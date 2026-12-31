package io.roomscanner.customer.commerce.adapters.out;

import io.roomscanner.customer.commerce.application.HotelAccounts;
import java.time.Clock;
import java.time.Duration;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/**
 * Simulated payout accounts for the demo without a Stripe key. The setup link leads straight back
 * to the Provider Portal, and the account is then ready. No provider details are collected.
 */
@Component
@Profile("commerce & commerce-demo")
@ConditionalOnExpression(
    "${commerce.provider.payout-accounts.enabled:false} and '${commerce.stripe.secret-key:}'.isBlank()")
public class FixtureHotelAccounts implements HotelAccounts {
  // ponytail: resets on restart, which only asks the demo provider to click again.
  private final Set<String> opened = ConcurrentHashMap.newKeySet();
  private final Clock clock;
  private final String returnUrl;

  public FixtureHotelAccounts(
      Clock clock, @Value("${commerce.provider.payout-accounts.return-url:}") String returnUrl) {
    this.clock = clock;
    this.returnUrl = StripeHotelAccounts.requireHttps(returnUrl);
  }

  /** The same limit as the real platform, which is Australian. */
  @Override
  public boolean canPay(String countryCode) {
    return "AU".equals(countryCode);
  }

  @Override
  public Optional<String> find(UUID providerId) {
    return Optional.empty();
  }

  @Override
  public String create(UUID attempt, UUID providerId, String countryCode, String contactEmail) {
    return "acct_fixture" + providerId.toString().replace("-", "");
  }

  @Override
  public State state(String account) {
    return opened.contains(account) ? State.READY : State.ACTION_REQUIRED;
  }

  @Override
  public SetupLink setupLink(String account) {
    opened.add(account);
    return new SetupLink(returnUrl, clock.instant().plus(Duration.ofMinutes(5)));
  }
}
