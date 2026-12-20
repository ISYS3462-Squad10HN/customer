package io.roomscanner.customer.commerce.adapters.out;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.roomscanner.customer.commerce.application.ReplyCache;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

class ReplyCacheRedisAdapterTest {
  private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
  private final ValueOperations<String, String> values = mockValues();
  private final ReplyCacheRedisAdapter cache = new ReplyCacheRedisAdapter(redis);

  @SuppressWarnings("unchecked")
  private ValueOperations<String, String> mockValues() {
    var ops = (ValueOperations<String, String>) mock(ValueOperations.class);
    when(redis.opsForValue()).thenReturn(ops);
    return ops;
  }

  @Test
  void storesTheReplyUnderTheCorrelationIdFor120Seconds() {
    cache.put("c-1", "{\"status\":200}");

    verify(values)
        .set("commerce:reply:c-1", "{\"status\":200}", Duration.ofSeconds(120));
    assertThat(ReplyCache.TTL).isEqualTo(Duration.ofSeconds(120));
  }

  @Test
  void returnsTheCachedReplyWhenPresent() {
    when(values.get("commerce:reply:c-1")).thenReturn("{\"status\":200}");

    assertThat(cache.find("c-1")).contains("{\"status\":200}");
  }

  @Test
  void returnsEmptyOnAMiss() {
    assertThat(cache.find("missing")).isEmpty();
  }

  @Test
  void aReadFailureIsAMissBecausePostgresStaysAuthoritative() {
    when(values.get(any())).thenThrow(new RedisConnectionFailureException("down"));

    assertThat(cache.find("c-1")).isEmpty();
  }

  @Test
  void aWriteFailureDoesNotFailTheCaller() {
    org.mockito.Mockito.doThrow(new RedisConnectionFailureException("down"))
        .when(values)
        .set(any(), any(), any(Duration.class));

    cache.put("c-1", "x");
  }
}
