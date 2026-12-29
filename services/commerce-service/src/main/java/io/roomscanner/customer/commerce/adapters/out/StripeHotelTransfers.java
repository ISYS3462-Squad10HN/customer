package io.roomscanner.customer.commerce.adapters.out;

import com.stripe.StripeClient;
import com.stripe.exception.InvalidRequestException;
import com.stripe.exception.StripeException;
import com.stripe.model.MetadataStore;
import com.stripe.model.Payout;
import com.stripe.net.RequestOptions;
import com.stripe.param.PaymentIntentRetrieveParams;
import com.stripe.param.PayoutCreateParams;
import com.stripe.param.PayoutListParams;
import com.stripe.param.TransferCreateParams;
import com.stripe.param.TransferListParams;
import com.stripe.param.TransferReversalCreateParams;
import com.stripe.param.TransferReversalListParams;
import io.roomscanner.customer.commerce.application.PaymentPort.Result;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;

/**
 * Moves captured money to a hotel's Stripe connected account, back again, and on to its bank. A
 * request is sent once. A lost reply is recovered by reading, never by sending again.
 */
final class StripeHotelTransfers {
  private static final String ACTION = "actionId";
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
    Optional<String> charge;
    try {
      charge = transferableCharge(payment, hotel.get(), currency);
    } catch (StripeException unavailable) {
      return notSent(currency, amount);
    }
    if (charge.isEmpty()) return notSent(currency, amount);
    var transfer =
        TransferCreateParams.builder()
            .setAmount(amount)
            .setCurrency(currency.toLowerCase(Locale.ROOT))
            .setDestination(hotel.get())
            .setSourceTransaction(charge.get())
            .putMetadata(ACTION, action.toString())
            .build();
    return send(
        currency,
        amount,
        () -> {
          var sent = stripe.v1().transfers().create(transfer, idempotent("release-" + action));
          return moved(sent.getId(), sent.getCurrency(), sent.getAmount());
        });
  }

  /** Sandboxes may accept a transfer the hotel could not receive live, so check it ourselves. */
  private Optional<String> transferableCharge(String payment, String hotel, String currency)
      throws StripeException {
    var capabilities = stripe.v1().accounts().retrieve(hotel).getCapabilities();
    if (capabilities == null || !"active".equals(capabilities.getTransfers()))
      return Optional.empty();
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
    var ledger = charge == null ? null : charge.getBalanceTransactionObject();
    return ledger != null && currency.equalsIgnoreCase(ledger.getCurrency())
        ? Optional.of(charge.getId())
        : Optional.empty();
  }

  private Result reverse(UUID action, String transfer, String currency, long amount) {
    var reversal =
        TransferReversalCreateParams.builder()
            .setAmount(amount)
            .putMetadata(ACTION, action.toString())
            .build();
    return send(
        currency,
        amount,
        () -> {
          var sent =
              stripe
                  .v1()
                  .transfers()
                  .reversals()
                  .create(transfer, reversal, idempotent("reversal-" + action));
          return moved(sent.getId(), sent.getCurrency(), sent.getAmount());
        });
  }

  private Result payOut(UUID action, String transfer, String currency, long amount) {
    String hotel;
    try {
      hotel = stripe.v1().transfers().retrieve(transfer).getDestination();
      if (available(hotel, currency) < amount) return notSent(currency, amount);
    } catch (StripeException unavailable) {
      return notSent(currency, amount);
    }
    var payout =
        PayoutCreateParams.builder()
            .setAmount(amount)
            .setCurrency(currency.toLowerCase(Locale.ROOT))
            .putMetadata(ACTION, action.toString())
            .build();
    var options =
        RequestOptions.builder()
            .setStripeAccount(hotel)
            .setIdempotencyKey("payout-" + action)
            .build();
    return send(
        currency, amount, () -> payoutResult(stripe.v1().payouts().create(payout, options)));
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

  Optional<Result> lookup(UUID action, String operation, String original) {
    try {
      return switch (operation) {
        case "RELEASE" -> findTransfer(action, original);
        case "REVERSAL" -> findReversal(action, original);
        case "PAYOUT" -> findPayout(action, original);
        default -> Optional.empty();
      };
    } catch (StripeException unavailable) {
      throw new IllegalStateException("Stripe hotel transfer lookup unavailable", unavailable);
    }
  }

  private Optional<Result> findTransfer(UUID action, String payment) throws StripeException {
    // Stripe names this group itself for a transfer made from a payment's charge.
    var query =
        TransferListParams.builder().setTransferGroup("group_" + payment).setLimit(PAGE).build();
    return only(action, stripe.v1().transfers().list(query).getData())
        .map(found -> moved(found.getId(), found.getCurrency(), found.getAmount()));
  }

  private Optional<Result> findReversal(UUID action, String transfer) throws StripeException {
    var query = TransferReversalListParams.builder().setLimit(PAGE).build();
    return only(action, stripe.v1().transfers().reversals().list(transfer, query).getData())
        .map(found -> moved(found.getId(), found.getCurrency(), found.getAmount()));
  }

  private Optional<Result> findPayout(UUID action, String transfer) throws StripeException {
    var hotel = stripe.v1().transfers().retrieve(transfer).getDestination();
    // ponytail: reads the hotel's newest 100 payouts. An older one stays pending for a person;
    // follow the cursor if a hotel ever has that many in flight.
    var query = PayoutListParams.builder().setLimit(PAGE).build();
    return only(action, stripe.v1().payouts().list(query, as(hotel)).getData())
        .map(this::payoutResult);
  }

  /** One exact match is evidence. None or several leave the action unresolved. */
  private static <T extends MetadataStore<?>> Optional<T> only(UUID action, List<T> found) {
    var matches =
        found.stream()
            .filter(
                item ->
                    item.getMetadata() != null
                        && action.toString().equals(item.getMetadata().get(ACTION)))
            .toList();
    return matches.size() == 1 ? Optional.of(matches.getFirst()) : Optional.empty();
  }

  private Result payoutResult(Payout payout) {
    var status =
        switch (payout.getStatus()) {
          case "paid" -> "SUCCESS";
          case "failed", "canceled" -> "FAILED";
          default -> "PENDING";
        };
    return result(status, payout.getId(), payout.getCurrency(), payout.getAmount());
  }

  private Result moved(String reference, String currency, long amount) {
    return result("SUCCESS", reference, currency, amount);
  }

  private Result notSent(String currency, long amount) {
    return result("NOT_SENT", null, currency, amount);
  }

  private Result result(String status, String reference, String currency, long amount) {
    return new Result(status, reference, account, currency.toUpperCase(Locale.ROOT), amount);
  }

  private static RequestOptions idempotent(String key) {
    return RequestOptions.builder().setIdempotencyKey(key).build();
  }

  private static RequestOptions as(String hotel) {
    return RequestOptions.builder().setStripeAccount(hotel).build();
  }
}
