package io.roomscanner.customer.reviews.adapters.in.kafka;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.health.contributor.Status;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.listener.MessageListenerContainer;

class RatingKafkaHealthIndicatorTest {
  @Test
  void disabledAdapterDoesNotRequireBrokerInfrastructure() {
    var provider = mock(ObjectProvider.class);
    assertEquals(Status.UP, new RatingKafkaHealthIndicator(false, provider).health().getStatus());
    verifyNoInteractions(provider);
  }

  @Test
  void missingRegistryOrListenerIsUnavailableWithoutDiagnostics() {
    var provider = mock(ObjectProvider.class);
    var health = new RatingKafkaHealthIndicator(true, provider);
    assertEquals(Status.DOWN, health.health().getStatus());
    var registry = mock(KafkaListenerEndpointRegistry.class);
    when(provider.getIfAvailable()).thenReturn(registry);
    assertEquals(Status.DOWN, health.health().getStatus());
    when(provider.getIfAvailable())
        .thenThrow(new IllegalStateException("PRIVATE broker configuration"));
    assertEquals(Status.DOWN, health.health().getStatus());
    assertTrue(health.health().getDetails().isEmpty());
  }

  @Test
  void runningMemberCanBeIdleButBecomesUnreadyWhenStoppedOrPausedAndRecovers() {
    var provider = mock(ObjectProvider.class);
    var registry = mock(KafkaListenerEndpointRegistry.class);
    var container = mock(MessageListenerContainer.class);
    when(provider.getIfAvailable()).thenReturn(registry);
    when(registry.getListenerContainer(RatingKafkaListener.LISTENER_ID)).thenReturn(container);
    var health = new RatingKafkaHealthIndicator(true, provider);
    assertEquals(Status.DOWN, health.health().getStatus());
    when(container.isRunning()).thenReturn(true);
    assertEquals(Status.DOWN, health.health().getStatus());
    when(container.isInExpectedState()).thenReturn(true);
    assertEquals(Status.UP, health.health().getStatus());
    verify(container, never()).getAssignedPartitions();
    when(container.isPauseRequested()).thenReturn(true);
    assertEquals(Status.DOWN, health.health().getStatus());
    when(container.isPauseRequested()).thenReturn(false);
    when(container.isContainerPaused()).thenReturn(true);
    assertEquals(Status.DOWN, health.health().getStatus());
    when(container.isContainerPaused()).thenReturn(false);
    when(container.isRunning()).thenReturn(false);
    assertEquals(Status.DOWN, health.health().getStatus());
    when(container.isRunning()).thenReturn(true);
    assertEquals(Status.UP, health.health().getStatus());
  }
}
