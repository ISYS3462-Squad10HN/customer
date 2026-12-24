package io.roomscanner.customer.commerce;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.roomscanner.customer.commerce.adapters.out.ProviderQuoteAdapter;
import io.roomscanner.customer.commerce.application.DemoPaymentProcessor;
import io.roomscanner.customer.commerce.application.FixtureOwnerService;
import io.roomscanner.customer.commerce.application.OwnerDecisionService;
import io.roomscanner.customer.commerce.application.OwnerQuotes;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.convention.TestBean;
import tools.jackson.databind.json.JsonMapper;

/** The separate profile and Provider link are compatible without reintroducing demo fixtures. */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "commerce.provider.kafka.enabled=true",
      "commerce.provider.kafka.quote-reply-group=roomscanner.cp.commerce.profile-test",
      "commerce.pms.kafka.enabled=true",
      "commerce.pms.return-origin=https://portal.example",
      "spring.kafka.properties.security.protocol=SASL_SSL",
      // No broker is involved. The quote consumer cannot become ready.
      "spring.kafka.listener.auto-startup=false",
      "spring.kafka.bootstrap-servers=127.0.0.1:1",
      "commerce.relay.enabled=false"
    })
@ActiveProfiles("commerce")
class CommerceProviderWithoutDemoTest {
  private static final String GATEWAY_KEY = UUID.randomUUID().toString();
  private static final String DATABASE =
      "profile_385_" + UUID.randomUUID().toString().replace("-", "");
  private static final JsonMapper JSON = new JsonMapper();

  @Autowired ApplicationContext context;
  @Autowired JdbcTemplate jdbc;
  @LocalServerPort int port;
  @TestBean DemoPaymentProcessor stripe;

  static DemoPaymentProcessor stripe() {
    var bean = org.mockito.Mockito.mock(DemoPaymentProcessor.class);
    when(bean.account()).thenReturn("acct_profile_test");
    when(bean.acceptsCardTokens()).thenReturn(true);
    return bean;
  }

  @DynamicPropertySource
  static void configure(DynamicPropertyRegistry properties) {
    // A distinct empty V13 store must apply V14 and bind itself at V17. Prior business rows
    // are intentionally not authorized by the profile marker; migration row coverage is separate.
    var postgres = CommerceDatabaseTest.POSTGRES;
    new JdbcTemplate(postgres.getPostgresDatabase()).execute("create database " + DATABASE);
    var old = postgres.getDatabase("postgres", DATABASE);
    CommerceDatabaseTest.migrate(old, CommerceDatabaseTest.BEFORE_PROVIDER_EXCHANGE);
    var oldJdbc = new JdbcTemplate(old);
    assertThat(
            oldJdbc.queryForObject(
                """
        select count(*) from information_schema.columns
        where table_name='commerce_quote' and column_name='order_id'
        """,
                Integer.class))
        .isZero();

    properties.add(
        "spring.datasource.url",
        () -> "jdbc:postgresql://127.0.0.1:" + postgres.getPort() + "/" + DATABASE);
    properties.add("spring.datasource.username", () -> "postgres");
    properties.add("commerce.webhook.secret", () -> "synthetic-profile-test");
    properties.add("GATEWAY_COMMERCE_SECRET", () -> GATEWAY_KEY);
  }

  @Test
  void onlyTheRealProviderIsSelectedAndTheOldSchemaIsUpgraded() throws Exception {
    assertThat(context.getBeansOfType(OwnerQuotes.class)).containsOnlyKeys("providerQuoteExchange");
    assertThat(context.getBeansOfType(ProviderQuoteAdapter.class)).isEmpty();
    assertThat(context.getBeansOfType(FixtureOwnerService.class)).isEmpty();
    assertThat(context.getBeansOfType(OwnerDecisionService.class)).hasSize(1);
    assertThat(context.containsBean("providerBookingDispatcher")).isTrue();
    assertThat(context.containsBean("providerBookingReplies")).isTrue();
    assertThat(context.containsBean("pmsDispatcher")).isTrue();
    assertThat(context.containsBean("pmsReplyListener")).isTrue();
    assertThat(
            jdbc.queryForObject(
                "select count(*) from information_schema.columns where table_name='commerce_quote' and column_name='order_id'",
                Integer.class))
        .isOne();
    assertThat(
            jdbc.queryForMap(
                "select runtime_mode,processor_account from commerce_database_identity"))
        .containsEntry("runtime_mode", "COMMERCE")
        .containsEntry("processor_account", "acct_profile_test");
    assertThat(jdbc.queryForObject("select count(*) from commerce_owner_reference", Integer.class))
        .isZero();

    var arrival = LocalDate.now(ZoneOffset.UTC).plusDays(8);
    var stay =
        Map.of(
            "providerId",
            UUID.randomUUID(),
            "roomId",
            UUID.randomUUID(),
            "cityCode",
            "JP-TYO",
            "checkInDate",
            arrival.toString(),
            "checkOutDate",
            arrival.plusDays(2).toString(),
            "roomQuantity",
            1,
            "adults",
            2,
            "children",
            0);
    var customer = UUID.randomUUID().toString();
    var origin = "http://127.0.0.1:" + port;
    var http = HttpClient.newHttpClient();
    var refused =
        http.send(
            HttpRequest.newBuilder(URI.create(origin + "/booking-quotes"))
                .timeout(Duration.ofSeconds(10))
                .header("X-Commerce-Gateway", GATEWAY_KEY)
                .header("X-Customer-Id", customer)
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(stay)))
                .build(),
            HttpResponse.BodyHandlers.ofString());
    assertThat(refused.statusCode()).isEqualTo(503);
    assertThat(JSON.readTree(refused.body()).path("code").asString())
        .isEqualTo("SERVICE_UNAVAILABLE");
    assertThat(jdbc.queryForObject("select count(*) from commerce_quote", Integer.class)).isZero();
    verify(stripe, never()).capture(any(), any(), any(), anyLong(), anyInt());

    var demo =
        http.send(
            HttpRequest.newBuilder(URI.create(origin + "/demo/partner"))
                .timeout(Duration.ofSeconds(10))
                .header("X-Commerce-Gateway", GATEWAY_KEY)
                .header("X-Customer-Id", customer)
                .GET()
                .build(),
            HttpResponse.BodyHandlers.ofString());
    assertThat(demo.statusCode()).isEqualTo(404);
  }
}
