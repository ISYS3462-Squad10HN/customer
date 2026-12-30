package io.roomscanner.customer.commerce.adapters.out;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

import io.roomscanner.customer.commerce.CommerceDatabaseTest;
import io.roomscanner.customer.commerce.Ids;
import io.roomscanner.customer.commerce.application.*;
import io.roomscanner.customer.commerce.application.PartnerCheckout.QuoteRequest;
import io.roomscanner.customer.commerce.domain.booking.BookingQuotePolicy.Stay;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.kafka.core.KafkaTemplate;
import tools.jackson.databind.json.JsonMapper;

class CommerceOutboxKafkaAdapterTest extends CommerceDatabaseTest {
  private static final Clock CLOCK =
      Clock.fixed(Instant.parse("2026-12-18T00:00:00Z"), ZoneOffset.UTC);
  private static final UUID ROOM = UUID.fromString("8cc667ad-ddec-470a-98b5-a21a8eac2994");
  private final UUID customer = Ids.next();
  private final String correlation = Ids.next().toString();
  private final CommerceOutbox outbox = new CommerceOutbox(jdbc);
  private final ReplyCache cache = mock(ReplyCache.class);
  private final String key = Ids.next().toString();
  private final CommerceRepository repository = new CommerceRepository(jdbc);
  private final PartnerCheckout owner = new PartnerCheckout(jdbc, repository, CLOCK);

  @SuppressWarnings("unchecked")
  private final KafkaTemplate<String, String> kafka = mock(KafkaTemplate.class);

  private CommerceOutboxKafkaAdapter broker(CommerceOutbox replies) {
    var partner = new PartnerFixtureRelay(owner, repository, replies, tx, jdbc, CLOCK, cache);
    return new CommerceOutboxKafkaAdapter(
        jdbc,
        kafka,
        mock(FixtureOwnerService.class),
        mock(BookingOutcomeService.class),
        partner,
        false,
        false);
  }

  private QuoteRequest quote(int adults) {
    var day = LocalDate.now(CLOCK).plusDays(8);
    var stay =
        new Stay(
            UUID.fromString("10b585c2-146d-4be1-aefb-bffe77ba0749"),
            ROOM,
            "VN-HAN",
            day,
            day.plusDays(2),
            1,
            adults,
            0);
    return new QuoteRequest(stay, null);
  }

  private String queueQuote(int adults) {
    var command =
        Map.of(
            "customer",
            customer,
            "key",
            key,
            "quote",
            quote(adults),
            "receivedAt",
            CLOCK.instant());
    outbox.enqueue("PMS_QUOTE", ROOM, correlation, new JsonMapper().writeValueAsString(command));
    return jdbc.queryForObject(
        "select id::text from commerce_outbox where kind='PMS_QUOTE'", String.class);
  }

  @Test
  void failedReplyWriteCannotLeaveAnOwnerMutationOrReceiptBehind() {
    var event = queueQuote(2);
    var broken = mock(CommerceOutbox.class);
    doThrow(new IllegalStateException("reply write failed"))
        .when(broken)
        .enqueue(eq("PMS_REPLY"), eq(ROOM), eq(correlation), anyString());
    var beforeRestart = broker(broken);
    assertThatThrownBy(() -> beforeRestart.receive(event)).hasMessage("reply write failed");
    assertThat(owner.history(customer)).isEmpty();
    assertThat(jdbc.queryForObject("select count(*) from commerce_inbox", Integer.class)).isZero();
    var restarted = broker(outbox);
    restarted.receive(event);
    restarted.receive(event);
    assertThat(owner.history(customer)).hasSize(1);
    assertSingleReply(200);
  }

  @Test
  void rejectedOwnerCommandLeavesNoPartialKeyAndReturnsOneDurableFailure() {
    var event = queueQuote(3);
    var adapter = broker(outbox);
    adapter.receive(event);
    adapter.receive(event);
    assertThat(owner.history(customer)).isEmpty();
    assertThat(
            jdbc.queryForObject(
                "select count(*) from commerce_booking_request where operation='PARTNER_QUOTE'",
                Integer.class))
        .isZero();
    assertSingleReply(400);
  }

  @Test
  void anUnreadableCommandIsRejectedOnceInsteadOfBeingRedeliveredForever() throws Exception {
    outbox.enqueue("PMS_QUOTE", ROOM, correlation, "{\"customer\":\"not-a-uuid\"}");
    var event =
        jdbc.queryForObject(
            "select id::text from commerce_outbox where kind='PMS_QUOTE'", String.class);
    var adapter = broker(outbox);

    adapter.receive(event);
    adapter.receive(event);

    assertThat(owner.history(customer)).isEmpty();
    assertSingleReply(500);
    jdbc.update("update commerce_outbox set published_at=now()-interval '31 seconds'");
    when(kafka.send(anyString(), anyString(), anyString()))
        .thenReturn(CompletableFuture.completedFuture(null));
    adapter.publish();
    verify(kafka, never()).send(CommerceOutboxKafkaAdapter.TOPIC, ROOM.toString(), event);
  }

