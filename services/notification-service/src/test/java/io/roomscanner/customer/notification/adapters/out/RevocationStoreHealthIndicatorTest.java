package io.roomscanner.customer.notification.adapters.out;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

import org.junit.jupiter.api.Test;
import org.springframework.boot.health.contributor.Status;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import reactor.core.publisher.Mono;

class RevocationStoreHealthIndicatorTest {
  private static final String KEY = "identity:revoked:00000000-0000-0000-0000-000000000000";
  private final ReactiveStringRedisTemplate redis = mock(ReactiveStringRedisTemplate.class);
  private final RevocationStoreHealthIndicator health = new RevocationStoreHealthIndicator(redis);

  @Test
  void checksOnlyThePermittedRevocationKey() {
    when(redis.hasKey(KEY)).thenReturn(Mono.just(false), Mono.just(true));
    assertThat(health.health().getStatus()).isEqualTo(Status.UP);
    assertThat(health.health().getStatus()).isEqualTo(Status.UP);
    verify(redis, times(2)).hasKey(KEY);
    verifyNoMoreInteractions(redis);
  }

  @Test
  void failsClosedForMissingFailedOrTimedOutResponses() {
    when(redis.hasKey(KEY))
        .thenReturn(Mono.empty(), Mono.error(new IllegalStateException("private")), Mono.never());
    for (int i = 0; i < 3; i++) {
      var result = health.health();
      assertThat(result.getStatus()).isEqualTo(Status.DOWN);
      assertThat(result.getDetails()).isEmpty();
    }
  }

  @Test
  void isDisabledUnlessExplicitlyEnabled() {
    var runner =
        new ApplicationContextRunner()
            .withUserConfiguration(RevocationStoreHealthIndicator.class)
            .withBean(ReactiveStringRedisTemplate.class, () -> redis);
    runner.run(ctx -> assertThat(ctx.containsBean("revocationStore")).isFalse());
    runner
        .withPropertyValues("notification.revocation-health.enabled=true")
        .run(
            ctx ->
                assertThat(ctx.getBean("revocationStore"))
                    .isInstanceOf(RevocationStoreHealthIndicator.class));
  }
}
