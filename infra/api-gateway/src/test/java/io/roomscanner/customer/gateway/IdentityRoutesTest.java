package io.roomscanner.customer.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.slf4j.LoggerFactory;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.json.JsonMapper;

/** The routes of the default profile, in front of a stand-in for Identity. */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "spring.cloud.discovery.enabled=true",
      "eureka.client.enabled=false",
      "roomscanner.gateway.auth.response-timeout=700ms",
      "roomscanner.gateway.trusted-peers=127.0.0.1,10.0.0.2"
    })
@ExtendWith(OutputCaptureExtension.class)
class IdentityRoutesTest {
  private static final String REFRESH_COOKIE =
      "rs_refresh=synthetic; Path=/api/auth; Secure; HttpOnly; SameSite=Strict";
  private static final AtomicInteger SEEN = new AtomicInteger();
  private static final CountDownLatch DONE = new CountDownLatch(1);
  private static final ExecutorService EXECUTOR = Executors.newVirtualThreadPerTaskExecutor();
  private static final HttpServer IDENTITY = start(IdentityRoutesTest::echo, EXECUTOR);
  private static final AtomicInteger CUSTOMERS = new AtomicInteger();

  @LocalServerPort private int port;
  private final HttpClient client =
      HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();

  /** Every test calls from its own address, so they do not share a limit. */
  private String customer = "203.0.113." + CUSTOMERS.incrementAndGet();

  private void restartLimit() {
    customer = "203.0.113." + CUSTOMERS.incrementAndGet();
  }

  @DynamicPropertySource
  static void discovery(DynamicPropertyRegistry properties) {
    properties.add(
        "spring.cloud.discovery.client.simple.instances.identity-service[0].uri",
        () -> "http://127.0.0.1:" + IDENTITY.getAddress().getPort());
  }

  @AfterAll
  static void stop() {
    DONE.countDown();
    IDENTITY.stop(0);
    EXECUTOR.shutdownNow();
  }

  @BeforeEach
  void identityIsReady() {
    var attempt = new AtomicInteger();
    await()
        .atMost(Duration.ofSeconds(25))
        .untilAsserted(
            () ->
                assertThat(
                        send("192.0.2." + attempt.incrementAndGet(), "POST", "sessions", "{}")
                            .statusCode())
                    .isEqualTo(200));
  }

  @Test
  void forwardsEachContractOperationWithWhatIdentityNeeds() throws Exception {
    for (String operation :
        List.of(
            "POST /auth/registrations",
            "POST /auth/activations",
            "POST /auth/activations/resend",
            "POST /auth/sessions",
            "POST /auth/tokens/refresh",
            "POST /auth/password-resets",
            "POST /auth/password-resets/confirm",
            "POST /auth/sso/registrations",
            "DELETE /auth/sessions/current")) {
      String[] parts = operation.split(" /auth/");
      var response = send(customer, parts[0], parts[1], "{\"a\":1}");

      assertThat(response.statusCode()).as(operation).isEqualTo(200);
      var seen = new JsonMapper().readTree(response.body());
      assertThat(seen.path("request").asString()).isEqualTo(operation);
      assertThat(seen.path("body").asString()).isEqualTo("{\"a\":1}");
      assertThat(seen.path("cookie").asString()).isEqualTo("rs_refresh=old");
      assertThat(seen.path("authorization").asString()).isEqualTo("Bearer fixture");
      // Only the gateway may name a customer or prove that it is the gateway.
      assertThat(seen.path("customer").asString()).isEqualTo("none");
      assertThat(seen.path("gateway").asString()).isEqualTo("none");
      assertThat(response.headers().allValues("Set-Cookie")).containsExactly(REFRESH_COOKIE);
    }
  }

  @Test
  void forwardsTheSsoRedirectAndItsQueryUnchanged() throws Exception {
    var start = send(customer, "GET", "sso/google/authorization?returnTo=%2Ftrips%3Fpage%3D2", "");
    assertThat(new JsonMapper().readTree(start.body()).path("request").asString())
        .isEqualTo("GET /auth/sso/google/authorization?returnTo=%2Ftrips%3Fpage%3D2");

    var redirect = send(customer, "GET", "sso/google/callback?code=redirect&state=s", "");
    assertThat(redirect.statusCode()).isEqualTo(302);
    assertThat(redirect.headers().firstValue("Location"))
        .contains("https://accounts.example.test/authorize?state=s");
  }

