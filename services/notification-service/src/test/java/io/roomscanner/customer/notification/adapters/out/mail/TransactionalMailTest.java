package io.roomscanner.customer.notification.adapters.out.mail;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import io.roomscanner.customer.notification.application.Delivery.Kind;
import io.roomscanner.customer.notification.application.Delivery.MailResult;
import io.roomscanner.customer.notification.application.Delivery.VerifiedMailbox;
import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.Optional;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.Executors;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManagerFactory;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;

@Isolated
class TransactionalMailTest {
  private static SSLContext tls;

  @BeforeAll
  static void createLoopbackCertificate() throws Exception {
    Path directory = Files.createTempDirectory("notification-smtp-");
    Path store = directory.resolve("smtp.p12");
    try {
      String password = UUID.randomUUID().toString();
      String tool = System.getProperty("os.name").startsWith("Windows") ? "keytool.exe" : "keytool";
      var keytool =
          new ProcessBuilder(
                  Path.of(System.getProperty("java.home"), "bin", tool).toString(),
                  "-genkeypair",
                  "-alias",
                  "smtp",
                  "-keystore",
                  store.toString(),
                  "-storetype",
                  "PKCS12",
                  "-storepass",
                  password,
                  "-keyalg",
                  "RSA",
                  "-dname",
                  "CN=localhost",
                  "-ext",
                  "SAN=dns:localhost",
                  "-validity",
                  "1")
              .redirectErrorStream(true)
              .redirectOutput(ProcessBuilder.Redirect.DISCARD)
              .start();
      assertEquals(0, keytool.waitFor());
      var keys = KeyStore.getInstance(store.toFile(), password.toCharArray());
      var managers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
      managers.init(keys, password.toCharArray());
      var trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
      trust.init(keys);
      tls = SSLContext.getInstance("TLS");
      tls.init(managers.getKeyManagers(), trust.getTrustManagers(), null);
    } finally {
      Files.deleteIfExists(store);
      Files.deleteIfExists(directory);
    }
  }

  private static final String CLIENT = "notification.roomscanner.internal";
  private static final String FROM = "notifications@example.test";
  private static final String TO = "guest@example.test";
  private static final UUID USER = UUID.randomUUID(),
      ID = UUID.randomUUID(),
      BOOKING = UUID.randomUUID();

  @Test
  void sendsBookingAndExpiryOverAuthenticatedTls() throws Exception {
    String raw = exercise(Kind.BOOKING_CONFIRMED, "localhost", true, true);
    var message =
        new MimeMessage(
            Session.getInstance(new Properties()),
            new ByteArrayInputStream(raw.getBytes(StandardCharsets.US_ASCII)));
    assertEquals(Kind.BOOKING_CONFIRMED.title, message.getSubject());
    assertEquals(TO, message.getAllRecipients()[0].toString());
    assertTrue(message.getContent().toString().contains("Trips"));
    assertFalse(raw.contains(USER.toString()));
    assertFalse(raw.contains(BOOKING.toString()));
    assertFalse(raw.contains(ID.toString()));
    String retry = exercise(Kind.BOOKING_CONFIRMED, "localhost", true, false);
    assertTrue(retry.contains(message.getMessageID()));
    assertTrue(
        exercise(Kind.MEMBERSHIP_EXPIRED, "localhost", true, true).contains("Premium membership"));
  }

  @Test
  void refusesPlaintextAndWrongCertificateHost() throws Exception {
    assertEquals("", exercise(Kind.BOOKING_CONFIRMED, "localhost", false, false));
    assertEquals("", exercise(Kind.MEMBERSHIP_EXPIRED, "127.0.0.1", true, false));
    assertEquals("", exercise(Kind.MEMBERSHIP_EXPIRED, "localhost", true, false, false));
  }

  @Test
  void passesVerifiedLookupTheRemainingBudgetForTheExactRecipient() {
    var budget = java.time.Duration.ofSeconds(3);
    var lookups = new java.util.concurrent.atomic.AtomicInteger();
    var relay =
        sender(
            (id, remaining) -> {
              assertEquals(USER, id);
              assertTrue(remaining.isPositive());
              assertTrue(remaining.compareTo(budget) <= 0);
              lookups.incrementAndGet();
              return Optional.empty();
            });
    assertEquals(
        MailResult.FAILED, relay.sendWithin(USER, ID, Kind.BOOKING_CONFIRMED, BOOKING, budget));
    assertEquals(1, lookups.get());
    assertEquals(
        MailResult.RETRY,
        relay.sendWithin(USER, ID, Kind.BOOKING_CONFIRMED, BOOKING, java.time.Duration.ZERO));
    assertEquals(1, lookups.get());
  }