  private void assertSingleReply(int status) {
    assertThat(
            jdbc.queryForList(
                "select (payload->>'status')::integer from commerce_outbox where kind='PMS_REPLY' and dedup_key=?",
                Integer.class,
                correlation))
        .containsExactly(status);
    assertThat(
            jdbc.queryForObject(
                "select count(*) from commerce_inbox where source='local'", Integer.class))
        .isOne();
  }

  @Test
  void onlyDeliveredRepliesAreCachedAndRetriesSurviveCacheLoss() {
    var adapter = broker(outbox);
    var request = quote(2);
    repository.reserveKey(customer, "PMS_QUOTE", key, "null:" + request + ":null");
    repository.bindKey(customer, "PMS_QUOTE", key, UUID.fromString(correlation));
    adapter.receive(queueQuote(2));
    verifyNoInteractions(cache);
    var response =
        jdbc.queryForMap(
            "select id::text as event, payload::text as body from commerce_outbox where kind='PMS_REPLY'");
    var event = (String) response.get("event");
    var body = (String) response.get("body");
    adapter.receive(event);
    adapter.receive(event);
    verify(cache).put(correlation, body);
    var relay = new PartnerFixtureRelay(owner, repository, outbox, tx, jdbc, CLOCK, cache);
    when(cache.find(correlation))
        .thenReturn(Optional.of(body))
        .thenReturn(Optional.empty())
        .thenReturn(Optional.of("broken"));
    var original = owner.history(customer).getFirst();
    for (int i = 0; i < 3; i++) {
      assertThat(relay.exchange(customer, key, null, request, null)).isEqualTo(original);
    }
    verify(cache, times(3)).find(correlation);
    assertThat(jdbc.queryForObject("select count(*) from commerce_outbox", Integer.class))
        .isEqualTo(2);
  }