  @Test
  void theGeneralLimitGuardsEveryProfileRoute() throws Exception {
    for (int i = 0; i < 60; i++) {
      assertThat(profile("GET", "me", "").statusCode()).isEqualTo(200);
    }
    int before = SEEN.get();
    for (String operation :
        List.of("GET me", "PATCH me", "PUT me/avatar", "GET avatars/a-link_1")) {
      String[] parts = operation.split(" ");
      var refused = profile(parts[0], parts[1], parts[0].equals("GET") ? "" : "{}");
      // RateLimited in the browser contract.
      assertThat(refused.statusCode()).as(operation).isEqualTo(429);
      assertThat(refused.headers().firstValue("Retry-After").map(Integer::parseInt).orElseThrow())
          .as(operation)
          .isBetween(1, 60);
      assertThat(refused.headers().firstValue("Content-Type").orElseThrow())
          .startsWith("application/json");
      var error = new JsonMapper().readTree(refused.body());
      assertThat(error.path("code").asString()).isEqualTo("RATE_LIMITED");
      assertThat(error.path("message").asString()).isNotBlank();
      assertThat(error.path("traceId").asString()).isNotBlank();
    }
    assertThat(SEEN).hasValue(before);
    // The two allowances are separate.
    assertThat(send(customer, "POST", "sessions", "{}").statusCode()).isEqualTo(200);
  }

