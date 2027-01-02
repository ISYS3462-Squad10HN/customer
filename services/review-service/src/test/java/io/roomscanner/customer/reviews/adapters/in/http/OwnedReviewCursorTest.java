package io.roomscanner.customer.reviews.adapters.in.http;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.roomscanner.customer.reviews.application.port.ReviewShardRepository.Cursor;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class OwnedReviewCursorTest {
  @Test
  void bindsCursorToTheOwnerAndItsExactPosition() {
    var codec = new OwnedReviewCursor("test-only-cursor-key-not-valid-anywhere-else");
    var customer = UUID.randomUUID();
    var cursor = new Cursor(Instant.parse("2026-12-31T07:00:00.123456Z"), UUID.randomUUID());
    String token = codec.encode(customer, cursor);
    assertThat(codec.decode(customer, token)).isEqualTo(cursor);
    assertThat(codec.decode(customer, null)).isNull();
    assertThatThrownBy(() -> codec.decode(UUID.randomUUID(), token))
        .isInstanceOf(IllegalArgumentException.class);
    var modified =
        token.substring(0, 12) + (token.charAt(12) == 'a' ? 'b' : 'a') + token.substring(13);
    assertThatThrownBy(() -> codec.decode(customer, modified))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
