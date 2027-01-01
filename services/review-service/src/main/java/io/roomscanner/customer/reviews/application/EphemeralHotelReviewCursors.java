package io.roomscanner.customer.reviews.application;

import io.roomscanner.customer.reviews.application.HotelReviewPages.Cursors;
import io.roomscanner.customer.reviews.application.HotelReviewPages.StoredPosition;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.LongSupplier;

/**
 * Bounded in-memory continuation handles. Entries hold only verified scope and an opaque source
 * position, never review pages. A process restart or eviction invalidates the handle.
 */
public final class EphemeralHotelReviewCursors implements Cursors {
  private static final int MAX_CAPACITY = 4096;
  private static final int MAX_RETAINED_BYTES = 2 * 1024 * 1024;
  private static final Duration MAX_LIFETIME = Duration.ofMinutes(10);

  private record Entry(StoredPosition position, long expiresAt, int bytes) {}

  private final int capacity;
  private final long lifetime;
  private final LongSupplier monotonicTime;
  private final LinkedHashMap<UUID, Entry> entries = new LinkedHashMap<>();
  private int retainedBytes;

  public EphemeralHotelReviewCursors(int capacity, Duration lifetime) {
    this(capacity, lifetime, System::nanoTime);
  }

  EphemeralHotelReviewCursors(int capacity, Duration lifetime, LongSupplier monotonicTime) {
    Objects.requireNonNull(lifetime);
    if (capacity < 1
        || capacity > MAX_CAPACITY
        || lifetime.isNegative()
        || lifetime.isZero()
        || lifetime.compareTo(MAX_LIFETIME) > 0)
      throw new IllegalArgumentException("Invalid cursor retention");
    this.capacity = capacity;
    this.lifetime = lifetime.toNanos();
    this.monotonicTime = Objects.requireNonNull(monotonicTime);
  }

  @Override
  public synchronized Optional<StoredPosition> resolve(UUID handle) {
    var entry = entries.get(handle);
    if (entry == null) return Optional.empty();
    if (monotonicTime.getAsLong() - entry.expiresAt() >= 0) {
      retainedBytes -= entries.remove(handle).bytes();
      return Optional.empty();
    }
    return Optional.of(entry.position());
  }

  @Override
  public synchronized UUID issue(StoredPosition position) {
    Objects.requireNonNull(position);
    int bytes = position.position().retainedBytes();
    if (bytes < 1 || bytes > MAX_RETAINED_BYTES)
      throw new IllegalArgumentException("Invalid cursor size");
    long now = monotonicTime.getAsLong();
    while (!entries.isEmpty() && now - entries.firstEntry().getValue().expiresAt() >= 0)
      retainedBytes -= entries.pollFirstEntry().getValue().bytes();
    while (!entries.isEmpty()
        && (entries.size() >= capacity || retainedBytes + bytes > MAX_RETAINED_BYTES))
      retainedBytes -= entries.pollFirstEntry().getValue().bytes();
    UUID handle;
    do {
      handle = UUID.randomUUID();
    } while (entries.containsKey(handle));
    entries.put(handle, new Entry(position, now + lifetime, bytes));
    retainedBytes += bytes;
    return handle;
  }
}