  @Test
  void ignoredLookupInterruptCannotStartALateSubmission() throws Exception {
    var lookup = new java.util.concurrent.CompletableFuture<Optional<String>>();
    var entered = new java.util.concurrent.CompletableFuture<Thread>();
    try (var server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
        var pool = Executors.newVirtualThreadPerTaskExecutor()) {
      server.setSoTimeout(300);
      var relay =
          new TransactionalMail(
              (id, remaining) -> {
                entered.complete(Thread.currentThread());
                return lookup.join();
              },
              server.getInetAddress().getHostAddress(),
              server.getLocalPort(),
              FROM,
              "test",
              "test",
              new Properties());
      assertEquals(
          MailResult.RETRY,
          relay.sendWithin(USER, ID, Kind.BOOKING_CONFIRMED, BOOKING, java.time.Duration.ZERO));
      assertFalse(entered.isDone());
      var call =
          pool.submit(
              () ->
                  relay.sendWithin(
                      USER, ID, Kind.BOOKING_CONFIRMED, BOOKING, java.time.Duration.ofSeconds(1)));
      try {
        var worker = entered.get(5, java.util.concurrent.TimeUnit.SECONDS);
        assertEquals(MailResult.RETRY, call.get(4, java.util.concurrent.TimeUnit.SECONDS));
        lookup.complete(Optional.of(TO));
        assertTrue(worker.join(java.time.Duration.ofSeconds(3)));
        assertThrows(java.net.SocketTimeoutException.class, server::accept);
      } finally {
        lookup.complete(Optional.empty());
      }
    }
  }

  @Test
  void stalledGreetingIsDisconnectedBeforeThePerReadTimeout() throws Exception {
    try (var server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"));
        var pool = Executors.newVirtualThreadPerTaskExecutor()) {
      server.setSoTimeout(4000);
      var relay =
          new TransactionalMail(
              (id, remaining) -> Optional.of(TO),
              "127.0.0.1",
              server.getLocalPort(),
              FROM,
              "test",
              "test",
              new Properties());
      var call =
          pool.submit(
              () ->
                  relay.sendWithin(
                      USER, ID, Kind.MEMBERSHIP_EXPIRED, null, java.time.Duration.ofSeconds(2)));
      try (var stalled = server.accept()) {
        assertEquals(MailResult.RETRY, call.get(4, java.util.concurrent.TimeUnit.SECONDS));
        stalled.setSoTimeout(1000);
        assertEquals(-1, stalled.getInputStream().read());
      }
    }
  }

  private static TransactionalMail sender(VerifiedMailbox lookup) {
    return new TransactionalMail(lookup, "localhost", 587, FROM, "test", "test", new Properties());
  }

