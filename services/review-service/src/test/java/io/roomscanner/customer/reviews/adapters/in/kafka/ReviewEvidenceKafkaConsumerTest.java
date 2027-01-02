package io.roomscanner.customer.reviews.adapters.in.kafka;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.common.errors.WakeupException;
import org.junit.jupiter.api.Test;

class ReviewEvidenceKafkaConsumerTest {
  private static final Duration CLOSE_DEADLINE = Duration.ofSeconds(3);

  @Test
  void exposesReadinessOnlyForTheRunningWorkerAndClosesItsOwnClient() throws Exception {
    var replay = mock(ReviewEvidenceReplay.class);
    var broker = broker();
    var polling = new CountDownLatch(1);
    var wakeup = new CountDownLatch(1);
    doAnswer(
            ignored -> {
              polling.countDown();
              if (!wakeup.await(5, TimeUnit.SECONDS)) {
                throw new IllegalStateException("fixture wakeup was not sent");
              }
              throw new WakeupException();
            })
        .when(replay)
        .step(broker);
    doAnswer(
            ignored -> {
              wakeup.countDown();
              return null;
            })
        .when(broker)
        .wakeup();
    var consumer = new ReviewEvidenceKafkaConsumer(() -> broker, replay);

    assertFalse(consumer.available());
    try {
      consumer.start();
      assertTrue(polling.await(5, TimeUnit.SECONDS));
      assertTrue(consumer.isRunning());
      assertFalse(consumer.available());
      when(replay.available()).thenReturn(true);
      assertTrue(consumer.available());
      consumer.start(); // A repeated lifecycle callback cannot start a second worker.
    } finally {
      consumer.stop();
    }
    assertFalse(consumer.isRunning());
    assertFalse(consumer.available());
    verify(replay).initialize(broker);
    verify(broker).wakeup();
    verify(broker).close(CLOSE_DEADLINE);
  }

  @Test
  void unexpectedBrokerOrClientShutdownFailuresLeaveCreationUnavailable() throws Exception {
    for (var failure : List.of(new IllegalStateException("fixture"), new WakeupException())) {
      var replay = mock(ReviewEvidenceReplay.class);
      var broker = broker();
      var closed = new CountDownLatch(1);
      doThrow(failure).when(replay).step(broker);
      doAnswer(
              ignored -> {
                closed.countDown();
                throw new IllegalStateException("fixture close failure");
              })
          .when(broker)
          .close(CLOSE_DEADLINE);
      var consumer = new ReviewEvidenceKafkaConsumer(() -> broker, replay);
      try {
        consumer.start();
        assertTrue(closed.await(5, TimeUnit.SECONDS));
        assertFalse(consumer.isRunning());
        assertFalse(consumer.available());
        verify(replay).unavailable();
      } finally {
        consumer.stop();
      }
    }
  }

  @SuppressWarnings("unchecked")
  private static Consumer<String, byte[]> broker() {
    return (Consumer<String, byte[]>) mock(Consumer.class);
  }
}
