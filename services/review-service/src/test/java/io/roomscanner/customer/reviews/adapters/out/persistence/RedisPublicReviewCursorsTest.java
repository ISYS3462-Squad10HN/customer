package io.roomscanner.customer.reviews.adapters.out.persistence;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import io.roomscanner.customer.reviews.application.port.ReviewShardRepository.Cursor;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

class RedisPublicReviewCursorsTest {
  @Test
  @SuppressWarnings("unchecked")
  void bindsAnOpaqueExpiringTokenToItsProviderAcrossInstances() {
    var redis = mock(StringRedisTemplate.class);
    ValueOperations<String, String> values = mock(ValueOperations.class);
    when(redis.opsForValue()).thenReturn(values);
    var provider = UUID.randomUUID();
    var row = new Cursor(Instant.parse("2027-01-01T15:00:00Z"), UUID.randomUUID());
    var ttl = Duration.ofMinutes(5);
    when(values.setIfAbsent(anyString(), anyString(), eq(ttl))).thenReturn(true);

    String token = new RedisPublicReviewCursors(redis, ttl).issue(provider, row).toString();
    assertNotEquals(provider.toString(), token);
    assertNotEquals(row.reviewId().toString(), token);
    var key = ArgumentCaptor.forClass(String.class);
    var value = ArgumentCaptor.forClass(String.class);
    verify(values).setIfAbsent(key.capture(), value.capture(), eq(ttl));
    when(values.get(key.getValue())).thenReturn(value.getValue()).thenReturn(null);

    var reader = new RedisPublicReviewCursors(redis, ttl);
    assertTrue(reader.resolve(UUID.randomUUID(), token).isEmpty());
    assertTrue(reader.resolve(provider, "malformed").isEmpty());
    assertEquals(row, reader.resolve(provider, token).orElseThrow());
    assertTrue(reader.resolve(provider, token).isEmpty());
  }
}
