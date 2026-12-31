package io.roomscanner.customer.identity.application;

import io.roomscanner.customer.identity.application.LocalSignInService.SignedIn;
import io.roomscanner.customer.identity.application.RegistrationFailure.Kind;
import io.roomscanner.customer.identity.application.RegistrationPorts.AbandonedRegistration;
import io.roomscanner.customer.identity.application.RegistrationPorts.Conflict;
import io.roomscanner.customer.identity.application.RegistrationPorts.Fate;
import io.roomscanner.customer.identity.application.RegistrationPorts.Identifier;
import io.roomscanner.customer.identity.application.RegistrationPorts.SecretSealer;
import io.roomscanner.customer.identity.application.SessionPorts.SessionOpener;
import io.roomscanner.customer.identity.application.SignInPorts.Route;
import io.roomscanner.customer.identity.application.SignInPorts.SessionIdentity;
import io.roomscanner.customer.identity.application.SsoPorts.IdentityProvider;
import io.roomscanner.customer.identity.application.SsoPorts.NewSsoAccount;
import io.roomscanner.customer.identity.application.SsoPorts.Provider;
import io.roomscanner.customer.identity.application.SsoPorts.ProviderIdentity;
import io.roomscanner.customer.identity.application.SsoPorts.SsoAccount;
import io.roomscanner.customer.identity.application.SsoPorts.SsoAccountShards;
import io.roomscanner.customer.identity.application.SsoPorts.SsoDirectory;
import io.roomscanner.customer.identity.application.SsoPorts.UsedAttempts;
import io.roomscanner.customer.identity.domain.AccountStatus;
import io.roomscanner.customer.identity.domain.RegistrationPolicy;
import io.roomscanner.customer.identity.domain.RegistrationPolicy.ValidSsoProfile;
import io.roomscanner.customer.identity.domain.ShardId;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * SSO registration and sign-in (#20, CP-REG-U01–U03, CP-LOGIN-U01–U02).
 *
 * <ul>
 *   <li>Start: a random state, nonce and PKCE verifier are sealed into a short-lived cookie. Only
 *       the browser that started the flow can finish it.
 *   <li>Callback: the state must match the cookie and work for the first time, the provider must
 *       accept the code, and the identity must pass the provider adapter's checks. A known identity
 *       gets a session. A new one whose email already has an account is refused; any other gets a
 *       sealed registration token for the fields the provider does not supply.
 *   <li>Registration: the same reserve, fence and commit workflow as local registration, with the
 *       provider identity as a third login identifier. The account is active, has no password and
 *       is never linked to an existing account: a taken email or phone is a conflict.
 * </ul>
 */
public final class SsoService implements SsoPorts.SsoFlow {
  private static final Logger LOG = Logger.getLogger(SsoService.class.getName());
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final Base64.Encoder URL = Base64.getUrlEncoder().withoutPadding();
  private static final Base64.Decoder URL_DECODER = Base64.getUrlDecoder();
  private static final ZoneOffset LATEST_ZONE = ZoneOffset.ofHours(14);
  private static final int RETURN_MAX = 512;
  private static final int SEALED_MAX = 4096;
  private static final Duration CLOCK_SKEW = Duration.ofMinutes(1);

  /** The fields Google does not supply, in the contract's order. */
  public static final List<String> MISSING_FIELDS =
      List.of("phone", "countryOfResidence", "birthday");

  public record Settings(Duration stateTtl, Duration registrationTtl, Duration staleReservation) {
    public static final Settings CONTRACT =
        new Settings(Duration.ofMinutes(10), Duration.ofMinutes(10), Duration.ofMinutes(10));
  }

  /** Where to send the browser, and the sealed value of the state cookie. */
  public record Started(URI location, String stateCookie) {
    @Override
    public String toString() {
      return "Started[location=" + location.getHost() + "]";
    }
  }

  /** The callback's answer: a session, or a registration token for the missing fields. */
  public sealed interface Completion permits Authenticated, RegistrationRequired {}

  public record Authenticated(SignedIn session) implements Completion {}

  public record RegistrationRequired(String registrationToken, List<String> missingFields)
      implements Completion {
    @Override
    public String toString() {
      return "RegistrationRequired" + missingFields;
    }
  }

  /** Untrusted text from the registration form. */
  public record Registration(
      String registrationToken,
      String dialCode,
      String phoneNumber,
      String countryOfResidence,
      String birthday,
      String passportNumber) {
    @Override
    public String toString() {
      return "Registration[countryOfResidence=" + countryOfResidence + "]";
    }
  }

  private final Map<Provider, IdentityProvider> providers;
  private final SsoDirectory directory;
  private final SsoAccountShards shards;
  private final SessionOpener sessions;
  private final UsedAttempts used;
  private final SecretSealer sealer;
  private final SecureRandom random;
  private final Supplier<UUID> ids;
  private final Clock clock;
  private final Settings settings;

  public SsoService(
      List<IdentityProvider> providers,
      SsoDirectory directory,
      SsoAccountShards shards,
      SessionOpener sessions,
      UsedAttempts used,
      SecretSealer sealer,
      SecureRandom random,
      Supplier<UUID> ids,
      Clock clock,
      Settings settings) {
    Map<Provider, IdentityProvider> byName = new EnumMap<>(Provider.class);
    providers.forEach(provider -> byName.put(provider.provider(), provider));
    this.providers = byName;
    this.directory = Objects.requireNonNull(directory);
    this.shards = Objects.requireNonNull(shards);
    this.sessions = Objects.requireNonNull(sessions);
    this.used = Objects.requireNonNull(used);
    this.sealer = Objects.requireNonNull(sealer);
    this.random = Objects.requireNonNull(random);
    this.ids = Objects.requireNonNull(ids);
    this.clock = Objects.requireNonNull(clock);
    this.settings = Objects.requireNonNull(settings);
  }

  /**
   * Starts the provider flow.
   *
   * @throws SsoFailure UNSUPPORTED_PROVIDER or UNSAFE_RETURN (400), UNAVAILABLE (503) when the
   *     provider is in the contract but not configured here
   */
  @Override
  public Started start(String providerKey, String returnTo) {
    Provider provider = provider(providerKey);
    if (returnTo != null && !safeReturn(returnTo)) {
      throw new SsoFailure(SsoFailure.Kind.UNSAFE_RETURN);
    }
    IdentityProvider idp = configured(provider);
    String state = randomText();
    String nonce = randomText();
    String verifier = randomText() + randomText();
    Map<String, Object> cookie = new LinkedHashMap<>();
    cookie.put("p", provider.key());
    cookie.put("s", state);
    cookie.put("n", nonce);
    cookie.put("v", verifier);
    cookie.put("e", clock.instant().plus(settings.stateTtl()).getEpochSecond());
    return new Started(idp.authorizationUrl(state, nonce, challenge(verifier)), seal(cookie));
  }

  /**
   * Finishes the provider flow for the browser that holds the state cookie. An attempt works once:
   * whatever the answer, a second callback with the same state is INVALID_STATE.
   *
   * @throws SsoFailure UNSUPPORTED_PROVIDER or INVALID_STATE (400), DENIED (401), EMAIL_TAKEN
   *     (409), UNAVAILABLE (503)
   */
  @Override
  public Completion complete(String providerKey, String code, String state, String stateCookie) {
    Provider provider = provider(providerKey);
    JsonNode cookie = open(stateCookie).orElseThrow(SsoService::invalidState);
    if (!provider.key().equals(text(cookie, "p"))
        || state == null
        || !constantTimeEquals(state, text(cookie, "s"))
        || expired(cookie)) {
      throw invalidState();
    }
    // Claimed before the code is redeemed, and kept until no instance would accept the cookie.
    if (!guarded(() -> used.claim(state, settings.stateTtl().plus(CLOCK_SKEW)))) {
      throw invalidState();
    }
    if (code == null || code.isBlank()) {
      throw new SsoFailure(SsoFailure.Kind.DENIED);
    }
    ProviderIdentity identity =
        configured(provider).exchange(code, text(cookie, "v"), text(cookie, "n"));

    Supplier<Optional<Route>> lookup =
        () -> directory.find(Identifier.SSO, identity.directoryKey());
    Optional<Route> route = guarded(lookup);
    if (route.isPresent()) {
      UUID customerId = route.get().customerId();
      // An account that moves right now (#97) must not look like a missing one.
      Optional<SsoAccount> account =
          guarded(
              () ->
                  MovingAccounts.follow(
                      route.get().shard(),
                      () -> lookup.get().map(Route::shard),
                      shard ->
                          shards
                              .shard(shard)
                              .ssoAccount(customerId, identity.issuer(), identity.subject()),
                      Optional::isEmpty));
      if (account.isPresent()) {
        return new Authenticated(open(route.get().shard(), account.get(), identity));
      }
      // A registration of this identity is still in progress or was abandoned. Registering again
      // settles it through the same stale-reservation recovery as local registration.
    }
    if (guarded(() -> emailTaken(identity, route))) {
      throw new SsoFailure(SsoFailure.Kind.EMAIL_TAKEN);
    }
    Map<String, Object> token = new LinkedHashMap<>();
    token.put("p", provider.key());
    token.put("iss", identity.issuer());
    token.put("sub", identity.subject());
    token.put("email", identity.email());
    token.put("name", identity.name());
    token.put("e", clock.instant().plus(settings.registrationTtl()).getEpochSecond());
    return new RegistrationRequired(seal(token), MISSING_FIELDS);
  }

  /**
   * Whether another customer's account has this email. A claim without an account does not count:
   * its registration is unfinished, and registering settles it.
   */
  private boolean emailTaken(ProviderIdentity identity, Optional<Route> own) {
    return directory
        .find(Identifier.EMAIL, RegistrationPolicy.normalizeEmail(identity.email()))
        .filter(holder -> own.isEmpty() || !holder.customerId().equals(own.get().customerId()))
        .filter(holder -> shards.shard(holder.shard()).exists(holder.customerId()))
        .isPresent();
  }

  /**
   * Creates the active, passwordless SSO account and signs it in.
   *
   * @throws SsoFailure INVALID_REGISTRATION (400), ALREADY_REGISTERED (409), UNAVAILABLE (503)
   * @throws RegistrationPolicy.Invalid for invalid fields (400)
   * @throws RegistrationFailure EMAIL_TAKEN or PHONE_TAKEN (409), UNAVAILABLE (503)
   */
  @Override
  public SignedIn register(Registration form) {
    JsonNode token =
        open(form.registrationToken())
            .filter(value -> !expired(value))
            .orElseThrow(() -> new SsoFailure(SsoFailure.Kind.INVALID_REGISTRATION));
    Provider provider =
        Provider.fromKey(text(token, "p"))
            .orElseThrow(() -> new SsoFailure(SsoFailure.Kind.INVALID_REGISTRATION));
    var identity =
        new ProviderIdentity(
            text(token, "iss"), text(token, "sub"), text(token, "email"), text(token, "name"));
    if (identity.issuer() == null || identity.subject() == null || identity.email() == null) {
      throw new SsoFailure(SsoFailure.Kind.INVALID_REGISTRATION);
    }
    Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
    ValidSsoProfile profile =
        RegistrationPolicy.checkSso(
            form.dialCode(),
            form.phoneNumber(),
            form.countryOfResidence(),
            form.birthday(),
            form.passportNumber(),
            LocalDate.ofInstant(now, LATEST_ZONE));
    byte[] passport =
        profile.passportNumber() == null ? null : sealer.seal(profile.passportNumber());
    String emailKey = RegistrationPolicy.normalizeEmail(identity.email());

    UUID customerId = ids.get();
    ShardId shard = profile.shard();
    // The provider identity first: if it already has an account, the answer is "sign in", not a
    // conflict on the email that account also holds.
    Map<Identifier, String> keys = new LinkedHashMap<>();
    keys.put(Identifier.SSO, identity.directoryKey());
    keys.put(Identifier.EMAIL, emailKey);
    keys.put(Identifier.PHONE, profile.phoneKey());
    reserve(customerId, shard, keys, now);

    var account =
        new NewSsoAccount(
            customerId,
            emailKey,
            profile.dialCode(),
            profile.phoneNumber(),
            profile.countryOfResidence(),
            profile.birthday(),
            passport,
            provider,
            identity,
            now);
    try {
      shards.shard(shard).createActive(account);
    } catch (AbandonedRegistration ex) {
      throw new RegistrationFailure(Kind.UNAVAILABLE, ex);
    } catch (RuntimeException ex) {
      if (!settledAsCreated(shard, customerId)) {
        throw new RegistrationFailure(Kind.UNAVAILABLE, ex);
      }
    }
    try {
      directory.commit(customerId);
    } catch (RuntimeException ex) {
      LOG.log(Level.WARNING, "Route commit deferred for a new SSO account", ex);
    }
    var created = new SsoAccount(customerId, "CUSTOMER", emailKey, AccountStatus.ACTIVE, identity);
    return open(shard, created, identity);
  }

  private SignedIn open(ShardId shard, SsoAccount account, ProviderIdentity identity) {
    if (!account.status().allowsPasswordLogin()) {
      throw new SsoFailure(SsoFailure.Kind.DENIED);
    }
    var provider =
        new ProviderIdentity(
            identity.issuer(), identity.subject(), account.email(), identity.name());
    var session =
        new SessionIdentity(account.customerId(), account.role(), account.email(), provider);
    try {
      // No password hash: the store opens it only for an active SSO account.
      return sessions.open(shard, session, null, clock.instant());
    } catch (SessionFailure ex) {
      throw new SsoFailure(
          ex.kind() == SessionFailure.Kind.UNAUTHENTICATED
              ? SsoFailure.Kind.DENIED
              : SsoFailure.Kind.UNAVAILABLE,
          ex);
    } catch (RuntimeException ex) {
      throw new SsoFailure(SsoFailure.Kind.UNAVAILABLE, ex);
    }
  }

  private void reserve(UUID customerId, ShardId shard, Map<Identifier, String> keys, Instant now) {
    for (int attempt = 0; attempt < 2; attempt++) {
      Optional<Conflict> conflict;
      try {
        conflict = directory.reserve(customerId, shard, keys, now);
      } catch (RuntimeException ex) {
        throw new RegistrationFailure(Kind.UNAVAILABLE, ex);
      }
      if (conflict.isEmpty()) {
        return;
      }
      if (!recoveredStaleClaim(conflict.get(), now)) {
        throw switch (conflict.get().identifier()) {
          case EMAIL -> new RegistrationFailure(Kind.EMAIL_TAKEN);
          case PHONE -> new RegistrationFailure(Kind.PHONE_TAKEN);
          case SSO -> new SsoFailure(SsoFailure.Kind.ALREADY_REGISTERED);
        };
      }
    }
    throw new RegistrationFailure(Kind.UNAVAILABLE);
  }

  /** As in local registration: release a claim only after ABANDONED wins its fence. */
  private boolean recoveredStaleClaim(Conflict conflict, Instant now) {
    boolean stale =
        !conflict.committed()
            && !conflict.reservedAt().isAfter(now.minus(settings.staleReservation()));
    if (!stale) {
      return false;
    }
    try {
      if (shards.shard(conflict.ownerShard()).settle(conflict.ownerId(), now) == Fate.CREATED) {
        directory.commit(conflict.ownerId());
        return false;
      }
      return directory.release(conflict.ownerId());
    } catch (RuntimeException ex) {
      throw new RegistrationFailure(Kind.UNAVAILABLE, ex);
    }
  }

  private boolean settledAsCreated(ShardId shard, UUID customerId) {
    Fate fate;
    try {
      fate = shards.shard(shard).settle(customerId, clock.instant());
    } catch (RuntimeException ex) {
      LOG.log(Level.WARNING, "SSO registration outcome unknown; the reservation stays", ex);
      return false;
    }
    if (fate == Fate.CREATED) {
      return true;
    }
    try {
      directory.release(customerId);
    } catch (RuntimeException ex) {
      LOG.log(Level.WARNING, "Could not release a failed SSO registration reservation", ex);
    }
    return false;
  }

  private Provider provider(String key) {
    return Provider.fromKey(key)
        .orElseThrow(() -> new SsoFailure(SsoFailure.Kind.UNSUPPORTED_PROVIDER));
  }

  private IdentityProvider configured(Provider provider) {
    IdentityProvider idp = providers.get(provider);
    if (idp == null) {
      throw new SsoFailure(SsoFailure.Kind.UNAVAILABLE);
    }
    return idp;
  }

  /**
   * A path in this web app: one leading slash, never {@code //} or a backslash that a browser could
   * read as another host, and no control characters.
   */
  static boolean safeReturn(String value) {
    if (value.isEmpty() || value.length() > RETURN_MAX || value.charAt(0) != '/') {
      return false;
    }
    if (value.length() > 1 && (value.charAt(1) == '/' || value.charAt(1) == '\\')) {
      return false;
    }
    for (int i = 0; i < value.length(); i++) {
      char c = value.charAt(i);
      if (c < 0x20 || c == 0x7f || c == '\\') {
        return false;
      }
    }
    return true;
  }

  private String seal(Map<String, Object> claims) {
    return URL.encodeToString(sealer.seal(JSON.writeValueAsString(claims)));
  }

  private Optional<JsonNode> open(String sealed) {
    if (sealed == null || sealed.isEmpty() || sealed.length() > SEALED_MAX) {
      return Optional.empty();
    }
    try {
      JsonNode value = JSON.readTree(sealer.open(URL_DECODER.decode(sealed)));
      return value.isObject() ? Optional.of(value) : Optional.empty();
    } catch (IllegalArgumentException | JacksonException ex) {
      return Optional.empty();
    } catch (RuntimeException ex) {
      // A tampered value fails authentication in the sealer.
      return Optional.empty();
    }
  }

  private boolean expired(JsonNode value) {
    JsonNode exp = value.get("e");
    return exp == null
        || !exp.canConvertToLong()
        || clock.instant().getEpochSecond() >= exp.asLong();
  }

  private static String text(JsonNode value, String name) {
    JsonNode field = value.get(name);
    return field != null && field.isTextual() ? field.stringValue() : null;
  }

  private String randomText() {
    byte[] bytes = new byte[32];
    random.nextBytes(bytes);
    return URL.encodeToString(bytes);
  }

  static String challenge(String verifier) {
    try {
      return URL.encodeToString(
          MessageDigest.getInstance("SHA-256")
              .digest(verifier.getBytes(StandardCharsets.US_ASCII)));
    } catch (NoSuchAlgorithmException ex) {
      throw new IllegalStateException("SHA-256 is unavailable", ex);
    }
  }

  private static boolean constantTimeEquals(String a, String b) {
    return b != null
        && MessageDigest.isEqual(
            a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));
  }

  private static SsoFailure invalidState() {
    return new SsoFailure(SsoFailure.Kind.INVALID_STATE);
  }

  private static <T> T guarded(Supplier<T> call) {
    try {
      return call.get();
    } catch (RuntimeException ex) {
      throw new SsoFailure(SsoFailure.Kind.UNAVAILABLE, ex);
    }
  }
}
