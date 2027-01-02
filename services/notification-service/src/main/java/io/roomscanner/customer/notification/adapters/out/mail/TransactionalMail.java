package io.roomscanner.customer.notification.adapters.out.mail;

import io.roomscanner.customer.notification.application.Delivery.Kind;
import io.roomscanner.customer.notification.application.Delivery.MailResult;
import io.roomscanner.customer.notification.application.Delivery.Relay;
import io.roomscanner.customer.notification.application.Delivery.TimedRelay;
import io.roomscanner.customer.notification.application.Delivery.VerifiedMailbox;
import jakarta.mail.Message;
import jakarta.mail.MessagingException;
import jakarta.mail.Session;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.eclipse.angus.mail.smtp.SMTPTransport;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** SMTP acceptance only. Never read customer contact data from a producer payload. */
final class TransactionalMail implements TimedRelay {
  private final VerifiedMailbox lookup;
  private final Session session;
  private final InternetAddress from;
  private final String username;
  private final String password;

  @Configuration(proxyBeanMethods = false)
  @ConditionalOnProperty(
      name = {
        "notification.delivery.enabled",
        "notification.mail.enabled",
        "notification.mail.smtp.enabled"
      },
      havingValue = "true")
  static class Wiring {
    @Bean
    Relay smtpRelay(
        VerifiedMailbox lookup,
        @Value("${notification.mail.smtp.host}") String host,
        @Value("${notification.mail.smtp.port:587}") int port,
        @Value("${notification.mail.smtp.from}") String sender,
        @Value("${notification.mail.smtp.username}") String username,
        @Value("${notification.mail.smtp.password}") String password) {
      return new TransactionalMail(
          lookup, host, port, sender, username, password, new Properties());
    }
  }

  TransactionalMail(
      VerifiedMailbox lookup,
      String host,
      int port,
      String sender,
      String username,
      String password,
      Properties settings) {
    if (port < 1
        || port > 65535
        || !host.matches("[A-Za-z0-9][A-Za-z0-9.-]*")
        || username.isBlank()
        || password.isBlank())
      throw new IllegalArgumentException("Invalid notification SMTP settings");
    try {
      from = mailbox(sender);
    } catch (MessagingException invalid) {
      throw new IllegalArgumentException("Invalid notification sender");
    }
    this.lookup = lookup;
    this.username = username;
    this.password = password;
    settings.setProperty("mail.smtp.host", host);
    settings.setProperty("mail.smtp.port", Integer.toString(port));
    settings.setProperty("mail.from", sender);
    settings.setProperty("mail.smtp.localhost", "notification.roomscanner.internal");
    settings.setProperty("mail.smtp.auth", "true");
    settings.setProperty("mail.smtp.quitwait", "false");
    settings.setProperty("mail.smtp.starttls.enable", "true");
    settings.setProperty("mail.smtp.starttls.required", "true");
    settings.setProperty("mail.smtp.ssl.checkserveridentity", "true");
    for (String key : new String[] {"connectiontimeout", "timeout", "writetimeout"})
      settings.setProperty("mail.smtp." + key, "5000");
    session = Session.getInstance(settings);
  }

  private static InternetAddress mailbox(String raw) throws MessagingException {
    if (raw == null || raw.contains("\r") || raw.contains("\n")) throw new MessagingException();
    var address = new InternetAddress(raw, true);
    address.validate();
    if (address.isGroup() || !raw.equals(address.getAddress())) throw new MessagingException();
    return address;
  }

  @Override
  public MailResult sendWithin(
      UUID recipient, UUID intentId, Kind template, UUID bookingId, Duration remaining) {
    if (!remaining.isPositive()) return MailResult.RETRY;
    long deadline = System.nanoTime() + Math.min(60_000L, remaining.toMillis()) * 1_000_000L;
    var result = new CompletableFuture<MailResult>();
    // Blocking socket I/O on a virtual thread closes the socket on interrupt.
    Thread attempt =
        Thread.startVirtualThread(
            () -> {
              try {
                result.complete(submit(recipient, intentId, template, bookingId, result, deadline));
              } catch (RuntimeException unavailable) {
                result.complete(MailResult.RETRY);
              }
            });
    try {
      return result.get(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
    } catch (java.util.concurrent.ExecutionException
        | java.util.concurrent.TimeoutException unavailable) {
      // No exception details from the private lookup or transport leave this adapter.
    }
    if (result.complete(MailResult.RETRY)) attempt.interrupt();
    return result.join();
  }

  private MailResult submit(
      UUID recipient,
      UUID intentId,
      Kind template,
      UUID bookingId,
      CompletableFuture<MailResult> result,
      long deadline) {
    if (result.isDone() || System.nanoTime() - deadline >= 0) return MailResult.RETRY;
    if (recipient == null || intentId == null) return MailResult.FAILED;
    String body;
    if (template == Kind.BOOKING_CONFIRMED && bookingId != null)
      body = "Your stay is confirmed. Open Trips in RoomScanner to view your booking.";
    else if (template == Kind.MEMBERSHIP_EXPIRED && bookingId == null)
      body =
          "Your Premium membership has expired. Open Account in RoomScanner to check your membership.";
    else return MailResult.FAILED;

    try {
      var lookupBudget = Duration.ofNanos(deadline - System.nanoTime());
      if (result.isDone() || !lookupBudget.isPositive()) return MailResult.RETRY;
      var contact = lookup.resolve(recipient, lookupBudget);
      // A lookup may ignore interruption. Never start SMTP after losing the claim budget.
      if (result.isDone() || System.nanoTime() - deadline >= 0) return MailResult.RETRY;
      if (contact.isEmpty()) return MailResult.FAILED;
      InternetAddress to;
      try {
        to = mailbox(contact.get());
      } catch (MessagingException invalid) {
        return MailResult.FAILED;
      }
      var message =
          new MimeMessage(session) {
            @Override
            protected void updateMessageID() throws MessagingException {
              var key =
                  UUID.nameUUIDFromBytes(
                      (recipient + ":" + intentId).getBytes(StandardCharsets.UTF_8));
              setHeader("Message-ID", "<" + key + "@notification.roomscanner.internal>");
            }
          };
      message.setFrom(from);
      message.setRecipient(Message.RecipientType.TO, to);
      message.setSubject(template.title, StandardCharsets.UTF_8.name());
      message.setText(body, StandardCharsets.UTF_8.name());
      message.saveChanges();
      var smtp = (SMTPTransport) session.getTransport("smtp");
      try {
        if (result.isDone() || System.nanoTime() - deadline >= 0) return MailResult.RETRY;
        smtp.connect(username, password);
        // Jakarta Mail may connect without authenticating when AUTH is not advertised.
        if (!smtp.isSSL() || !smtp.supportsExtension("AUTH")) return MailResult.RETRY;
        if (result.isDone() || System.nanoTime() - deadline >= 0) return MailResult.RETRY;
        smtp.sendMessage(message, message.getAllRecipients());
        // Persist DATA acceptance without waiting for QUIT.
        result.complete(MailResult.ACCEPTED);
        return MailResult.ACCEPTED;
      } finally {
        try {
          smtp.close();
        } catch (MessagingException ignored) {
          // A lost QUIT response must not undo a successful DATA acknowledgement.
        }
      }
    } catch (MessagingException | RuntimeException unavailable) {
      // Never log provider messages, contact data or authentication diagnostics.
      return MailResult.RETRY;
    }
  }
}
