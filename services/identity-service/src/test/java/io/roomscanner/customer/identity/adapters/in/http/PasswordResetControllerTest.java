package io.roomscanner.customer.identity.adapters.in.http;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.roomscanner.customer.identity.application.PasswordResetPorts.ConfirmFailure;
import io.roomscanner.customer.identity.application.PasswordResetPorts.PasswordReset;
import io.roomscanner.customer.identity.application.RegistrationFailure;
import io.roomscanner.customer.identity.application.RegistrationFailure.Kind;
import io.roomscanner.customer.identity.domain.FieldIssue;
import io.roomscanner.customer.identity.domain.RegistrationPolicy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** The password reset wire contract (#19). The service is replaced by scripted answers. */
class PasswordResetControllerTest {
  static final String REQUEST = "{\"email\":\"a@example.com\"}";
  static final String CONFIRM =
      """
      {"token":"synthetic","password":"Synthetic2!","repeatPassword":"Synthetic2!"}
      """;

  MockMvc mvc;
  List<List<String>> calls;
  RuntimeException failure;
  PasswordReset scripted;

  @BeforeEach
  void setUp() {
    calls = new ArrayList<>();
    failure = null;
    scripted =
        new PasswordReset() {
          @Override
          public void request(String email) {
            answer(email);
          }

          @Override
          public void confirm(String token, String password, String repeatPassword) {
            answer(token, password, repeatPassword);
          }

          private void answer(String... values) {
            calls.add(Arrays.asList(values));
            if (failure != null) {
              throw failure;
            }
          }
        };
    mvc = MockMvcBuilders.standaloneSetup(new PasswordResetController(scripted)).build();
  }

  ResultActions send(String path, String body) throws Exception {
    return mvc.perform(
        post("/auth/password-resets" + path).contentType("application/json").content(body));
  }

  @Test
  void sandboxDoesNotRequestMailForOtherAccounts() throws Exception {
    mvc = MockMvcBuilders.standaloneSetup(new PasswordResetController(scripted, true)).build();
    send("", REQUEST).andExpect(status().isAccepted());
    assertThat(calls).isEmpty();
    send("", "{\"email\":\"roomscanner-508-production@example.invalid\"}")
        .andExpect(status().isAccepted());
    assertThat(calls).containsExactly(List.of("roomscanner-508-production@example.invalid"));
  }

  @Test
  void answersWithTheContractResults() throws Exception {
    send("", REQUEST)
        .andExpect(status().isAccepted())
        .andExpect(jsonPath("$.status").value("ACCEPTED"))
        .andExpect(jsonPath("$.message").value("If the account exists, an email is on its way"));
    send("/confirm", CONFIRM)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("PASSWORD_CHANGED"));
    assertThat(calls)
        .containsExactly(
            List.of("a@example.com"), List.of("synthetic", "Synthetic2!", "Synthetic2!"));
  }

  @Test
  void refusesMalformedBodiesWithoutCallingTheService() throws Exception {
    for (String body : List.of("[]", "{", "{\"email\":\"a@example.com\",\"customerId\":\"x\"}")) {
      send("", body)
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }
    assertThat(calls).isEmpty();
  }

  @Test
  void reportsAnInvalidFieldAndReadsANumberAsMissing() throws Exception {
    failure = new RegistrationPolicy.Invalid(List.of(new FieldIssue("email", "synthetic")));
    send("", "{\"email\":1}")
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.details[0].field").value("email"));
    assertThat(calls.getLast()).containsExactly((String) null);
  }

  @Test
  void mapsFailures() throws Exception {
    failure = new RegistrationFailure(Kind.TOKEN_GONE);
    send("/confirm", CONFIRM)
        .andExpect(status().isGone())
        .andExpect(jsonPath("$.code").value("TOKEN_EXPIRED"));
    failure = new ConfirmFailure(true, null);
    send("/confirm", CONFIRM)
        .andExpect(status().isServiceUnavailable())
        .andExpect(jsonPath("$.code").value("PASSWORD_NOT_CHANGED"));
    failure = new ConfirmFailure(false, null);
    send("/confirm", CONFIRM)
        .andExpect(status().isServiceUnavailable())
        .andExpect(jsonPath("$.code").value("SERVICE_UNAVAILABLE"));
    failure = new RegistrationFailure(Kind.UNAVAILABLE);
    send("", REQUEST).andExpect(status().isServiceUnavailable());
  }
}