  @Test
  void forwardsAPictureOfFiveMegabytesAndItsLinks() throws Exception {
    var put =
        client.send(
            picture(5 * 1024 * 1024).build(),
            HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    assertThat(put.statusCode()).isEqualTo(200);
    var seen = new JsonMapper().readTree(put.body());
    assertThat(seen.path("request").asString()).isEqualTo("PUT /customers/me/avatar");
    assertThat(seen.path("authorization").asString()).isEqualTo("Bearer fixture");
    assertThat(seen.path("customer").asString()).isEqualTo("none");
    assertThat(seen.path("body").asString()).hasSize(5 * 1024 * 1024);

    int before = SEEN.get();
    var refused =
        client.send(
            picture(5 * 1024 * 1024 + 1).build(),
            HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    assertThat(refused.statusCode()).isEqualTo(413);
    assertThat(refused.body()).contains("PAYLOAD_TOO_LARGE", "5 MB");
    assertThat(SEEN).hasValue(before);

    var image =
        client.send(
            HttpRequest.newBuilder(
                    URI.create("http://127.0.0.1:" + port + "/api/customers/avatars/a-link_1"))
                .build(),
            HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    assertThat(new JsonMapper().readTree(image.body()).path("request").asString())
        .isEqualTo("GET /customers/avatars/a-link_1");
  }

  private HttpRequest.Builder picture(int bytes) {
    return HttpRequest.newBuilder(
            URI.create("http://127.0.0.1:" + port + "/api/customers/me/avatar"))
        .timeout(Duration.ofSeconds(10))
        .header("Authorization", "Bearer fixture")
        .header(IdentitySessionGatewayFilterFactory.CUSTOMER_HEADER, "forged")
        .PUT(HttpRequest.BodyPublishers.ofString("p".repeat(bytes)));
  }

  @Test
  void forwardsTheProfileOutsideTheAuthLimit() throws Exception {
    for (int i = 0; i < 11; i++) {
      var read = new JsonMapper().readTree(profile("GET", "me", "").body());
      assertThat(read.path("request").asString()).isEqualTo("GET /customers/me");
      assertThat(read.path("authorization").asString()).isEqualTo("Bearer fixture");
      assertThat(read.path("customer").asString()).isEqualTo("none");
    }
    var edited =
        new JsonMapper().readTree(profile("PATCH", "me", "{\"passportNumber\":null}").body());
    assertThat(edited.path("request").asString()).isEqualTo("PATCH /customers/me");
    assertThat(edited.path("body").asString()).isEqualTo("{\"passportNumber\":null}");
    assertThat(edited.path("type").asString()).isEqualTo("application/merge-patch+json");
    assertThat(send(customer, "POST", "sessions", "{}").statusCode()).isEqualTo(200);

    int before = SEEN.get();
    assertThat(profile("DELETE", "me", "").statusCode()).isEqualTo(404);
    assertThat(profile("GET", "019af234-5100-7000-8d00-00000000000b", "").statusCode())
        .isEqualTo(404);
    assertThat(profile("GET", "me/internal", "").statusCode()).isEqualTo(404);
    assertThat(SEEN).hasValue(before);
  }

  @Test
  void keepsOtherMethodsAndPathsOut() throws Exception {
    int before = SEEN.get();
    for (String operation :
        List.of(
            "GET sessions",
            "GET registrations",
            "POST sessions/current",
            "POST sso/google/callback",
            "GET sso/google/internal",
            "GET sso/registrations",
            "POST internal",
            "DELETE sessions")) {
      String[] parts = operation.split(" ");
      assertThat(send(customer, parts[0], parts[1], "").statusCode()).as(operation).isEqualTo(404);
    }
    assertThat(SEEN).hasValue(before);
  }

  @Test
  void checksTheCompleteUtf8BodyBeforeDispatchingIdentityWrites() throws Exception {
    String json = "{\"fixture\":\"東京\"}";
    String atLimit = json + " ".repeat(16_384 - json.getBytes(StandardCharsets.UTF_8).length);
    for (String method : List.of("POST", "PATCH", "DELETE")) {
      for (boolean streamed : List.of(true, false)) {
        int before = SEEN.get();
        var accepted = write(method, atLimit, streamed, "Identity");
        assertThat(accepted.statusCode()).isEqualTo(200);
        assertThat(new JsonMapper().readTree(accepted.body()).path("body").asString())
            .isEqualTo(atLimit);
        assertThat(SEEN).hasValue(before + 1);

        var refused = write(method, atLimit + " ", streamed);
        assertThat(refused.statusCode()).as("%s streamed=%s", method, streamed).isEqualTo(413);
        assertThat(refused.headers().firstValue("Cache-Control")).contains("no-store");
        assertThat(refused.body()).contains("PAYLOAD_TOO_LARGE", "traceId").doesNotContain("東京");
        assertThat(SEEN).hasValue(before + 1);
      }
    }
  }

  @Test
  void forwardsEmptyWritesAndKeepsTheDeclaredLengthCheckOnReads() throws Exception {
    for (String method : List.of("POST", "DELETE")) {
      var response = write(method, "", true);
      assertThat(response.statusCode()).isEqualTo(200);
      assertThat(new JsonMapper().readTree(response.body()).path("body").asString()).isEmpty();
    }
    int before = SEEN.get();
    assertThat(profile("GET", "me", "x".repeat(16_385)).statusCode()).isEqualTo(413);
    for (String path : List.of("sso/google/authorization", "sso/google/callback")) {
      assertThat(send(customer, "GET", path, "x".repeat(16_385)).statusCode()).isEqualTo(413);
    }
    assertThat(SEEN).hasValue(before);
  }

  @Test
  void rejectsUnsupportedContentEncodingsBeforeIdentitySeesAnyWrite() throws Exception {
    int before = SEEN.get();
    for (String method : List.of("POST", "PATCH", "DELETE")) {
      for (var refused :
          List.of(
              write(method, "{}", false, "gzip"),
              write(method, "{}", true, "identity, gzip"),
              write(method, "{}", true, "identity", "br"))) {
        assertThat(refused.statusCode()).isEqualTo(415);
        assertThat(refused.headers().firstValue("Content-Type")).contains("application/json");
        assertThat(refused.headers().firstValue("Cache-Control")).contains("no-store");
        var error = new JsonMapper().readTree(refused.body());
        assertThat(error.path("code").asString()).isEqualTo("UNSUPPORTED_MEDIA_TYPE");
        assertThat(error.path("message").asString()).isNotEmpty();
        assertThat(error.path("traceId").asString()).matches("[0-9a-f-]{36}");
      }
    }
    assertThat(SEEN).hasValue(before);
  }

  private HttpResponse<String> write(
      String method, String json, boolean streamed, String... encodings) throws Exception {
    String path =
        switch (method) {
          case "POST" -> "auth/sessions";
          case "DELETE" -> "auth/sessions/current";
          case "PATCH" -> "customers/me";
          default -> throw new IllegalArgumentException(method);
        };
    byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
    var body =
        streamed
            ? HttpRequest.BodyPublishers.ofInputStream(() -> new ByteArrayInputStream(bytes))
            : HttpRequest.BodyPublishers.ofByteArray(bytes);
    String type = method.equals("PATCH") ? "application/merge-patch+json" : "application/json";
    var request =
        request(customer, path, type).version(HttpClient.Version.HTTP_1_1).method(method, body);
    for (String encoding : encodings) request.header("Content-Encoding", encoding);
    return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
  }

  @Test
  void refusesTheEleventhRequestInAMinuteBeforeIdentitySeesIt() throws Exception {
    // All operations share the limit.
    for (int i = 0; i < 10; i++) {
      assertThat(send(customer, "POST", i % 2 == 0 ? "sessions" : "registrations", "{}"))
          .extracting(HttpResponse::statusCode)
          .isEqualTo(200);
    }
    int before = SEEN.get();

    for (String addresses : List.of(customer, "198.51.100.1, " + customer)) {
      var refused = send(addresses, "POST", "tokens/refresh", "");
      assertThat(refused.statusCode()).isEqualTo(429);
      assertThat(new JsonMapper().readTree(refused.body()).path("code").asString())
          .isEqualTo("RATE_LIMITED");
      assertThat(refused.headers().firstValueAsLong("Retry-After").orElseThrow())
          .isBetween(1L, 60L);
    }
    // An exhausted source is refused before the gateway reads or checks the body.
    assertThat(write("POST", "{}", true, "gzip").statusCode()).isEqualTo(429);
    assertThat(SEEN).hasValue(before);
    assertThat(send("198.51.100.77", "POST", "sessions", "{}").statusCode()).isEqualTo(200);
  }

  @Test
  void aRequestThatGotNoAnswerIsReportedAsUnknown() throws Exception {
    for (String behaviour : List.of("stall", "drop")) {
      var response = send(customer, "POST", "registrations", behaviour);

      assertThat(response.statusCode()).as(behaviour).isEqualTo(504);
      assertThat(response.headers().firstValue("Cache-Control")).contains("no-store");
      assertThat(new JsonMapper().readTree(response.body()).path("code").asString())
          .isEqualTo("GATEWAY_TIMEOUT");
    }
  }

  /**
   * Google's code, the emailed links and the refresh cookie work once, and a second registration is
   * refused because the account exists. So a copy does harm.
   */
  @Test
  void sendsARequestWhoseAnswerIsLostToIdentityOnlyOnce() throws Exception {
    for (String behaviour : List.of("drop", "stall")) {
      for (String operation :
          List.of(
              "GET sso/google/callback?code=" + behaviour + "&state=s",
              "DELETE sessions/current",
              "POST tokens/refresh",
              "POST activations",
              "POST sso/registrations")) {
        String[] parts = operation.split(" ");
        int before = SEEN.get();
        // Leaves a kept connection behind, which is when an HTTP client is tempted to try again.
        assertThat(send(customer, "GET", "sso/google/authorization", "").statusCode())
            .isEqualTo(200);

        var lost = send(customer, parts[0], parts[1], parts[0].equals("GET") ? "" : behaviour);

        assertThat(lost.statusCode()).as(operation).isEqualTo(504);
        assertThat(lost.body()).contains("GATEWAY_TIMEOUT", "may still have gone through");
        Thread.sleep(200);
        assertThat(SEEN).as("%s %s", behaviour, operation).hasValue(before + 2);
      }
      restartLimit();
    }
  }

  /** The first upload may have been saved, so the page reads the profile again instead. */
  @Test
  void sendsAPictureWhoseAnswerIsLostToIdentityOnlyOnce() throws Exception {
    for (String behaviour : List.of("drop", "stall")) {
      int before = SEEN.get();
      assertThat(profile("GET", "me", "").statusCode()).isEqualTo(200);

      var lost = profile("PUT", "me/avatar", behaviour);

      assertThat(lost.statusCode()).as(behaviour).isEqualTo(504);
      assertThat(lost.body()).contains("GATEWAY_TIMEOUT", "may still have gone through");
      Thread.sleep(200);
      assertThat(SEEN).as(behaviour).hasValue(before + 2);
    }
  }

  /**
   * Whoever has the link can open the picture for five minutes. Every logger writes at TRACE here,
   * except those that application.yml holds back.
   */
  @Test
  void keepsThePictureLinkOutOfTheLogAtEveryLevel(CapturedOutput log) {
    var loggers = (LoggerContext) LoggerFactory.getILoggerFactory();
    var root = loggers.getLogger(Logger.ROOT_LOGGER_NAME);
    Level before = root.getLevel();
    // The stand-in for Identity and the client of this test log their requests as well.
    var ours = List.of(loggers.getLogger("com.sun.net.httpserver"), loggers.getLogger("jdk"));
    ours.forEach(logger -> logger.setLevel(Level.OFF));
    root.setLevel(Level.TRACE);
    try {
      Map<String, Integer> answers =
          Map.of(
              "shown", 200, "no/route", 404, "cut", 0, "garbled", 500, "drop", 504, "stall", 504);
      answers.forEach(
          (picture, status) -> {
            String link = picture + "-synthetic-link";
            assertThat(open(link)).as(picture).isEqualTo(status);
            await()
                .during(Duration.ofMillis(300))
                .untilAsserted(() -> assertThat(log.getAll()).as(picture).doesNotContain(link));
          });
      // The requests did log at this level.
      assertThat(log.getAll()).contains("TRACE", "routeId=identity-avatar-image");
    } finally {
      root.setLevel(before);
      ours.forEach(logger -> logger.setLevel(null));
    }
  }

  /** The status, or 0 when the answer broke off: part of a picture must not look like all of it. */
  private int open(String link) {
    var picture =
        HttpRequest.newBuilder(
                URI.create("http://127.0.0.1:" + port + "/api/customers/avatars/" + link))
            .timeout(Duration.ofSeconds(3))
            .build();
    try {
      return client.send(picture, HttpResponse.BodyHandlers.ofString()).statusCode();
    } catch (HttpTimeoutException waiting) {
      throw new AssertionError(link + " left the browser waiting", waiting);
    } catch (IOException ended) {
      return 0;
    } catch (InterruptedException interrupted) {
      throw new AssertionError(interrupted);
    }
  }

  private HttpResponse<String> send(String addresses, String method, String path, String body)
      throws Exception {
    return send(addresses, method, "auth/" + path, "application/json", body);
  }

  private HttpResponse<String> profile(String method, String path, String body) throws Exception {
    return send(customer, method, "customers/" + path, "application/merge-patch+json", body);
  }

  private HttpResponse<String> send(
      String addresses, String method, String path, String type, String body) throws Exception {
    return client.send(
        request(addresses, path, type)
            .method(method, HttpRequest.BodyPublishers.ofString(body))
            .build(),
        HttpResponse.BodyHandlers.ofString());
  }

  private HttpRequest.Builder request(String addresses, String path, String type) {
    return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/" + path))
        .timeout(Duration.ofSeconds(6))
        .header("X-Forwarded-For", addresses + ", 10.0.0.2")
        .header("Content-Type", type)
        .header("Cookie", "rs_refresh=old")
        .header("Authorization", "Bearer fixture")
        .header("X-Customer-Id", "019af234-5100-7000-8d00-00000000000b")
        .header("X-Commerce-Gateway", "forged");
  }

  static HttpServer start(com.sun.net.httpserver.HttpHandler identity, ExecutorService executor) {
    try {
      var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
      server.setExecutor(executor);
      server.createContext(
          "/actuator/health/readiness",
          exchange -> {
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
          });
      server.createContext("/auth/", identity);
      server.createContext("/customers/", identity);
      server.start();
      return server;
    } catch (IOException error) {
      throw new UncheckedIOException(error);
    }
  }

  private static void echo(HttpExchange exchange) throws IOException {
    try (exchange) {
      SEEN.incrementAndGet();
      String asked = exchange.getRequestURI().toString();
      String body = new String(exchange.getRequestBody().readAllBytes());
      if (asked.contains("code=drop")) return;
      if (asked.contains("code=stall")) DONE.await(5, TimeUnit.SECONDS);
      if (asked.contains("/avatars/drop")) return;
      if (asked.contains("/avatars/stall")) DONE.await(5, TimeUnit.SECONDS);
      if (asked.contains("/avatars/cut")) {
        exchange.sendResponseHeaders(200, 3_000);
        exchange.getResponseBody().write(new byte[1_000]);
        exchange.getResponseBody().flush();
        return;
      }
      if (asked.contains("/avatars/garbled")) {
        exchange.getResponseHeaders().set("X-Bad", "a\u0000b");
        exchange.sendResponseHeaders(200, -1);
        return;
      }
      if (body.equals("drop")) return; // Closes the connection without an answer.
      if (body.equals("stall")) DONE.await(5, TimeUnit.SECONDS);
      var response = exchange.getResponseHeaders();
      String query = exchange.getRequestURI().getRawQuery();
      if (query != null && query.startsWith("code=redirect")) {
        response.set("Location", "https://accounts.example.test/authorize?state=s");
        exchange.sendResponseHeaders(302, -1);
        return;
      }
      var headers = exchange.getRequestHeaders();
      byte[] seen =
          new JsonMapper()
              .writeValueAsBytes(
                  Map.of(
                      "request", exchange.getRequestMethod() + " " + exchange.getRequestURI(),
                      "body", body,
                      "type",
                          String.join("|", headers.getOrDefault("Content-Type", List.of("none"))),
                      "cookie", String.join("|", headers.getOrDefault("Cookie", List.of("none"))),
                      "authorization",
                          String.join("|", headers.getOrDefault("Authorization", List.of("none"))),
                      "customer",
                          String.join("|", headers.getOrDefault("X-Customer-Id", List.of("none"))),
                      "gateway",
                          String.join(
                              "|", headers.getOrDefault("X-Commerce-Gateway", List.of("none")))));
      response.set("Set-Cookie", REFRESH_COOKIE);
      exchange.sendResponseHeaders(200, seen.length);
      exchange.getResponseBody().write(seen);
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
    }
  }
}
