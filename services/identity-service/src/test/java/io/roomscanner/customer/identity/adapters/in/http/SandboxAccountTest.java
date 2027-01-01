package io.roomscanner.customer.identity.adapters.in.http;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class SandboxAccountTest {
  static String email(int index) {
    return "roomscanner-508-" + "0".repeat(31) + index + "@example.invalid";
  }

  static String emails() {
    return IntStream.range(0, 4)
        .mapToObj(SandboxAccountTest::email)
        .collect(Collectors.joining(","));
  }

  static SandboxAccount enabled() {
    return new SandboxAccount(true, emails());
  }

  @Test
  void acceptsOnlyTheFourConfiguredAccounts() {
    var accounts = enabled();
    for (int i = 0; i < 4; i++) assertThat(accounts.allows(email(i))).isTrue();
    assertThat(accounts.allows(null)).isFalse();
    assertThat(accounts.allows("other@example.invalid")).isFalse();
    assertThat(new SandboxAccount(false, "").allows("other@example.invalid")).isTrue();
    assertThat(accounts.allowsPasswordReset()).isFalse();
    assertThat(new SandboxAccount(false, "").allowsPasswordReset()).isTrue();
  }

  @Test
  void rejectsMissingInvalidAndDuplicateAccounts() {
    for (String invalid :
        new String[] {
          "",
          email(0),
          emails().replace(email(1), email(0)),
          emails().replace(email(1), "other@example.invalid")
        }) {
      assertThatIllegalArgumentException().isThrownBy(() -> new SandboxAccount(true, invalid));
    }
  }
}
