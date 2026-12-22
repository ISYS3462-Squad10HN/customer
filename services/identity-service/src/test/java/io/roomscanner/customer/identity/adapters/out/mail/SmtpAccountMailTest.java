package io.roomscanner.customer.identity.adapters.out.mail;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import io.roomscanner.customer.identity.application.RegistrationPorts.MailPurpose;
import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Properties;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;

class SmtpAccountMailTest {
  private static final String TOKEN = "B." + "x".repeat(43);
  private static final String FROM = "accounts@example.test";
  private static final String TO = "guest@example.test";
  private static final String ORIGIN = "https://portal.example.test";

  @Test
  void deliversBothLinksToOneMailbox() throws Exception {
    for (var purpose : MailPurpose.values()) {
      String raw = exercise(purpose, false, true);
      var message =
          new MimeMessage(
              Session.getInstance(new Properties()),
              new ByteArrayInputStream(raw.getBytes(StandardCharsets.US_ASCII)));
      assertEquals(1, message.getAllRecipients().length);
      assertEquals(TO, message.getAllRecipients()[0].toString());
      assertEquals(FROM, message.getFrom()[0].toString());
      boolean reset = purpose == MailPurpose.PASSWORD_RESET;
      assertEquals(
          reset ? "Reset your RoomScanner password" : "Activate your RoomScanner account",
          message.getSubject());
      assertFalse(raw.substring(0, raw.indexOf("\r\n\r\n")).contains(TOKEN));
      assertTrue(
          message
              .getContent()
              .toString()
              .contains(ORIGIN + (reset ? "/reset-password" : "/activate") + "#token=" + TOKEN));
    }
  }

  @Test
  void refusesDowngradeBeforeEnvelopeAndLeavesRejectedMailPending() throws Exception {
    assertEquals("", exercise(MailPurpose.PASSWORD_RESET, true, false));
    assertFalse(exercise(MailPurpose.ACTIVATION, false, false).isEmpty());
  }

  @Test
  void refusesUnsafeConfigurationAndMalformedMessages() {
    for (String origin :
        new String[] {
          "http://portal.test",
          "https://user@portal.test",
          "https://portal.test/path",
          "https://portal.test?x",
          "https://portal.test#x",
          "https:///"
        }) {
      assertThrows(
          IllegalArgumentException.class,
          () -> SmtpAccountMail.create("localhost", 587, FROM, origin, null, null));
    }
    assertThrows(
        IllegalArgumentException.class,
        () -> SmtpAccountMail.create("localhost", 587, FROM, ORIGIN, "user", null));
    assertThrows(
        IllegalArgumentException.class,
        () -> SmtpAccountMail.create("localhost", 587, "bad", ORIGIN, null, null));
    assertThrows(
        IllegalArgumentException.class,
        () -> SmtpAccountMail.create("", 587, FROM, ORIGIN, null, null));
    var mail = SmtpAccountMail.create("localhost", 587, FROM, ORIGIN, null, null);
    for (String recipient :
        new String[] {
          TO + ",other@example.test",
          TO + "\r\nBcc: other@example.test",
          "Guest <" + TO + ">",
          "Team:;"
        }) {
      assertFalse(mail.send(MailPurpose.ACTIVATION, recipient, TOKEN));
    }
    assertFalse(mail.send(MailPurpose.ACTIVATION, TO, TOKEN + "&redirect=x"));
  }

  // Only the test session talks plaintext to this single-use loopback sink.
  private static String exercise(MailPurpose purpose, boolean requireTls, boolean accepted)
      throws Exception {
    try (var server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"));
        var executor = Executors.newVirtualThreadPerTaskExecutor()) {
      server.setSoTimeout(5000);
      var result = executor.submit(() -> receive(server, requireTls, accepted));
      Properties props = new Properties();
      props.setProperty("mail.smtp.host", "127.0.0.1");
      props.setProperty("mail.smtp.port", Integer.toString(server.getLocalPort()));
      props.setProperty("mail.smtp.timeout", "5000");
      var sender =
          requireTls
              ? SmtpAccountMail.create("127.0.0.1", server.getLocalPort(), FROM, ORIGIN, null, null)
              : new SmtpAccountMail(Session.getInstance(props), FROM, ORIGIN + "/", null, null);
      boolean sent = sender.send(purpose, TO, TOKEN);
      String raw = result.get();
      assertEquals(accepted, sent);
      return raw;
    }
  }

  private static String receive(ServerSocket server, boolean requireTls, boolean accepted)
      throws Exception {
    try (Socket socket = server.accept()) {
      socket.setSoTimeout(5000);
      var in =
          new BufferedReader(
              new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII));
      var out = new PrintWriter(socket.getOutputStream(), true, StandardCharsets.US_ASCII);
      out.println("220 localhost");
      StringBuilder body = new StringBuilder();
      for (String line; (line = in.readLine()) != null; ) {
        if (line.startsWith("EHLO") || line.startsWith("HELO")) out.println("250 localhost");
        else if (line.equals("QUIT")) {
          out.println("221 bye");
          break;
        } else if (requireTls) fail("Plaintext envelope attempted");
        else if (line.equals("DATA")) {
          out.println("354 send");
          while ((line = in.readLine()) != null && !line.equals("."))
            body.append(line).append("\r\n");
          out.println(accepted ? "250 queued" : "451 retry");
        } else out.println("250 OK");
      }
      return body.toString();
    }
  }
}
