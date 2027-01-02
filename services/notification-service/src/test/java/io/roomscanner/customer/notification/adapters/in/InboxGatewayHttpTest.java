package io.roomscanner.customer.notification.adapters.in;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import io.roomscanner.customer.notification.adapters.out.NotificationStore;
import io.roomscanner.customer.notification.application.Delivery.EligibilityUnavailable;
import io.roomscanner.customer.notification.application.Delivery.Event;
import io.roomscanner.customer.notification.application.Delivery.Hint;
import io.roomscanner.customer.notification.application.Delivery.Item;
import io.roomscanner.customer.notification.application.Delivery.Kind;
import io.roomscanner.customer.notification.application.Delivery.Page;
import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.*;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import reactor.core.publisher.Mono;

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "notification.inbox.enabled=true",
      "notification.gateway-session.enabled=true",
      "GATEWAY_NOTIFICATION_SECRET=notification-fixture",
      "spring.data.redis.username=fixture-reader",
      "spring.data.redis.password=fixture-password",
      "spring.autoconfigure.exclude=org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration"
    })
class InboxGatewayHttpTest {
  @LocalServerPort int port;
  @MockitoBean NotificationStore store;
  @MockitoBean ReactiveStringRedisTemplate redis;
  private final HttpClient client =
      HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
  private final UUID alice = UUID.randomUUID(), bob = UUID.randomUUID();
  private final UUID session = UUID.randomUUID(), token = UUID.randomUUID();
  private final UUID cursor = UUID.randomUUID();

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.CsvSource({
    "Seoul,Seoul",
    "A & B+서울,A+%26+B%2B%EC%84%9C%EC%9A%B8"
  })
  void onlySuggestionsLinkToTheirMarket(String city, String encoded) throws Exception {
    var event =
        new Event(
            UUID.randomUUID(),
            "Festival",
            city,
            "KR",
            "KR-SEL",
            java.time.LocalDate.of(2027, 4, 12));
    var suggestion =
        new Item(
            UUID.randomUUID(),
            Kind.EVENT_ROOMS_SUGGESTED,
            "Suggestions",
            Instant.EPOCH,
            false,
            null,
            event,
            List.of());
    var booking =
        new Item(
            UUID.randomUUID(),
            Kind.BOOKING_CONFIRMED,
            "Booked",
            Instant.EPOCH,
            false,
            UUID.randomUUID(),
            null,
            List.of());
    when(store.inbox(alice, null, 10)).thenReturn(new Page(List.of(suggestion, booking), cursor));
    var response = get(hop("/notifications", alice));
    assertThat(response.statusCode()).isEqualTo(200);
    var page = new tools.jackson.databind.json.JsonMapper().readTree(response.body());
    assertThat(page.path("nextCursor").asString()).isEqualTo(cursor.toString());
    var items = page.path("items");
    assertThat(items.get(0).path("notificationId").asString())
        .isEqualTo(suggestion.notificationId().toString());
    assertThat(items.get(0).path("searchPath").asString())
        .isEqualTo("/search?city=" + encoded + "&country=KR&cityCode=KR-SEL");
    assertThat(items.get(1).has("searchPath")).isFalse();
    assertThat(items.get(1).path("bookingId").asString()).isEqualTo(booking.bookingId().toString());
  }

  @Test
  void unhandledEligibilityOutageUsesTheSamePrivateErrorAsStorage() throws Exception {
    when(store.inbox(alice, null, 10)).thenThrow(new EligibilityUnavailable());
    error(
        get(hop("/notifications", alice)), 503, "UNAVAILABLE", "Inbox is temporarily unavailable.");
  }

  private List<String> keys() {
    return List.of("identity:revoked:" + session, "identity:revoked:" + token);
  }

  @BeforeEach
  void setup() {
    when(redis.countExistingKeys(keys())).thenReturn(Mono.just(0L));
    when(store.inbox(any(UUID.class), isNull(), eq(10))).thenReturn(new Page(List.of(), null));
  }

