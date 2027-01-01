package io.roomscanner.customer.engagement.tls;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MutualTlsTest {
  @TempDir static Path dir;
  private static final String PASSWORD = "test-only-password";
  private static MutualTls event;
  private static MutualTls notification;
  private static MutualTls other;

  private static void keytool(String... args) throws Exception {
    var command = new java.util.ArrayList<String>();
    command.add(
        Path.of(
                System.getProperty("java.home"),
                "bin",
                System.getProperty("os.name").startsWith("Windows") ? "keytool.exe" : "keytool")
            .toString());
    command.addAll(java.util.List.of(args));
    var process =
        new ProcessBuilder(command)
            .redirectErrorStream(true)
            .redirectOutput(ProcessBuilder.Redirect.DISCARD)
            .start();
    assertThat(process.waitFor(45, TimeUnit.SECONDS)).isTrue();
    assertThat(process.exitValue()).isZero();
  }

  @BeforeAll
  static void certificates() throws Exception {
    System.setProperty("sun.net.httpserver.maxReqTime", "1");
    System.setProperty("sun.net.httpserver.maxRspTime", "15");
    System.setProperty("sun.net.httpserver.timerMillis", "100");
    for (String name : java.util.List.of("event", "notification", "other")) {
      keytool(
          "-genkeypair",
          "-alias",
          name,
          "-dname",
          "CN=" + name,
          "-keyalg",
          "EC",
          "-groupname",
          "secp256r1",
          "-validity",
          "2",
          "-storetype",
          "PKCS12",
          "-keystore",
          dir.resolve(name + ".p12").toString(),
          "-storepass",
          PASSWORD,
          "-keypass",
          PASSWORD,
          "-ext",
          "SAN=dns:localhost,uri:urn:roomscanner:service:" + name);
      keytool(
          "-exportcert",
          "-rfc",
          "-alias",
          name,
          "-keystore",
          dir.resolve(name + ".p12").toString(),
          "-storepass",
          PASSWORD,
          "-file",
          dir.resolve(name + ".cer").toString());
    }
    var bundle = new StringBuilder();
    for (String name : java.util.List.of("event", "notification", "other"))
      bundle.append(java.nio.file.Files.readString(dir.resolve(name + ".cer")));
    java.nio.file.Files.writeString(dir.resolve("trust.pem"), bundle.toString());
    event = load("event");
    notification = load("notification");
    other = load("other");
  }

  private static MutualTls load(String name) {
    return MutualTls.load(dir.resolve(name + ".p12"), PASSWORD, dir.resolve("trust.pem"));
  }

  @Test
  void onlyTheExpectedWorkloadCanCallTheExactEndpoint() throws Exception {
    var calls = new AtomicInteger();
    try (var server =
        notification.listen(
            new InetSocketAddress("127.0.0.1", 0),
            "urn:roomscanner:service:event",
            "/v1/suggestions",
            body -> {
              calls.incrementAndGet();
              return body;
            })) {
      URI target = URI.create("https://localhost:" + server.port() + "/v1/suggestions");
      byte[] body = "{\"version\":1}".getBytes(StandardCharsets.UTF_8);
      assertThat(event.post(target, "urn:roomscanner:service:notification", body)).isEqualTo(body);
      assertThatThrownBy(() -> other.post(target, "urn:roomscanner:service:notification", body))
          .isInstanceOf(MutualTls.Unavailable.class);
      assertThatThrownBy(
              () ->
                  event.post(
                      target.resolve("/v1/other"), "urn:roomscanner:service:notification", body))
          .isInstanceOf(MutualTls.Unavailable.class);
      assertThatThrownBy(
              () -> event.post(target, "urn:roomscanner:service:notification", new byte[65537]))
          .isInstanceOf(MutualTls.Unavailable.class);
      assertThat(calls).hasValue(1);
    }
  }

  @Test
  void listenerFailuresAndUnavailablePeersFailClosed() {
    var address = new InetSocketAddress("127.0.0.1", 0);
    assertThatThrownBy(
            () ->
                notification.listen(
                    address, "urn:roomscanner:service:event", "/wrong", body -> body))
        .isInstanceOf(IllegalArgumentException.class);
    int port;
    try (var server =
        notification.listen(
            address,
            "urn:roomscanner:service:event",
            "/v1/eligibility",
            body -> {
              throw new IllegalStateException("unavailable");
            })) {
      port = server.port();
      assertThatThrownBy(
              () ->
                  notification.listen(
                      new InetSocketAddress("127.0.0.1", port),
                      "urn:roomscanner:service:event",
                      "/v1/eligibility",
                      body -> body))
          .isInstanceOf(IllegalStateException.class);
      assertThatThrownBy(
              () ->
                  event.post(
                      URI.create("https://localhost:" + port + "/v1/eligibility"),
                      "urn:roomscanner:service:notification",
                      new byte[0]))
          .isInstanceOf(MutualTls.Unavailable.class);
      assertThatThrownBy(
              () ->
                  event.post(
                      URI.create("https://127.0.0.1:" + port + "/v1/eligibility"),
                      "urn:roomscanner:service:notification",
                      new byte[0]))
          .isInstanceOf(MutualTls.Unavailable.class);
    }
    assertThatThrownBy(
            () ->
                event.post(
                    URI.create("https://localhost:" + port + "/v1/eligibility"),
                    "urn:roomscanner:service:notification",
                    new byte[0]))
        .isInstanceOf(MutualTls.Unavailable.class);
  }

  @Test
  void requestDeadlineIncludesTheEntireResponseBody() throws Exception {
    var context = testContext("notification");
    var server =
        com.sun.net.httpserver.HttpsServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    var executor = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor();
    var started = new java.util.concurrent.CountDownLatch(1);
    var release = new java.util.concurrent.CountDownLatch(1);
    server.setHttpsConfigurator(
        new com.sun.net.httpserver.HttpsConfigurator(context) {
          @Override
          public void configure(com.sun.net.httpserver.HttpsParameters parameters) {
            var settings = context.getDefaultSSLParameters();
            settings.setNeedClientAuth(true);
            parameters.setSSLParameters(settings);
          }
        });
    server.setExecutor(executor);
    server.createContext(
        "/",
        exchange -> {
          try (exchange) {
            exchange.getRequestBody().readAllBytes();
            exchange.sendResponseHeaders(200, 2);
            exchange.getResponseBody().write('a');
            exchange.getResponseBody().flush();
            started.countDown();
            try {
              release.await(8, TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
              Thread.currentThread().interrupt();
            }
          }
        });
    server.start();
    try {
      var target =
          URI.create("https://localhost:" + server.getAddress().getPort() + "/v1/eligibility");
      long start = System.nanoTime();
      assertThatThrownBy(
              () ->
                  event.post(
                      target,
                      "urn:roomscanner:service:notification",
                      new byte[0],
                      java.time.Duration.ofSeconds(2)))
          .isInstanceOf(MutualTls.Unavailable.class);
      assertThat(started.getCount()).isZero();
      assertThat(java.time.Duration.ofNanos(System.nanoTime() - start))
          .isLessThan(java.time.Duration.ofSeconds(6));
    } finally {
      release.countDown();
      server.stop(0);
      executor.shutdownNow();
    }
  }

  @Test
  void rejectsUnboundedOrInvalidRequestDeadlines() {
    var target = URI.create("https://localhost:8444/v1/eligibility");
    for (var timeout :
        new java.time.Duration[] {
          java.time.Duration.ZERO, java.time.Duration.ofMillis(-1), java.time.Duration.ofSeconds(11)
        }) {
      assertThatThrownBy(
              () ->
                  event.post(target, "urn:roomscanner:service:notification", new byte[0], timeout))
          .isInstanceOf(MutualTls.Unavailable.class);
    }
    assertThatThrownBy(
            () -> event.post(target, "urn:roomscanner:service:notification", new byte[0], null))
        .isInstanceOf(MutualTls.Unavailable.class);
  }

  @Test
  void rejectsTheWrongServerIdentityBeforeSendingTheBody() {
    var calls = new AtomicInteger();
    try (var server =
        other.listen(
            new InetSocketAddress("127.0.0.1", 0),
            "urn:roomscanner:service:event",
            "/v1/suggestions",
            body -> {
              calls.incrementAndGet();
              return body;
            })) {
      var uri = URI.create("https://localhost:" + server.port() + "/v1/suggestions");
      assertThatThrownBy(() -> event.post(uri, "urn:roomscanner:service:notification", new byte[0]))
          .isInstanceOf(MutualTls.Unavailable.class);
      assertThat(calls).hasValue(0);
    }
  }

  @Test
  void nestedRoundTripAuthenticatesBothWorkloads() {
    var checked = new AtomicInteger();
    try (var authority =
        event.listen(
            new InetSocketAddress("127.0.0.1", 0),
            "urn:roomscanner:service:notification",
            "/v1/eligibility",
            body -> {
              checked.incrementAndGet();
              return "{\"eligible\":true}".getBytes(StandardCharsets.UTF_8);
            })) {
      var eligibility = URI.create("https://localhost:" + authority.port() + "/v1/eligibility");
      try (var inbox =
          notification.listen(
              new InetSocketAddress("127.0.0.1", 0),
              "urn:roomscanner:service:event",
              "/v1/suggestions",
              body -> notification.post(eligibility, "urn:roomscanner:service:event", body))) {
        var target = URI.create("https://localhost:" + inbox.port() + "/v1/suggestions");
        var result =
            event.post(
                target,
                "urn:roomscanner:service:notification",
                "{}".getBytes(StandardCharsets.UTF_8));
        assertThat(new String(result, StandardCharsets.UTF_8)).isEqualTo("{\"eligible\":true}");
        assertThat(checked).hasValue(1);
      }
    }
  }

  private static javax.net.ssl.SSLContext testContext(String name) throws Exception {
    var keys = java.security.KeyStore.getInstance("PKCS12");
    try (var input = java.nio.file.Files.newInputStream(dir.resolve(name + ".p12"))) {
      keys.load(input, PASSWORD.toCharArray());
    }
    var km =
        javax.net.ssl.KeyManagerFactory.getInstance(
            javax.net.ssl.KeyManagerFactory.getDefaultAlgorithm());
    km.init(keys, PASSWORD.toCharArray());
    var trust = java.security.KeyStore.getInstance("PKCS12");
    trust.load(null, null);
    try (var input = java.nio.file.Files.newInputStream(dir.resolve("trust.pem"))) {
      int n = 0;
      for (var cert :
          java.security.cert.CertificateFactory.getInstance("X.509").generateCertificates(input))
        trust.setCertificateEntry("test-" + n++, cert);
    }
    var tm =
        javax.net.ssl.TrustManagerFactory.getInstance(
            javax.net.ssl.TrustManagerFactory.getDefaultAlgorithm());
    tm.init(trust);
    var context = javax.net.ssl.SSLContext.getInstance("TLS");
    context.init(km.getKeyManagers(), tm.getTrustManagers(), null);
    return context;
  }

  @Test
  void partialRequestBodyCannotHoldAListenerWorker() throws Exception {
    var context = testContext("event");
    var calls = new AtomicInteger();
    try (var server =
            notification.listen(
                new InetSocketAddress("127.0.0.1", 0),
                "urn:roomscanner:service:event",
                "/v1/suggestions",
                body -> {
                  calls.incrementAndGet();
                  return body;
                });
        var socket =
            (javax.net.ssl.SSLSocket)
                context.getSocketFactory().createSocket("localhost", server.port())) {
      socket.setSoTimeout(6000);
      socket.startHandshake();
      socket
          .getOutputStream()
          .write(
              ("POST /v1/suggestions HTTP/1.1\r\nHost: localhost\r\n"
                      + "Content-Type: application/json\r\nContent-Length: 100\r\n\r\n{")
                  .getBytes(StandardCharsets.US_ASCII));
      socket.getOutputStream().flush();
      try {
        assertThat(socket.getInputStream().read()).isEqualTo(-1);
      } catch (javax.net.ssl.SSLException closed) {
        // The server may close the TLS connection with an alert.
      }
      assertThat(calls).hasValue(0);
    }
  }

  @Test
  void rejectsUnsupportedAndOversizedRequests() throws Exception {
    var client =
        java.net.http.HttpClient.newBuilder()
            .sslContext(testContext("event"))
            .version(java.net.http.HttpClient.Version.HTTP_1_1)
            .build();
    try (var server =
        notification.listen(
            new InetSocketAddress("127.0.0.1", 0),
            "urn:roomscanner:service:event",
            "/v1/suggestions",
            body -> body)) {
      var target = URI.create("https://localhost:" + server.port() + "/v1/suggestions");
      for (var test :
          java.util.List.of(
              new Object[] {"text/plain", "identity", new byte[1], 415},
              new Object[] {"application/json", "gzip", new byte[1], 415},
              new Object[] {"application/json", "identity", new byte[65537], 413})) {
        var request =
            java.net.http.HttpRequest.newBuilder(target)
                .header("Content-Type", (String) test[0])
                .header("Content-Encoding", (String) test[1])
                .POST(java.net.http.HttpRequest.BodyPublishers.ofByteArray((byte[]) test[2]))
                .build();
        assertThat(
                client
                    .send(request, java.net.http.HttpResponse.BodyHandlers.discarding())
                    .statusCode())
            .isEqualTo(test[3]);
      }
    }
  }

  @Test
  void trustManagerDelegatesEveryTlsModeAndChecksTheWorkload() throws Exception {
    var store = java.security.KeyStore.getInstance("PKCS12");
    try (var input = java.nio.file.Files.newInputStream(dir.resolve("event.p12"))) {
      store.load(input, PASSWORD.toCharArray());
    }
    var chain =
        new java.security.cert.X509Certificate[] {
          (java.security.cert.X509Certificate) store.getCertificate("event")
        };
    var delegate = org.mockito.Mockito.mock(javax.net.ssl.X509ExtendedTrustManager.class);
    var trust = new MutualTls.PeerTrust(delegate, "urn:roomscanner:service:event");
    try (var socket = new java.net.Socket()) {
      var engine = testContext("event").createSSLEngine();
      trust.checkServerTrusted(chain, "EC");
      trust.checkServerTrusted(chain, "EC", socket);
      trust.checkServerTrusted(chain, "EC", engine);
      trust.checkClientTrusted(chain, "EC");
      trust.checkClientTrusted(chain, "EC", socket);
      trust.checkClientTrusted(chain, "EC", engine);
      trust.getAcceptedIssuers();
      var wrong = new MutualTls.PeerTrust(delegate, "urn:roomscanner:service:notification");
      assertThatThrownBy(() -> wrong.checkServerTrusted(chain, "EC"))
          .isInstanceOf(java.security.cert.CertificateException.class);
    }
  }

  @Test
  void refusesToListenWithoutBoundedServerTimeouts() {
    String previous = System.getProperty("sun.net.httpserver.maxReqTime");
    try {
      System.setProperty("sun.net.httpserver.maxReqTime", "invalid");
      assertThatThrownBy(
              () ->
                  notification.listen(
                      new InetSocketAddress("127.0.0.1", 0),
                      "urn:roomscanner:service:event",
                      "/v1/suggestions",
                      body -> body))
          .isInstanceOf(IllegalStateException.class);
    } finally {
      System.setProperty("sun.net.httpserver.maxReqTime", previous);
    }
  }

  @Test
  void refusesInsecureTargetsAndMissingMaterial() {
    assertThatThrownBy(
            () ->
                event.post(
                    URI.create("http://localhost/v1/suggestions"),
                    "urn:roomscanner:service:notification",
                    new byte[0]))
        .isInstanceOf(MutualTls.Unavailable.class);
    assertThatThrownBy(
            () -> MutualTls.load(dir.resolve("missing"), PASSWORD, dir.resolve("trust.pem")))
        .isInstanceOf(IllegalStateException.class);
  }
}
