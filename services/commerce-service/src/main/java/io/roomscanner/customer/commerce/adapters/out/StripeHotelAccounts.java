package io.roomscanner.customer.commerce.adapters.out;

import com.stripe.StripeClient;
import com.stripe.exception.InvalidRequestException;
import com.stripe.exception.StripeException;
import com.stripe.model.v2.core.Account;
import com.stripe.net.RequestOptions;
import com.stripe.param.BalanceSettingsUpdateParams;
import com.stripe.param.BalanceSettingsUpdateParams.Payments;
import com.stripe.param.v2.core.AccountCreateParams;
import com.stripe.param.v2.core.AccountCreateParams.Configuration;
import com.stripe.param.v2.core.AccountCreateParams.Configuration.Recipient;
import com.stripe.param.v2.core.AccountCreateParams.Defaults.Responsibilities;
import com.stripe.param.v2.core.AccountLinkCreateParams;
import com.stripe.param.v2.core.AccountListParams;
import com.stripe.param.v2.core.AccountRetrieveParams;
import io.roomscanner.customer.commerce.application.HotelAccounts;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/**
 * Creates and reads the Stripe test-mode accounts connected to Commerce's own platform. Stripe's
 * hosted page collects the bank and identity details, so Commerce never sees them.
 *
 * <p>Errors never carry Stripe's own text, because it can repeat the contact email.
 */
@Component
@Profile("commerce")
@ConditionalOnExpression(
    "${commerce.provider.payout-accounts.enabled:false} and !'${commerce.stripe.secret-key:}'.isBlank()")
public class StripeHotelAccounts implements HotelAccounts {
  private static final String PROVIDER = "providerId";
  private final StripeClient stripe;
  private final String returnUrl;
  private final String refreshUrl;

  /** The Provider Portal stops waiting after 10 seconds, so a slow answer has nobody to use it. */
  @Autowired
  public StripeHotelAccounts(
      @Value("${commerce.stripe.secret-key}") String key,
      @Value("${commerce.provider.payout-accounts.return-url:}") String returnUrl,
      @Value("${commerce.provider.payout-accounts.refresh-url:}") String refreshUrl) {
    this(
        StripePaymentAdapter.testMode(key)
            .setConnectTimeout(2_000)
            .setReadTimeout(6_000)
            .setMaxNetworkRetries(0)
            .build(),
        returnUrl,
        refreshUrl);
  }

  StripeHotelAccounts(StripeClient stripe, String returnUrl, String refreshUrl) {
    this.stripe = stripe;
    this.returnUrl = requireHttps(returnUrl);
    this.refreshUrl = requireHttps(refreshUrl);
  }

  static String requireHttps(String url) {
    try {
      var page = URI.create(url);
      if ("https".equals(page.getScheme()) && page.getHost() != null) return url;
    } catch (IllegalArgumentException malformed) {
      // Reported below.
    }
    throw new IllegalStateException(
        "Payout accounts need https return-url and refresh-url pages of the Provider Portal");
  }

  private interface StripeCall<T> {
    T run() throws StripeException;
  }

  private static <T> T ask(StripeCall<T> call) {
    try {
      return call.run();
    } catch (StripeException unavailable) {
      throw unavailable(unavailable);
    }
  }

  private static IllegalStateException unavailable(StripeException failure) {
    return new IllegalStateException(
        "Stripe accounts unavailable, status " + failure.getStatusCode());
  }

  /** Stripe decides this by the platform's own country, so it follows a change of platform. */
  @Override
  public boolean canPay(String countryCode) {
    return ask(
        () -> {
          var platform = stripe.v1().accounts().retrieveCurrent().getCountry();
          return stripe
              .v1()
              .countrySpecs()
              .retrieve(platform)
              .getSupportedTransferCountries()
              .contains(countryCode);
        });
  }

  @Override
  public Optional<String> find(UUID providerId) {
    var matches = new ArrayList<String>();
    try {
      // Stripe omits closed accounts by default. A closed match still owns this provider ID.
      for (boolean closed : List.of(false, true)) {
        var query = AccountListParams.builder().setClosed(closed).build();
        for (var account : stripe.v2().core().accounts().list(query).autoPagingIterable())
          if (account.getMetadata() != null
              && providerId.toString().equals(account.getMetadata().get(PROVIDER)))
            matches.add(account.getId());
      }
    } catch (StripeException | RuntimeException unreadable) {
      throw new IllegalStateException("Stripe account list unavailable");
    }
    if (matches.size() > 1)
      throw new IllegalStateException("Several Stripe accounts exist for one provider");
    return matches.stream().findFirst();
  }

  @Override
  public String create(UUID attempt, UUID providerId, String countryCode, String contactEmail) {
    var options = RequestOptions.builder().setIdempotencyKey("payout-account-" + attempt).build();
    try {
      return stripe
          .v2()
          .core()
          .accounts()
          .create(recipient(providerId, countryCode, contactEmail), options)
          .getId();
    } catch (InvalidRequestException refused) {
      throw new Refused();
    } catch (StripeException unknown) {
      throw unavailable(unknown);
    }
  }

