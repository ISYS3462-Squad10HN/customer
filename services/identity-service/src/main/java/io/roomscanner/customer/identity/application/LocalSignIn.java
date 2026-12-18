package io.roomscanner.customer.identity.application;

import io.roomscanner.customer.identity.application.LocalSignInService.SignInRequest;
import io.roomscanner.customer.identity.application.LocalSignInService.SignedIn;

/** Inbound port for password sign-in (#77). */
@FunctionalInterface
public interface LocalSignIn {
  /**
   * @throws SignInFailure REJECTED (401), NOT_ACTIVATED (403), LOCKED (423) or UNAVAILABLE (503)
   */
  SignedIn signIn(SignInRequest request);
}
