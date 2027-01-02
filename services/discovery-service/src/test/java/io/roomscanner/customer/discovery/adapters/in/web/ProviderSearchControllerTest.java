package io.roomscanner.customer.discovery.adapters.in.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.roomscanner.customer.discovery.application.SearchProviders;
import io.roomscanner.customer.discovery.application.SharedCatalogue;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.util.LinkedMultiValueMap;

class ProviderSearchControllerTest {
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
