package io.roomscanner.customer.identity.adapters.out.redis;

import static org.assertj.core.api.Assertions.assertThat;

import io.roomscanner.customer.identity.application.RegistrationPorts.Identifier;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;

class RedisRouteCacheKeyTest {
  static RedisRouteCache cache(int secret) {
    byte[] key = new byte[32];
    key[0] = (byte) secret;
    return new RedisRouteCache(new StringRedisTemplate(), Duration.ofHours(1), key);
  }

  @Test
  void aKeyCannotBeRecomputedWithoutTheSecret() throws Exception {
    String phone = "84912345678";
    String key = cache(1).redisKey(Identifier.PHONE, phone);
    String plainHash =
        HexFormat.of()
            .formatHex(
                MessageDigest.getInstance("SHA-256")
                    .digest(phone.getBytes(StandardCharsets.UTF_8)));

    assertThat(key).startsWith("identity:route:phone:").doesNotContain(phone, plainHash);
    assertThat(cache(1).redisKey(Identifier.PHONE, phone)).isEqualTo(key);
    assertThat(cache(2).redisKey(Identifier.PHONE, phone)).isNotEqualTo(key);
  }
}
