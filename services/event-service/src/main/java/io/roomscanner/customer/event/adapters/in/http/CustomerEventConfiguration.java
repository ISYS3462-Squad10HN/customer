package io.roomscanner.customer.event.adapters.in.http;

import io.roomscanner.customer.event.adapters.out.postgres.JdbcEventFavouriteStore;
import io.roomscanner.customer.event.adapters.out.postgres.JdbcEventStore;
import io.roomscanner.customer.event.application.EventAdministration.MarketDirectory;
import io.roomscanner.customer.event.application.EventCatalogue;
import io.roomscanner.customer.event.application.EventFavouriteService;
import io.roomscanner.customer.event.application.EventFavouriteService.EntitlementUnavailable;
import io.roomscanner.customer.event.application.EventFavouriteService.PremiumEntitlements;
import java.time.Clock;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "roomscanner.event.customer-http.enabled", havingValue = "true")
class CustomerEventConfiguration {
  /** Without the link to Commerce nobody's Premium is certain, so protected requests get a 503. */
  @Bean
  @ConditionalOnProperty(
      name = "roomscanner.event.entitlements.enabled",
      havingValue = "false",
      matchIfMissing = true)
  PremiumEntitlements premiumUnavailable() {
    return customerId -> {
      throw new EntitlementUnavailable();
    };
  }

  @Bean
  EventFavouriteService eventFavourites(DataSource dataSource, PremiumEntitlements entitlements) {
    var store =
        new JdbcEventFavouriteStore(
            JdbcClient.create(dataSource),
            new TransactionTemplate(new DataSourceTransactionManager(dataSource)));
    return new EventFavouriteService(store, entitlements, UUID::randomUUID, Clock.systemUTC());
  }

  @Bean
  EventCatalogue eventCatalogue(
      DataSource dataSource, MarketDirectory markets, EventFavouriteService favourites) {
    var store =
        new JdbcEventStore(
            JdbcClient.create(dataSource),
            new TransactionTemplate(new DataSourceTransactionManager(dataSource)));
    return new EventCatalogue(store, markets, favourites);
  }
}
