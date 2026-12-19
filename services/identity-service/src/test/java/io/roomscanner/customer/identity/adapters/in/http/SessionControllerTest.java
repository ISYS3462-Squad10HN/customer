package io.roomscanner.customer.identity.adapters.in.http;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.matchesPattern;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.roomscanner.customer.identity.application.LocalSignInService.SignInRequest;
import io.roomscanner.customer.identity.application.LocalSignInService.SignedIn;
import io.roomscanner.customer.identity.application.SignInFailure;
import io.roomscanner.customer.identity.application.SignInPorts.IssuedToken;
import io.roomscanner.customer.identity.application.SignInPorts.LocalSignIn;
import io.roomscanner.customer.identity.application.SignInPorts.SessionIdentity;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** The wire contract for createLocalSession. The service is replaced by a scripted answer. */
class SessionControllerTest {
  static final UUID ID = UUID.fromString("0194e07e-8a21-7bd0-8c15-1e33cb4d0021");

  MockMvc mvc;
  List<SignInRequest> requests;
  Function<SignInRequest, SignedIn> answer;

  @BeforeEach
  void setUp() {
    requests = new ArrayList<>();
    answer =
        request ->
            new SignedIn(
                new IssuedToken("synthetic.jwe", Duration.ofMinutes(15)),
                new SessionIdentity(ID, "CUSTOMER", "a@example.com"));
    LocalSignIn scripted =
        request -> {
          requests.add(request);
          return answer.apply(request);
        };
    mvc = MockMvcBuilders.standaloneSetup(new SessionController(scripted)).build();
  }

  ResultActions signIn(String body) throws Exception {
    return mvc.perform(post("/auth/sessions").contentType("application/json").content(body));
  }

  @Test
  void returnsTheSessionResultForEmailAndPhone() throws Exception {
    signIn("{\"email\":\"a@example.com\",\"password\":\"Synthetic1!\"}")
        .andExpect(status().isOk())
        .andExpect(header().string("Cache-Control", "no-store"))
        .andExpect(jsonPath("$.accessToken").value("synthetic.jwe"))
        .andExpect(jsonPath("$.tokenType").value("Bearer"))
        .andExpect(jsonPath("$.expiresInSeconds").value(900))
        .andExpect(jsonPath("$.customer.customerId").value(ID.toString()))
        .andExpect(jsonPath("$.customer.role").value("CUSTOMER"))
        .andExpect(jsonPath("$.customer.email").value("a@example.com"));
    signIn(
            "{\"phone\":{\"dialCode\":\"+84\",\"number\":\"912345678\"},"
                + "\"password\":\"Synthetic1!\"}")
        .andExpect(status().isOk());

    assertThat(requests)
        .containsExactly(
            SignInRequest.byEmail("a@example.com", "Synthetic1!"),
            SignInRequest.byPhone("+84", "912345678", "Synthetic1!"));
  }

  @Test
  void mapsEachFailureToTheContractResponse() throws Exception {
    answer =
        request -> {
          throw SignInFailure.rejected();
        };
    signIn("{\"email\":\"a@example.com\",\"password\":\"x\"}")
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"))
        .andExpect(jsonPath("$.message").value("Email, phone or password is incorrect"))
        .andExpect(jsonPath("$.traceId").value(matchesPattern("[0-9a-f]{16}")));

    answer =
        request -> {
          throw SignInFailure.notActivated();
        };
    signIn("{\"email\":\"a@example.com\",\"password\":\"x\"}")
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("ACCOUNT_NOT_ACTIVATED"));

    answer =
        request -> {
          throw SignInFailure.locked(Duration.ofMillis(899_001));
        };
    signIn("{\"email\":\"a@example.com\",\"password\":\"x\"}")
        .andExpect(status().isLocked())
        .andExpect(header().string("Retry-After", "900"))
        .andExpect(jsonPath("$.code").value("ACCOUNT_LOCKED"));

    answer =
        request -> {
          throw SignInFailure.unavailable(new IllegalStateException("synthetic"));
        };
    signIn("{\"email\":\"a@example.com\",\"password\":\"x\"}")
        .andExpect(status().isServiceUnavailable())
        .andExpect(jsonPath("$.code").value("SERVICE_UNAVAILABLE"));
  }

  @Test
  void rejectsBodiesThatAreNotExactlyOneIdentifierAndAPassword() throws Exception {
    signIn("{\"password\":\"x\"}")
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
        .andExpect(jsonPath("$.details[*].field").value(hasItem("email")));
    signIn(
            "{\"email\":\"a@example.com\",\"phone\":{\"dialCode\":\"+84\",\"number\":\"1\"},"
                + "\"password\":\"x\"}")
        .andExpect(status().isBadRequest());
    signIn("{\"email\":\"a@example.com\"}")
        .andExpect(jsonPath("$.details[*].field").value(hasItem("password")));
    signIn("{\"email\":\"a@example.com\",\"password\":\"" + "x".repeat(1025) + "\"}")
        .andExpect(status().isBadRequest());
    signIn("{\"email\":\"not-an-email\",\"password\":\"x\"}")
        .andExpect(jsonPath("$.details[*].field").value(hasItem("email")));
    signIn("{\"email\":7,\"password\":\"x\"}").andExpect(status().isBadRequest());
    signIn("{\"phone\":{\"dialCode\":\"84\",\"number\":\"1\"},\"password\":\"x\"}")
        .andExpect(jsonPath("$.details[*].field").value(hasItem("phone")));
    signIn("{\"phone\":{\"dialCode\":\"+84\",\"number\":\"1\",\"x\":1},\"password\":\"x\"}")
        .andExpect(jsonPath("$.details[*].field").value(hasItem("phone.x")));
    signIn("{\"phone\":\"+841\",\"password\":\"x\"}").andExpect(status().isBadRequest());
    signIn("{\"email\":\"a@example.com\",\"password\":\"x\",\"remember\":true}")
        .andExpect(jsonPath("$.details[*].field").value(hasItem("remember")));
    signIn("[]").andExpect(status().isBadRequest());
    signIn("{")
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));

    assertThat(requests).isEmpty();
  }
}
