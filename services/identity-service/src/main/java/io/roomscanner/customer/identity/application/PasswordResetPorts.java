package io.roomscanner.customer.identity.application;

import io.roomscanner.customer.identity.application.RegistrationPorts.ActivationToken;
import io.roomscanner.customer.identity.application.RegistrationPorts.OutboxMail;
import io.roomscanner.customer.identity.domain.ShardId;
import java.io.Serial;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

/** Password reset ports (#19, CP-LOGIN-M02 recovery). */
public final class PasswordResetPorts {
  private PasswordResetPorts() {}

  /** Inbound port, implemented by {@link PasswordResetService}. */
  public interface PasswordReset {
    /**
     * Queues a reset link for an active local account. Every valid email gets the same answer.
     *
     * @throws io.roomscanner.customer.identity.domain.RegistrationPolicy.Invalid (400)
     * @throws RegistrationFailure UNAVAILABLE (503)
     */
    void request(String email);

    /**
     * Sets the password, clears a lockout and ends every session.
     *
     * @throws io.roomscanner.customer.identity.domain.RegistrationPolicy.Invalid (400)
     * @throws RegistrationFailure TOKEN_GONE (410)
     * @throws ConfirmFailure (503) says whether the password is known to be unchanged
     */
    void confirm(String token, String password, String repeatPassword);
  }

  /** A confirmation that failed. Old sessions may have ended and a lock may be gone either way. */
  public static final class ConfirmFailure extends RuntimeException {
    @Serial private static final long serialVersionUID = 1L;
    private final boolean unchanged;

    /**
     * @param unchanged true only if the link was found valid and the commit was never sent, so the
     *     old password and the link still stand; false if either is uncertain
     */
    public ConfirmFailure(boolean unchanged, Throwable cause) {
      super(unchanged ? "Password not changed" : "Password change outcome unknown", cause);
      this.unchanged = unchanged;
    }

    public boolean unchanged() {
      return unchanged;
    }
  }

  /**
   * @param sessions the sessions that were open, whose access tokens must be revoked as well
   */
  public record PasswordChange(UUID customerId, List<UUID> sessions) {}

  /** Reset links in one account shard. Each method is a single local transaction. */
  public interface PasswordResets {
    /**
     * Adds a reset link and queues its message. Earlier links keep working until one is used or
     * they expire, so a stranger who requests resets cannot break a link the customer already has.
     * Does nothing when a message with a usable link is still queued, or when the account is
     * missing, not active, not local or has another email.
     */
    boolean queue(UUID customerId, ActivationToken token, OutboxMail mail, Instant now);

    /**
     * Consumes the link, changes the password, ends every refresh session and voids the account's
     * other reset links.
     *
     * @param clock read once the account is locked
     * @param beforeCommit runs while the account is locked; if it throws, the shard is unchanged
     * @return false when the link is unknown, used or expired
     * @throws AccountMoving when the link is valid, but the account is moving to the other shard;
     *     nothing was changed
     * @throws ConfirmFailure for every other failure
     */
    boolean complete(
        String tokenHash, String passwordHash, Clock clock, Consumer<PasswordChange> beforeCommit);
  }

  @FunctionalInterface
  public interface PasswordResetStores {
    PasswordResets shard(ShardId id);
  }
}
