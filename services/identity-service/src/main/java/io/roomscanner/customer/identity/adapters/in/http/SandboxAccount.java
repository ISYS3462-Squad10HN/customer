package io.roomscanner.customer.identity.adapters.in.http;

/** The only account permitted to receive mail in the optional Production sandbox. */
final class SandboxAccount {
  private static final String EMAIL = "roomscanner-508-production@example.invalid";

  private SandboxAccount() {}

  static boolean allows(boolean sandboxOnly, String email) {
    return !sandboxOnly || EMAIL.equalsIgnoreCase(email);
  }
}
