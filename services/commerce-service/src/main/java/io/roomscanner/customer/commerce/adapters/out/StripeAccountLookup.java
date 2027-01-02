package io.roomscanner.customer.commerce.adapters.out;

import com.stripe.exception.ApiConnectionException;
import com.stripe.exception.StripeException;

/** Bounded retries for the read-only Stripe account check during Commerce startup. */
final class StripeAccountLookup {
  private static final int MAX_ATTEMPTS = 4;

  @FunctionalInterface
  interface Lookup {
    String get() throws StripeException;
  }

  @FunctionalInterface
  interface Sleeper {
    void sleep(long millis) throws InterruptedException;
  }

  private StripeAccountLookup() {}

  static String lookup(Lookup lookup, Sleeper sleeper) {
    for (int attempt = 1; ; attempt++) {
      try {
        String account = lookup.get();
        if (account == null || account.isBlank())
          throw new IllegalStateException("Stripe account unavailable");
        return account;
      } catch (StripeException unavailable) {
        if (attempt == MAX_ATTEMPTS || !transientFailure(unavailable))
          throw new IllegalStateException("Stripe account unavailable", unavailable);
        try {
          sleeper.sleep(1000L << (attempt - 1));
        } catch (InterruptedException interrupted) {
          Thread.currentThread().interrupt();
          throw new IllegalStateException("Stripe account lookup interrupted", interrupted);
        }
      }
    }
  }

  private static boolean transientFailure(StripeException failure) {
    Integer status = failure.getStatusCode();
    return failure instanceof ApiConnectionException
        || (status != null && (status == 429 || (status >= 500 && status < 600)));
  }
}
