package io.roomscanner.customer.identity.adapters.in.http;

import java.util.Arrays;
import java.util.Locale;
import java.util.Set;

/** Restricts the optional Production sandbox to private, per-host smoke accounts. */
final class SandboxAccount {
  private final boolean enabled;
  private final Set<String> emails;

  SandboxAccount(boolean enabled, String configured) {
    this.enabled = enabled;
    if (!enabled) {
      emails = Set.of();
      return;
    }
    var values = Arrays.stream(configured.split(",", -1)).map(String::strip).toList();
    if (values.size() != 4
        || values.stream()
            .anyMatch(value -> !value.matches("roomscanner-508-[a-f0-9]{32}@example[.]invalid"))
        || Set.copyOf(values).size() != 4) {
      throw new IllegalArgumentException("Invalid sandbox accounts");
    }
    emails = Set.copyOf(values);
  }

  boolean allowsPasswordReset() {
    return !enabled;
  }

  boolean allows(String email) {
    return !enabled || (email != null && emails.contains(email.toLowerCase(Locale.ROOT)));
  }
}
