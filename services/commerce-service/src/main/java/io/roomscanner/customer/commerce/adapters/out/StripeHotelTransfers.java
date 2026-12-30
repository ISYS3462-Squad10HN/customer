package io.roomscanner.customer.commerce.adapters.out;

import com.stripe.StripeClient;
import com.stripe.exception.InvalidRequestException;
import com.stripe.exception.StripeException;
import com.stripe.model.Charge;
import com.stripe.model.HasId;
import com.stripe.model.MetadataStore;
import com.stripe.model.Payout;
import com.stripe.model.StripeCollection;
import com.stripe.model.Transfer;
import com.stripe.model.TransferReversal;
import com.stripe.net.RequestOptions;
import com.stripe.param.PaymentIntentRetrieveParams;
import com.stripe.param.PayoutCreateParams;
import com.stripe.param.PayoutListParams;
import com.stripe.param.TransferCreateParams;
import com.stripe.param.TransferListParams;
import com.stripe.param.TransferReversalCreateParams;
import com.stripe.param.TransferReversalListParams;
import io.roomscanner.customer.commerce.application.HotelAccounts.State;
import io.roomscanner.customer.commerce.application.PaymentPort.Moved;
import io.roomscanner.customer.commerce.application.PaymentPort.Result;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;

/**
 * Moves captured money to a hotel's Stripe connected account, back again, and on to its bank. A
 * request is sent once. A lost reply is recovered by reading, never by sending again.
 *
 * <p>Stripe moves the currency the charge settled in, which can differ from the order's. Each
 * object carries the order's own amount as metadata, and results report that amount.
 */
final class StripeHotelTransfers {
  private static final String ACTION = "actionId";
  private static final String ORDER_CURRENCY = "orderCurrency";
  private static final String ORDER_AMOUNT = "orderAmount";
  private static final long PAGE = 100;
  private final StripeClient stripe;
  private final String account;
  private final Function<String, Optional<String>> hotelAccount;

  StripeHotelTransfers(
      StripeClient stripe, String account, Function<String, Optional<String>> hotelAccount) {
    this.stripe = stripe;
    this.account = account;
    this.hotelAccount = hotelAccount;
  }

  private interface StripeCall<T> {
    T run() throws StripeException;
  }

  Result settle(UUID action, String operation, String original, String currency, long amount) {
    return switch (operation) {
      case "RELEASE" -> release(action, original, currency, amount);
      case "REVERSAL" -> reverse(action, original, currency, amount);
      case "PAYOUT" -> payOut(action, original, currency, amount);
      default -> throw new IllegalArgumentException("Unknown settlement operation");
    };
  }

  private Result release(UUID action, String payment, String currency, long amount) {
    var hotel = hotelAccount.apply(payment);
    if (hotel.isEmpty()) return notSent(currency, amount);
    Optional<Charge> charge;
    try {
      charge = canReceive(hotel.get()) ? settledCharge(payment) : Optional.empty();
    } catch (StripeException | IllegalStateException unavailable) {
      return notSent(currency, amount);
    }
    if (charge.isEmpty()) return notSent(currency, amount);
    var settled = charge.get().getBalanceTransactionObject();
    var transfer =
        TransferCreateParams.builder()
            .setAmount(settled.getAmount())
            .setCurrency(settled.getCurrency())
            .setDestination(hotel.get())
            .setSourceTransaction(charge.get().getId())
            .putAllMetadata(evidence(action, currency, amount))
            .build();
    return send(
        currency,
        amount,
        () ->
            transferResult(
                stripe.v1().transfers().create(transfer, newRequest("release", action).build()),
                action,
                charge.get(),
                hotel.get()));
  }

  /** A recovered account may be active even if setting its manual payout schedule failed. */
  private boolean canReceive(String hotel) throws StripeException {
    if (StripeHotelAccounts.readState(stripe, hotel) != State.READY) return false;

    var options = RequestOptions.builder().setStripeAccount(hotel).build();
    var payments = stripe.v1().balanceSettings().retrieve(options).getPayments();
    if (payments == null || payments.getPayouts() == null) return false;
    var schedule = payments.getPayouts().getSchedule();
    return schedule != null && "manual".equals(schedule.getInterval());
  }

