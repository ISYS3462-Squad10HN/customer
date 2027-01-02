package io.roomscanner.customer.discovery.adapters.in.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.roomscanner.customer.discovery.application.SearchProviders;
import io.roomscanner.customer.discovery.application.SharedCatalogue;
import java.math.BigDecimal;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.core.task.support.TaskExecutorAdapter;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.util.LinkedMultiValueMap;

class ProviderSearchControllerTest {
  private final SearchProviders.Catalogue local = mock(SearchProviders.Catalogue.class);
  private final SharedCatalogue.Gateway shared = mock(SharedCatalogue.Gateway.class);

  @Test
  void resolvesLocalExactSearchByNameWithoutTouchingPms() throws Exception {
    when(local.findExact(any())).thenReturn(new SearchProviders.Page(List.of(), null));

    assertThat(search("tokyo", "JP").getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(search("Seoul", "KR").getStatusCode()).isEqualTo(HttpStatus.OK);
    assertInvalidLocation(search("Seoul", "JP"));
    verify(local)
        .findExact(
            argThat(
                query ->
                    "JP-TYO".equals(query.cityCode())
                        && "Tokyo".equals(query.city())
                        && "opaque".equals(query.cursor())
                        && Integer.valueOf(2).equals(query.stay().adults())));
    verify(local).findExact(argThat(query -> "KR-SEL".equals(query.cityCode())));
    verify(shared, never()).cities(any());
  }

  @Test
  void resolvesSharedSearchOnceWithinTheRequestedCountry() throws Exception {
    when(shared.cities(SharedCatalogue.REQUESTER))
        .thenReturn(
            List.of(
                new SharedCatalogue.Market("VN-HAN", "Hanoi", "SQUAD-9"),
                new SharedCatalogue.Market("FR-PAR", "Paris", "SQUAD-4")));
    var paris =
        new SearchProviders.Match(
            "01a1f640-bc00-7cf6-bcad-121d5cd73070",
            "Paris Hotel",
            SearchProviders.Category.HOTEL,
            "Paris",
            "FR",
            "FR-PAR",
            Set.of(SearchProviders.RoomType.DOUBLE_BED),
            Set.of(),
            SearchProviders.StockBasis.CATALOGUE,
            2,
            new BigDecimal("55.10"));
    when(shared.search(any(), any(), any()))
        .thenReturn(
            new SharedCatalogue.Batch<>(
                List.of(new SharedCatalogue.Owned<>("SQUAD-4", paris)), null))
        .thenReturn(new SharedCatalogue.Batch<>(List.of(), null));

    var response = search("paris", "FR");
    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
    var result = ((ProviderSearchController.SearchPage) response.getBody()).items().getFirst();
    assertThat(result.providerId()).isEqualTo(paris.id());
    assertThat(result.cityCode()).isEqualTo("FR-PAR");
    assertThat(result.sourceSquadId()).isEqualTo("SQUAD-4");
    assertThat(search("hanoi", "VN").getStatusCode()).isEqualTo(HttpStatus.OK);
    verify(shared)
        .search(
            eq(SharedCatalogue.REQUESTER),
            eq(SharedCatalogue.Mode.ALL),
            argThat(
                query ->
                    "FR-PAR".equals(query.cityCode())
                        && "Paris".equals(query.city())
                        && "opaque".equals(query.cursor())
                        && query.stay().adults() == null));
    verify(shared, times(2)).cities(SharedCatalogue.REQUESTER);
    verify(local, never()).findExact(any());
  }

  @Test
  void ambiguousAndUnknownSharedMarketsReturn400ButDirectoryTimeoutReturns503() throws Exception {
    when(shared.cities(SharedCatalogue.REQUESTER))
        .thenReturn(
            List.of(
                new SharedCatalogue.Market("FR-PAR", "Paris", "SQUAD-4"),
                new SharedCatalogue.Market("FR-PAS", "Paris", "SQUAD-4")));
    assertInvalidLocation(search("Paris", "FR"));
    when(shared.cities(SharedCatalogue.REQUESTER)).thenReturn(List.of());
    assertInvalidLocation(search("Paris", "FR"));
    when(shared.cities(SharedCatalogue.REQUESTER)).thenThrow(new TimeoutException());
    assertThat(search("Paris", "FR").getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
    verify(shared, never()).search(any(), any(), any());
    verify(local, never()).findExact(any());
  }

  private ResponseEntity<?> search(String city, String country) {
    var beans = new DefaultListableBeanFactory();
    beans.registerSingleton("local", local);
    beans.registerSingleton("shared", shared);
    var executor = new TaskExecutorAdapter(Runnable::run);
    var controller =
        new ProviderSearchController(
            beans.getBeanProvider(SearchProviders.Catalogue.class),
            beans.getBeanProvider(SharedCatalogue.Gateway.class),
            beans.getBeanProvider(SearchProviders.FullText.class),
            executor,
            executor,
            true,
            false);
    var params = new LinkedMultiValueMap<String, String>();
    params.add("city", city);
    params.add("country", country);
    params.add("cursor", "opaque");
    params.add("adults", "2");
    return (ResponseEntity<?>) controller.search(params).getResult();
  }

  private static void assertInvalidLocation(ResponseEntity<?> response) {
    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    assertThat(response.getBody())
        .isInstanceOfSatisfying(
            ProviderSearchController.ApiError.class,
            error ->
                assertThat(error.details())
                    .containsExactly(
                        new ProviderSearchController.Detail("cityCode", "ERR_INVALID_LOCATION")));
  }

  @Test
  void saturatedExecutorReturnsRetryableUnavailable() {
    var beans = new DefaultListableBeanFactory();
    var executor = mock(AsyncTaskExecutor.class);
    when(executor.submit(any(Runnable.class))).thenThrow(new TaskRejectedException("busy"));
    var controller =
        new ProviderSearchController(
            beans.getBeanProvider(SearchProviders.Catalogue.class),
            beans.getBeanProvider(SharedCatalogue.Gateway.class),
            beans.getBeanProvider(SearchProviders.FullText.class),
            executor,
            mock(AsyncTaskExecutor.class),
            false,
            false);

    var response = (ResponseEntity<?>) controller.search(new LinkedMultiValueMap<>()).getResult();
    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
    assertThat(response.getHeaders().getCacheControl()).isEqualTo("no-store");
    assertThat(response.getBody())
        .isInstanceOfSatisfying(
            ProviderSearchController.ApiError.class,
            error -> {
              assertThat(error.code()).isEqualTo("SEARCH_UNAVAILABLE");
              assertThat(error.traceId()).isNotBlank();
            });
  }
}
