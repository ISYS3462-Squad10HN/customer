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
     * @throws io.roomscanner.customer.identity.domain.RegistrationPolicy.Invalid for a field that
     *     breaks its rule, or a residence this account cannot move to (400)
     * @throws SessionFailure UNAUTHENTICATED (401) when the account no longer exists
     * @throws ProfileFailure PHONE_TAKEN (409) or UNAVAILABLE (503)
     */
    Profile edit(UUID customerId, Edit edit);
  }

  /**
   * One account as its shard stores it.
   *
   * @param version changes with every write to the account
   */
  public record StoredProfile(
      UUID customerId,
      String email,
      String authMethod,
      Phone phone,
      String countryOfResidence,
      LocalDate birthday,
      byte[] passportNumberSealed,
      int version) {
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
     */
    boolean update(StoredProfile edited);

    /**
     * Makes every update that has read the account but not saved yet fail, and returns the phone
     * number that stays.
     */
    Optional<Phone> settle(UUID customerId);
  }

  @FunctionalInterface
  public interface ProfileStores {
    ProfileStore shard(ShardId id);
  }

  /** A change of phone number that was started and not finished. */
  public record OpenChange(UUID customerId, UUID changeId) {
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
     * @return false if this is no longer the latest change; nothing changes
     */
    boolean finish(UUID customerId, UUID changeId, String phoneKey);

    /**
     * Changes for accounts in one shard that started at or before the given time. The one that has
     * waited longest since it started, or since it was last tried, comes first.
     */
    List<OpenChange> unfinished(ShardId shard, Instant startedBy, int limit);

    /**
     * Records that recovery is about to settle this change, which puts it behind the others.
     *
     * @return false if it is no longer the latest change
     */
    boolean retry(OpenChange change, Instant now);
  }
}
