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

class RedisPmsSourceReviewCursorsTest {
  @Test
  @SuppressWarnings("unchecked")
  void expirationProviderAndPmsNamespaceRemainIndependentOfLocalFeed() {
    var redis = mock(StringRedisTemplate.class);
    ValueOperations<String, String> values = mock(ValueOperations.class);
    when(redis.opsForValue()).thenReturn(values);
    UUID provider = UUID.randomUUID();
    var row = new Cursor(Instant.parse("2027-01-01T15:00:00Z"), UUID.randomUUID());
    var ttl = Duration.ofMinutes(5);
    when(values.setIfAbsent(anyString(), anyString(), eq(ttl))).thenReturn(true);
    var pms = new RedisPmsSourceReviewCursors(redis, ttl);
    String token = pms.issue(provider, row).toString();
    assertNotEquals(provider.toString(), token);
    assertNotEquals(row.reviewId().toString(), token);

    var key = ArgumentCaptor.forClass(String.class);
    var value = ArgumentCaptor.forClass(String.class);
    verify(values).setIfAbsent(key.capture(), value.capture(), eq(ttl));
    assertEquals("reviews:pms-source:v1:" + provider + ":" + token, key.getValue());
    when(values.get(key.getValue())).thenReturn(value.getValue(), (String) null);

    var local = new RedisPublicReviewCursors(redis, ttl);
    assertTrue(local.resolve(provider, token).isEmpty());
    assertTrue(pms.resolve(UUID.randomUUID(), token).isEmpty());
    assertTrue(pms.resolve(provider, "invalid").isEmpty());
    assertEquals(row, pms.resolve(provider, token).orElseThrow());
    assertTrue(pms.resolve(provider, token).isEmpty());
  }

  @Test
  @SuppressWarnings("unchecked")
  void neverReusesCollisionOrAcceptsCorruptStoredPosition() {
    var redis = mock(StringRedisTemplate.class);
    ValueOperations<String, String> values = mock(ValueOperations.class);
    when(redis.opsForValue()).thenReturn(values);
    var ttl = Duration.ofSeconds(30);
    var source = new RedisPmsSourceReviewCursors(redis, ttl);
    var provider = UUID.randomUUID();
    assertThrows(
        IllegalArgumentException.class,
        () -> new RedisPmsSourceReviewCursors(redis, Duration.ZERO));
    assertThrows(
        IllegalStateException.class,
        () -> source.issue(provider, new Cursor(Instant.EPOCH, UUID.randomUUID())));
    when(values.get(anyString())).thenReturn("corrupt/short");
    assertThrows(
        IllegalStateException.class, () -> source.resolve(provider, UUID.randomUUID().toString()));
  }
}