  @ParameterizedTest
  @ValueSource(strings = {"BOOKING_CREATE", "BOOKING_CANCEL", "PAYMENT_SETTLEMENT"})
  void thePartnerLinkTakesOverEvenCommandsTheLocalRelayAlreadyPublished(String kind)
      throws Exception {
    var booking = Ids.next();
    outbox.enqueue(kind, booking, booking.toString(), "{}");
    var event = jdbc.queryForObject("select id::text from commerce_outbox", String.class);
    var simulated = mock(FixtureOwnerService.class);
    var adapter =
        new CommerceOutboxKafkaAdapter(
            jdbc,
            kafka,
            simulated,
            mock(BookingOutcomeService.class),
            mock(PartnerFixtureRelay.class),
            true,
            false);

    adapter.publish();
    adapter.receive(event);

    verifyNoInteractions(kafka, simulated);
    assertThat(jdbc.queryForObject("select count(*) from commerce_inbox", Integer.class)).isZero();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "BOOKING_CONFIRMED",
        "BOOKING_CANCELLED",
        "REFUND_COMPLETED",
        "MEMBERSHIP_EXPIRED"
      })
  void theNoticeLinkTakesOverCustomerNotices(String kind) throws Exception {
    var booking = Ids.next();
    outbox.enqueue(kind, booking, booking.toString(), "{}");

    new CommerceOutboxKafkaAdapter(
            jdbc,
            kafka,
            mock(FixtureOwnerService.class),
            mock(BookingOutcomeService.class),
            mock(PartnerFixtureRelay.class),
            false,
            true)
        .publish();

    verifyNoInteractions(kafka);
  }

  private String uncertainCreate(UUID booking, CommerceOutboxKafkaAdapter adapter)
      throws Exception {
    outbox.enqueue("BOOKING_CREATE", booking, booking.toString(), "{}");
    String event =
        jdbc.queryForObject(
            "select id::text from commerce_outbox where kind='BOOKING_CREATE'", String.class);
    when(kafka.send(CommerceOutboxKafkaAdapter.TOPIC, booking.toString(), event))
        .thenReturn(CompletableFuture.completedFuture(null));
    adapter.publish();
    // The send went out but no receipt came back within the resend window.
    jdbc.update(
        "update commerce_outbox set dispatch_started_at=null, published_at=now()-interval '31 seconds'");
    return event;
  }

  private CommerceOutboxKafkaAdapter withOwner(FixtureOwnerService fixture) {
    var partner = new PartnerFixtureRelay(owner, repository, outbox, tx, jdbc, CLOCK, cache);
    return new CommerceOutboxKafkaAdapter(
        jdbc, kafka, fixture, mock(BookingOutcomeService.class), partner, false, false);
  }

  @ParameterizedTest
  @ValueSource(strings = {"PENDING_APPROVAL", "REJECTED"})
  void anUncertainCreateTheOwnerAlreadyDecidedIsNotResent(String decided) throws Exception {
    // #96 L66: status lookup by order ID before resending a paid create.
    UUID booking = Ids.next();
    var adapter = withOwner(new FixtureOwnerService(jdbc, outbox));
    String event = uncertainCreate(booking, adapter);
    jdbc.update("insert into commerce_demo_owner values(?,?,1,?)", booking, Ids.next(), decided);
    adapter.publish();
    adapter.publish();
    verify(kafka, times(1)).send(CommerceOutboxKafkaAdapter.TOPIC, booking.toString(), event);
    assertThat(
            jdbc.queryForObject(
                "select count(*) from commerce_inbox where source='local' and event_id=?",
                Integer.class,
                event))
        .isOne();
  }

  @Test
  void anUncertainCreateWithAnUnknownStatusIsResentWithTheSamePointer() throws Exception {
    UUID booking = Ids.next();
    var adapter = withOwner(new FixtureOwnerService(jdbc, outbox));
    String event = uncertainCreate(booking, adapter);
    adapter.publish();
    verify(kafka, times(2)).send(CommerceOutboxKafkaAdapter.TOPIC, booking.toString(), event);
    assertThat(jdbc.queryForObject("select count(*) from commerce_inbox", Integer.class)).isZero();
  }

  @Test
  void anUnreachableStatusExchangeFallsBackToTheResend() throws Exception {
    UUID booking = Ids.next();
    var fixture = mock(FixtureOwnerService.class);
    when(fixture.status(booking)).thenThrow(new IllegalStateException("status timeout"));
    var adapter = withOwner(fixture);
    String event = uncertainCreate(booking, adapter);
    adapter.publish();
    verify(kafka, times(2)).send(CommerceOutboxKafkaAdapter.TOPIC, booking.toString(), event);
  }

  @Test
  void lostBrokerAcknowledgementChecksOwnerBeforeRetrying() throws Exception {
    UUID booking = Ids.next();
    var adapter = withOwner(new FixtureOwnerService(jdbc, outbox));
    outbox.enqueue("BOOKING_CREATE", booking, booking.toString(), "{}");
    when(kafka.send(anyString(), anyString(), anyString()))
        .thenReturn(CompletableFuture.failedFuture(new IllegalStateException("lost ack")));
    assertThatThrownBy(adapter::publish).isInstanceOf(ExecutionException.class);
    jdbc.update("insert into commerce_demo_owner values(?,?,1,'CONFIRMED')", booking, Ids.next());
    assertThat(
            jdbc.update(
                """
                update commerce_outbox set dispatch_started_at=dispatch_started_at-interval '31 seconds'
                where dispatch_started_at is not null and published_at is null
                """))
        .isOne();
    adapter.publish();
    verify(kafka).send(anyString(), anyString(), anyString());
    assertThat(jdbc.queryForObject("select count(*) from commerce_inbox", Integer.class)).isOne();
  }

  @Test
  void aFirstSendNeverWaitsForAStatusLookup() throws Exception {
    UUID booking = Ids.next();
    var fixture = mock(FixtureOwnerService.class);
    uncertainCreate(booking, withOwner(fixture));
    verify(fixture, never()).status(any());
  }

  @Test
  void failedSendAndMissingReceiptReplayOnlyTheOriginalPointer() throws Exception {
    var event = queueQuote(2);
    String topic = CommerceOutboxKafkaAdapter.TOPIC;
    when(kafka.send(topic, ROOM.toString(), event))
        .thenReturn(CompletableFuture.failedFuture(new IllegalStateException("broker offline")))
        .thenReturn(CompletableFuture.completedFuture(null));
    var adapter = broker(outbox);
    assertThatThrownBy(adapter::publish).isInstanceOf(ExecutionException.class);
    adapter.publish();
    adapter.publish();
    verify(kafka, times(2)).send(topic, ROOM.toString(), event);
    jdbc.update(
        "update commerce_outbox set dispatch_started_at=null, published_at=now()-interval '31 seconds'");
    adapter.publish();
    verify(kafka, times(3)).send(topic, ROOM.toString(), event);
    verifyNoMoreInteractions(kafka);
    adapter.receive(event);
    assertSingleReply(200);
  }
}
