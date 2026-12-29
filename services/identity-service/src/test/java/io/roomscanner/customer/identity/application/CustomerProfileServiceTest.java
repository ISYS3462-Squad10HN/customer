package io.roomscanner.customer.identity.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.roomscanner.customer.identity.adapters.out.crypto.AesGcmSecretSealer;
import io.roomscanner.customer.identity.adapters.out.jdbc.H2Stores;
import io.roomscanner.customer.identity.application.LocalRegistrationServiceTest.MutableClock;
import io.roomscanner.customer.identity.application.LocalSignInService.SignInRequest;
import io.roomscanner.customer.identity.application.LocalSignInServiceTest.MapRouteCache;
import io.roomscanner.customer.identity.application.LocalSignInServiceTest.WindowAttempts;
import io.roomscanner.customer.identity.application.ProfileFailure.Kind;
import io.roomscanner.customer.identity.application.ProfilePorts.OpenChange;
import io.roomscanner.customer.identity.application.ProfilePorts.PhoneClaims;
import io.roomscanner.customer.identity.application.ProfilePorts.ProfileStore;
import io.roomscanner.customer.identity.application.ProfilePorts.StoredProfile;
import io.roomscanner.customer.identity.application.SignInPorts.IssuedToken;
import io.roomscanner.customer.identity.config.CustomerProfileConfigurationTest;
import io.roomscanner.customer.identity.domain.FieldIssue;
import io.roomscanner.customer.identity.domain.ProfilePolicy.Details;
import io.roomscanner.customer.identity.domain.ProfilePolicy.Edit;
import io.roomscanner.customer.identity.domain.ProfilePolicy.Phone;
import io.roomscanner.customer.identity.domain.RegistrationForm;
import io.roomscanner.customer.identity.domain.RegistrationPolicy;
import io.roomscanner.customer.identity.domain.ShardId;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;
import java.util.logging.SimpleFormatter;
import java.util.logging.StreamHandler;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * Profile edits (#102) on the owned H2 stores, with failures injected before and after each step.
 * Synthetic data.
 */
class CustomerProfileServiceTest {
  static final Instant START = Instant.parse("2026-12-25T03:00:00Z");
  static final Duration SETTLE_AFTER = Duration.ofMinutes(2);
  // How long PostgreSQL lets a statement of this service wait for a lock.
  static final Duration STATEMENT_TIMEOUT = Duration.ofSeconds(3);
  static final String PASSWORD = "Synthetic1!";
  static final Phone OLD = new Phone("+81", "312345678");
  static final Phone NEW = new Phone("+81", "387654321");

  /** Where a call fails. The LOST steps do their work first, so only the answer is missing. */
  enum Step {
    LOCATE,
    CLAIM,
    CLAIM_LOST,
    UPDATE,
    UPDATE_LOST,
    FINISH,
    SETTLE,
    LIST
  }

  H2Stores stores;
  MutableClock clock;
  MapRouteCache routes;
  LocalRegistrationService registration;
  LocalSignInService signIn;
  CustomerProfileService profiles;
  List<String> activationTokens;
  Set<Step> failing;
  Set<UUID> failingCustomers;
  Set<UUID> lockedCustomers;
  Duration settleTakes;
  ShardId shardDown;
  Runnable beforeUpdate;
  UUID customer;

  @BeforeEach
  void setUp() {
    stores = new H2Stores();
    clock = new MutableClock(START);
    routes = new MapRouteCache();
    failing = EnumSet.noneOf(Step.class);
    failingCustomers = new HashSet<>();
    lockedCustomers = new HashSet<>();
    settleTakes = Duration.ZERO;
    shardDown = null;
    beforeUpdate = null;
    activationTokens = new ArrayList<>();
    var random = new SecureRandom();
    var sealer = new AesGcmSecretSealer(new byte[32], random);
    registration =
        new LocalRegistrationService(
            stores.directory,
            stores.shards::get,
            raw -> "h:" + raw,
            sealer,
            (purpose, recipient, token) -> activationTokens.add(token),
            new ActivationTokens(random),
            UUID::randomUUID,
            clock,
            new LocalRegistrationService.Settings(Duration.ofHours(24), Duration.ofMinutes(10)));
    signIn =
        new LocalSignInService(
            routes,
            stores.directory,
            stores.shards::get,
            (raw, hash) -> hash.equals("h:" + raw),
            () -> "decoy-hash",
            new WindowAttempts(),
            (shard, identity, passwordHash, now) ->
                new LocalSignInService.SignedIn(
                    new IssuedToken("access", Duration.ofMinutes(15)),
                    new IssuedToken("refresh", Duration.ofDays(7)),
                    identity),
            clock);
    profiles =
        new CustomerProfileService(
            id -> {
              failAt(Step.LOCATE);
              return stores.directory.shardOf(id);
            },
            new FailingClaims(),
            FailingStore::new,
            sealer,
            UUID::randomUUID,
            clock,
            SETTLE_AFTER);
    customer = register("a@example.com", OLD, "JP", "P1234567");
  }

  final class FailingClaims implements PhoneClaims {
    @Override
    public boolean claim(UUID customerId, String phoneKey, UUID changeId, Instant now) {
      failAt(Step.CLAIM);
      boolean claimed = stores.phoneClaims.claim(customerId, phoneKey, changeId, now);
      failAt(Step.CLAIM_LOST);
      return claimed;
    }

    @Override
    public boolean finish(UUID customerId, UUID changeId, String phoneKey) {
      failAt(Step.FINISH);
      if (lockedCustomers.contains(customerId)) {
        clock.advance(STATEMENT_TIMEOUT);
        throw new IllegalStateException("synthetic statement timeout");
      }
      return stores.phoneClaims.finish(customerId, changeId, phoneKey);
    }

    @Override
    public List<OpenChange> unfinished(
        ShardId shard, Instant startedBy, OpenChange after, int limit) {
      failAt(Step.LIST);
      return stores.phoneClaims.unfinished(shard, startedBy, after, limit);
    }
  }

  final class FailingStore implements ProfileStore {
    private final ShardId shard;
    private final ProfileStore store;

    FailingStore(ShardId shard) {
      this.shard = shard;
      this.store = stores.profiles.get(shard);
    }

    @Override
    public Optional<StoredProfile> find(UUID customerId) {
      check();
      return store.find(customerId);
    }

    @Override
    public boolean update(StoredProfile edited) {
      check();
      failAt(Step.UPDATE);
      if (beforeUpdate != null) {
        beforeUpdate.run();
      }
      boolean saved = store.update(edited);
      failAt(Step.UPDATE_LOST);
      return saved;
    }

    @Override
    public Optional<Phone> settle(UUID customerId) {
      clock.advance(settleTakes);
      check();
      failAt(Step.SETTLE);
      if (failingCustomers.contains(customerId)) {
        throw new IllegalStateException("synthetic failure for " + customerId + " " + NEW.key());
      }
      return store.settle(customerId);
    }

    private void check() {
      if (shard == shardDown) {
        throw new IllegalStateException("synthetic shard outage");
      }
    }
  }

  void failAt(Step step) {
    if (failing.contains(step)) {
      throw new IllegalStateException(
          "synthetic failure at " + step + " for " + customer + " " + NEW.key(),
          new IllegalArgumentException("a@example.com P1234567"));
    }
  }

  UUID register(String email, Phone phone, String country, String passport) {
    UUID id =
        registration
            .register(
                new RegistrationForm(
                    email,
                    phone.dialCode(),
                    phone.number(),
                    country,
                    "1990-01-01",
                    passport,
                    PASSWORD,
                    PASSWORD))
            .customerId();
    registration.activate(activationTokens.getLast());
    return id;
  }

  static Edit phone(Phone phone) {
    return new Edit(phone, null, null, false, null);
  }

  static Edit birthday(String birthday) {
    return new Edit(null, null, birthday, false, null);
  }

  Details saved(UUID id) {
    return profiles.read(id).details();
  }

  int version(ShardId shard, UUID id) {
    return stores.profiles.get(shard).find(id).orElseThrow().version();
  }

  /** The phone numbers the directory keeps for a customer. */
  List<String> numbers(UUID id) {
    return stores
        .directorySql()
        .sql(
            """
            SELECT normalized_value FROM login_identifier
            WHERE customer_id = :id AND identifier_type = 'PHONE' ORDER BY normalized_value
            """)
        .param("id", id)
        .query(String.class)
        .list();
  }

  int openChanges() {
    return stores
        .directorySql()
        .sql("SELECT COUNT(*) FROM phone_change")
        .query(Integer.class)
        .single();
  }

  /** The customer who signs in with this number, or empty when sign-in is refused. */
  Optional<UUID> signsIn(Phone phone) {
    try {
      return Optional.of(
          signIn
              .signIn(SignInRequest.byPhone(phone.dialCode(), phone.number(), PASSWORD))
              .identity()
              .customerId());
    } catch (SignInFailure refused) {
      assertThat(refused.kind()).isEqualTo(SignInFailure.Kind.REJECTED);
      return Optional.empty();
    }
  }

  static void assertFailure(Runnable call, Kind kind) {
    assertThatThrownBy(call::run)
        .isInstanceOfSatisfying(
            ProfileFailure.class, failure -> assertThat(failure.kind()).isEqualTo(kind));
  }

  @Test
  void showsOnlyTheCustomersOwnSavedValues() {
    UUID other = register("b@example.com", NEW, "KR", null);

    var own = profiles.read(customer);
    assertThat(own.customerId()).isEqualTo(customer);
    assertThat(own.email()).isEqualTo("a@example.com");
    assertThat(own.authMethod()).isEqualTo("LOCAL");
    assertThat(own.details())
        .isEqualTo(new Details(OLD, "JP", LocalDate.of(1990, 1, 1), "P1234567"));
    assertThat(saved(other)).isEqualTo(new Details(NEW, "KR", LocalDate.of(1990, 1, 1), null));
    assertThatThrownBy(() -> profiles.read(UUID.randomUUID()))
        .isInstanceOfSatisfying(
            SessionFailure.class,
            failure -> assertThat(failure.kind()).isEqualTo(SessionFailure.Kind.UNAUTHENTICATED));
  }

  @Test
  void savesTheSentFieldsInTheSameShardAndKeepsTheRest() {
    String neighbour =
        List.of(Locale.getISOCountries()).stream()
            .filter(code -> !code.equals("JP") && ShardId.forResidence(code) == ShardId.A)
            .findFirst()
            .orElseThrow();
    byte[] sealed =
        stores.profiles.get(ShardId.A).find(customer).orElseThrow().passportNumberSealed();

    var edited = profiles.edit(customer, new Edit(null, neighbour, "1991-02-03", false, null));

    var expected = new Details(OLD, neighbour, LocalDate.of(1991, 2, 3), "P1234567");
    assertThat(edited.details()).isEqualTo(expected);
    assertThat(saved(customer)).isEqualTo(expected);
    var stored = stores.profiles.get(ShardId.A).find(customer).orElseThrow();
    // A value that did not change is not sealed again.
    assertThat(stored.passportNumberSealed()).isEqualTo(sealed);
    assertThat(stores.profiles.get(ShardId.B).find(customer)).isEmpty();
  }

  @Test
  void aPassportNumberIsSealedWhenItChangesAndRemovedWhenItIsCleared() {
    profiles.edit(customer, new Edit(null, null, null, true, "K7654321"));

    assertThat(saved(customer).passportNumber()).isEqualTo("K7654321");
    byte[] sealed =
        stores.profiles.get(ShardId.A).find(customer).orElseThrow().passportNumberSealed();
    assertThat(new String(sealed, StandardCharsets.ISO_8859_1)).doesNotContain("K7654321");

    profiles.edit(customer, new Edit(null, null, null, true, null));
    assertThat(saved(customer).passportNumber()).isNull();
    assertThat(stores.profiles.get(ShardId.A).find(customer).orElseThrow().passportNumberSealed())
        .isNull();
  }

  @Test
  void anEditThatChangesNothingWritesNothing() {
    int before = version(ShardId.A, customer);

    var same = profiles.edit(customer, new Edit(OLD, "JP", "1990-01-01", true, "P1234567"));

    assertThat(same.details()).isEqualTo(saved(customer));
    assertThat(version(ShardId.A, customer)).isEqualTo(before);
    assertThat(openChanges()).isZero();
  }

  @Test
  void aRefusedEditChangesNothingAtAll() {
    Details before = saved(customer);
    int version = version(ShardId.A, customer);

    assertThatThrownBy(
            () -> profiles.edit(customer, new Edit(NEW, null, "2030-01-01", false, null)))
        .isInstanceOf(RegistrationPolicy.Invalid.class);
    // South Korea is on the other shard. Moving an account is #97.
    assertThatThrownBy(() -> profiles.edit(customer, new Edit(NEW, "KR", null, true, null)))
        .isInstanceOfSatisfying(
            RegistrationPolicy.Invalid.class,
            invalid ->
                assertThat(invalid.issues())
                    .extracting(FieldIssue::field)
                    .containsExactly("countryOfResidence"));

    assertThat(saved(customer)).isEqualTo(before);
    assertThat(version(ShardId.A, customer)).isEqualTo(version);
    assertThat(numbers(customer)).containsExactly(OLD.key());
    assertThat(openChanges()).isZero();
  }

  @Test
  void aNewPhoneNumberSignsInAndTheOldOneIsFree() {
    assertThat(signsIn(OLD)).contains(customer);

    assertThat(profiles.edit(customer, phone(NEW)).details().phone()).isEqualTo(NEW);

    // The route cache still knows the old number, and it must not matter.
    assertThat(signsIn(OLD)).isEmpty();
    assertThat(signsIn(NEW)).contains(customer);
    assertThat(numbers(customer)).containsExactly(NEW.key());
    assertThat(openChanges()).isZero();
    UUID next = register("next@example.com", OLD, "KR", null);
    assertThat(signsIn(OLD)).contains(next);
    assertThat(signsIn(NEW)).contains(customer);
  }

  @Test
  void movingADigitToTheDialingCodeKeepsTheSameLoginNumber() {
    var regrouped = new Phone("+813", "12345678");

    assertThat(profiles.edit(customer, phone(regrouped)).details().phone()).isEqualTo(regrouped);

    assertThat(numbers(customer)).containsExactly(OLD.key());
    assertThat(signsIn(regrouped)).contains(customer);
    assertThat(openChanges()).isZero();
  }

  @Test
  void aPhoneNumberOfAnotherAccountIsRefusedOnBothShards() {
    var third = new Phone("+82", "1012345678");
    UUID sameShard = register("same@example.com", NEW, "JP", null);
    UUID otherShard = register("other@example.com", third, "KR", null);
    Details before = saved(customer);

    assertFailure(
        () -> profiles.edit(customer, new Edit(NEW, null, "1991-02-03", false, null)),
        Kind.PHONE_TAKEN);
    assertFailure(() -> profiles.edit(customer, phone(third)), Kind.PHONE_TAKEN);

    assertThat(saved(customer)).isEqualTo(before);
    assertThat(numbers(customer)).containsExactly(OLD.key());
    assertThat(numbers(sameShard)).containsExactly(NEW.key());
    assertThat(numbers(otherShard)).containsExactly(third.key());
    assertThat(openChanges()).isZero();
  }

  @Test
  void aNumberThatIsStillBeingRegisteredIsRefused() {
    UUID registering = UUID.randomUUID();
    stores.directory.reserve(registering, ShardId.B, "r@example.com", NEW.key(), clock.instant());

    assertFailure(() -> profiles.edit(customer, phone(NEW)), Kind.PHONE_TAKEN);

    assertThat(numbers(registering)).containsExactly(NEW.key());
  }

  @Test
  void anSsoAccountIsEditedTheSameWayAndStillHasNoPassword() {
    var shard = stores.shardSql(ShardId.A);
    shard.sql("UPDATE customer_account SET auth_method = 'GOOGLE', password_hash = NULL").update();

    var edited = profiles.edit(customer, new Edit(NEW, null, "1991-02-03", false, null));

    assertThat(edited.authMethod()).isEqualTo("GOOGLE");
    assertThat(edited.details().phone()).isEqualTo(NEW);
    assertThat(numbers(customer)).containsExactly(NEW.key());
    assertThat(
            shard
                .sql("SELECT COUNT(*) FROM customer_account WHERE password_hash IS NULL")
                .query(Integer.class)
                .single())
        .isEqualTo(1);
  }

  @Test
  void anEditIsAppliedAgainWhenTheAccountChangedInTheMeantime() {
    beforeUpdate =
        () -> {
          beforeUpdate = null;
          // What a password reset does, and another device that edits the birthday.
          stores
              .shardSql(ShardId.A)
              .sql(
                  """
                  UPDATE customer_account SET password_hash = 'h:Changed1!',
                      birthday = DATE '1980-05-06', version = version + 1
                  """)
              .update();
        };

    profiles.edit(customer, new Edit(NEW, null, null, true, null));

    assertThat(saved(customer)).isEqualTo(new Details(NEW, "JP", LocalDate.of(1980, 5, 6), null));
    assertThat(stores.shards.get(ShardId.A).credentials(customer).orElseThrow().passwordHash())
        .isEqualTo("h:Changed1!");
    assertThat(numbers(customer)).containsExactly(NEW.key());
    assertThat(openChanges()).isZero();
  }

  @Test
  void anAccountThatKeepsChangingIsLeftAloneAndTheNumberIsFreeAgain() {
    beforeUpdate = () -> stores.profiles.get(ShardId.A).settle(customer);

    assertFailure(() -> profiles.edit(customer, phone(NEW)), Kind.UNAVAILABLE);

    assertThat(saved(customer).phone()).isEqualTo(OLD);
    assertThat(numbers(customer)).containsExactly(OLD.key());
    assertThat(openChanges()).isZero();
  }

  @Test
  void aStoreOutageIsReportedAndChangesNothing() {
    for (Step step : List.of(Step.LOCATE, Step.CLAIM)) {
      failing.add(step);
      assertFailure(() -> profiles.edit(customer, phone(NEW)), Kind.UNAVAILABLE);
      failing.clear();
    }
    shardDown = ShardId.A;
    assertFailure(() -> profiles.read(customer), Kind.UNAVAILABLE);
    assertFailure(() -> profiles.edit(customer, birthday("1991-02-03")), Kind.UNAVAILABLE);
    shardDown = null;

    assertThat(saved(customer).phone()).isEqualTo(OLD);
    assertThat(numbers(customer)).containsExactly(OLD.key());
    assertThat(openChanges()).isZero();
  }

  @Test
  void aPassportNumberThatCannotBeOpenedIsAnOutageNotAnEmptyField() {
    stores
        .shardSql(ShardId.A)
        .sql("UPDATE customer_account SET passport_number_enc = X'0102'")
        .update();

    assertFailure(() -> profiles.read(customer), Kind.UNAVAILABLE);
  }

  /**
   * Whatever step fails, the saved number signs in, no other one does, and the rest is cleaned up.
   */
  @Test
  void aPhoneChangeThatStopsHalfwayIsSettledFromTheShard() {
    record Case(Set<Step> failing, Phone kept, boolean answered) {}
    for (Case at :
        List.of(
            new Case(EnumSet.of(Step.CLAIM_LOST), OLD, false),
            new Case(EnumSet.of(Step.UPDATE), OLD, false),
            new Case(EnumSet.of(Step.UPDATE, Step.SETTLE), OLD, false),
            new Case(EnumSet.of(Step.UPDATE_LOST), NEW, false),
            new Case(EnumSet.of(Step.UPDATE_LOST, Step.SETTLE), NEW, false),
            new Case(EnumSet.of(Step.UPDATE_LOST, Step.FINISH), NEW, false),
            new Case(EnumSet.of(Step.FINISH), NEW, true))) {
      setUp();
      Phone gone = at.kept().equals(OLD) ? NEW : OLD;
      failing.addAll(at.failing());
      if (at.answered()) {
        assertThat(profiles.edit(customer, phone(NEW)).details().phone()).isEqualTo(NEW);
      } else {
        assertFailure(() -> profiles.edit(customer, phone(NEW)), Kind.UNAVAILABLE);
      }

      // Before anything is cleaned up, sign-in already follows the shard.
      assertThat(signsIn(at.kept())).as(at.toString()).contains(customer);
      assertThat(signsIn(gone)).as(at.toString()).isEmpty();

      failing.clear();
      clock.advance(SETTLE_AFTER.minusSeconds(1));
      assertThat(profiles.settleUnfinished(50)).as(at.toString()).isZero();
      clock.advance(Duration.ofSeconds(1));
      profiles.settleUnfinished(50);

      assertThat(numbers(customer)).as(at.toString()).containsExactly(at.kept().key());
      assertThat(openChanges()).as(at.toString()).isZero();
      assertThat(signsIn(at.kept())).as(at.toString()).contains(customer);
      UUID next = register("next@example.com", gone, "KR", null);
      assertThat(signsIn(gone)).as(at.toString()).contains(next);
    }
  }

  @Test
  void cleanupAndRecoveryLogOnlyTheOperationAndExceptionType() {
    String log =
        logged(
            () -> {
              failing.add(Step.FINISH);
              assertThat(profiles.edit(customer, phone(NEW)).details().phone()).isEqualTo(NEW);
              clock.advance(SETTLE_AFTER);
              assertThat(profiles.settleUnfinished(50)).isZero();
            });
    assertThat(log)
        .contains(
            "Phone change cleanup failed: IllegalStateException",
            "Phone change recovery failed 1 times in shard A: IllegalStateException")
        .doesNotContain(
            NEW.number(),
            "P1234567",
            "a@example.com",
            customer.toString(),
            "synthetic failure",
            "IllegalArgumentException");
  }

  @ParameterizedTest
  @EnumSource(
      value = Step.class,
      names = {"CLAIM_LOST", "FINISH"})
  void rollbackReleasesTheUnusedNumberAfterRestart(Step failure) {
    failing.add(failure);
    if (failure == Step.CLAIM_LOST) {
      assertFailure(() -> profiles.edit(customer, phone(NEW)), Kind.UNAVAILABLE);
    } else {
      assertThat(profiles.edit(customer, phone(NEW)).details().phone()).isEqualTo(NEW);
    }
    assertThat(numbers(customer)).containsExactlyInAnyOrder(OLD.key(), NEW.key());
    assertThat(openChanges()).isOne();

    CustomerProfileConfigurationTest.restartWithProfileOff(stores);

    Phone kept = failure == Step.CLAIM_LOST ? OLD : NEW;
    Phone unused = kept.equals(OLD) ? NEW : OLD;
    assertThat(openChanges()).isZero();
    assertThat(numbers(customer)).containsExactly(kept.key());
    assertThat(signsIn(kept)).contains(customer);
    assertThat(signsIn(unused)).isEmpty();
    UUID next = register("next@example.com", unused, "KR", null);
    assertThat(signsIn(unused)).contains(next);
  }

  @Test
  void theSameEditCanBeSentAgainAfterALostAnswer() {
    failing.addAll(EnumSet.of(Step.UPDATE_LOST, Step.SETTLE));
    assertFailure(() -> profiles.edit(customer, phone(NEW)), Kind.UNAVAILABLE);
    failing.clear();

    assertThat(profiles.edit(customer, phone(NEW)).details().phone()).isEqualTo(NEW);
    assertThat(signsIn(NEW)).contains(customer);

    failing.addAll(EnumSet.of(Step.UPDATE, Step.SETTLE));
    assertFailure(() -> profiles.edit(customer, phone(OLD)), Kind.UNAVAILABLE);
    failing.clear();
    profiles.edit(customer, phone(OLD));
    assertThat(signsIn(OLD)).contains(customer);
    assertThat(numbers(customer)).containsExactly(OLD.key());
    assertThat(openChanges()).isZero();
  }

  @Test
  void aSlowRequestCannotUndoANewerChange() {
    var newest = new Phone("+81", "300000000");
    UUID slow = UUID.randomUUID();
    var claims = stores.phoneClaims;
    var stored = stores.profiles.get(ShardId.A).find(customer).orElseThrow();
    assertThat(claims.claim(customer, NEW.key(), slow, clock.instant())).isTrue();
    assertThat(stores.profiles.get(ShardId.A).update(with(stored, NEW))).isTrue();

    profiles.edit(customer, phone(newest));
    claims.finish(customer, slow, NEW.key());

    assertThat(numbers(customer)).containsExactly(newest.key());
    assertThat(signsIn(newest)).contains(customer);
  }

  @Test
  void settlingStopsAnUpdateThatIsStillRunning() {
    var stored = stores.profiles.get(ShardId.A).find(customer).orElseThrow();
    stores.phoneClaims.claim(customer, NEW.key(), UUID.randomUUID(), clock.instant());
    clock.advance(SETTLE_AFTER);
    assertThat(profiles.settleUnfinished(50)).isEqualTo(1);

    // The paused request goes on, with the account as it was before the change was settled.
    assertThat(stores.profiles.get(ShardId.A).update(with(stored, NEW))).isFalse();

    assertThat(numbers(customer)).containsExactly(OLD.key());
    assertThat(signsIn(OLD)).contains(customer);
  }

  @Test
  void oneShardThatIsDownDoesNotKeepTheOtherFromSettling() {
    var korean = new Phone("+82", "1012345678");
    UUID other = register("b@example.com", korean, "KR", null);
    for (UUID id : List.of(customer, other)) {
      stores.phoneClaims.claim(id, "+1" + id.hashCode(), UUID.randomUUID(), clock.instant());
    }
    clock.advance(SETTLE_AFTER);

    shardDown = ShardId.A;
    assertThat(profiles.settleUnfinished(50)).isEqualTo(1);
    assertThat(numbers(other)).containsExactly(korean.key());
    assertThat(numbers(customer)).hasSize(2);

    shardDown = null;
    assertThat(profiles.settleUnfinished(50)).isEqualTo(1);
    assertThat(numbers(customer)).containsExactly(OLD.key());
  }

  /** One change that always fails neither stops the next one nor blocks it on later passes. */
  @Test
  void aChangeThatKeepsFailingDoesNotHoldUpTheOthersInItsShard() {
    UUID other = register("b@example.com", new Phone("+81", "311111111"), "JP", null);
    halfway(customer, "+81911");
    clock.advance(Duration.ofSeconds(1));
    halfway(other, "+81922");
    clock.advance(SETTLE_AFTER);
    failingCustomers.add(customer);

    assertThat(profiles.settleUnfinished(50)).isEqualTo(1);
    assertThat(numbers(other)).containsExactly("+81311111111");
    assertThat(numbers(customer)).containsExactlyInAnyOrder(OLD.key(), "+81911");
    for (int pass = 0; pass < 3; pass++) {
      clock.advance(Duration.ofMinutes(1));
      assertThat(profiles.settleUnfinished(50)).isZero();
    }
    assertThat(openChanges()).isOne();

    failingCustomers.clear();
    assertThat(profiles.settleUnfinished(50)).isEqualTo(1);
    assertThat(numbers(customer)).containsExactly(OLD.key());
    assertThat(openChanges()).isZero();
  }

  @Test
  void failuresThatFillTheBatchGoBehindTheChangesNotYetTried() {
    List<UUID> broken = new ArrayList<>();
    for (int i = 0; i < 4; i++) {
      UUID id =
          register("broken" + i + "@example.com", new Phone("+81", "32000000" + i), "JP", null);
      halfway(id, "+8193" + i);
      clock.advance(Duration.ofSeconds(1));
      broken.add(id);
    }
    halfway(customer, "+81911");
    clock.advance(SETTLE_AFTER);
    failingCustomers.addAll(broken);

    // The batch holds two, so the four broken ones fill the first two passes.
    int settled = 0;
    for (int pass = 0; pass < 3; pass++) {
      settled += profiles.settleUnfinished(2);
      clock.advance(Duration.ofMinutes(1));
    }
    assertThat(settled).isEqualTo(1);
    assertThat(numbers(customer)).containsExactly(OLD.key());

    // One that arrives later waits its turn too, and the broken ones finish once they can.
    halfway(customer, "+81912");
    failingCustomers.removeAll(broken.subList(0, 3));
    clock.advance(SETTLE_AFTER);
    for (int pass = 0; pass < 3; pass++) {
      settled += profiles.settleUnfinished(2);
      clock.advance(Duration.ofMinutes(1));
    }
    assertThat(settled).isEqualTo(5);
    assertThat(openChanges()).isOne();
    failingCustomers.clear();
    assertThat(profiles.settleUnfinished(2)).isEqualTo(1);
    assertThat(openChanges()).isZero();
  }

  /** Seven locked changes use up the time of a pass. The next pass has to go on behind them. */
  @Test
  void lockedChangesDoNotHoldUpTheOneBehindThem() {
    for (int i = 0; i < 7; i++) {
      UUID id = register("lock" + i + "@example.com", new Phone("+81", "35000000" + i), "JP", null);
      halfway(id, "+8196" + i);
      clock.advance(Duration.ofSeconds(1));
      lockedCustomers.add(id);
    }
    halfway(customer, NEW.key());
    clock.advance(SETTLE_AFTER);
    Instant start = clock.instant();

    assertThat(profiles.settleUnfinished(50)).isZero();
    assertThat(Duration.between(start, clock.instant()))
        .isEqualTo(STATEMENT_TIMEOUT.multipliedBy(7));
    assertThat(profiles.settleUnfinished(50)).isEqualTo(1);
    assertThat(numbers(customer)).containsExactly(OLD.key());

    lockedCustomers.clear();
    assertThat(profiles.settleUnfinished(50)).isEqualTo(7);
    assertThat(openChanges()).isZero();
  }

  @Test
  void aDirectoryThatIsDownIsAskedOnceForEachShard() {
    halfway(customer, NEW.key());
    clock.advance(SETTLE_AFTER);
    failing.add(Step.LIST);

    String log = logged(() -> assertThat(profiles.settleUnfinished(50)).isZero());

    assertThat(log).contains("failed 1 times in shard A", "failed 1 times in shard B");
    failing.clear();
    assertThat(profiles.settleUnfinished(50)).isEqualTo(1);
  }

  /**
   * During an outage every change waits for a timeout, and the other shard waits behind it. The 20
   * seconds only decide whether another change starts, so the fourth one here ends after 24.
   */
  @Test
  void aSlowShardLeavesTimeForTheOther() {
    var korean = new Phone("+82", "1012345678");
    UUID other = register("b@example.com", korean, "KR", null);
    halfway(other, "+8297");
    for (int i = 0; i < 9; i++) {
      UUID id = register("slow" + i + "@example.com", new Phone("+81", "33000000" + i), "JP", null);
      halfway(id, "+8194" + i);
    }
    clock.advance(SETTLE_AFTER);
    settleTakes = Duration.ofSeconds(6);
    shardDown = ShardId.A;
    Instant start = clock.instant();

    assertThat(profiles.settleUnfinished(50)).isEqualTo(1);

    assertThat(numbers(other)).containsExactly(korean.key());
    assertThat(Duration.between(start, clock.instant())).isEqualTo(Duration.ofSeconds(24 + 6));
    settleTakes = Duration.ZERO;
    shardDown = null;
    assertThat(profiles.settleUnfinished(50)).isEqualTo(9);
    assertThat(openChanges()).isZero();
  }

  /** Without the account nothing says which number is right, so nothing is released or counted. */
  @Test
  void aChangeWhoseAccountIsMissingStaysOpenAndIsReported() {
    halfway(customer, NEW.key());
    var shard = stores.shardSql(ShardId.A);
    shard.sql("SET REFERENTIAL_INTEGRITY FALSE").update();
    shard.sql("DELETE FROM customer_account").update();
    clock.advance(SETTLE_AFTER);

    String log = logged(() -> assertThat(profiles.settleUnfinished(50)).isZero());

    assertThat(log)
        .contains("Phone changes left open in shard A because it has no such account: 1")
        .doesNotContain(customer.toString(), NEW.number());
    assertThat(openChanges()).isOne();
    assertThat(numbers(customer)).containsExactlyInAnyOrder(OLD.key(), NEW.key());
  }

  @Test
  void aChangeReplacedDuringRecoveryIsNotCounted() {
    UUID newer = UUID.randomUUID();
    halfway(customer, NEW.key());
    var old = stores.phoneClaims.unfinished(ShardId.A, clock.instant(), null, 50).getFirst();
    clock.advance(SETTLE_AFTER);
    stores.phoneClaims.claim(customer, "+81999", newer, clock.instant());

    assertThat(stores.phoneClaims.finish(customer, old.changeId(), OLD.key())).isFalse();
    assertThat(profiles.settleUnfinished(50)).isZero();

    assertThat(openChanges()).isOne();
    assertThat(numbers(customer)).hasSize(3);
    clock.advance(SETTLE_AFTER);
    assertThat(profiles.settleUnfinished(50)).isEqualTo(1);
    assertThat(numbers(customer)).containsExactly(OLD.key());
  }

  /** The rollback of README.md: the profile is off, and the count still has to reach zero. */
  @Test
  void rollbackDrainsEveryOpenChangeToZero() {
    for (int i = 0; i < 60; i++) {
      boolean japan = i % 2 == 0;
      var phone = new Phone(japan ? "+81" : "+82", "3400000" + (10 + i));
      UUID id = register("drain" + i + "@example.com", phone, japan ? "JP" : "KR", null);
      halfway(id, "+8195" + i);
    }
    assertThat(openChanges()).isEqualTo(60);

    CustomerProfileConfigurationTest.restartWithProfileOff(stores);

    assertThat(openChanges()).isZero();
  }

  /** A claim whose request never got further. */
  private void halfway(UUID id, String phoneKey) {
    assertThat(stores.phoneClaims.claim(id, phoneKey, UUID.randomUUID(), clock.instant())).isTrue();
  }

  private static String logged(Runnable work) {
    var output = new ByteArrayOutputStream();
    var logger = Logger.getLogger(CustomerProfileService.class.getName());
    var handler = new StreamHandler(output, new SimpleFormatter());
    logger.addHandler(handler);
    try {
      work.run();
    } finally {
      logger.removeHandler(handler);
      handler.close();
    }
    return output.toString(StandardCharsets.UTF_8);
  }

  private static StoredProfile with(StoredProfile stored, Phone phone) {
    return new StoredProfile(
        stored.customerId(),
        stored.email(),
        stored.authMethod(),
        phone,
        stored.countryOfResidence(),
        stored.birthday(),
        stored.passportNumberSealed(),
        stored.version());
  }
}
