package io.roomscanner.customer.commerce.adapters.out.kafka;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.roomscanner.customer.commerce.CommerceError;
import io.roomscanner.customer.commerce.adapters.out.RoomListing;
import io.roomscanner.customer.commerce.adapters.out.RoomListing.ListedRoom;
import io.roomscanner.customer.commerce.application.OwnerQuotes.Ask;
import io.roomscanner.customer.commerce.application.OwnerQuotes.Offer;
import io.roomscanner.customer.commerce.domain.booking.BookingQuotePolicy.OwnerPrice;
import io.roomscanner.customer.commerce.domain.booking.BookingQuotePolicy.OwnerTerms;
import io.roomscanner.customer.commerce.domain.booking.BookingQuotePolicy.Stay;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Currency;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.kafka.core.KafkaTemplate;
import tools.jackson.databind.json.JsonMapper;

class ProviderQuoteExchangeTest {
  private static final UUID ORDER = UUID.fromString("0194e08c-8a21-7bd0-8c15-1e33cb4d1001");
  private static final Instant MEMBER_UNTIL = Instant.parse("2027-06-01T00:00:00Z");
  private static final Stay STAY =
      new Stay(
          UUID.fromString("0194e08c-8a21-7bd0-8c15-1e33cb4d2001"),
          UUID.fromString("0194e08c-8a21-7bd0-8c15-1e33cb4d2002"),
          "KR-SEL",
          LocalDate.parse("2027-01-15"),
          LocalDate.parse("2027-01-18"),
          1,
          2,
          0);
  private static final String QUOTED =
      """
      {"orderId":"%s","status":"QUOTED","quoteId":"quote-7","amountMinor":148500,"currency":"KRW",
       "appliedDiscountId":"dsc-102938","discountAmountMinor":16500,
       "expiresAt":"2027-01-10T10:15:00+07:00","addedLater":true}
      """
          .formatted(ORDER);

  @SuppressWarnings("unchecked")
  private final KafkaTemplate<String, byte[]> kafka = mock(KafkaTemplate.class);

  private final RoomListing listing = mock(RoomListing.class);
  private final List<ProducerRecord<String, byte[]>> sent = new ArrayList<>();
  private final ProviderQuoteAssignment assignment = mock(ProviderQuoteAssignment.class);
  private final AtomicReference<Object> ready = new AtomicReference<>(new Object());
  private ProviderQuoteExchange exchange =
      new ProviderQuoteExchange(
          new ProviderMessages(kafka), listing, assignment, Duration.ofMillis(100));

  @BeforeEach
  void listed() {
    when(assignment.token()).thenAnswer(call -> ready.get());
    when(listing.find(STAY)).thenReturn(new ListedRoom("Han Hotel", "Twin", null, null, null));
  }

  private void onSend(Consumer<ProducerRecord<String, byte[]>> partner) {
    when(kafka.send(any(ProducerRecord.class)))
        .thenAnswer(
            call -> {
              ProducerRecord<String, byte[]> message = call.getArgument(0);
              sent.add(message);
              partner.accept(message);
              return CompletableFuture.completedFuture(null);
            });
  }

  private void answer(String correlationId, String body) {
    var reply =
        new ConsumerRecord<String, byte[]>(
            ProviderMessages.QUOTE_REPLY, 0, 0, ORDER.toString(), body.getBytes(UTF_8));
    if (correlationId != null) reply.headers().add("correlationId", correlationId.getBytes(UTF_8));
    exchange.receive(reply);
  }

  private static String header(ProducerRecord<String, byte[]> message, String name) {
    return new String(message.headers().lastHeader(name).value(), UTF_8);
  }

  private static Ask ask() {
    return new Ask(ORDER, STAY, MEMBER_UNTIL, false, null);
  }

  private void fails(int status) {
    assertThatThrownBy(() -> exchange.quote(ask()))
        .isInstanceOfSatisfying(
            CommerceError.class, error -> assertThat(error.status()).isEqualTo(status));
  }

  @Test
  void aFreshGroupCannotSendUntilItsConsumerHasResolvedLatestThenRecovers() {
    ready.set(null);

    fails(503);

    verifyNoInteractions(kafka, listing);
    ready.set(new Object());
    onSend(message -> answer(header(message, "correlationId"), QUOTED));
    assertThat(exchange.quote(ask()).terms().ownerQuoteId()).isEqualTo("quote-7");
    assertThat(sent).hasSize(1);
  }

