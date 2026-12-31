package io.roomscanner.customer.identity.application;

import io.roomscanner.customer.identity.application.AccountMovePorts.MovableAccountShards;
import io.roomscanner.customer.identity.application.AccountMovePorts.Move;
import io.roomscanner.customer.identity.application.AccountMovePorts.MoveJournal;
import io.roomscanner.customer.identity.application.AccountMovePorts.OpenMove;
import io.roomscanner.customer.identity.application.AccountMovePorts.Phase;
import io.roomscanner.customer.identity.application.ProfilePorts.AccountMoves;
import io.roomscanner.customer.identity.application.ProfilePorts.StoredProfile;
import io.roomscanner.customer.identity.application.RegistrationPorts.Identifier;
import io.roomscanner.customer.identity.application.SessionPorts.AccountLocator;
import io.roomscanner.customer.identity.domain.ShardId;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Moves an account to the other shard when its owner moves to a country that belongs there
 * (CP-PROFILE-U02; #97). The directory and both shards are separate databases, so a move is a row
 * of small transactions:
 *
 * <ol>
 *   <li>The directory's journal records the move.
 *   <li>The old shard freezes the account, so nothing changes any more, and returns all of it.
 *   <li>The new shard stores the copy together with the edit, and checks it. The copy is frozen as
 *       well, because a request with an outdated route can already find it.
 *   <li>The directory switches the route. Until then the old account counts, and from then on the
 *       new one does.
 *   <li>The new shard opens its account, once the new route has been checked. The cached routes are
 *       forgotten, the old account is removed, and the move leaves the journal.
 * </ol>
 *
 * <p>Any step can fail, and its answer can be lost. The journal then tells how the move ends:
 * forward when the route was switched, back when it was not. The request does that itself if it
 * can. Otherwise {@link #settleUnfinished} does it, and until then the account stays frozen.
 */
public final class AccountMoveService implements AccountMoves {
  private static final Logger LOG = Logger.getLogger(AccountMoveService.class.getName());
  // While a database is down every move waits for a timeout. After this time a pass starts no more.
  private static final Duration RECOVERY_TIME = Duration.ofSeconds(20);

  private final MoveJournal journal;
  private final AccountLocator directory;
  private final MovableAccountShards shards;
  private final BiConsumer<Identifier, String> forgetRoute;
  private final Supplier<UUID> ids;
  private final Clock clock;
  private final Duration settleAfter;
  // The move that recovery tried last. The next pass goes on behind it.
  private volatile OpenMove lastTried;

  /**
   * @param forgetRoute drops a cached route of sign-in
   * @param settleAfter how long a move may stay open before {@link #settleUnfinished} ends it. A
   *     request that is still running loses nothing but this attempt.
   */
  public AccountMoveService(
      MoveJournal journal,
      AccountLocator directory,
      MovableAccountShards shards,
      BiConsumer<Identifier, String> forgetRoute,
      Supplier<UUID> ids,
      Clock clock,
      Duration settleAfter) {
    this.journal = Objects.requireNonNull(journal);
    this.directory = Objects.requireNonNull(directory);
    this.shards = Objects.requireNonNull(shards);
    this.forgetRoute = Objects.requireNonNull(forgetRoute);
    this.ids = Objects.requireNonNull(ids);
    this.clock = Objects.requireNonNull(clock);
    this.settleAfter = Objects.requireNonNull(settleAfter);
  }

  @Override
  public boolean move(ShardId from, ShardId to, StoredProfile edited) {
    var move = new Move(ids.get(), edited.customerId(), from, to);
    RuntimeException failure = null;
    try {
      copyAndSwitch(move, edited);
    } catch (RuntimeException ex) {
      failure = ex;
    }
    // A lost answer looks like a failure, so only the journal tells whether the account has moved.
    Optional<Phase> phase = journal.decide(move.id());
    try {
      phase.ifPresent(decided -> end(move, decided));
    } catch (RuntimeException ex) {
      // The move stays in the journal, and recovery goes on from here.
      LOG.log(Level.WARNING, "Account move cleanup failed: {0}", ex.getClass().getSimpleName());
    }
    if (phase.isPresent() && phase.get() == Phase.SWITCHED) {
      return true;
    }
    if (failure != null) {
      throw failure;
    }
    return false;
  }

  private void copyAndSwitch(Move move, StoredProfile edited) {
    if (!journal.start(move, clock.instant())) {
      return;
    }
    var account = shards.shard(move.from()).freeze(move, edited.version());
    if (account.isPresent()
        && shards.shard(move.to()).copy(move, account.get(), edited, clock.instant())) {
      journal.switchRoute(move, clock.instant());
    }
  }

  /**
   * Ends moves that stopped halfway. Every pass goes on behind the move that was tried last, so one
   * that cannot be ended never keeps the others waiting. That place is only in memory: after a
   * restart recovery begins with the oldest move.
   *
   * @return how many were ended
   */
  public int settleUnfinished(int limit) {
    int settled = 0;
    int failed = 0;
    // Only the types: a database message could contain an email address.
    Set<String> causes = new TreeSet<>();
    Instant start = clock.instant();
    try {
      for (OpenMove open : journal.unfinished(start.minus(settleAfter), lastTried, limit)) {
        if (clock.instant().isAfter(start.plus(RECOVERY_TIME))) {
          break;
        }
        // Before the attempt, and without a database write that could fail as well.
        lastTried = open;
        Move move = open.move();
        try {
          journal.decide(move.id()).ifPresent(phase -> end(move, phase));
          settled++;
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
          "Account move recovery failed {0} times: {1}",
          new Object[] {failed, String.join(", ", causes)});
    }
    return settled;
  }

  /**
   * Every step can be repeated, also by two callers at once, until the move has left the journal.
   */
  private void end(Move move, Phase phase) {
    if (phase == Phase.SWITCHED) {
      // First, because the customer's other requests wait for it. A slow cache must not hold it up.
      if (!directory.shardOf(move.customerId()).equals(Optional.of(move.to()))
          || !shards.shard(move.to()).open(move)) {
        throw new MissingAccount();
      }
      forgetRoutes(move.customerId());
      // The old account is the only other copy, so it goes last, and only if the new one exists.
      shards.shard(move.from()).remove(move);
    } else {
      // The old shard first: the account works again even if the new shard is down.
      shards.shard(move.from()).unfreeze(move);
      shards.shard(move.to()).discard(move, clock.instant());
    }
    journal.end(move.id());
  }

  /** Sign-in also notices an outdated route itself, so a cache outage does not stop the move. */
  private void forgetRoutes(UUID customerId) {
    try {
      journal.loginKeys(customerId).forEach(key -> forgetRoute.accept(key.type(), key.value()));
    } catch (RuntimeException ex) {
      LOG.log(
          Level.WARNING,
          "Cached routes of a moved account were not removed: {0}",
          ex.getClass().getSimpleName());
    }
  }

  /** The route was switched, but the new shard has no such account. The old one must stay then. */
  static final class MissingAccount extends IllegalStateException {
    private static final long serialVersionUID = 1L;

    MissingAccount() {
      super("The moved account is not in its new shard");
    }
  }
}
