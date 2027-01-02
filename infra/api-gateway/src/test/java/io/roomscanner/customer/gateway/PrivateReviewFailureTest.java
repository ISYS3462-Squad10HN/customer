package io.roomscanner.customer.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.ConnectException;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.server.ResponseStatusException;

class PrivateReviewFailureTest {
  private static final String PRIVATE_DIAGNOSTIC = "synthetic-private-upstream-detail";
  private static final Duration DEADLINE = Duration.ofSeconds(2);

  @Test
  void refusesToConstructRoutesWithoutDedicatedCredential() {
    assertThatThrownBy(() -> new PrivateReviewRoutes().privateReviews(null, null, "short"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("A dedicated internal Reviews gateway credential is required");
  }

  @Test
  void unavailabilityDoesNotExposeUpstreamFailureDetails() {
    check(
        new ConnectException(PRIVATE_DIAGNOSTIC),
        HttpStatus.SERVICE_UNAVAILABLE,
        "SERVICE_UNAVAILABLE");
    check(
        new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, PRIVATE_DIAGNOSTIC),
        HttpStatus.SERVICE_UNAVAILABLE,
        "SERVICE_UNAVAILABLE");
  }

  @Test
  void lostWriteResponseKeepsTheOutcomeUncertainWithoutExposingDetails() {
    check(
        new IOException(PRIVATE_DIAGNOSTIC),
        HttpStatus.SERVICE_UNAVAILABLE,
        "Check My reviews before retrying a write.");
    check(
        new ResponseStatusException(HttpStatus.GATEWAY_TIMEOUT, PRIVATE_DIAGNOSTIC),
        HttpStatus.SERVICE_UNAVAILABLE,
        "Check My reviews before retrying a write.");
  }

  @Test
  void doesNotReplaceCommittedResponsesOrSwallowUnexpectedFailures() {
    var committed = exchange();
    committed.getResponse().setStatusCode(HttpStatus.OK);
    committed.getResponse().setComplete().block(DEADLINE);
    var failure = new IOException(PRIVATE_DIAGNOSTIC);
    assertThatThrownBy(() -> PrivateReviewRoutes.withoutAnswer(committed, failure).block(DEADLINE))
        .hasCause(failure);
    assertThat(committed.getResponse().getStatusCode()).isEqualTo(HttpStatus.OK);
    var unexpected = new IllegalStateException(PRIVATE_DIAGNOSTIC);
    var pending = exchange();
    assertThatThrownBy(() -> PrivateReviewRoutes.withoutAnswer(pending, unexpected).block(DEADLINE))
        .isSameAs(unexpected);
    assertThat(pending.getResponse().getStatusCode()).isNull();
  }

  private static MockServerWebExchange exchange() {
    return MockServerWebExchange.from(MockServerHttpRequest.post("/api/reviews").build());
  }

  private static void check(Throwable failure, HttpStatus status, String expected) {
    var exchange = exchange();
    PrivateReviewRoutes.withoutAnswer(exchange, failure).block(DEADLINE);
    assertThat(exchange.getResponse().getStatusCode()).isEqualTo(status);
    assertThat(exchange.getResponse().getBodyAsString().block(DEADLINE))
        .contains(expected, "\"code\":\"SERVICE_UNAVAILABLE\"")
        .doesNotContain(PRIVATE_DIAGNOSTIC, "REVIEW_ELIGIBILITY_UNAVAILABLE");
  }
}
