package io.roomscanner.customer.identity.adapters.in.http;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.ThrowableProxyUtil;
import ch.qos.logback.core.read.ListAppender;
import io.roomscanner.customer.identity.application.AvatarPorts.Avatars;
import io.roomscanner.customer.identity.application.AvatarPorts.SavedAvatar;
import io.roomscanner.customer.identity.application.ProfileFailure;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.slf4j.LoggerFactory;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;

/**
 * Whoever has the link of a picture can open it for five minutes, so no log level may show one
 * (#102). Every logger writes at TRACE here, except those that application.yml holds back, on the
 * real web server: it logs requests too, which MockMvc does not show. Synthetic data.
 */
@SpringBootTest(
    classes = PictureLinkLoggingTest.Pictures.class,
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class PictureLinkLoggingTest {
  private static final String LINK = "link-sentinel";
  private static final String TOKEN = "synthetic.jwe.sentinel";

  private final Logger root =
      ((LoggerContext) LoggerFactory.getILoggerFactory()).getLogger(Logger.ROOT_LOGGER_NAME);
  private final Level before = root.getLevel();
  private final ListAppender<ILoggingEvent> log = new ListAppender<>();
  private final HttpClient client = HttpClient.newHttpClient();
  @LocalServerPort private int port;

  @BeforeEach
  void logEverything() {
    log.setContext(root.getLoggerContext());
    log.start();
    root.addAppender(log);
    root.setLevel(Level.TRACE);
  }

  @AfterEach
  void restore() {
    root.setLevel(before);
    root.detachAppender(log);
  }

  @ParameterizedTest
  @CsvSource({
    "GET, 200, ''",
    "GET, 404, gone-",
    "GET, 503, down-",
    "GET, 500, broken-",
    "GET, 404, not/a/route-",
    "POST, 405, ''"
  })
  void openingAPictureDoesNotLogItsLink(String method, int status, String kind) throws Exception {
    assertThat(send(method, "/customers/avatars/" + kind + LINK)).isEqualTo(status);
    assertHidden();
  }

  @Test
  void anUploadLogsNeitherTheNewLinkNorTheAccessToken() throws Exception {
    assertThat(send("PUT", "/customers/me/avatar")).isEqualTo(200);
    assertHidden();
  }

  private int send(String method, String path) throws Exception {
    var request =
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
            .timeout(Duration.ofSeconds(5))
            .header("Authorization", "Bearer " + TOKEN)
            .method(method, BodyPublishers.ofString("synthetic"))
            .build();
    return client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
  }

  private void assertHidden() {
    // The client of this test logs what it sends as well.
    var service =
        List.copyOf(log.list).stream().filter(e -> !e.getLoggerName().startsWith("jdk.")).toList();
    assertThat(service).anyMatch(event -> event.getLevel() == Level.TRACE);
    assertThat(service)
        .extracting(event -> event.getLoggerName() + " " + text(event))
        .noneMatch(line -> line.contains(LINK) || line.contains(TOKEN));
  }

  private static String text(ILoggingEvent event) {
    var thrown = event.getThrowableProxy();
    return event.getFormattedMessage()
        + (thrown == null ? "" : ThrowableProxyUtil.asString(thrown));
  }

  @SpringBootConfiguration
  @EnableAutoConfiguration(
      excludeName = "org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration")
  static class Pictures implements Avatars {
    @Bean
    AvatarController avatarController() {
      return new AvatarController(this);
    }

    @Bean
    ProfileController profileController() {
      return new ProfileController(token -> UUID.randomUUID(), null, this);
    }

    @Override
    public SavedAvatar save(UUID customerId, InputStream upload) throws IOException {
      return new SavedAvatar(
          "https://portal.example/api/customers/avatars/" + LINK, upload.readAllBytes().length);
    }

    @Override
    public Optional<String> link(UUID customerId) {
      return Optional.empty();
    }

    @Override
    public Optional<byte[]> open(String token) {
      if (token.startsWith("gone")) return Optional.empty();
      if (token.startsWith("broken")) throw new IllegalStateException("synthetic");
      if (token.startsWith("down")) {
        throw new ProfileFailure(ProfileFailure.Kind.UNAVAILABLE, new IOException("synthetic"));
      }
      return Optional.of(new byte[3]);
    }
  }
}
