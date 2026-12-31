package io.roomscanner.registrysecurity;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.net.URI;
import java.util.Set;
import org.apache.hc.client5.http.config.RequestConfig;
import org.junit.jupiter.api.Test;
import org.springframework.cloud.netflix.eureka.http.EurekaClientHttpRequestFactorySupplier;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpRequest;
import org.springframework.http.client.ClientHttpRequestExecution;
import org.springframework.http.client.ClientHttpResponse;

class RegistryAuthAutoConfigurationTest {
  @Test
  void refusesInvalidOrCredentialBearingOriginsWithoutEchoingInput() {
    var configuration = new RegistryAuthAutoConfiguration();
    var factory = mock(EurekaClientHttpRequestFactorySupplier.class);
    for (var raw :
        new String[] {
          "http://registry:synthetic%40@host/eureka/",
          "https://host/eureka/?fake=synthetic",
          "https://host/eureka/#synthetic",
          "https://host/eureka/../synthetic",
          "ftp://host/eureka/",
          "https://bad host/eureka/"
        }) {
      var failure =
          assertThrows(
              IllegalArgumentException.class,
              () -> configuration.scopedRegistryTransport(raw, "unused", factory));
      assertEquals(
          "Configure a credential-free Eureka URL ending in /eureka/", failure.getMessage());
      assertNull(failure.getCause());
    }
  }

  @Test
  void sendsHeaderOnlyToConfiguredOriginAndPath() throws Exception {
    var origin =
        RegistryAuthAutoConfiguration.Origin.configured("https://Registry.Example/eureka/");
    var execution = mock(ClientHttpRequestExecution.class);
    var interceptor =
        RegistryAuthAutoConfiguration.scopedInterceptor(Set.of(origin), "Basic synthetic");
    var body = new byte[0];
    for (var raw :
        new String[] {
          "http://registry.example/eureka/apps",
          "https://registry.example:444/eureka/apps",
          "https://other.example/eureka/apps",
          "https://x@registry.example/eureka/apps",
          "https://registry.example/private",
          "https://registry.example/eureka/../private",
          "https://registry.example/eureka/%2e%2e/private",
          "https://registry.example/eureka/%252e",
          "https://registry.example/eureka/%2Fprivate",
          "https://registry.example/eureka/%5cprivate"
        }) {
      var request = request(raw);
      assertThrows(
          java.io.IOException.class, () -> interceptor.intercept(request, body, execution));
      assertNull(request.getHeaders().getFirst(HttpHeaders.AUTHORIZATION));
    }
    verifyNoInteractions(execution);
    var allowed = request("https://registry.example:443/eureka/apps/delta?regions=zone");
    var response = mock(ClientHttpResponse.class);
    when(execution.execute(allowed, body)).thenReturn(response);
    assertSame(response, interceptor.intercept(allowed, body, execution));
    assertEquals("Basic synthetic", allowed.getHeaders().getFirst(HttpHeaders.AUTHORIZATION));
    var anonymous = request("https://registry.example/eureka/apps");
    RegistryAuthAutoConfiguration.scopedInterceptor(Set.of(origin), null)
        .intercept(anonymous, body, execution);
    assertNull(anonymous.getHeaders().getFirst(HttpHeaders.AUTHORIZATION));
  }

  @Test
  void keepsRedirectsOffAndPreservesFactoryConstruction() {
    var configuration = new RegistryAuthAutoConfiguration();
    var request = RequestConfig.custom();
    configuration.registryRedirectPolicy().customize(request);
    assertFalse(request.build().isRedirectsEnabled());
    var factory = mock(EurekaClientHttpRequestFactorySupplier.class);
    var configured =
        configuration.scopedRegistryTransport(
            "http://registry/eureka/,https://registry2/eureka/", "synthetic", factory);
    var anonymous = configuration.scopedRegistryTransport("http://registry/eureka/", "", factory);
    assertNotNull(configured.newTransportClientFactory(null, java.util.List.of(), null));
    var transport = anonymous.newTransportClientFactory(null, java.util.List.of(), null);
    assertNotNull(transport);
    transport.shutdown();
  }

  private static HttpRequest request(String raw) {
    var request = mock(HttpRequest.class);
    when(request.getURI()).thenReturn(URI.create(raw));
    when(request.getHeaders()).thenReturn(new HttpHeaders());
    return request;
  }
}
