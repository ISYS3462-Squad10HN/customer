package io.roomscanner.customer.reviews.application;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import io.roomscanner.customer.reviews.application.port.ReviewShardRepository;
import io.roomscanner.customer.reviews.domain.Review;
import io.roomscanner.customer.reviews.domain.ReviewScores;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

class ProviderRatingServiceTest {
  @Test
  void snapshotsTheRequestedBatchBeforeAnyStoreCanChangeIt() {
    var ids = new ArrayList<>(List.of("A", "B"));
    var first = mock(ReviewShardRepository.class);
    when(first.transaction(any()))
        .thenAnswer(
            call -> {
              ids.clear();
              return List.of(row("A"));
            });
    var second = shard(List.of(row("B")));
    var service = new ProviderRatingService(Map.of("A", List.of(first), "B", List.of(second)));
    assertEquals(
        List.of("A", "B"),
        service.statistics(ids).stream().map(RatingCalculator.Statistics::providerId).toList());
  }

  @Test
  void interruptionStopsReadsWithoutClearingTheShutdownSignal() {
    var first = shard(List.of());
    var second = shard(List.of());
    var service = new ProviderRatingService(Map.of("A", List.of(first), "B", List.of(second)));
    try {
      Thread.currentThread().interrupt();
      assertThrows(ReviewFailure.class, () -> service.statistics(List.of("A", "B")));
      verify(first, never()).transaction(any());
      assertTrue(Thread.interrupted());
      doAnswer(
              call -> {
                Thread.currentThread().interrupt();
                return List.of();
              })
          .when(first)
          .transaction(any());
      assertThrows(ReviewFailure.class, () -> service.statistics(List.of("A", "B")));
      verify(second, never()).transaction(any());
      assertTrue(Thread.currentThread().isInterrupted());
    } finally {
      Thread.interrupted();
    }
  }

  @Test
  void rejectsIncompleteConfigurationAndTreatsMissingRowsAsUnavailable() {
    assertThrows(IllegalArgumentException.class, () -> new ProviderRatingService(null));
    assertThrows(IllegalArgumentException.class, () -> new ProviderRatingService(Map.of()));
    var routes = new java.util.HashMap<String, List<ReviewShardRepository>>();
    routes.put("A", null);
    assertThrows(IllegalArgumentException.class, () -> new ProviderRatingService(routes));
    routes.put("A", Arrays.asList((ReviewShardRepository) null));
    assertThrows(IllegalArgumentException.class, () -> new ProviderRatingService(routes));
    var service = new ProviderRatingService(Map.of("A", List.of(shard(null))));
    assertEquals(
        ReviewFailure.Kind.UNAVAILABLE,
        assertThrows(ReviewFailure.class, () -> service.statistics(List.of("A"))).kind());
  }

  private ReviewShardRepository shard(List<Review> rows) {
    var repository = mock(ReviewShardRepository.class);
    var session = mock(ReviewShardRepository.Session.class);
    when(session.activeForProvider(anyString())).thenReturn(rows);
    when(repository.transaction(any()))
        .thenAnswer(
            call -> {
              Function<ReviewShardRepository.Session, Object> action = call.getArgument(0);
              return action.apply(session);
            });
    return repository;
  }

  private Review row(String provider) {
    return new Review(
        UUID.randomUUID(),
        UUID.randomUUID(),
        provider,
        UUID.randomUUID(),
        new ReviewScores(5, null, null, null),
        List.of(),
        "PRIVATE",
        Instant.EPOCH,
        Instant.EPOCH);
  }

  @Test
  void routesIndependentlyAndNeverTouchesUnrelatedStores() {
    var a = shard(List.of(row("prv-A")));
    var b = shard(List.of());
    var unused = mock(ReviewShardRepository.class);
    var service =
        new ProviderRatingService(
            Map.of("prv-A", List.of(a), "B", List.of(b), "C", List.of(unused)));
    var result = service.statistics(List.of("B", "prv-A"));
    assertEquals(
        List.of("B", "prv-A"),
        result.stream().map(RatingCalculator.Statistics::providerId).toList());
    assertNull(result.getFirst().overall().average());
    assertEquals(1, result.getLast().overall().count());
    verifyNoInteractions(unused);
    assertThrows(UnsupportedOperationException.class, () -> result.clear());
  }

  @Test
  void validatesBeforeReadingAndRefusesMissingRoutes() {
    var a = shard(List.of());
    var service = new ProviderRatingService(Map.of("A", List.of(a)));
    for (var ids :
        List.of(List.<String>of(), List.of("A", "A"), List.of(" "), Arrays.asList("A", null)))
      assertThrows(IllegalArgumentException.class, () -> service.statistics(ids));
    assertThrows(IllegalArgumentException.class, () -> service.statistics(null));
    var many = new ArrayList<String>();
    for (int i = 0; i < 101; i++) many.add("p" + i);
    assertThrows(IllegalArgumentException.class, () -> service.statistics(many));
    assertThrows(ReviewFailure.class, () -> service.statistics(List.of("A", "unknown")));
    verify(a, never()).transaction(any());
  }

  @Test
  void failsClosedOnMissingShardDuplicateOrForeignRows() {
    var row = row("A");
    var broken = mock(ReviewShardRepository.class);
    when(broken.transaction(any())).thenThrow(new RuntimeException("PRIVATE database URL"));
    for (var shards :
        List.of(
            List.of(shard(List.of(row)), broken),
            List.of(shard(List.of(row)), shard(List.of(row))),
            List.of(shard(List.of(row("foreign")))))) {
      var failure =
          assertThrows(
              ReviewFailure.class,
              () -> new ProviderRatingService(Map.of("A", shards)).statistics(List.of("A")));
      assertEquals(ReviewFailure.Kind.UNAVAILABLE, failure.kind());
      assertNull(failure.getCause());
      assertFalse(failure.toString().contains("PRIVATE"));
    }
  }

  @Test
  void copiesRoutingAndRejectsEmptyOrRepeatedPrimaries() {
    var a = shard(List.of());
    assertThrows(
        IllegalArgumentException.class, () -> new ProviderRatingService(Map.of("A", List.of())));
    assertThrows(
        IllegalArgumentException.class,
        () -> new ProviderRatingService(Map.of("A", List.of(a, a))));
    assertThrows(
        IllegalArgumentException.class, () -> new ProviderRatingService(Map.of(" ", List.of(a))));
    var routes = new java.util.HashMap<String, List<ReviewShardRepository>>();
    routes.put("A", new ArrayList<>(List.of(a)));
    var service = new ProviderRatingService(routes);
    routes.get("A").clear();
    routes.clear();
    assertEquals(0, service.statistics(List.of("A")).getFirst().overall().count());
  }
}
