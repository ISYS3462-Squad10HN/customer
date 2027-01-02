package io.roomscanner.customer.event.adapters.in.http;

import io.roomscanner.customer.event.adapters.out.markets.RegisteredMarketDirectory;
import io.roomscanner.customer.event.adapters.out.postgres.JdbcEventStore;
import io.roomscanner.customer.event.application.EventAdministration;
import io.roomscanner.customer.event.application.EventAdministration.MarketDirectory;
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
@ConditionalOnProperty(name = "roomscanner.event.admin-http.enabled", havingValue = "true")
class EventAdminConfiguration {
  @Bean
  EventAdministration eventAdministration(DataSource dataSource, MarketDirectory markets) {
    var transactions = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
    var store = new JdbcEventStore(JdbcClient.create(dataSource), transactions);
    MarketDirectory writable =
        (city, country, code) ->
            markets
                .resolve(city, country, code)
                .filter(RegisteredMarketDirectory::supportsSuggestions);
    return new EventAdministration(store, writable, UUID::randomUUID, Clock.systemUTC());
  }
}