  private Optional<Charge> settledCharge(String payment) throws StripeException {
    var charge =
        stripe
            .v1()
            .paymentIntents()
            .retrieve(
                payment,
                PaymentIntentRetrieveParams.builder()
                    .addExpand(StripePaymentAdapter.LATEST_CHARGE)
                    .build())
            .getLatestChargeObject();
    return Optional.ofNullable(charge).filter(paid -> paid.getBalanceTransactionObject() != null);
  }

  /** Stripe never reverses more than was transferred, so a repeat cannot take money twice. */
  private Result reverse(UUID action, String transfer, String currency, long amount) {
    Transfer sent;
    try {
      sent = stripe.v1().transfers().retrieve(transfer);
    } catch (StripeException unavailable) {
      return notSent(currency, amount);
    }
    var reversal =
        TransferReversalCreateParams.builder()
            .setAmount(sent.getAmount())
            .putAllMetadata(evidence(action, currency, amount))
            .build();
    return send(
        currency,
        amount,
        () ->
            reversalResult(
                stripe
                    .v1()
                    .transfers()
                    .reversals()
                    .create(transfer, reversal, newRequest("reversal", action).build()),
                action,
                sent));
  }

  private Result payOut(UUID action, String transfer, String currency, long amount) {
    Transfer sent;
    try {
      sent = stripe.v1().transfers().retrieve(transfer);
      if (available(sent.getDestination(), sent.getCurrency()) < sent.getAmount())
        return notSent(currency, amount);
    } catch (StripeException unavailable) {
      return notSent(currency, amount);
    }
    var payout =
        PayoutCreateParams.builder()
            .setAmount(sent.getAmount())
            .setCurrency(sent.getCurrency())
            .putAllMetadata(evidence(action, currency, amount))
            .build();
    var options = newRequest("payout", action).setStripeAccount(sent.getDestination()).build();
    return send(
        currency,
        amount,
        () -> payoutResult(stripe.v1().payouts().create(payout, options), action, sent));
  }

  private long available(String hotel, String currency) throws StripeException {
    return stripe.v1().balance().retrieve(as(hotel)).getAvailable().stream()
        .filter(funds -> currency.equalsIgnoreCase(funds.getCurrency()))
        .mapToLong(funds -> funds.getAmount())
        .sum();
  }

  /** Only a refusal of the request itself proves that no money moved. */
  private Result send(String currency, long amount, StripeCall<Result> request) {
    try {
      return request.run();
    } catch (InvalidRequestException refused) {
      return "balance_insufficient".equals(refused.getCode())
          ? notSent(currency, amount)
          : new Result("FAILED", null, account, currency, amount);
    } catch (StripeException unavailable) {
      throw new IllegalStateException("Stripe hotel transfer unresolved", unavailable);
    }
  }

  Optional<Result> lookup(UUID action, String operation, String original, String known) {
    try {
      return switch (operation) {
        case "RELEASE" -> findTransfer(action, original);
        case "REVERSAL" -> findReversal(action, original);
        case "PAYOUT" -> findPayout(action, original, known);
        default -> Optional.empty();
      };
    } catch (StripeException | RuntimeException unavailable) {
      throw new IllegalStateException("Stripe hotel transfer lookup unavailable", unavailable);
    }
  }

  private Optional<Result> findTransfer(UUID action, String payment) throws StripeException {
    // Stripe names this group itself for a transfer made from a payment's charge.
    var query =
        TransferListParams.builder().setTransferGroup("group_" + payment).setLimit(PAGE).build();
    var found = only(action, stripe.v1().transfers().list(query));
    if (found.isEmpty()) return Optional.empty();
    return Optional.of(
        transferResult(
            found.get(),
            action,
            settledCharge(payment).orElseThrow(),
            hotelAccount.apply(payment).orElseThrow()));
  }

  private Optional<Result> findReversal(UUID action, String transfer) throws StripeException {
    var query = TransferReversalListParams.builder().setLimit(PAGE).build();
    var found = only(action, stripe.v1().transfers().reversals().list(transfer, query));
    if (found.isEmpty()) return Optional.empty();
    return Optional.of(
        reversalResult(found.get(), action, stripe.v1().transfers().retrieve(transfer)));
  }

