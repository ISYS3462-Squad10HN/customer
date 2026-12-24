package io.roomscanner.customer.identity.config;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import io.roomscanner.customer.identity.adapters.out.mail.SmtpAccountMail;
import io.roomscanner.customer.identity.adapters.out.mail.UnconfiguredAccountMail;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

class AccountMailConfigurationTest {
  @Test
  void requiresExplicitOptInAndCompleteConfiguration() {
    var env = new MockEnvironment();
    assertInstanceOf(
        UnconfiguredAccountMail.class, IdentityRegistrationConfiguration.accountMail(env));
    env.setProperty("roomscanner.identity.mail.enabled", "true");
    assertThrows(
        IllegalStateException.class, () -> IdentityRegistrationConfiguration.accountMail(env));
    env.setProperty("roomscanner.identity.mail.host", "smtp.example.test");
    env.setProperty("roomscanner.identity.mail.from", "accounts@example.test");
    env.setProperty("roomscanner.identity.mail.portal-origin", "https://portal.example.test");
    assertThrows(
        IllegalStateException.class, () -> IdentityRegistrationConfiguration.accountMail(env));
    env.setProperty("roomscanner.identity.mail.client-hostname", "mailer.example.test");
    assertInstanceOf(SmtpAccountMail.class, IdentityRegistrationConfiguration.accountMail(env));
  }
}
