package io.roomscanner.customer.identity.adapters.out.mail;

import io.roomscanner.customer.identity.application.RegistrationPorts.ActivationMail;

/**
 * Placeholder until the activation intent contract with Notification is agreed. Every message stays
 * pending in the shard outbox, so nothing is lost and the relay delivers it once a real adapter is
 * configured. It never logs the recipient or the token.
 */
public final class UnconfiguredActivationMail implements ActivationMail {
  @Override
  public boolean send(String recipient, String activationToken) {
    return false;
  }
}
