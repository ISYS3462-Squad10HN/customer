package io.roomscanner.registrysecurity;

import com.netflix.appinfo.InstanceInfo;
import com.netflix.discovery.EurekaClientConfig;
import com.netflix.discovery.shared.transport.TransportClientFactory;
import com.netflix.discovery.shared.transport.jersey.TransportClientFactories;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collection;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.SSLContext;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.cloud.netflix.eureka.EurekaClientAutoConfiguration;
import org.springframework.cloud.netflix.eureka.http.EurekaClientHttpRequestFactorySupplier;
import org.springframework.cloud.netflix.eureka.http.RestClientTransportClientFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.http.HttpHeaders;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.web.client.RestClient;

@AutoConfiguration(before = EurekaClientAutoConfiguration.class)
@ConditionalOnProperty(name = "eureka.client.enabled", havingValue = "true")
public class RegistryAuthAutoConfiguration {
  @Bean
  TransportClientFactories<Void> scopedRegistryTransport(
      @Value("${eureka.client.service-url.defaultZone:http://127.0.0.1:8761/eureka/}") String urls,
      @Value("${eureka.auth.password:${EUREKA_AUTH_PASSWORD:}}") String password,
      EurekaClientHttpRequestFactorySupplier requestFactory) {
    Set<Origin> origins =
        Arrays.stream(urls.split(",", -1))
            .map(Origin::configured)
            .collect(Collectors.toUnmodifiableSet());
    String header =
        password.isEmpty()
            ? null
            : "Basic " + HttpHeaders.encodeBasicAuth("registry", password, StandardCharsets.UTF_8);
    return new TransportClientFactories<>() {
      @Override
      public TransportClientFactory newTransportClientFactory(
          EurekaClientConfig config, Collection<Void> filters, InstanceInfo instance) {
        return newTransportClientFactory(
            config, filters, instance, Optional.empty(), Optional.empty());
      }

      @Override
      public TransportClientFactory newTransportClientFactory(
          EurekaClientConfig config,
          Collection<Void> filters,
          InstanceInfo instance,
          Optional<SSLContext> tls,
          Optional<HostnameVerifier> verifier) {
        return new RestClientTransportClientFactory(
            tls,
            verifier,
            requestFactory,
            () -> RestClient.builder().requestInterceptor(scopedInterceptor(origins, header)));
      }
    };
  }

  @Bean
  EurekaClientHttpRequestFactorySupplier.RequestConfigCustomizer registryRedirectPolicy() {
    return builder -> builder.setRedirectsEnabled(false);
  }

  static ClientHttpRequestInterceptor scopedInterceptor(Set<Origin> origins, String header) {
    return (request, body, execution) -> {
      URI uri = request.getURI();
      String path = uri.getRawPath();
      if (!origins.contains(Origin.from(uri))
          || uri.getRawUserInfo() != null
          || path == null
          || !path.startsWith("/eureka/")
          || !path.equals(uri.normalize().getRawPath())
          || path.toLowerCase(Locale.ROOT).matches(".*%(?:2e|2f|5c|25).*"))
        throw new IOException("Registry transport refused an unapproved destination");
      if (header != null) request.getHeaders().set(HttpHeaders.AUTHORIZATION, header);
      return execution.execute(request, body);
    };
  }

  record Origin(String scheme, String host, int port) {
    static Origin configured(String raw) {
      try {
        URI uri = URI.create(raw.strip());
        if (uri.getRawUserInfo() != null
            || uri.getRawQuery() != null
            || uri.getRawFragment() != null
            || !"/eureka/".equals(uri.getRawPath())) throw new IllegalArgumentException();
        return from(uri);
      } catch (RuntimeException invalid) {
        throw new IllegalArgumentException(
            "Configure a credential-free Eureka URL ending in /eureka/");
      }
    }

    static Origin from(URI uri) {
      String scheme = uri.getScheme();
      String host = uri.getHost();
      if (host == null || (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme)))
        throw new IllegalArgumentException("Invalid registry origin");
      return new Origin(
          scheme.toLowerCase(Locale.ROOT),
          host.toLowerCase(Locale.ROOT),
          uri.getPort() < 0 ? ("https".equalsIgnoreCase(scheme) ? 443 : 80) : uri.getPort());
    }
  }
}