  private Optional<Result> findPayout(UUID action, String transfer, String known)
      throws StripeException {
    var sent = stripe.v1().transfers().retrieve(transfer);
    var hotel = as(sent.getDestination());
    if (known != null)
      return Optional.of(payoutResult(stripe.v1().payouts().retrieve(known, hotel), action, sent));
    var query = PayoutListParams.builder().setLimit(PAGE).build();
    return only(action, stripe.v1().payouts().list(query, hotel))
        .map(found -> payoutResult(found, action, sent));
  }

  /**
   * Reads every page. One exact match in the complete history is evidence. None or several leave
   * the action unresolved, and an unreadable page throws.
   */
  private static <T extends HasId & MetadataStore<?>> Optional<T> only(
      UUID action, StripeCollection<T> history) {
    T match = null;
    for (var item : history.autoPagingIterable()) {
      if (!isFor(action, item.getMetadata())) continue;
      if (match != null) return Optional.empty();
      match = item;
    }
    return Optional.ofNullable(match);
  }

  private static boolean isFor(UUID action, Map<String, String> metadata) {
    return metadata != null && action.toString().equals(metadata.get(ACTION));
  }

  private Result transferResult(Transfer sent, UUID action, Charge charge, String hotel) {
    var settled = charge.getBalanceTransactionObject();
    verify(
        isFor(action, sent.getMetadata())
            && settled.getAmount().equals(sent.getAmount())
            && settled.getCurrency().equals(sent.getCurrency())
            && hotel.equals(sent.getDestination())
            && charge.getId().equals(sent.getSourceTransaction()));
    return result("SUCCESS", sent.getId(), sent.getMetadata(), sent);
  }

  private Result reversalResult(TransferReversal reversal, UUID action, Transfer sent) {
    verify(
        isFor(action, reversal.getMetadata())
            && sent.getAmount().equals(reversal.getAmount())
            && sent.getCurrency().equals(reversal.getCurrency())
            && sent.getId().equals(reversal.getTransfer()));
    return result("SUCCESS", reversal.getId(), reversal.getMetadata(), sent);
  }

  private Result payoutResult(Payout payout, UUID action, Transfer sent) {
    verify(
        isFor(action, payout.getMetadata())
            && sent.getAmount().equals(payout.getAmount())
            && sent.getCurrency().equals(payout.getCurrency()));
    var status =
        switch (payout.getStatus()) {
          case "paid" -> "SUCCESS";
          case "failed", "canceled" -> "FAILED";
          default -> "PENDING";
        };
    return result(status, payout.getId(), payout.getMetadata(), sent);
  }

  /** The metadata is only our own note. A mismatch stays unresolved until a person checks it. */
  private static void verify(boolean isWhatWasAuthorized) {
    if (!isWhatWasAuthorized)
      throw new IllegalStateException("Stripe moved something other than what was authorized");
  }

  private static Map<String, String> evidence(UUID action, String currency, long amount) {
    return Map.of(
        ACTION, action.toString(), ORDER_CURRENCY, currency, ORDER_AMOUNT, Long.toString(amount));
  }

  private Result notSent(String currency, long amount) {
    return new Result("NOT_SENT", null, account, currency, amount);
  }

  private Result result(
      String status, String reference, Map<String, String> evidence, Transfer sent) {
    return new Result(
        status,
        reference,
        account,
        evidence.get(ORDER_CURRENCY),
        Long.parseLong(evidence.get(ORDER_AMOUNT)),
        null,
        null,
        new Moved(
            sent.getCurrency().toUpperCase(Locale.ROOT), sent.getAmount(), sent.getDestination()));
  }

  /**
   * Every request has a new key, because Stripe replays a stored low-balance refusal for a reused
   * one. An action is only sent again after a refusal, never after an unknown outcome.
   */
  private static RequestOptions.RequestOptionsBuilder newRequest(String operation, UUID action) {
    return RequestOptions.builder()
        .setIdempotencyKey(operation + "-" + action + "-" + UUID.randomUUID());
  }

  private static RequestOptions as(String hotel) {
    return RequestOptions.builder().setStripeAccount(hotel).build();
  }
}