  @Test
  void authenticatedReadsAndStaleCursorRespectRecipient() throws Exception {
    assertThat(get(hop("/notifications", alice)).statusCode()).isEqualTo(200);
    verify(store).inbox(alice, null, 10);
    assertThat(get(hop("/notifications", bob)).statusCode()).isEqualTo(200);
    verify(store).inbox(bob, null, 10);
    when(store.position(bob, cursor)).thenThrow(new IllegalArgumentException());
    var stale = get(hop("/notifications/stream", bob).header("Last-Event-ID", cursor.toString()));
    assertThat(stale.statusCode()).isEqualTo(410);
    assertThat(stale.body()).isEmpty();
    assertThat(stale.headers().firstValue("Cache-Control")).contains("no-store");
    verify(store).position(bob, cursor);
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(
      strings = {"/notifications", "/notifications/stream"})
  void refusesWithPrivateJsonBeforeReading(String path) throws Exception {
    var req = hop(path, alice);
    if (path.endsWith("/stream")) req.header("Accept", "text/event-stream");
    error(
        get(req.copy().setHeader("X-Notification-Gateway", "wrong")),
        401,
        "UNAUTHENTICATED",
        "Sign in to continue.");
    verifyNoInteractions(redis);
    when(redis.countExistingKeys(keys())).thenReturn(Mono.just(1L));
    error(get(req), 401, "UNAUTHENTICATED", "Sign in to continue.");
    when(redis.countExistingKeys(keys()))
        .thenReturn(Mono.error(new IllegalStateException("private fixture")));
    error(get(req), 503, "UNAVAILABLE", "Inbox is temporarily unavailable.");
    verifyNoInteractions(store);
  }

  private static void error(HttpResponse<String> result, int status, String code, String message) {
    assertThat(result.statusCode()).isEqualTo(status);
    assertThat(result.headers().firstValue("Cache-Control")).contains("no-store");
    assertThat(result.headers().firstValue("Content-Type").orElseThrow())
        .startsWith("application/json");
    var json = new tools.jackson.databind.json.JsonMapper().readTree(result.body());
    assertThat(json.size()).isEqualTo(3);
    assertThat(json.path("code").asString()).isEqualTo(code);
    assertThat(json.path("message").asString()).isEqualTo(message);
    assertThat(UUID.fromString(json.path("traceId").asString())).isNotNull();
  }

  @Test
  void missingOrUnavailableVerificationDeniesBeforeReading() throws Exception {
    assertThat(
            get(hop("/notifications", alice).setHeader("X-Notification-Gateway", "event-fixture"))
                .statusCode())
        .isEqualTo(401);
    assertThat(
            get(hop("/notifications", alice).header("Authorization", "Bearer fixture"))
                .statusCode())
        .isEqualTo(401);
    when(redis.countExistingKeys(keys())).thenReturn(Mono.just(1L));
    assertThat(get(hop("/notifications", alice)).statusCode()).isEqualTo(401);
    when(redis.countExistingKeys(keys()))
        .thenReturn(Mono.error(new IllegalStateException("fixture")));
    assertThat(get(hop("/notifications", alice)).statusCode()).isEqualTo(503);
    verifyNoInteractions(store);
  }

  @Test
  void revocationDuringHistoryReadSuppressesResponse() throws Exception {
    when(store.inbox(alice, null, 10))
        .thenAnswer(
            call -> {
              when(redis.countExistingKeys(keys())).thenReturn(Mono.just(1L));
              return new Page(List.of(), null);
            });
    assertThat(get(hop("/notifications", alice)).statusCode()).isEqualTo(401);
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
  @Timeout(15)
  void existingStreamClosesBeforePublishingHintAfterFailedVerification(boolean unavailable)
      throws Exception {
    var hint = new Hint(UUID.randomUUID(), Kind.BOOKING_CANCELLED);
    when(store.push(eq(alice), anyLong(), any()))
        .thenAnswer(
            call -> {
              when(redis.countExistingKeys(keys()))
                  .thenReturn(
                      unavailable
                          ? Mono.error(new IllegalStateException("fixture"))
                          : Mono.just(1L));
              Consumer<Hint> deliver = call.getArgument(2);
              deliver.accept(hint);
              return 1L;
            });
    var response = get(hop("/notifications/stream", alice));
    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(response.body()).doesNotContain(hint.notificationId().toString());
    verify(store, times(1)).push(eq(alice), anyLong(), any());
  }

  private HttpRequest.Builder hop(String path, UUID customer) {
    return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
        .timeout(Duration.ofSeconds(8))
        .header("X-Notification-Gateway", "notification-fixture")
        .header("X-Customer-Id", customer.toString())
        .header("X-Customer-Role", "CUSTOMER")
        .header("X-Session-Id", session.toString())
        .header("X-Token-Id", token.toString())
        .header(
            "X-Session-Expires-At", Long.toString(Instant.now().plusSeconds(300).getEpochSecond()));
  }

  private HttpResponse<String> get(HttpRequest.Builder request) throws Exception {
    return client.send(
        request.GET().build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
  }
}
