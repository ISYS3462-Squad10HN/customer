package io.roomscanner.customer.event.adapters.privatehop;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.roomscanner.customer.engagement.tls.MutualTls;
import io.roomscanner.customer.event.application.EventFavouriteService;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class PrivateSuggestionConfigurationTest {
  private static byte[] json(String s) {
    return s.getBytes(StandardCharsets.UTF_8);
  }

  private static final UUID CUSTOMER = UUID.randomUUID();
  private static final UUID EVENT = UUID.randomUUID();
  private static final UUID CORRELATION = UUID.randomUUID();

  @Test
  void checksTheCurrentEventPlanForTheExactRecipientAndCorrelation() {
    var service = mock(EventFavouriteService.class);
    when(service.authorizesSuggestion(CUSTOMER, EVENT, CORRELATION)).thenReturn(true);
    var body =
        json(
            "{\"recipient\":\""
                + CUSTOMER
                + "\",\"eventId\":\""
                + EVENT
                + "\",\"correlationId\":\""
                + CORRELATION
                + "\"}");
    assertThat(
            new String(
                PrivateSuggestionConfiguration.eligibility(service, body), StandardCharsets.UTF_8))
        .isEqualTo("{\"eligible\":true}");
    verify(service).authorizesSuggestion(CUSTOMER, EVENT, CORRELATION);
    assertThatThrownBy(() -> PrivateSuggestionConfiguration.eligibility(service, json("{}")))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(
            () -> PrivateSuggestionConfiguration.eligibility(service, json("{\"other\":1}")))
        .isInstanceOf(RuntimeException.class);
  }

  @Test
  void inboxRequiresAnExplicitAuthenticatedAcknowledgement() {
    var tls = mock(MutualTls.class);
    var endpoint = URI.create("https://notification-suggestion-private:8444/v1/suggestions");
    byte[] intent = json("{\"version\":1}");
    when(tls.post(eq(endpoint), any(), any()))
        .thenReturn(json("{\"accepted\":true}"), json("{\"accepted\":false}"), json("{}"));
    var inbox = new PrivateSuggestionConfiguration().privateSuggestionInbox(tls);
    assertThat(inbox.accept(intent)).isTrue();
    assertThat(inbox.accept(intent)).isFalse();
    assertThatThrownBy(() -> inbox.accept(intent)).isInstanceOf(MutualTls.Unavailable.class);
    verify(tls, org.mockito.Mockito.times(3))
        .post(endpoint, "urn:roomscanner:service:notification", intent);
  }

  @Test
  void listenerRequiresTheNotificationWorkload() {
    var tls = mock(MutualTls.class);
    var service = mock(EventFavouriteService.class);
    new PrivateSuggestionConfiguration().privateEligibilityListener(tls, service);
    verify(tls)
        .listen(any(), eq("urn:roomscanner:service:notification"), eq("/v1/eligibility"), any());
  }
}