  @Test
  void aRebalanceCannotAcceptAnInFlightQuoteEvenWhenItHasAReply() {
    onSend(
        message -> {
          answer(header(message, "correlationId"), QUOTED);
          ready.set(null);
          ready.set(new Object());
        });

    fails(503);

    assertThat(sent).hasSize(1);
    onSend(message -> answer(header(message, "correlationId"), QUOTED));
    assertThat(exchange.quote(ask()).terms().ownerQuoteId()).isEqualTo("quote-7");
  }

  @Test
  void completedReplyCannotWinAfterTheAbsoluteDeadlineIncludingProducerWait() {
    AtomicLong clock = new AtomicLong();
    exchange =
        new ProviderQuoteExchange(
            new ProviderMessages(kafka), listing, assignment, Duration.ofSeconds(2), clock::get);
    onSend(
        message -> {
          answer(header(message, "correlationId"), QUOTED);
          // Simulate a blocked producer returning an already-completed future after the full
          // budget.
          clock.addAndGet(Duration.ofMillis(8500).toNanos());
        });

    fails(503);

    assertThat(sent).hasSize(1);
    onSend(message -> answer(header(message, "correlationId"), QUOTED));
    assertThat(exchange.quote(ask()).terms().ownerQuoteId()).isEqualTo("quote-7");
  }

  @Test
  void theListingLookupConsumesTheSameAbsoluteBudgetAndDoesNotSendWhenItIsSpent() {
    AtomicLong clock = new AtomicLong();
    exchange =
        new ProviderQuoteExchange(
            new ProviderMessages(kafka), listing, assignment, Duration.ofSeconds(2), clock::get);
    when(listing.find(STAY))
        .thenAnswer(
            call -> {
              clock.addAndGet(Duration.ofMillis(8500).toNanos());
              return new ListedRoom("Han Hotel", "Twin", null, null, null);
            });

    fails(503);

    verifyNoInteractions(kafka);
  }

  @Test
  void wrongTopicAndOrderKeyCannotCompleteAWaitingQuote() {
    onSend(
        message -> {
          for (String[] wrong :
              List.of(
                  new String[] {ProviderMessages.CREATE_REPLY, ORDER.toString()},
                  new String[] {ProviderMessages.QUOTE_REPLY, UUID.randomUUID().toString()})) {
            var reply =
                new ConsumerRecord<String, byte[]>(
                    wrong[0], 0, 0, wrong[1], QUOTED.getBytes(UTF_8));
            reply.headers().add("correlationId", header(message, "correlationId").getBytes(UTF_8));
            exchange.receive(reply);
          }
        });

    fails(503);

    assertThat(sent).hasSize(3);
  }

  @Test
  void explicitNullIsAValidNoDiscountOwnerReply() {
    onSend(
        message ->
            answer(
                header(message, "correlationId"),
                QUOTED
                    .replace("\"dsc-102938\"", "null")
                    .replace("\"discountAmountMinor\":16500", "\"discountAmountMinor\":0")));
    var offer = exchange.quote(new Ask(ORDER, STAY, null, false, null));
    assertThat(offer.appliedDiscountId()).isNull();
    assertThat(offer.terms().price().discountAmountMinor()).isZero();
  }

  @Test
  void sendsTheContractRequestAndReturnsTheProvidersTerms() {
    onSend(message -> answer(header(message, "correlationId"), QUOTED));

    var offer = exchange.quote(ask());

    var terms =
        new OwnerTerms(
            "quote-7",
            new OwnerPrice(Currency.getInstance("KRW"), 148500, 16500),
            Instant.parse("2027-01-10T03:15:00Z"));
    assertThat(offer).isEqualTo(new Offer("Han Hotel", "Twin", terms, "dsc-102938"));
    var message = sent.getFirst();
    assertThat(message.topic()).isEqualTo("rs.cp.pp.booking-quote.request");
    assertThat(message.key()).isEqualTo(ORDER.toString());
    assertThat(header(message, "replyTo")).isEqualTo("rs.pp.cp.booking-quote.reply");
    assertThat(Instant.parse(header(message, "sentAt"))).isBefore(Instant.now().plusSeconds(1));
    var json = new JsonMapper();
    assertThat(json.readTree(message.value()))
        .isEqualTo(
            json.readTree(
                """
                {"originSquadId":"SQUAD-10","orderId":"%s","providerId":"%s","roomId":"%s",
                 "checkInDate":"2027-01-15","checkOutDate":"2027-01-18","roomQuantity":1,
                 "adults":2,"children":0,"membershipTier":"PREMIUM",
                 "membershipValidUntil":"2027-06-01T00:00:00Z"}
                """
                    .formatted(ORDER, STAY.providerId(), STAY.roomId())));
  }

