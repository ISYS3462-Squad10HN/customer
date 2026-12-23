package io.roomscanner.customer.identity.adapters.out.mail;

import io.roomscanner.customer.identity.application.RegistrationPorts.AccountMail;
import io.roomscanner.customer.identity.application.RegistrationPorts.MailPurpose;

/**
 * Placeholder until the mail intent contract with Notification is agreed. Every message stays
 * pending in the shard outbox, so nothing is lost and the relay delivers it once a real adapter is
 * configured. It never logs the recipient or the token.
 */
public final class UnconfiguredAccountMail implements AccountMail {
  @Override
  public boolean send(MailPurpose purpose, String recipient, String token) {
    return false;
  }
}
