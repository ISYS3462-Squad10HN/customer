package io.roomscanner.customer.identity.application;

import io.roomscanner.customer.identity.application.ProfilePorts.StoredProfile;
import io.roomscanner.customer.identity.application.RegistrationPorts.Identifier;
import io.roomscanner.customer.identity.domain.ShardId;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** Ports for moving an account to the other shard (CP-PROFILE-U02; #97). */
public final class AccountMovePorts {
  private AccountMovePorts() {}

  /** One account on its way from one shard to the other. */
  public record Move(UUID id, UUID customerId, ShardId from, ShardId to) {}

  /** A move that has not ended. */
  public record OpenMove(Move move, Instant startedAt) {}

  /** Where a move stands. SWITCHED and UNDOING are final. */
  public enum Phase {
    /** The old shard has the account, and the new one may get a copy. */
    COPYING,
    /** The new shard has the account. It has to be opened there, and the old one removed. */
    SWITCHED,
    /** The move was given up, so the old shard keeps the account. A copy still has to go. */
    UNDOING
  }

  /** An identifier that signs in to an account, as the directory stores it. */
  public record LoginKey(Identifier type, String value) {
    @Override
    public String toString() {
      return "LoginKey[" + type + "]";
    }
  }

  /** The directory's list of open moves. Each method is a single local transaction. */
  public interface MoveJournal {
    /**
     * Starts the move.
     *
     * @return false when the account is not in the shard it should leave; nothing changes
     * @throws AccountMoving when another move of this account has not ended yet
     */
    boolean start(Move move, Instant now);

    /**
     * Points the account at its new shard. This is the step that decides: before it a move can only
     * be undone, and after it only finished.
     *
     * @return false when the move was given up in the meantime; nothing changes
     */
    boolean switchRoute(Move move, Instant now);

    /**
     * Gives up the move unless its route was switched, and returns where it stands then. Empty when
     * the move has ended, or never started.
     */
    Optional<Phase> decide(UUID moveId);

    /** Removes the move from the list. Idempotent. */
    void end(UUID moveId);

    /**
     * Moves that started at or before the given time, oldest first. The list begins behind the
     * given move, and goes on with the oldest after the newest. So one that cannot be ended never
     * keeps the others waiting for good.
     *
     * @param after null to begin with the oldest
     */
    List<OpenMove> unfinished(Instant startedBy, OpenMove after, int limit);

    /** Every identifier that leads to the account, including a phone number that is changing. */
    List<LoginKey> loginKeys(UUID customerId);
  }

  /** All that moves with an account: its rows by table, as the old shard stores them. */
  public record AccountCopy(Map<String, List<Map<String, Object>>> tables) {
    @Override
    public String toString() {
      return "AccountCopy[hidden]";
    }
  }

  /**
   * One shard, as the old or the new home of an account that moves. Each method is a single local
   * transaction, and all but {@link #freeze} and {@link #copy} can be repeated at any time.
   */
  public interface MovableAccounts {
    /**
     * Old shard: stops every change to the account and returns all of it.
     *
     * @param version the version that the edit was based on
     * @return empty when the account has changed since; it is not frozen then
     */
    Optional<AccountCopy> freeze(Move move, int version);

    /**
     * New shard: writes the account, compares what was stored with the original, and applies the
     * edit. The copy is frozen too. A request with an outdated route can find it, and the directory
     * may never name this shard.
     *
     * @return false when the move was given up in the meantime; nothing is written
     * @throws RuntimeException when anything does not fit, such as an email address that another
     *     account has there; nothing is written
     */
    boolean copy(Move move, AccountCopy account, StoredProfile edited, Instant now);

    /**
     * New shard: lets the copy of this move take changes. Only for a move that was switched.
     *
     * @return false when the account is not there
     */
    boolean open(Move move);

    /** Old shard: removes the account that this move has frozen, and no other. */
    void remove(Move move);

    /** Old shard: takes changes again. A {@link #freeze} that is still on its way fails. */
    void unfreeze(Move move);

    /** New shard: removes the copy of this move, or makes sure that it is never written. */
    void discard(Move move, Instant now);
  }

  @FunctionalInterface
  public interface MovableAccountShards {
    MovableAccounts shard(ShardId id);
  }
}