  @Test
  void holdsUnsupportedChannelsAndInvalidContactWithoutSending() {
    var relay =
        sender(
            (id, remaining) -> {
              throw new AssertionError("unexpected lookup");
            });
    for (var kind : Kind.values())
      if (kind != Kind.MEMBERSHIP_EXPIRED)
        assertEquals(MailResult.FAILED, relay.send(USER, ID, kind, null));
    assertEquals(MailResult.FAILED, relay.send(USER, ID, Kind.MEMBERSHIP_EXPIRED, BOOKING));
    assertEquals(MailResult.FAILED, relay.send(null, ID, Kind.MEMBERSHIP_EXPIRED, null));
    assertEquals(
        MailResult.FAILED,
        sender((id, remaining) -> Optional.empty())
            .send(USER, ID, Kind.BOOKING_CONFIRMED, BOOKING));
    for (String bad :
        new String[] {
          "a@example.test\\nBcc: b@example.test",
          "Name <a@example.test>",
          "a@example.test,b@example.test"
        })
      assertEquals(
          MailResult.FAILED,
          sender((id, remaining) -> Optional.of(bad))
              .send(USER, ID, Kind.MEMBERSHIP_EXPIRED, null));
    assertEquals(
        MailResult.RETRY,
        sender(
                (id, remaining) -> {
                  throw new IllegalStateException();
                })
            .send(USER, ID, Kind.MEMBERSHIP_EXPIRED, null));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new TransactionalMail(
                (id, remaining) -> Optional.empty(),
                "localhost",
                0,
                FROM,
                "test",
                "test",
                new Properties()));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new TransactionalMail(
                (id, remaining) -> Optional.empty(),
                "localhost",
                587,
                "bad",
                "test",
                "test",
                new Properties()));
  }

  @Test
  void wiringNeedsExplicitSwitchesAndPrivateLookup() {
    var runner =
        new org.springframework.boot.test.context.runner.ApplicationContextRunner()
            .withUserConfiguration(TransactionalMail.Wiring.class)
            .withPropertyValues(
                "notification.delivery.enabled=true", "notification.mail.enabled=true");
    runner.run(
        c ->
            org.assertj.core.api.Assertions.assertThat(c).doesNotHaveBean(TransactionalMail.class));
    var enabled =
        runner.withPropertyValues(
            "notification.mail.smtp.enabled=true",
            "notification.mail.smtp.host=localhost",
            "notification.mail.smtp.from=" + FROM,
            "notification.mail.smtp.username=test",
            "notification.mail.smtp.password=test");
    enabled.run(c -> org.assertj.core.api.Assertions.assertThat(c).hasFailed());
    enabled
        .withBean(VerifiedMailbox.class, () -> (id, remaining) -> Optional.empty())
        .run(
            c ->
                org.assertj.core.api.Assertions.assertThat(c)
                    .hasSingleBean(
                        io.roomscanner.customer.notification.application.Delivery.Relay.class));
  }

  private static String exercise(Kind kind, String host, boolean advertiseTls, boolean accepted)
      throws Exception {
    return exercise(kind, host, advertiseTls, accepted, true);
  }

  private static String exercise(
      Kind kind, String host, boolean advertiseTls, boolean accepted, boolean auth)
      throws Exception {
    try (var server = new ServerSocket(0, 1, InetAddress.getByName(host));
        var executor = Executors.newVirtualThreadPerTaskExecutor()) {
      server.setSoTimeout(10000);
      var result =
          executor.submit(
              () -> receive(server, advertiseTls, accepted, host.equals("localhost"), auth));
      var settings = new Properties();
      settings.put("mail.smtp.ssl.socketFactory", tls.getSocketFactory());
      var relay =
          new TransactionalMail(
              (id, remaining) -> {
                assertEquals(USER, id);
                return Optional.of(TO);
              },
              host,
              server.getLocalPort(),
              FROM,
              "test",
              "test",
              settings);
      var sent = relay.send(USER, ID, kind, kind == Kind.BOOKING_CONFIRMED ? BOOKING : null);
      String raw = result.get();
      assertEquals(accepted ? MailResult.ACCEPTED : MailResult.RETRY, sent);
      return raw;
    }
  }

  private static BufferedReader reader(Socket socket) throws Exception {
    return new BufferedReader(
        new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII));
  }

  private static PrintWriter writer(Socket socket) throws Exception {
    return new PrintWriter(socket.getOutputStream(), true, StandardCharsets.US_ASCII);
  }

  private static String receive(
      ServerSocket server,
      boolean advertiseTls,
      boolean accepted,
      boolean matchingHost,
      boolean auth)
      throws Exception {
    try (Socket socket = server.accept()) {
      socket.setSoTimeout(5000);
      var in = reader(socket);
      var out = writer(socket);
      out.println("220 localhost");
      assertEquals("EHLO " + CLIENT, in.readLine());
      if (!advertiseTls) {
        out.println("250 localhost");
        String next = in.readLine();
        if ("QUIT".equals(next)) out.println("221 bye");
        else if (next != null) fail("Plaintext envelope attempted");
        return "";
      }
      out.println("250-localhost");
      out.println("250 STARTTLS");
      assertEquals("STARTTLS", in.readLine());
      out.println("220 begin TLS");
      try (var secure =
          (SSLSocket)
              tls.getSocketFactory().createSocket(socket, "localhost", socket.getPort(), true)) {
        secure.setUseClientMode(false);
        secure.setSoTimeout(5000);
        secure.startHandshake();
        in = reader(secure);
        out = writer(secure);
        if (matchingHost) {
          assertEquals("EHLO " + CLIENT, in.readLine());
          if (!auth) {
            out.println("250 localhost");
            assertEquals("QUIT", in.readLine());
            out.println("221 bye");
            return "";
          }
          out.println("250-localhost");
          out.println("250 AUTH LOGIN");
          assertEquals("AUTH LOGIN", in.readLine());
          out.println("334 VXNlcm5hbWU6");
          assertEquals("dGVzdA==", in.readLine());
          out.println("334 UGFzc3dvcmQ6");
          assertEquals("dGVzdA==", in.readLine());
          out.println("235 OK");
        }
        StringBuilder body = new StringBuilder();
        for (String line; (line = in.readLine()) != null; ) {
          if (!matchingHost) fail("Client continued after hostname mismatch");
          if (line.equals("QUIT")) {
            out.println("221 bye");
            break;
          } else if (line.equals("DATA")) {
            out.println("354 send");
            while ((line = in.readLine()) != null && !line.equals("."))
              body.append(line).append("\r\n");
            out.println(accepted ? "250 queued" : "451 retry");
          } else out.println("250 OK");
        }
        return body.toString();
      } catch (SSLException | SocketException rejected) {
        // The client can close the connection during the handshake on a name mismatch.
        if (matchingHost) throw rejected;
        return "";
      }
    }
  }
}
