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
import java.util.function.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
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
       "appliedDiscountId":"premium-10","discountAmountMinor":16500,
       "expiresAt":"2027-01-10T10:15:00+07:00","addedLater":true}
      """
          .formatted(ORDER);

  @SuppressWarnings("unchecked")
  private final KafkaTemplate<String, byte[]> kafka = mock(KafkaTemplate.class);

  private final RoomListing listing = mock(RoomListing.class);
  private final List<ProducerRecord<String, byte[]>> sent = new ArrayList<>();
  private final ProviderQuoteExchange exchange =
      new ProviderQuoteExchange(new ProviderMessages(kafka), listing, Duration.ofMillis(60));

  @BeforeEach
  void listed() {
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
  void sendsTheContractRequestAndReturnsTheProvidersTerms() {
    onSend(message -> answer(header(message, "correlationId"), QUOTED));

    var offer = exchange.quote(ask());

    var terms =
        new OwnerTerms(
            "quote-7",
            new OwnerPrice(Currency.getInstance("KRW"), 148500, 16500),
            Instant.parse("2027-01-10T03:15:00Z"));
    assertThat(offer).isEqualTo(new Offer("Han Hotel", "Twin", terms, "premium-10"));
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

  @Test
  void confirmingTermsRepeatsTheIdempotencyKeyWithoutLookingUpNames() {
    onSend(message -> answer(header(message, "correlationId"), QUOTED));
    var first = exchange.quote(ask());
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
