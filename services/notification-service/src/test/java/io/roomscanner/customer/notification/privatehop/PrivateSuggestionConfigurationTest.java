package io.roomscanner.customer.notification.privatehop;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.roomscanner.customer.engagement.tls.MutualTls;
import io.roomscanner.customer.notification.adapters.out.NotificationStore;
import io.roomscanner.customer.notification.application.Delivery.EligibilityUnavailable;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class PrivateSuggestionConfigurationTest {
  private static final UUID CUSTOMER = UUID.randomUUID();
  private static final UUID EVENT = UUID.randomUUID();
  private static final UUID CORRELATION = UUID.randomUUID();

  private static byte[] json(String s) {
    return s.getBytes(StandardCharsets.UTF_8);
  }

  @Test
  void eligibilityFailsClosedWhenEventCannotVerify() {
    var tls = mock(MutualTls.class);
    var endpoint = URI.create("https://event-suggestion-private:8444/v1/eligibility");
    when(tls.post(eq(endpoint), any(), any(), eq(Duration.ofSeconds(1))))
        .thenReturn(json("{\"eligible\":true}"), json("{\"eligible\":false}"), json("{}"));
    var check = new PrivateSuggestionConfiguration().privateSuggestionEligibility(tls);
    assertThat(check.eligible(CUSTOMER, EVENT, CORRELATION)).isTrue();
    assertThat(check.eligible(CUSTOMER, EVENT, CORRELATION)).isFalse();
    assertThatThrownBy(() -> check.eligible(CUSTOMER, EVENT, CORRELATION))
        .isInstanceOf(EligibilityUnavailable.class);
    when(tls.post(eq(endpoint), any(), any(), eq(Duration.ofSeconds(1))))
        .thenThrow(new MutualTls.Unavailable());
    assertThatThrownBy(() -> check.eligible(CUSTOMER, EVENT, CORRELATION))
        .isInstanceOf(EligibilityUnavailable.class);
  }

  @Test
  void authenticatedEventIntentUsesTheExistingReceiver() {
    var tls = mock(MutualTls.class);
    var store = mock(NotificationStore.class);
    when(store.accept(any())).thenReturn(Optional.of(UUID.randomUUID()));
    new PrivateSuggestionConfiguration().privateSuggestionListener(tls, store);
    var handler = ArgumentCaptor.forClass(MutualTls.Handler.class);
    verify(tls)
        .listen(
            any(), eq("urn:roomscanner:service:event"), eq("/v1/suggestions"), handler.capture());
    var body =
        json(
            "{\"version\":1,\"intentId\":\""
                + CORRELATION
                + "\",\"recipient\":\""
                + CUSTOMER
                + "\",\"event\":{\"eventId\":\""
                + EVENT
                + "\",\"name\":\"Seoul fixture\",\"city\":\"Seoul\",\"country\":\"KR\","
                + "\"cityCode\":\"KR-SEL\",\"startDate\":\"2027-04-12\"},\"topProviders\":[]}");
    assertThat(new String(handler.getValue().handle(body), StandardCharsets.UTF_8))
        .isEqualTo("{\"accepted\":true}");
    verify(store).accept(any());
  }
}
