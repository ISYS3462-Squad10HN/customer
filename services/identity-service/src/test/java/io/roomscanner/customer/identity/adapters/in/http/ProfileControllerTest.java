package io.roomscanner.customer.identity.adapters.in.http;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.roomscanner.customer.identity.adapters.out.crypto.AesGcmSecretSealer;
import io.roomscanner.customer.identity.adapters.out.jdbc.H2Stores;
import io.roomscanner.customer.identity.application.ProfileFailure;
import io.roomscanner.customer.identity.application.ProfilePorts.Profile;
import io.roomscanner.customer.identity.application.ProfilePorts.Profiles;
import io.roomscanner.customer.identity.application.SessionFailure;
import io.roomscanner.customer.identity.domain.FieldIssue;
import io.roomscanner.customer.identity.domain.ProfilePolicy.Details;
import io.roomscanner.customer.identity.domain.ProfilePolicy.Edit;
import io.roomscanner.customer.identity.domain.ProfilePolicy.Phone;
import io.roomscanner.customer.identity.domain.RegistrationPolicy;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.logging.SimpleFormatter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** The profile wire contract (#102). The session check and the service are scripted. */
class ProfileControllerTest {
  static final UUID ID = UUID.fromString("0194e07e-8a21-7bd0-8c15-1e33cb4d0021");
  static final String MERGE_PATCH = "application/merge-patch+json";

  MockMvc mvc;
  List<Edit> edits;
  RuntimeException sessionFailure;
  RuntimeException failure;
  String passport;

  @BeforeEach
  void setUp() {
    edits = new ArrayList<>();
    sessionFailure = null;
    failure = null;
    passport = null;
    Profiles profiles =
        new Profiles() {
          @Override
          public Profile read(UUID customerId) {
            if (failure != null) {
              throw failure;
            }
            return new Profile(
                customerId,
                "minh_nguyen@example.com",
                "LOCAL",
                new Details(
                    new Phone("+84", "912345678"), "VN", LocalDate.of(1998, 4, 12), passport));
          }

          @Override
          public Profile edit(UUID customerId, Edit edit) {
            edits.add(edit);
            return read(customerId);
          }
        };
    mvc =
        MockMvcBuilders.standaloneSetup(
                new ProfileController(
                    token -> {
                      if (sessionFailure != null) {
                        throw sessionFailure;
                      }
                      if (!"synthetic.jwe".equals(token)) {
                        throw new SessionFailure(SessionFailure.Kind.UNAUTHENTICATED, null);
                      }
                      return ID;
                    },
                    profiles,
                    new H2Stores()
                        .avatarService(
                            new AesGcmSecretSealer(new byte[32], new SecureRandom()),
                            Clock.systemUTC())))
            .build();
  }

  ResultActions read() throws Exception {
    return mvc.perform(get("/customers/me").header("Authorization", "Bearer synthetic.jwe"));
  }

  ResultActions edit(String body) throws Exception {
    return mvc.perform(
        patch("/customers/me")
            .header("Authorization", "Bearer synthetic.jwe")
            .contentType(MERGE_PATCH)
            .content(body));
  }

  @Test
  void answersWithTheContractFieldsThatIdentityOwns() throws Exception {
    read()
        .andExpect(status().isOk())
        .andExpect(header().string("Cache-Control", "no-store"))
        .andExpect(
            content()
                .json(
                    """
                    {
                      "customerId": "0194e07e-8a21-7bd0-8c15-1e33cb4d0021",
                      "email": "minh_nguyen@example.com",
                      "phone": {"dialCode": "+84", "number": "912345678"},
                      "countryOfResidence": "VN",
                      "birthday": "1998-04-12",
                      "passportNumber": null,
                      "authMethod": "LOCAL",
                      "avatarUrl": null
                    }
                    """,
                    org.springframework.test.json.JsonCompareMode.STRICT));
    passport = "P1234567";
    read().andExpect(jsonPath("$.passportNumber").value("P1234567"));
  }

  @Test
  void passesOnOnlyTheFieldsThatWereSent() throws Exception {
    edit("{\"birthday\":\"1999-01-31\"}")
        .andExpect(status().isOk())
        .andExpect(header().string("Cache-Control", "no-store"))
        .andExpect(jsonPath("$.customerId").value(ID.toString()));
    edit("{\"passportNumber\":null}").andExpect(status().isOk());
    edit("""
            {"phone":{"dialCode":"+82","number":"1012345678"},"countryOfResidence":"KR",
             "passportNumber":"K7654321"}
            """)
        .andExpect(status().isOk());

    assertThat(edits)
        .containsExactly(
            new Edit(null, null, "1999-01-31", false, null),
            new Edit(null, null, null, true, null),
            new Edit(new Phone("+82", "1012345678"), "KR", null, true, "K7654321"));
  }

  @Test
  void refusesFieldsThatCannotBeChangedAndValuesOfTheWrongType() throws Exception {
    edit("""
            {"email":"other@example.com","password":"Synthetic1!","customerId":"x",
             "countryOfResidence":null,"birthday":19990131,"passportNumber":7,
             "phone":{"dialCode":"+84","country":"VN"}}
            """)
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
        .andExpect(jsonPath("$.traceId").isNotEmpty())
        .andExpect(
            jsonPath(
                "$.details[*].field",
                containsInAnyOrder(
                    "email",
                    "password",
                    "customerId",
                    "countryOfResidence",
                    "birthday",
                    "passportNumber",
                    "phone.country",
                    "phone.number")));
    assertThat(edits).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {"{}", "[]", "\"birthday\"", "null", "{\"phone\":null}", "{\"phone\":\"1\"}"})
  void refusesABodyThatIsNotAnEdit(String body) throws Exception {
    edit(body)
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    assertThat(edits).isEmpty();
  }

  @Test
  void refusesBrokenJsonAndOtherContentTypes() throws Exception {
    edit("{\"birthday\":").andExpect(status().isBadRequest());
    mvc.perform(
            patch("/customers/me")
                .header("Authorization", "Bearer synthetic.jwe")
                .contentType("application/json")
                .content("{\"birthday\":\"1999-01-31\"}"))
        .andExpect(status().isUnsupportedMediaType());
    assertThat(edits).isEmpty();
  }

  @Test
  void anUnknownSessionIsRefusedBeforeTheEditIsRead() throws Exception {
    for (String authorization : List.of("Bearer other", "Basic synthetic.jwe", "Bearer")) {
      mvc.perform(get("/customers/me").header("Authorization", authorization))
          .andExpect(status().isUnauthorized())
          .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
      mvc.perform(
              patch("/customers/me")
                  .header("Authorization", authorization)
                  .contentType(MERGE_PATCH)
                  .content("{\"email\":\"not-allowed\"}"))
          .andExpect(status().isUnauthorized());
    }
    mvc.perform(get("/customers/me")).andExpect(status().isUnauthorized());
    assertThat(edits).isEmpty();
  }

  @Test
  void anOutageLeavesItsCauseInTheLogWithoutCustomerData() throws Exception {
    List<LogRecord> records = new ArrayList<>();
    Handler handler =
        new Handler() {
          @Override
          public void publish(LogRecord entry) {
            records.add(entry);
          }

          @Override
          public void flush() {}

          @Override
          public void close() {}
        };
    Logger logger = Logger.getLogger(ProfileController.class.getName());
    logger.addHandler(handler);
    try {
      failure =
          new ProfileFailure(
              ProfileFailure.Kind.UNAVAILABLE,
              new IllegalStateException("Key (phone_number)=(912345678) already exists"));
      String body =
          edit("{\"birthday\": \"1998-04-13\"}")
              .andExpect(status().isServiceUnavailable())
              .andReturn()
              .getResponse()
              .getContentAsString();
      assertThat(records).hasSize(1);
      String line = new SimpleFormatter().formatMessage(records.getFirst());
      assertThat(line)
          .contains("ProfileFailure, caused by IllegalStateException")
          .doesNotContain("912345678");
      // The answer and the log share the trace id, so a customer's report leads to the cause.
      String trace = line.replaceAll(".*\\(trace (\\w+)\\).*", "$1");
      assertThat(body).contains("\"traceId\":\"" + trace + "\"").doesNotContain("912345678");
    } finally {
      logger.removeHandler(handler);
    }
  }

  @Test
  void eachFailureHasItsOwnAnswer() throws Exception {
    failure =
        new RegistrationPolicy.Invalid(List.of(new FieldIssue("birthday", "Enter a real date")));
    edit("{\"birthday\":\"2026-02-30\"}")
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.details[*].field", contains("birthday")));
    failure = new ProfileFailure(ProfileFailure.Kind.PHONE_TAKEN, null);
    edit("{\"phone\":{\"dialCode\":\"+84\",\"number\":\"1\"}}")
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("PHONE_TAKEN"))
        .andExpect(jsonPath("$.details").doesNotExist());
    failure = new ProfileFailure(ProfileFailure.Kind.UNAVAILABLE, null);
    read()
        .andExpect(status().isServiceUnavailable())
        .andExpect(jsonPath("$.code").value("SERVICE_UNAVAILABLE"));
    sessionFailure = new SessionFailure(SessionFailure.Kind.UNAVAILABLE, null);
    read().andExpect(status().isServiceUnavailable());
  }
}
