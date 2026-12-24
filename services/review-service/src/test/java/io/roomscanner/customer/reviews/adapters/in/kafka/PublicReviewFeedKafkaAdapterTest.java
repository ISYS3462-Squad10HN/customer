package io.roomscanner.customer.reviews.adapters.in.kafka;

import static io.roomscanner.customer.reviews.adapters.in.kafka.PublicReviewFeedKafkaAdapter.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import io.roomscanner.customer.reviews.application.PublicReviewFeed;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class PublicReviewFeedKafkaAdapterTest {
  private static final UUID PROVIDER = UUID.fromString("ed775348-b577-470b-b13d-5f0491fedcd0");
  private static final String CORRELATION = "f1c58446-983f-4cb1-84b5-7d18b3817611";
  private static final String BODY = "{\"providerId\":\"" + PROVIDER + "\"";

  @Test
  void usesTheAgreedPublicFieldsAndCorrelatesTheReply() {
    var feed = mock(PublicReviewFeed.class);
    var item =
        new PublicReviewFeed.Item(
            "Anonymous",
            4,
            "2027-01-01T09:00:00Z",
            "서울",
            Map.of("room", 5),
            List.of(new PublicReviewFeed.Preset("room", "The room was spotless")));
    when(feed.read(PROVIDER, null, 1))
        .thenReturn(new PublicReviewFeed.Result(PublicReviewFeed.Status.OK, List.of(item), null));
    var reply =
        new PublicReviewFeedKafkaAdapter(feed, 4096)
            .reply(request(BODY + ",\"limit\":1}"))
            .orElseThrow();
    assertEquals(REPLY_TOPIC, reply.topic());
    assertEquals(PROVIDER.toString(), reply.key());
    assertEquals(
        CORRELATION,
        new String(reply.headers().lastHeader("correlationId").value(), StandardCharsets.UTF_8));
    var body = JsonMapper.builder().build().readTree(reply.value());
    assertTrue(body.path("nextCursor").isNull());
    assertEquals(3, body.size());
    var review = body.path("items").get(0);
    assertEquals(6, review.size());
    assertEquals("서울", review.path("comment").asString());
    assertEquals("Anonymous", review.path("alias").asString());
    assertEquals(5, review.path("subratings").path("room").asInt());
    assertEquals("room", review.path("presetFeedback").get(0).path("subcategory").asString());
  }

  @Test
  void refusesUntrustedEnvelopeAndMalformedPayloadBeforeAnyRead() {
    var feed = mock(PublicReviewFeed.class);
    var adapter = new PublicReviewFeedKafkaAdapter(feed, 4096);
    var duplicateHeader = request(BODY + "}");
    header(duplicateHeader, "replyTo", "other-topic");
    assertTrue(adapter.reply(duplicateHeader).isEmpty());
    for (String bad :
        List.of(
            ",\"limit\":11}",
            ",\"limit\":1.5}",
            ",\"limit\":2147483648}",
            ",\"limit\":1,\"limit\":2}",
            ",\"customerId\":\"private\"}",
            "}{}")) {
      assertTrue(adapter.reply(request(BODY + bad)).isEmpty());
    }
    verifyNoInteractions(feed);
  }

  @Test
  void defaultsToTenAndNeverTruncatesAnOversizeReview() {
    var feed = mock(PublicReviewFeed.class);
    var item =
        new PublicReviewFeed.Item(
            "Anonymous", 4, "2027-01-01T09:00:00Z", "word ".repeat(1000), Map.of(), List.of());
    when(feed.read(PROVIDER, null, 10))
        .thenReturn(
            new PublicReviewFeed.Result(PublicReviewFeed.Status.OK, List.of(item), "token"));
    var reply =
        new PublicReviewFeedKafkaAdapter(feed, 128).reply(request(BODY + "}")).orElseThrow();
    assertEquals("{\"status\":\"UNAVAILABLE\"}", new String(reply.value(), StandardCharsets.UTF_8));
  }

  private static ConsumerRecord<String, byte[]> request(String payload) {
    var record =
        new ConsumerRecord<>(
            REQUEST_TOPIC, 0, 0, PROVIDER.toString(), payload.getBytes(StandardCharsets.UTF_8));
    header(record, "replyTo", REPLY_TOPIC);
    header(record, "correlationId", CORRELATION);
    header(record, "sentAt", "2027-01-01T09:00:00Z");
    header(record, "idempotencyKey", "0123456789abcdef");
    return record;
  }

  private static void header(ConsumerRecord<String, byte[]> record, String name, String value) {
    record.headers().add(name, value.getBytes(StandardCharsets.UTF_8));
  }
}
