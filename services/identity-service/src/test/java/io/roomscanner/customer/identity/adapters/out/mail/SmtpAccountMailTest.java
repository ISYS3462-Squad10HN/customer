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
import java.net.SocketException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.Executors;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManagerFactory;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;

@Isolated
class SmtpAccountMailTest {
  private static SSLContext tls;

  @BeforeAll
  static void createLoopbackCertificate() throws Exception {
    Path directory = Files.createTempDirectory("account-smtp-");
    Path store = directory.resolve("smtp.p12");
    try {
      String password = UUID.randomUUID().toString();
      String tool = System.getProperty("os.name").startsWith("Windows") ? "keytool.exe" : "keytool";
      var keytool =
          new ProcessBuilder(
                  Path.of(System.getProperty("java.home"), "bin", tool).toString(),
                  "-genkeypair",
                  "-alias",
                  "smtp",
                  "-keystore",
                  store.toString(),
                  "-storetype",
                  "PKCS12",
                  "-storepass",
                  password,
                  "-keyalg",
                  "RSA",
                  "-dname",
                  "CN=localhost",
                  "-ext",
                  "SAN=dns:localhost",
                  "-validity",
                  "1")
              .redirectErrorStream(true)
              .redirectOutput(ProcessBuilder.Redirect.DISCARD)
              .start();
      assertEquals(0, keytool.waitFor());
      var keys = KeyStore.getInstance(store.toFile(), password.toCharArray());
      var managers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
      managers.init(keys, password.toCharArray());
      var trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
      trust.init(keys);
      tls = SSLContext.getInstance("TLS");
      tls.init(managers.getKeyManagers(), trust.getTrustManagers(), null);
    } finally {
      Files.deleteIfExists(store);
      Files.deleteIfExists(directory);
    }
  }

  private static final String TOKEN = "B." + "x".repeat(43);
  private static final String CLIENT = "mailer.example.test";
  private static final String FROM = "accounts@example.test";
  private static final String TO = "guest@example.test";
  private static final String ORIGIN = "https://portal.example.test";

  @Test
  void deliversBothLinksToOneMailbox() throws Exception {
    for (var purpose : MailPurpose.values()) {
      String raw = exercise(purpose, "localhost", true, true);
      var message =
          new MimeMessage(
              Session.getInstance(new Properties()),
              new ByteArrayInputStream(raw.getBytes(StandardCharsets.US_ASCII)));
      assertEquals(1, message.getAllRecipients().length);
      assertEquals(TO, message.getAllRecipients()[0].toString());
      assertEquals(FROM, message.getFrom()[0].toString());
      assertTrue(message.getMessageID().endsWith("@example.test>"));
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
    assertEquals("", exercise(MailPurpose.PASSWORD_RESET, "localhost", false, false));
    assertFalse(exercise(MailPurpose.ACTIVATION, "localhost", true, false).isEmpty());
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
          () -> SmtpAccountMail.create("localhost", 587, CLIENT, FROM, origin, null, null));
    }
    assertThrows(
        IllegalArgumentException.class,
        () -> SmtpAccountMail.create("localhost", 587, CLIENT, FROM, ORIGIN, "user", null));
    assertThrows(
        IllegalArgumentException.class,
        () -> SmtpAccountMail.create("localhost", 587, CLIENT, "bad", ORIGIN, null, null));
    assertThrows(
        IllegalArgumentException.class,
        () -> SmtpAccountMail.create("", 587, CLIENT, FROM, ORIGIN, null, null));
    var mail = SmtpAccountMail.create("localhost", 587, CLIENT, FROM, ORIGIN, null, null);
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

  @Test
  void rejectsTrustedCertificateForAnotherHost() throws Exception {
    // The same trusted certificate used for success covers localhost but not its IP address.
    assertEquals("", exercise(MailPurpose.PASSWORD_RESET, "127.0.0.1", true, false));
  }

  private static String exercise(
      MailPurpose purpose, String host, boolean advertiseTls, boolean accepted) throws Exception {
    return exercise(purpose, host, advertiseTls, accepted, ORIGIN);
  }

