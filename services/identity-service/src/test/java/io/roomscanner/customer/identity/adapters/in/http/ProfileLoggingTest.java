package io.roomscanner.customer.identity.adapters.in.http;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.ThrowableProxyUtil;
import ch.qos.logback.core.read.ListAppender;
import io.roomscanner.customer.identity.adapters.out.crypto.AesGcmSecretSealer;
import io.roomscanner.customer.identity.adapters.out.jdbc.H2Stores;
import io.roomscanner.customer.identity.application.ActivationTokens;
import io.roomscanner.customer.identity.application.CustomerProfileService;
import io.roomscanner.customer.identity.application.LocalRegistrationService;
import io.roomscanner.customer.identity.domain.RegistrationForm;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.EnumerablePropertySource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/**
 * No log level may show a customer's details (#102). Every logger writes at TRACE here, except
 * those that application.yml holds back, while real requests run through Spring MVC, the service
 * and Spring JDBC on H2. Synthetic data.
 */
class ProfileLoggingTest {
  private static final String TOKEN = "synthetic.jwe.sentinel";
  private static final String EMAIL = "sentinel_mail@example.com";
  private static final String OLD_PHONE = "312340001";
  private static final String NEW_PHONE = "312340002";
  private static final String OLD_PASSPORT = "PSENTINEL1";
  private static final String NEW_PASSPORT = "PSENTINEL2";
  private static final String NEW_BIRTHDAY = "1991-02-03";

  private final LoggerContext context = (LoggerContext) LoggerFactory.getILoggerFactory();
  private final Logger root = context.getLogger(Logger.ROOT_LOGGER_NAME);
  private final ListAppender<ILoggingEvent> log = new ListAppender<>();
  private final Map<Logger, Level> before = new HashMap<>();
  private MockMvc mvc;
  private UUID customer;

  @BeforeEach
  void setUp() throws Exception {
    var stores = new H2Stores();
    var random = new SecureRandom();
    var sealer = new AesGcmSecretSealer(new byte[32], random);
    customer =
        new LocalRegistrationService(
                stores.directory,
                stores.shards::get,
                raw -> "h:" + raw,
                sealer,
                (purpose, recipient, token) -> true,
                new ActivationTokens(random),
                UUID::randomUUID,
                Clock.systemUTC(),
                new LocalRegistrationService.Settings(Duration.ofHours(24), Duration.ofMinutes(10)))
            .register(
                new RegistrationForm(
                    EMAIL,
                    "+81",
                    OLD_PHONE,
                    "JP",
                    "1990-01-01",
                    OLD_PASSPORT,
                    "Synthetic1!",
                    "Synthetic1!"))
            .customerId();
    var profiles =
        new CustomerProfileService(
            stores.directory,
            stores.phoneClaims,
            stores.profiles::get,
            stores.moves(Clock.systemUTC()),
            sealer,
            UUID::randomUUID,
            Clock.systemUTC(),
            Duration.ofMinutes(2));
    mvc =
        MockMvcBuilders.standaloneSetup(
                new ProfileController(
                    t -> customer, profiles, stores.avatarService(sealer, Clock.systemUTC())))
            .build();

    context.getLoggerList().forEach(logger -> before.put(logger, logger.getLevel()));
    context.getLoggerList().stream().filter(l -> l != root).forEach(l -> l.setLevel(null));
    root.setLevel(Level.TRACE);
    heldBack().forEach((name, level) -> context.getLogger(name).setLevel(Level.valueOf(level)));
    log.setContext(context);
    log.start();
    root.addAppender(log);
  }

  @AfterEach
  void restore() {
    root.detachAppender(log);
    context.getLoggerList().stream().filter(l -> l != root).forEach(l -> l.setLevel(null));
    before.forEach(Logger::setLevel);
  }

  /** The {@code logging.level} entries that ship with the service. */
  private static Map<String, String> heldBack() throws Exception {
    Map<String, String> levels = new HashMap<>();
    for (var source :
        new YamlPropertySourceLoader().load("yml", new ClassPathResource("application.yml"))) {
      for (String name : ((EnumerablePropertySource<?>) source).getPropertyNames()) {
        if (name.startsWith("logging.level.")) {
          levels.put(
              name.substring("logging.level.".length()), source.getProperty(name).toString());
        }
      }
    }
    return levels;
  }

  @Test
  void readingAndEditingTheProfileLogsNoneOfItsValues() throws Exception {
    mvc.perform(get("/customers/me").header("Authorization", "Bearer " + TOKEN))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.phone.number").value(OLD_PHONE));
    mvc.perform(
            patch("/customers/me")
                .header("Authorization", "Bearer " + TOKEN)
                .contentType("application/merge-patch+json")
                .content(
                    """
                    {"phone":{"dialCode":"+81","number":"%s"},"birthday":"%s",
                     "passportNumber":"%s"}
                    """
                        .formatted(NEW_PHONE, NEW_BIRTHDAY, NEW_PASSPORT)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.phone.number").value(NEW_PHONE))
        .andExpect(jsonPath("$.passportNumber").value(NEW_PASSPORT));

    // The paths that could show the values did run and did log.
    assertThat(lines())
        .anyMatch(line -> line.contains("Read ") && line.contains("ProfilePatch[hidden]"))
        .anyMatch(line -> line.contains("Writing ") && line.contains("ProfileResult[hidden]"))
        .anyMatch(line -> line.contains("Executing prepared SQL statement"));
    assertHidden();
  }

  @Test
  void aRefusedEditLogsNoneOfItsValues() throws Exception {
    for (String body :
        List.of(
            "{\"passportNumber\":" + NEW_PASSPORT + "}",
            "{\"birthday\":\"" + NEW_BIRTHDAY + "\",\"email\":\"" + EMAIL + "\"}",
            "{\"passportNumber\":\"" + NEW_PASSPORT + "x".repeat(300) + "\"}",
            "[\"" + NEW_PHONE + "\"]")) {
      mvc.perform(
              patch("/customers/me")
                  .header("Authorization", "Bearer " + TOKEN)
                  .contentType("application/merge-patch+json")
                  .content(body))
          .andExpect(status().isBadRequest());
    }
    assertHidden();
  }

  private void assertHidden() {
    var secrets =
        List.of(
            TOKEN,
            EMAIL,
            OLD_PHONE,
            NEW_PHONE,
            OLD_PASSPORT,
            NEW_PASSPORT,
            NEW_BIRTHDAY,
            customer.toString());
    var leaks =
        List.copyOf(log.list).stream()
            .filter(event -> secrets.stream().anyMatch(text(event)::contains))
            .map(event -> event.getLevel() + " " + event.getLoggerName() + " " + text(event))
            .collect(Collectors.toCollection(ArrayList::new));
    assertThat(leaks).isEmpty();
  }

  private List<String> lines() {
    return List.copyOf(log.list).stream().map(ProfileLoggingTest::text).toList();
  }

  private static String text(ILoggingEvent event) {
    var thrown = event.getThrowableProxy();
    return event.getFormattedMessage()
        + (thrown == null ? "" : ThrowableProxyUtil.asString(thrown));
  }
}
