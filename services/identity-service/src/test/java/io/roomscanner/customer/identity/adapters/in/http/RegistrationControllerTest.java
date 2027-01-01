package io.roomscanner.customer.identity.adapters.in.http;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.matchesPattern;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.roomscanner.customer.identity.adapters.out.crypto.AesGcmSecretSealer;
import io.roomscanner.customer.identity.adapters.out.jdbc.H2Stores;
import io.roomscanner.customer.identity.application.ActivationTokens;
import io.roomscanner.customer.identity.application.LocalRegistrationService;
import io.roomscanner.customer.identity.domain.ShardId;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** The wire contract for registerLocalCustomer and activateCustomer, including direct requests. */
class RegistrationControllerTest {
  static final String VALID =
      """
      {"email":"minh_nguyen@example.com","phone":{"dialCode":"+84","number":"912345678"},
       "countryOfResidence":"VN","birthday":"1998-04-12","passportNumber":null,
       "password":"Synthetic1!","repeatPassword":"Synthetic1!"}
      """;

  MockMvc mvc;
  List<String> tokens;
  H2Stores stores;
  LocalRegistrationService service;

  @BeforeEach
  void setUp() {
    stores = new H2Stores();
    tokens = new ArrayList<>();
    var random = new SecureRandom();
    service =
        new LocalRegistrationService(
            stores.directory,
            stores.shards::get,
            raw -> "test-hash",
            new AesGcmSecretSealer(new byte[32], random),
            (purpose, recipient, token) -> tokens.add(token),
            new ActivationTokens(random),
            UUID::randomUUID,
            Clock.systemUTC(),
            new LocalRegistrationService.Settings(Duration.ofHours(24), Duration.ofMinutes(10)));
    mvc = MockMvcBuilders.standaloneSetup(new RegistrationController(service)).build();
  }

  ResultActions register(String body) throws Exception {
    return mvc.perform(post("/auth/registrations").contentType("application/json").content(body));
  }

  ResultActions activate(String body) throws Exception {
    return mvc.perform(post("/auth/activations").contentType("application/json").content(body));
  }

  ResultActions resend(String body) throws Exception {
    return mvc.perform(
        post("/auth/activations/resend").contentType("application/json").content(body));
  }

  @Test
  void sandboxRegistrationAcceptsOnlyTheSyntheticAccount() throws Exception {
    mvc =
        MockMvcBuilders.standaloneSetup(
                new RegistrationController(service, true, SandboxAccountTest.emails()))
            .build();
    register(VALID).andExpect(status().isBadRequest());
    assertThat(tokens).isEmpty();
    var sandbox = VALID.replace("minh_nguyen@example.com", SandboxAccountTest.email(0));
    register(sandbox).andExpect(status().isCreated());
    assertThat(tokens).hasSize(1);
    resend("{\"email\":\"minh_nguyen@example.com\"}").andExpect(status().isAccepted());
    assertThat(tokens).hasSize(1);
  }

  @Test
  void createsAPendingAccountAndActivatesIt() throws Exception {
    register(VALID)
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.status").value("PENDING_ACTIVATION"))
        .andExpect(jsonPath("$.activationEmailSent").value(true))
        .andExpect(jsonPath("$.customerId").value(matchesPattern("[0-9a-f-]{36}")));

    activate("{\"token\":\"" + tokens.getFirst() + "\"}")
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("ACTIVATED"));
    activate("{\"token\":\"" + tokens.getFirst() + "\"}")
        .andExpect(status().isGone())
        .andExpect(jsonPath("$.code").value("TOKEN_EXPIRED"))
        .andExpect(jsonPath("$.traceId").value(matchesPattern("[0-9a-f]{16}")));
  }

  @Test
  void directRequestsThatSkipTheWebAppAreValidated() throws Exception {
    register(VALID.replace("Synthetic1!\"}", "Different1!\"}"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
        .andExpect(jsonPath("$.details[*].field").value(hasItem("repeatPassword")));
    register(VALID.replace("\"VN\"", "\"vn\""))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.details[*].field").value(hasItem("countryOfResidence")));
    register(VALID.replace("\"912345678\"", "\"1234567890123\""))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.details[*].field").value(hasItem("phone.number")));
  }

  @Test
  void onlyTheSpecifiedFieldsAreAccepted() throws Exception {
    register(VALID.replace("\"passportNumber\":null", "\"passportNumber\":null,\"role\":\"ADMIN\""))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.details[*].field").value(hasItem("role")));
    register(VALID.replace("\"number\":\"912345678\"", "\"number\":\"912345678\",\"ext\":\"1\""))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.details[*].field").value(hasItem("phone.ext")));
    register(VALID.replace("\"912345678\"", "912345678"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.details[*].field").value(hasItem("phone.number")));
    register(VALID.replace("{\"dialCode\":\"+84\",\"number\":\"912345678\"}", "\"+84912345678\""))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.details[*].field").value(hasItem("phone")));
    register("[]").andExpect(status().isBadRequest());
    register("{").andExpect(status().isBadRequest());
    register("{}")
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.details.length()").value(7));
  }

  @Test
  void aDuplicateEmailIsAConflict() throws Exception {
    register(VALID).andExpect(status().isCreated());
    register(
            VALID
                .replace("minh_nguyen@example.com", "MINH_NGUYEN@example.com")
                .replace("912345678", "999"))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("EMAIL_TAKEN"));
    register(VALID.replace("minh_nguyen@", "other@"))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("PHONE_TAKEN"));
  }

  @Test
  void malformedActivationRequestsAreBadRequests() throws Exception {
    activate("{}").andExpect(status().isBadRequest());
    activate("{\"token\":42}").andExpect(status().isBadRequest());
    activate("{\"token\":\"too-short\"}")
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.details[0].field").value("token"));
    activate("{\"token\":\"B." + "x".repeat(43) + "\"}").andExpect(status().isGone());
  }

  @Test
  void aResendAnswersTheSameForPendingActiveAndUnknownEmails() throws Exception {
    register(VALID).andExpect(status().isCreated());
    for (String email : new String[] {"minh_nguyen@example.com", "nobody@example.com"}) {
      resend("{\"email\":\"" + email + "\"}")
          .andExpect(status().isAccepted())
          .andExpect(
              content()
                  .json(
                      "{\"status\":\"ACCEPTED\",\"message\":\"If the account needs activation,"
                          + " we will send an email.\"}",
                      JsonCompareMode.STRICT));
    }
    for (String bad :
        new String[] {
          "{}",
          "[]",
          "{\"email\":42}",
          "{\"email\":\"bad\"}",
          "{\"email\":\"a@example.com\",\"token\":\"x\"}"
        }) {
      resend(bad)
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }
  }

  @Test
  void aStoreOutageIsReportedAsUnavailable() throws Exception {
    new org.springframework.jdbc.core.JdbcTemplate(stores.shardSources.get(ShardId.A))
        .execute("DROP TABLE outbox");
    // VN maps to shard A.
    register(VALID)
        .andExpect(status().isServiceUnavailable())
        .andExpect(jsonPath("$.code").value("SERVICE_UNAVAILABLE"));
  }
}
