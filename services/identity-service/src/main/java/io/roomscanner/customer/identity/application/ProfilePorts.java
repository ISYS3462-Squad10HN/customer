package io.roomscanner.customer.identity.application;

import io.roomscanner.customer.identity.domain.ProfilePolicy.Details;
import io.roomscanner.customer.identity.domain.ProfilePolicy.Edit;
import io.roomscanner.customer.identity.domain.ProfilePolicy.Phone;
import io.roomscanner.customer.identity.domain.ShardId;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Ports for reading and editing a customer's own profile (#102). */
public final class ProfilePorts {
  private ProfilePorts() {}

  /** What Identity knows about a customer. Membership belongs to Commerce. */
  public record Profile(UUID customerId, String email, String authMethod, Details details) {
    @Override
    public String toString() {
      return "Profile[hidden]";
    }
  }

  /** Inbound port, implemented by {@link CustomerProfileService}. */
  public interface Profiles {
    /**
     * @throws SessionFailure UNAUTHENTICATED (401) when the account no longer exists
     * @throws ProfileFailure UNAVAILABLE (503)
     */
    Profile read(UUID customerId);

    /**
     * Saves the fields that were sent and returns the saved profile. Nothing changes unless it
     * returns normally, except that after UNAVAILABLE the outcome may be unknown. The same edit can
     * be sent again.
     *
     * <p>A country that belongs to the other shard moves the whole account there first (#97).
     *
     * @throws io.roomscanner.customer.identity.domain.RegistrationPolicy.Invalid for a field that
     *     breaks its rule (400)
     * @throws SessionFailure UNAUTHENTICATED (401) when the account no longer exists
     * @throws ProfileFailure PHONE_TAKEN (409) or UNAVAILABLE (503)
     */
    Profile edit(UUID customerId, Edit edit);
  }

  /**
   * One account as its shard stores it.
   *
   * @param version changes with every write to the account
   * @param moving whether the account is on its way to the other shard. Both shards can have it
   *     then, and the directory tells which one counts.
   */
  public record StoredProfile(
      UUID customerId,
      String email,
      String authMethod,
      Phone phone,
      String countryOfResidence,
      LocalDate birthday,
      byte[] passportNumberSealed,
      int version,
      boolean moving) {
    @Override
    public String toString() {
      return "StoredProfile[hidden]";
    }
  }

  /** Profiles in one account shard. Each method is a single local transaction. */
  public interface ProfileStore {
    Optional<StoredProfile> find(UUID customerId);

    /**
     * Saves the editable fields, if the account is still at the version that was read.
     *
     * @return false when it is not, and nothing was saved
     * @throws AccountMoving when the account is moving to the other shard
     */
    boolean update(StoredProfile edited);

    /**
     * Makes every update that has read the account but not saved yet fail, and returns the phone
     * number that stays.
     *
     * @throws AccountMoving when the account is moving, because the edit that moves it can bring a
     *     new number
     */
    Optional<Phone> settle(UUID customerId);
  }

  @FunctionalInterface
  public interface ProfileStores {
    ProfileStore shard(ShardId id);
  }

  /** Moves accounts between the shards, implemented by {@link AccountMoveService}. */
  @FunctionalInterface
  public interface AccountMoves {
    /**
     * Saves the edit by moving the whole account to the other shard.
     *
     * @return false when the account has changed since it was read, and nothing was saved
     * @throws AccountMoving when another move of this account has not ended yet
     * @throws RuntimeException when a store failed; the outcome may be unknown
     */
    boolean move(ShardId from, ShardId to, StoredProfile edited);
  }

  /** A change of phone number that was started and not finished. */
  public record OpenChange(UUID customerId, UUID changeId, Instant startedAt) {
    @Override
    public String toString() {
      return "OpenChange[hidden]";
    }
  }

  /**
   * Phone numbers in the directory while an account changes its own. A number is only ever dropped
   * for the latest change of a customer, so a slow request cannot undo a newer one.
   */
  public interface PhoneClaims {
    /**
     * Claims the number, next to the one in use, and makes this the customer's latest change. Read
     * the account before calling this: an update based on an older read then fails if the change is
     * settled in the meantime.
     *
     * @return false when another account has the number; nothing changes
     */
    boolean claim(UUID customerId, String phoneKey, UUID changeId, Instant now);

    /**
     * Keeps only the given number and closes the change.
     *
     * @return false if this is no longer the latest change, or while the account is moving, because
     *     both shards can hold a number then; nothing changes
     */
    boolean finish(UUID customerId, UUID changeId, String phoneKey);

    /**
     * Changes for accounts in one shard that started at or before the given time, oldest first. The
     * list begins behind the given change, and goes on with the oldest after the newest.
     *
     * @param after a change from an earlier list, open or closed, or null to begin with the oldest
     */
    List<OpenChange> unfinished(ShardId shard, Instant startedBy, OpenChange after, int limit);
  }
}