  private static AccountCreateParams recipient(
      UUID providerId, String countryCode, String contactEmail) {
    var transfers =
        Recipient.Capabilities.StripeBalance.StripeTransfers.builder().setRequested(true).build();
    var balance =
        Recipient.Capabilities.StripeBalance.builder().setStripeTransfers(transfers).build();
    var capabilities = Recipient.Capabilities.builder().setStripeBalance(balance).build();
    var responsibilities =
        Responsibilities.builder()
            .setFeesCollector(Responsibilities.FeesCollector.APPLICATION)
            .setLossesCollector(Responsibilities.LossesCollector.APPLICATION)
            .build();
    return AccountCreateParams.builder()
        .setContactEmail(contactEmail)
        .setDashboard(AccountCreateParams.Dashboard.EXPRESS)
        .setIdentity(AccountCreateParams.Identity.builder().setCountry(countryCode).build())
        .setConfiguration(
            Configuration.builder()
                .setRecipient(Recipient.builder().setCapabilities(capabilities).build())
                .build())
        .setDefaults(
            AccountCreateParams.Defaults.builder().setResponsibilities(responsibilities).build())
        .putMetadata(PROVIDER, providerId.toString())
        .build();
  }

  @Override
  public State state(String account) {
    return ask(() -> readState(stripe, account));
  }

  static State readState(StripeClient stripe, String account) throws StripeException {
    var query =
        AccountRetrieveParams.builder()
            .addInclude(AccountRetrieveParams.Include.CONFIGURATION__RECIPIENT)
            .addInclude(AccountRetrieveParams.Include.REQUIREMENTS)
            .build();
    return state(stripe.v2().core().accounts().retrieve(account, query));
  }

  private record Capability(String status, List<String> resolutions) {}

  private static State state(Account account) {
    if (Boolean.TRUE.equals(account.getClosed())) return State.RESTRICTED;
    var balance =
        Optional.ofNullable(account.getConfiguration())
            .map(Account.Configuration::getRecipient)
            .map(Account.Configuration.Recipient::getCapabilities)
            .map(Account.Configuration.Recipient.Capabilities::getStripeBalance)
            .orElseThrow(
                () -> new IllegalStateException("Stripe account cannot receive transfers"));
    var capabilities = Stream.of(transfers(balance), payouts(balance)).toList();
    if (capabilities.stream().allMatch(each -> "active".equals(each.status()))) return State.READY;
    if (capabilities.stream().anyMatch(StripeHotelAccounts::isStopped)) return State.RESTRICTED;
    boolean needsProvider =
        capabilities.stream().anyMatch(each -> each.resolutions().contains("provide_info"))
            || awaitsProvider(account.getRequirements());
    return needsProvider ? State.ACTION_REQUIRED : State.IN_REVIEW;
  }

  private static Capability transfers(
      Account.Configuration.Recipient.Capabilities.StripeBalance balance) {
    var transfers = balance.getStripeTransfers();
    if (transfers == null) return new Capability(null, List.of());
    var details = transfers.getStatusDetails();
    return new Capability(
        transfers.getStatus(),
        details == null ? List.of() : details.stream().map(each -> each.getResolution()).toList());
  }

  private static Capability payouts(
      Account.Configuration.Recipient.Capabilities.StripeBalance balance) {
    var payouts = balance.getPayouts();
    if (payouts == null) return new Capability(null, List.of());
    var details = payouts.getStatusDetails();
    return new Capability(
        payouts.getStatus(),
        details == null ? List.of() : details.stream().map(each -> each.getResolution()).toList());
  }

  /** Opening setup again cannot help with these. */
  private static boolean isStopped(Capability capability) {
    return "rejected".equals(capability.status())
        || "unsupported".equals(capability.status())
        || capability.resolutions().contains("contact_stripe")
        || capability.resolutions().contains("no_resolution");
  }

  private static boolean awaitsProvider(Account.Requirements requirements) {
    return requirements != null
        && requirements.getEntries() != null
        && requirements.getEntries().stream()
            .anyMatch(entry -> "user".equals(entry.getAwaitingActionFrom()));
  }

  @Override
  public SetupLink setupLink(String account) {
    var onboarding =
        AccountLinkCreateParams.UseCase.AccountOnboarding.builder()
            .setReturnUrl(returnUrl)
            .setRefreshUrl(refreshUrl)
            .build();
    var request =
        AccountLinkCreateParams.builder()
            .setAccount(account)
            .setUseCase(
                AccountLinkCreateParams.UseCase.builder()
                    .setType(AccountLinkCreateParams.UseCase.Type.ACCOUNT_ONBOARDING)
                    .setAccountOnboarding(onboarding)
                    .build())
            .build();
    return ask(
        () -> {
          holdUntilCheckOut(account);
          var link = stripe.v2().core().accountLinks().create(request);
          return new SetupLink(link.getUrl(), link.getExpiresAt());
        });
  }

  /**
   * Commerce pays the bank after check-out. Stripe's own schedule would empty the balance first.
   */
  private void holdUntilCheckOut(String account) throws StripeException {
    var manual =
        Payments.Payouts.Schedule.builder()
            .setInterval(Payments.Payouts.Schedule.Interval.MANUAL)
            .build();
    var settings =
        BalanceSettingsUpdateParams.builder()
            .setPayments(
                Payments.builder()
                    .setPayouts(Payments.Payouts.builder().setSchedule(manual).build())
                    .build())
            .build();
    stripe
        .v1()
        .balanceSettings()
        .update(settings, RequestOptions.builder().setStripeAccount(account).build());
  }
}
