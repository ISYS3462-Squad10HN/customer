package io.roomscanner.customer.identity.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.roomscanner.customer.identity.adapters.out.jdbc.H2Stores;
import io.roomscanner.customer.identity.application.CircuitBreaker;
import io.roomscanner.customer.identity.application.SignInPorts.CredentialStore;
import io.roomscanner.customer.identity.config.IdentityRegistrationConfiguration.IdentityDatabases;
import io.roomscanner.customer.identity.config.IdentityRegistrationProperties.Database;
import io.roomscanner.customer.identity.domain.ShardId;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

/**
 * A shard that accepts connections and then stops answering (#95, CP-LOGIN-U06), on the real pool
 * and driver. Needs the disposable PostgreSQL of PostgresRegistrationTest; skipped without it.
 */
@EnabledIfEnvironmentVariable(named = "IDENTITY_TEST_JDBC_URL", matches = ".+")
class StalledShardTest {
  private static final String URL = System.getenv("IDENTITY_TEST_JDBC_URL");
  private static final String USER = System.getenv("IDENTITY_TEST_JDBC_USER");
  private static final String PASSWORD = System.getenv("IDENTITY_TEST_JDBC_PASSWORD");

  /** The 4 second limit plus room for a slow machine. */
  private static final Duration LIMIT = Duration.ofSeconds(8);

  /** Forwards to PostgreSQL. While stalled, it swallows each login read and never answers it. */
  static final class StallingProxy implements AutoCloseable {
    private final ServerSocket server = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
    private final Set<Socket> sockets = ConcurrentHashMap.newKeySet();
    final AtomicInteger swallowed = new AtomicInteger();
    volatile boolean stalled;

    StallingProxy(String host, int port) throws IOException {
      Thread.ofVirtual()
          .start(
              () -> {
                try {
                  while (true) {
                    Socket client = server.accept();
                    Socket database = new Socket(host, port);
                    sockets.add(client);
                    sockets.add(database);
                    pump(client, database, true);
                    pump(database, client, false);
                  }
                } catch (IOException closed) {
                  // The test is over.
                }
              });
    }

    private void pump(Socket from, Socket to, boolean requests) {
      Thread.ofVirtual()
          .start(
              () -> {
                byte[] buffer = new byte[65536];
                boolean silent = false;
                try (from;
                    to) {
                  int read;
                  while ((read = from.getInputStream().read(buffer)) >= 0) {
                    if (requests && stalled && !silent) {
                      var text = new String(buffer, 0, read, StandardCharsets.ISO_8859_1);
                      silent = text.contains("password_hash");
                      if (silent) {
                        swallowed.incrementAndGet();
                      }
                    }
                    if (!silent) {
                      to.getOutputStream().write(buffer, 0, read);
                    }
                  }
                } catch (IOException closed) {
                  // Either side ended the connection.
                }
              });
    }

    @Override
    public void close() throws IOException {
      server.close();
      for (Socket socket : sockets) {
        socket.close();
      }
    }
  }

  @Test
  void aStalledReadEndsInTimeAndTheShardRecoversWhileTheOtherKeepsWorking() throws Exception {
    String schema = "stall_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    var admin = JdbcClient.create(new DriverManagerDataSource(URL, USER, PASSWORD));
    admin.sql("CREATE SCHEMA " + schema).update();
    String direct = URL + (URL.contains("?") ? "&" : "?") + "currentSchema=" + schema;
    var schemaScripts = new ResourceDatabasePopulator();
    H2Stores.SHARD_MIGRATIONS.forEach(file -> schemaScripts.addScript(new ClassPathResource(file)));
    schemaScripts.execute(new DriverManagerDataSource(direct, USER, PASSWORD));
    var address = URI.create(URL.substring("jdbc:".length()));

    try (var proxy = new StallingProxy(address.getHost(), address.getPort());
        var databases =
            new IdentityDatabases(
                new IdentityRegistrationProperties(
                    new Database(direct, USER, PASSWORD),
                    Map.of(
                        "a",
                        new Database(
                            direct.replace(
                                address.getAuthority(), "127.0.0.1:" + proxy.server.getLocalPort()),
                            USER,
                            PASSWORD),
                        "b",
                        new Database(direct, USER, PASSWORD)),
                    "unused",
                    null,
                    null,
                    null,
                    null))) {
      var nanos = new AtomicLong();
      var stores = IdentityRegistrationConfiguration.credentialStores(databases.shards, nanos::get);
      var stalling = stores.get(ShardId.A);
      var healthy = stores.get(ShardId.B);
      assertThat(
              JdbcClient.create(databases.shards.get(ShardId.A))
                  .sql("SHOW statement_timeout")
                  .query(String.class)
                  .single())
          .isEqualTo("3s");
      assertAnswers(stalling);

      proxy.stalled = true;
      for (int i = 1; i <= 3; i++) {
        assertEndsInTime(stalling);
        // The read was on the wire, not waiting for a connection.
        assertThat(proxy.swallowed).hasValue(i);
        assertAnswers(healthy);
      }
      assertRefusedAtOnce(stalling);
      assertAnswers(healthy);

      // A probe that stalls as well gives its place back.
      nanos.addAndGet(CircuitBreaker.Settings.LOGIN.openFor().toNanos());
      assertEndsInTime(stalling);
      assertThat(proxy.swallowed).hasValue(4);
      assertRefusedAtOnce(stalling);

      proxy.stalled = false;
      nanos.addAndGet(CircuitBreaker.Settings.LOGIN.openFor().toNanos());
      assertAnswers(stalling);
      assertAnswers(stalling);
    } finally {
      admin.sql("DROP SCHEMA IF EXISTS " + schema + " CASCADE").update();
    }
  }

  private static void assertAnswers(CredentialStore store) {
    assertThat(store.credentials(UUID.randomUUID())).isEmpty();
  }

  /** Sign-in answers 503 for any exception from a store (LocalSignInServiceTest). */
  private static void assertEndsInTime(CredentialStore store) {
    long start = System.nanoTime();
    assertThatThrownBy(() -> store.credentials(UUID.randomUUID()))
        .isNotInstanceOf(CircuitBreaker.OpenException.class);
    assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(LIMIT);
  }

  private static void assertRefusedAtOnce(CredentialStore store) {
    assertThatThrownBy(() -> store.credentials(UUID.randomUUID()))
        .isInstanceOf(CircuitBreaker.OpenException.class);
  }
}
