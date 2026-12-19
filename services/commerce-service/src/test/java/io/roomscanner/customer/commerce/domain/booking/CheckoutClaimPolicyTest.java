package io.roomscanner.customer.commerce.domain.booking;

import static io.roomscanner.customer.commerce.domain.booking.CheckoutClaimPolicy.decide;
import static org.junit.jupiter.api.Assertions.assertEquals;

import io.roomscanner.customer.commerce.domain.booking.CheckoutClaimPolicy.Attempt;
import io.roomscanner.customer.commerce.domain.booking.CheckoutClaimPolicy.AttemptState;
import io.roomscanner.customer.commerce.domain.booking.CheckoutClaimPolicy.KeyBinding;
import io.roomscanner.customer.commerce.domain.booking.CheckoutClaimPolicy.NewClaim;
import io.roomscanner.customer.commerce.domain.booking.CheckoutClaimPolicy.OwnerCheck;
import io.roomscanner.customer.commerce.domain.booking.CheckoutClaimPolicy.Quote;
import io.roomscanner.customer.commerce.domain.booking.CheckoutClaimPolicy.Refusal;
import io.roomscanner.customer.commerce.domain.booking.CheckoutClaimPolicy.Replay;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class CheckoutClaimPolicyTest {
  private static final Instant NOW = Instant.parse("2026-12-20T14:00:00Z");
  private static final Quote CURRENT = new Quote(true, NOW.plusSeconds(60));
  private static final Quote OLD = new Quote(false, NOW.minusSeconds(60));
  private static final Attempt PROCESSING = attempt(AttemptState.PROCESSING);
  private static final KeyBinding BOUND = new KeyBinding("original-digest", PROCESSING);

  @Test
  void retryAfterLostReplyRecoversTheOriginalAttemptBeforeExpiryAndOwnerChecks() {
    assertEquals(
        new Replay(PROCESSING, false),
        decide("original-digest", BOUND, null, OLD, NOW, OwnerCheck.UNAVAILABLE));
  }

  @Test
  void changedPayloadWithSameKeyConflictsEvenAfterTheQuoteIsGone() {
    assertEquals(
        Refusal.IDEMPOTENCY_CONFLICT,
        decide("changed-digest", BOUND, null, null, NOW, OwnerCheck.UNAVAILABLE));
  }

  @Test
  void differentKeyOnOldHandleRecoversTheProcessingOrCapturedIntentAndBindsTheAlias() {
    for (var state : new AttemptState[] {AttemptState.PROCESSING, AttemptState.CAPTURED}) {
      var attempt = attempt(state);
      var replay = decide("alias-digest", null, attempt, OLD, NOW, OwnerCheck.UNAVAILABLE);
      assertEquals(new Replay(attempt, true), replay);
      var alias = new KeyBinding("alias-digest", attempt);
      assertEquals(
          Refusal.IDEMPOTENCY_CONFLICT,
          decide("changed-digest", alias, attempt, OLD, NOW, OwnerCheck.UNAVAILABLE));
    }
  }

  @Test
  void inaccessibleHandleDoesNotExposeTheIntent() {
    assertEquals(
        Refusal.QUOTE_NOT_FOUND, decide("digest", null, PROCESSING, null, NOW, OwnerCheck.MATCHED));
  }

  @Test
  void refreshWinnerSupersedesTheOldHandleBeforeAnyGatewayClaim() {
    assertEquals(Refusal.PRICE_CHANGED, decide("digest", null, null, OLD, NOW, OwnerCheck.MATCHED));
  }

  @Test
  void newClaimRequiresUnexpiredUnchangedOwnerTerms() {
    assertEquals(
        Refusal.QUOTE_EXPIRED,
        decide("digest", null, null, new Quote(true, NOW), NOW, OwnerCheck.MATCHED));
    assertEquals(
        Refusal.PRICE_CHANGED,
        decide("digest", null, null, CURRENT, NOW, OwnerCheck.TERMS_CHANGED));
    assertEquals(
        Refusal.OWNER_UNAVAILABLE,
        decide("digest", null, null, CURRENT, NOW, OwnerCheck.UNAVAILABLE));
    assertEquals(NewClaim.INSTANCE, decide("digest", null, null, CURRENT, NOW, OwnerCheck.MATCHED));
  }

  @Test
  void aDefinitiveDeclineIsReplayedWithItsKeyButDoesNotLockANewKey() {
    var declined = attempt(AttemptState.DECLINED);
    assertEquals(
        new Replay(declined, false),
        decide(
            "digest",
            new KeyBinding("digest", declined),
            declined,
            CURRENT,
            NOW,
            OwnerCheck.MATCHED));
    assertEquals(
        NewClaim.INSTANCE, decide("new-digest", null, declined, CURRENT, NOW, OwnerCheck.MATCHED));
  }

  private static Attempt attempt(AttemptState state) {
    return new Attempt(
        UUID.fromString("019af234-5100-7000-8d00-000000000002"),
        UUID.fromString("019af234-5100-7000-8d00-000000000012"),
        state);
  }
}
