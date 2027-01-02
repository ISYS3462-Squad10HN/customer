package io.roomscanner.customer.reviews.adapters.in.kafka;

import io.roomscanner.customer.reviews.application.port.ReviewEligibilityAvailability;
import java.time.Duration;
import java.util.function.Supplier;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.common.errors.WakeupException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;

/** Drives the replay without consumer-group offsets or a per-partition assignment to a standby. */
final class ReviewEvidenceKafkaConsumer implements SmartLifecycle, ReviewEligibilityAvailability {
  private static final Logger LOG = LoggerFactory.getLogger(ReviewEvidenceKafkaConsumer.class);
  private final Supplier<Consumer<String, byte[]>> consumers;
  private final ReviewEvidenceReplay replay;
  private volatile Thread thread;
  private volatile Consumer<String, byte[]> client;
  private volatile boolean active;

  ReviewEvidenceKafkaConsumer(
      Supplier<Consumer<String, byte[]>> consumers, ReviewEvidenceReplay replay) {
    this.consumers = consumers;
    this.replay = replay;
  }

  @Override
  public synchronized void start() {
    if (thread != null && thread.isAlive()) return;
    active = true;
    thread = Thread.ofPlatform().daemon().name("commerce-review-evidence").unstarted(this::run);
    thread.start();
  }

  private void run() {
    try {
      client = consumers.get();
      if (active) replay.initialize(client);
      while (active) replay.step(client);
    } catch (WakeupException stopped) {
      if (active) logUnavailable();
    } catch (RuntimeException failure) {
      if (active) logUnavailable();
    } finally {
      active = false;
      replay.unavailable();
      try {
        if (client != null) client.close(Duration.ofSeconds(3));
      } catch (RuntimeException unavailable) {
        logUnavailable();
      } finally {
        client = null;
      }
    }
  }

  private static void logUnavailable() {
    LOG.warn("Commerce review evidence replay stopped; review creation remains unavailable.");
  }

  @Override
  public synchronized void stop() {
    active = false;
    replay.unavailable();
    var consumer = client;
    if (consumer != null) consumer.wakeup();
    if (thread != null && thread != Thread.currentThread()) {
      try {
        thread.join(Duration.ofSeconds(5));
      } catch (InterruptedException stopping) {
        Thread.currentThread().interrupt();
      }
    }
  }

  @Override
  public boolean isRunning() {
    var worker = thread;
    return active && worker != null && worker.isAlive();
  }

  @Override
  public boolean available() {
    return isRunning() && replay.available();
  }
}
