package io.roomscanner.customer.reviews.adapters.in.kafka;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import io.roomscanner.customer.reviews.application.ProviderRatingService;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.core.KafkaTemplate;

class RatingKafkaListenerTest {
  @Test
  void shutdownInterruptionCannotPublishOrAcknowledgeAnInFlightRead() {
    var adapter = mock(RatingKafkaAdapter.class);
    var template = mock(KafkaTemplate.class);
    var listener = new RatingKafkaListener(adapter, template);
    var request = RatingKafkaAdapterTest.request("{}");
    try {
      Thread.currentThread().interrupt();
      assertThrows(IllegalStateException.class, () -> listener.receive(request));
      verifyNoInteractions(adapter, template);
      assertTrue(Thread.interrupted());
      when(adapter.reply(any()))
          .thenAnswer(
              call -> {
                Thread.currentThread().interrupt();
                return Optional.empty();
              });
      assertThrows(IllegalStateException.class, () -> listener.receive(request));
      assertEquals(0, listener.rejectedRequests());
      verifyNoInteractions(template);
      assertTrue(Thread.currentThread().isInterrupted());
    } finally {
      Thread.interrupted();
    }
  }

  @Test
  void waitsForBrokerReceiptAndAllowsSafeRedeliveryAfterFailure() throws Exception {
    var service = mock(ProviderRatingService.class);
    when(service.statistics(any())).thenReturn(List.of());
    var adapter = spy(new RatingKafkaAdapter(service));
    var template = mock(KafkaTemplate.class);
    var future = mock(CompletableFuture.class);
    when(template.send(any(ProducerRecord.class))).thenReturn(future);
    when(future.get(15, TimeUnit.SECONDS)).thenThrow(new TimeoutException("PRIVATE broker"));
    var listener = new RatingKafkaListener(adapter, template);
    var request = RatingKafkaAdapterTest.request("{\"providerIds\":[\"prv-A\"]}");
    var failure = assertThrows(IllegalStateException.class, () -> listener.receive(request));
    assertNull(failure.getCause());
    assertFalse(failure.toString().contains("PRIVATE"));
    doReturn(null).when(future).get(15, TimeUnit.SECONDS);
    listener.receive(request);
    verify(service, times(2)).statistics(List.of("prv-A"));
    doThrow(new InterruptedException()).when(future).get(15, TimeUnit.SECONDS);
    try {
      assertThrows(IllegalStateException.class, () -> listener.receive(request));
      assertTrue(Thread.currentThread().isInterrupted());
    } finally {
      Thread.interrupted();
    }
  }

  @Test
  void invalidEnvelopeIsCountedWithoutReply() {
    var adapter = mock(RatingKafkaAdapter.class);
    when(adapter.reply(any())).thenReturn(Optional.empty());
    var template = mock(KafkaTemplate.class);
    var listener = new RatingKafkaListener(adapter, template);
    listener.receive(RatingKafkaAdapterTest.request("{}"));
    assertEquals(1, listener.rejectedRequests());
    verifyNoInteractions(template);
  }
}
