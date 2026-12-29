package io.roomscanner.customer.identity.application;

import io.roomscanner.customer.identity.application.ProfileFailure.Kind;
import io.roomscanner.customer.identity.application.ProfilePorts.AccountMoves;
import io.roomscanner.customer.identity.application.ProfilePorts.OpenChange;
import io.roomscanner.customer.identity.application.ProfilePorts.PhoneClaims;
import io.roomscanner.customer.identity.application.ProfilePorts.Profile;
import io.roomscanner.customer.identity.application.ProfilePorts.ProfileStores;
import io.roomscanner.customer.identity.application.ProfilePorts.Profiles;
import io.roomscanner.customer.identity.application.ProfilePorts.StoredProfile;
import io.roomscanner.customer.identity.application.RegistrationPorts.SecretSealer;
import io.roomscanner.customer.identity.application.SessionPorts.AccountLocator;
import io.roomscanner.customer.identity.domain.ProfilePolicy;
import io.roomscanner.customer.identity.domain.ProfilePolicy.Details;
import io.roomscanner.customer.identity.domain.ProfilePolicy.Edit;
import io.roomscanner.customer.identity.domain.ProfilePolicy.ValidEdit;
import io.roomscanner.customer.identity.domain.ShardId;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Reads and edits a customer's own profile (CP-PROFILE-S01, U01, U02; #102, #97).
 *
 * <ul>
 *   <li>An edit is saved in the account's shard before the answer, and only if nobody else changed
 *       the account since it was read. Otherwise it is applied again to the newer account.
 *   <li>A new phone number is claimed in the directory, then saved in the shard, then the old
 *       number is dropped. Sign-in compares the number with the shard, so a claimed number signs
 *       nobody in before it is saved. A change that stops halfway is settled later from the shard.
 *   <li>A new country of residence that belongs to the other shard moves the whole account there
 *       before the answer ({@link AccountMoveService}). Any other edit stays in its shard.
 * </ul>
 */
public final class CustomerProfileService implements Profiles {
  private static final Logger LOG = Logger.getLogger(CustomerProfileService.class.getName());
  // The first place on Earth to reach a new date, so no customer's real birthday is refused.
  private static final ZoneOffset LATEST_ZONE = ZoneOffset.ofHours(14);
  // Edits of one account at the same moment are rare; each round lets at least one of them through.
  // A round that meets a move waits a moment before the next one.
  private static final int ATTEMPTS = 20;
  // While a store is down every change waits for a timeout, and the other shard waits behind it.
  // After this time, recovery starts no further change in the shard. One that has started still
  // finishes, so a pass can take longer.
  private static final Duration RECOVERY_TIME = Duration.ofSeconds(20);

  private final AccountLocator directory;
  private final PhoneClaims phones;
  private final ProfileStores shards;
  private final AccountMoves moves;
  private final SecretSealer sealer;
  private final Supplier<UUID> ids;
  private final Clock clock;
  private final Duration settleAfter;
  // The change that recovery tried last in each shard. The next pass goes on behind it.
  private final Map<ShardId, OpenChange> lastTried = new ConcurrentHashMap<>();

  private record Located(ShardId shard, StoredProfile profile) {}

  /**
   * @param settleAfter how long a phone change may stay open before {@link #settleUnfinished}
   *     settles it. Longer than a request takes, so a running change is left alone.
   */
  public CustomerProfileService(
      AccountLocator directory,
      PhoneClaims phones,
      ProfileStores shards,
      AccountMoves moves,
      SecretSealer sealer,
      Supplier<UUID> ids,
      Clock clock,
      Duration settleAfter) {
    this.directory = Objects.requireNonNull(directory);
    this.phones = Objects.requireNonNull(phones);
    this.shards = Objects.requireNonNull(shards);
    this.moves = Objects.requireNonNull(moves);
    this.sealer = Objects.requireNonNull(sealer);
    this.ids = Objects.requireNonNull(ids);
    this.clock = Objects.requireNonNull(clock);
    this.settleAfter = Objects.requireNonNull(settleAfter);
  }

  @Override
  public Profile read(UUID customerId) {
    StoredProfile stored = find(customerId).profile();
    return profile(stored, details(stored));
  }

  @Override
  public Profile edit(UUID customerId, Edit edit) {
    ValidEdit valid = ProfilePolicy.check(edit, LocalDate.ofInstant(clock.instant(), LATEST_ZONE));
    UUID openChange = null;
    try {
      for (int attempt = 0; attempt < ATTEMPTS; attempt++) {
        Located account = find(customerId);
        StoredProfile stored = account.profile();
        Details current = details(stored);
        Details next = valid.applyTo(current);
        if (next.equals(current)) {
          return profile(stored, current);
        }
        String phoneKey = next.phone().key();
        if (!phoneKey.equals(current.phone().key())) {
          UUID changeId = ids.get();
          if (!guarded(() -> phones.claim(customerId, phoneKey, changeId, clock.instant()))) {
            throw new ProfileFailure(Kind.PHONE_TAKEN, null);
          }
          openChange = changeId;
        }
        if (save(account, edited(stored, current, next))) {
          if (openChange != null) {
            UUID saved = openChange;
            openChange = null;
            quietly(() -> phones.finish(customerId, saved, phoneKey));
          }
          return profile(stored, next);
        }
      }
      throw new ProfileFailure(Kind.UNAVAILABLE, null);
    } finally {
      if (openChange != null) {
        UUID unsaved = openChange;
        quietly(() -> settle(shardOf(customerId), customerId, unsaved));
      }
    }
  }