  @Test
  void portalAddressesOnlyAffectTheLink() throws Exception {
    for (String origin :
        new String[] {"https://127.0.0.1:8443", "https://[::1]", "https://localhost"}) {
      String raw = exercise(MailPurpose.ACTIVATION, "localhost", true, true, origin);
      var message =
          new MimeMessage(
              Session.getInstance(new Properties()),
              new ByteArrayInputStream(raw.getBytes(StandardCharsets.US_ASCII)));
      assertTrue(message.getContent().toString().contains(origin + "/activate#token=" + TOKEN));
      assertTrue(message.getMessageID().endsWith("@example.test>"));
    }
  }

  @Test
  void requiresAnIndependentClientHostname() {
    for (String invalid :
        new String[] {
          null,
          "",
          "localhost",
          "127.0.0.1",
          "[::1]",
          "::1",
          "a..test",
          "-x.test",
          "x-.test",
          "x.test\r\nQUIT",
          "a".repeat(64) + ".test",
          "x.test:587"
        }) {
      assertThrows(
          IllegalArgumentException.class,
          () -> SmtpAccountMail.create("localhost", 587, invalid, FROM, ORIGIN, null, null));
    }
  }

  private static String exercise(
      MailPurpose purpose, String host, boolean advertiseTls, boolean accepted, String origin)
      throws Exception {
    var previous = SSLContext.getDefault();
    try (var server = new ServerSocket(0, 1, InetAddress.getByName(host));
        var executor = Executors.newVirtualThreadPerTaskExecutor()) {
      server.setSoTimeout(5000);
      SSLContext.setDefault(tls);
      var result =
          executor.submit(() -> receive(server, advertiseTls, accepted, host.equals("localhost")));
      var sender =
          SmtpAccountMail.create(
              host, server.getLocalPort(), CLIENT, FROM, origin + "/", null, null);
      boolean sent = sender.send(purpose, TO, TOKEN);
      String raw = result.get();
      assertEquals(accepted, sent);
      return raw;
    } finally {
      SSLContext.setDefault(previous);
    }
  }

  private static BufferedReader reader(Socket socket) throws Exception {
    return new BufferedReader(
        new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII));
  }

  private static PrintWriter writer(Socket socket) throws Exception {
    return new PrintWriter(socket.getOutputStream(), true, StandardCharsets.US_ASCII);
  }

  private static String receive(
      ServerSocket server, boolean advertiseTls, boolean accepted, boolean matchingHost)
      throws Exception {
    try (Socket socket = server.accept()) {
      socket.setSoTimeout(5000);
      var in = reader(socket);
      var out = writer(socket);
      out.println("220 localhost");
      assertEquals("EHLO " + CLIENT, in.readLine());
      if (!advertiseTls) {
        out.println("250 localhost");
        String next = in.readLine();
        if ("QUIT".equals(next)) out.println("221 bye");
        else if (next != null) fail("Plaintext envelope attempted");
        return "";
      }
      out.println("250-localhost");
      out.println("250 STARTTLS");
      assertEquals("STARTTLS", in.readLine());
      out.println("220 begin TLS");
      try (var secure =
          (SSLSocket)
              tls.getSocketFactory().createSocket(socket, "localhost", socket.getPort(), true)) {
        secure.setUseClientMode(false);
        secure.setSoTimeout(5000);
        secure.startHandshake();
        in = reader(secure);
        out = writer(secure);
        if (matchingHost) {
          assertEquals("EHLO " + CLIENT, in.readLine());
          out.println("250 localhost");
        }
        StringBuilder body = new StringBuilder();
        for (String line; (line = in.readLine()) != null; ) {
          if (!matchingHost) fail("Client continued after hostname mismatch");
          if (line.equals("QUIT")) {
            out.println("221 bye");
            break;
          } else if (line.equals("DATA")) {
            out.println("354 send");
            while ((line = in.readLine()) != null && !line.equals("."))
              body.append(line).append("\r\n");
            out.println(accepted ? "250 queued" : "451 retry");
          } else out.println("250 OK");
        }
        return body.toString();
      } catch (SSLException | SocketException rejected) {
        // The client can close the connection during the handshake on a name mismatch.
        if (matchingHost) throw rejected;
        return "";
      }
    }
  }
}