  @Test
  void aSilentPartnerGetsTheSameMessageThreeTimesThenTheCustomerCanRetry() {
    onSend(message -> {});

    fails(503);

    assertThat(sent).hasSize(3);
    assertThat(sent)
        .allSatisfy(
            message -> {
              assertThat(message.value()).isEqualTo(sent.getFirst().value());
              for (String name : List.of("correlationId", "idempotencyKey", "sentAt"))
                assertThat(header(message, name)).isEqualTo(header(sent.getFirst(), name));
            });
  }

  @Test
  void aLostFirstReplyIsRecoveredByTheResend() {
    onSend(
        message -> {
          if (sent.size() == 2) answer(header(message, "correlationId"), QUOTED);
        });

    assertThat(exchange.quote(ask()).terms().ownerQuoteId()).isEqualTo("quote-7");
    assertThat(sent).hasSize(2);
  }

  @Test
  void aBrokerFailureIsRetriedLikeSilence() {
    when(kafka.send(any(ProducerRecord.class)))
        .thenReturn(CompletableFuture.failedFuture(new IllegalStateException("broker down")));

    fails(503);
    verify(kafka, times(3)).send(any(ProducerRecord.class));
  }

  @Test
  void repliesThatMatchNoWaitingRequestAreIgnored() {
    onSend(
        message -> {
          answer(null, QUOTED);
          answer("not-an-id", QUOTED);
          answer(UUID.randomUUID().toString(), QUOTED);
        });

    fails(503);
  }

  @ParameterizedTest
  @CsvSource({"USD,14850,1650", "KRW,148500,16500"})
  void confirmingTermsRepeatsTheIdempotencyKeyWithoutLookingUpNames(
      String currency, long amountMinor, long discountMinor) {
    // A Seoul stay can carry the owner's USD quote or a retained quote in whole won.
    var wire = (tools.jackson.databind.node.ObjectNode) new JsonMapper().readTree(QUOTED);
    wire.put("currency", currency);
    wire.put("amountMinor", amountMinor);
    wire.put("discountAmountMinor", discountMinor);
    onSend(message -> answer(header(message, "correlationId"), wire.toString()));
    var first = exchange.quote(ask());
    assertThat(first.terms())
        .isEqualTo(
            new OwnerTerms(
                "quote-7",
                new OwnerPrice(Currency.getInstance(currency), amountMinor, discountMinor),
                Instant.parse("2027-01-10T03:15:00Z")));
    org.mockito.Mockito.clearInvocations(listing);

    var confirmed = exchange.quote(new Ask(ORDER, STAY, MEMBER_UNTIL, false, first.terms()));

    assertThat(confirmed.terms()).isEqualTo(first.terms());
    assertThat(header(sent.getLast(), "idempotencyKey"))
        .isEqualTo(header(sent.getFirst(), "idempotencyKey"));
    assertThat(header(sent.getLast(), "correlationId"))
        .isNotEqualTo(header(sent.getFirst(), "correlationId"));
    assertThat(sent.getLast().value()).isEqualTo(sent.getFirst().value());
    verifyNoInteractions(listing);
  }

  @Test
  void aRejectedQuoteTellsTheCustomerTheStayIsUnavailable() {
    onSend(
        message ->
            answer(
                header(message, "correlationId"),
                """
                {"orderId":"%s","status":"REJECTED",
                 "error":{"errorCode":"ERR_ROOM_UNAVAILABLE","message":"Full"}}
                """
                    .formatted(ORDER)));

    fails(422);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "not json",
        "null",
        "{}",
        "ORDER",
        "\"status\":\"QUOTED\"|\"status\":\"MAYBE\"",
        "\"quoteId\":\"quote-7\",|",
        "\"appliedDiscountId\":\"dsc-102938\",|",
        "\"appliedDiscountId\":\"dsc-102938\"|\"appliedDiscountId\":102938",
        "\"amountMinor\":148500|\"amountMinor\":-1",
        "\"amountMinor\":148500|\"amountMinor\":9007199254740992",
        "\"amountMinor\":148500|\"amountMinor\":0",
        "\"currency\":\"KRW\"|\"currency\":\"WON\"",
        "\"currency\":\"KRW\"|\"currency\":\"JPY\"",
        "2027-01-10T10:15:00+07:00|soon"
      })
  void anUnusableReplyIsNeverGuessed(String change) {
    String body =
        change.equals("ORDER")
            ? QUOTED.replace(ORDER.toString(), UUID.randomUUID().toString())
            : change.contains("|")
                ? QUOTED.replace(
                    change.substring(0, change.indexOf('|')),
                    change.substring(change.indexOf('|') + 1))
                : change;
    onSend(message -> answer(header(message, "correlationId"), body));

    fails(503);
  }
}