  /**
   * Finishes phone changes that stopped halfway, so that a number nobody uses can be registered
   * again. Every pass goes on behind the change that was tried last, so one that cannot be settled
   * never keeps the others waiting. That place is only in memory: after a restart recovery begins
   * with the oldest change.
   *
   * @return how many were closed
   */
  public int settleUnfinished(int limitPerShard) {
    int settled = 0;
    for (ShardId shard : ShardId.values()) {
      settled += settleUnfinished(shard, limitPerShard);
    }
    return settled;
  }

  private int settleUnfinished(ShardId shard, int limit) {
    int settled = 0;
    int withoutAccount = 0;
    int failed = 0;
    // Only the types: a database message could contain a phone number.
    Set<String> causes = new TreeSet<>();
    Instant start = clock.instant();
    try {
      var open = phones.unfinished(shard, start.minus(settleAfter), lastTried.get(shard), limit);
      for (OpenChange change : open) {
        if (clock.instant().isAfter(start.plus(RECOVERY_TIME))) {
          break;
        }
        // Before the attempt, and without a database write that could fail as well.
        lastTried.put(shard, change);
        try {
          switch (settle(shard, change.customerId(), change.changeId())) {
            case SETTLED -> settled++;
            case NO_ACCOUNT -> withoutAccount++;
            case REPLACED -> {}
          }
        } catch (RuntimeException ex) {
          failed++;
          causes.add(ex.getClass().getSimpleName());
        }
      }
    } catch (RuntimeException ex) {
      failed++;
      causes.add(ex.getClass().getSimpleName());
    }
    if (failed > 0) {
      LOG.log(
          Level.WARNING,
          "Phone change recovery failed {0} times in shard {1}: {2}",
          new Object[] {failed, shard, String.join(", ", causes)});
    }
    if (withoutAccount > 0) {
      LOG.log(
          Level.WARNING,
          "Phone changes left open in shard {0} because it has no such account: {1}",
          new Object[] {shard, withoutAccount});
    }
    return settled;
  }

  private enum Outcome {
    SETTLED,
    /** A newer change took over, and is settled on its own. */
    REPLACED,
    /** Nothing says which number is right, so both stay claimed until somebody finds out. */
    NO_ACCOUNT
  }

  /** The shard decides which number the account has. Its answer also ends updates still running. */
  private Outcome settle(ShardId shard, UUID customerId, UUID changeId) {
    var kept = shards.shard(shard).settle(customerId);
    if (kept.isEmpty()) {
      return Outcome.NO_ACCOUNT;
    }
    return phones.finish(customerId, changeId, kept.get().key())
        ? Outcome.SETTLED
        : Outcome.REPLACED;
  }

  /**
   * Returns false when the account has changed or is moving, so the edit has to be applied again.
   */
  private boolean save(Located account, StoredProfile edited) {
    ShardId shard = account.shard();
    String country = edited.countryOfResidence();
    ShardId home = ShardId.forResidence(country);
    // Only a new country moves an account.
    boolean stays = home == shard || country.equals(account.profile().countryOfResidence());
    try {
      return stays ? shards.shard(shard).update(edited) : moves.move(shard, home, edited);
    } catch (AccountMoving ex) {
      return guarded(
          () -> {
            MovingAccounts.pause();
            return false;
          });
    } catch (RuntimeException ex) {
      throw new ProfileFailure(Kind.UNAVAILABLE, ex);
    }
  }

  private StoredProfile edited(StoredProfile stored, Details current, Details next) {
    String passport = next.passportNumber();
    byte[] sealed =
        Objects.equals(passport, current.passportNumber())
            ? stored.passportNumberSealed()
            : passport == null ? null : sealer.seal(passport);
    return new StoredProfile(
        stored.customerId(),
        stored.email(),
        stored.authMethod(),
        next.phone(),
        next.countryOfResidence(),
        next.birthday(),
        sealed,
        stored.version(),
        stored.moving());
  }

  private Details details(StoredProfile stored) {
    byte[] sealed = stored.passportNumberSealed();
    return new Details(
        stored.phone(),
        stored.countryOfResidence(),
        stored.birthday(),
        sealed == null ? null : guarded(() -> sealer.open(sealed)));
  }

  private static Profile profile(StoredProfile stored, Details details) {
    return new Profile(stored.customerId(), stored.email(), stored.authMethod(), details);
  }

  private ShardId shardOf(UUID customerId) {
    return guarded(() -> directory.shardOf(customerId))
        .orElseThrow(CustomerProfileService::unauthenticated);
  }

  /** The account in the shard that has it now, also when it moves between the two reads. */
  private Located find(UUID customerId) {
    ShardId first = shardOf(customerId);
    return guarded(
            () ->
                MovingAccounts.follow(
                    first,
                    () -> directory.shardOf(customerId),
                    shard ->
                        shards
                            .shard(shard)
                            .find(customerId)
                            .map(profile -> new Located(shard, profile)),
                    account -> account.isEmpty() || account.get().profile().moving()))
        .orElseThrow(CustomerProfileService::unauthenticated);
  }

  private static SessionFailure unauthenticated() {
    return new SessionFailure(SessionFailure.Kind.UNAUTHENTICATED, null);
  }

  private static <T> T guarded(Supplier<T> call) {
    try {
      return call.get();
    } catch (RuntimeException ex) {
      throw new ProfileFailure(Kind.UNAVAILABLE, ex);
    }
  }

  private static void quietly(Runnable cleanup) {
    try {
      cleanup.run();
    } catch (RuntimeException ex) {
      LOG.log(Level.WARNING, "Phone change cleanup failed: {0}", ex.getClass().getSimpleName());
    }
  }
}
