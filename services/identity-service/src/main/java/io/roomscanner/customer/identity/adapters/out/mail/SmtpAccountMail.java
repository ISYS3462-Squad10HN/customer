package io.roomscanner.customer.identity.adapters.out.mail;

import io.roomscanner.customer.identity.application.ActivationTokens;
import io.roomscanner.customer.identity.application.RegistrationPorts.AccountMail;
import io.roomscanner.customer.identity.application.RegistrationPorts.MailPurpose;
import jakarta.mail.Message;
import jakarta.mail.MessagingException;
import jakarta.mail.Session;
import jakarta.mail.Transport;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Properties;

/** Delivers private one-time links directly from the Identity outbox. */
public final class SmtpAccountMail implements AccountMail {
  private final Session session;
  private final InternetAddress from;
  private final String origin;
  private final String username;
  private final String password;

  public static SmtpAccountMail create(
      String host,
      int port,
      String clientHostname,
      String from,
      String origin,
      String username,
      String password) {
    if (host == null
        || host.isBlank()
        || !validClientHostname(clientHostname)
        || port < 1
        || port > 65535
        || (username == null) != (password == null)
        || username != null && (username.isBlank() || password.isBlank())) {
      throw new IllegalArgumentException("Invalid account SMTP configuration");
    }
    Properties settings = new Properties();
    settings.setProperty("mail.smtp.host", host);
    settings.setProperty("mail.smtp.localhost", clientHostname);
    settings.setProperty("mail.smtp.port", Integer.toString(port));
    settings.setProperty("mail.smtp.auth", Boolean.toString(username != null));
    settings.setProperty("mail.smtp.starttls.enable", "true");
    settings.setProperty("mail.smtp.starttls.required", "true");
    settings.setProperty("mail.smtp.ssl.checkserveridentity", "true");
    for (String timeout : new String[] {"connectiontimeout", "timeout", "writetimeout"}) {
      settings.setProperty("mail.smtp." + timeout, "5000");
    }
    return new SmtpAccountMail(settings, from, origin, username, password);
  }

  private SmtpAccountMail(
      Properties settings, String from, String origin, String username, String password) {
    this.username = username;
    this.password = password;
    try {
      this.from = mailbox(from);
      URI uri = URI.create(origin);
      if (!"https".equalsIgnoreCase(uri.getScheme())
          || uri.getHost() == null
          || uri.getRawUserInfo() != null
          || uri.getRawQuery() != null
          || uri.getRawFragment() != null
          || !("".equals(uri.getRawPath()) || "/".equals(uri.getRawPath()))
          || uri.getPort() > 65535
          || uri.getPort() == 0) {
        throw new IllegalArgumentException();
      }
      this.origin = "https://" + uri.getRawAuthority();
      // Use the sender for Message-ID without resolving the machine hostname.
      settings.setProperty("mail.from", this.from.getAddress());
    } catch (MessagingException | RuntimeException invalid) {
      throw new IllegalArgumentException("Invalid account sender or portal origin");
    }
    this.session = Session.getInstance(settings);
  }

  private static boolean validClientHostname(String name) {
    if (name == null || name.length() > 253) return false;
    String[] labels = name.split("\\.", -1);
    if (labels.length < 2 || !labels[labels.length - 1].matches(".*[A-Za-z].*")) return false;
    for (String label : labels) {
      if (!label.matches("[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?")) return false;
    }
    return true;
  }

  private static InternetAddress mailbox(String value) throws MessagingException {
    if (value == null || value.contains("\r") || value.contains("\n"))
      throw new MessagingException();
    InternetAddress address = new InternetAddress(value, true);
    address.validate();
    if (address.isGroup() || !value.equals(address.getAddress())) throw new MessagingException();
    return address;
  }

  @Override
  public boolean send(MailPurpose purpose, String recipient, String token) {
    if (purpose == null || token == null || ActivationTokens.shardOf(token).isEmpty()) return false;
    try {
      MimeMessage message = new MimeMessage(session);
      message.setFrom(from);
      message.setRecipient(Message.RecipientType.TO, mailbox(recipient));
      String subject =
          switch (purpose) {
            case ACTIVATION -> "Activate your RoomScanner account";
            case PASSWORD_RESET -> "Reset your RoomScanner password";
          };
      String path =
          switch (purpose) {
            case ACTIVATION -> "/activate";
            case PASSWORD_RESET -> "/reset-password";
          };
      message.setSubject(subject);
      message.setText(
          subject
              + " using this one-time link:\n\n"
              + origin
              + path
              + "#token="
              + token
              + "\n\nIf you didn't request this, ignore this email.",
          StandardCharsets.UTF_8.name());
      Transport.send(message, username, password);
      return true;
    } catch (MessagingException | RuntimeException failure) {
      // Provider errors can contain private addresses or message content. Keep the row pending.
      return false;
    }
  }
}
