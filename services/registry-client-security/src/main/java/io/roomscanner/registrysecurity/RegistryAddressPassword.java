package io.roomscanner.registrysecurity;

import java.net.URI;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;

/**
 * Accepts the old registry address, which holds the password, until every server has the new
 * settings.
 *
 * <p>It runs before anything reads or logs the address. The other classes only ever see an address
 * without a login. Remove this class with #477.
 */
public class RegistryAddressPassword implements EnvironmentPostProcessor {
  private static final String ADDRESS = "eureka.client.service-url.defaultZone";
  private static final String USER = "registry:";

  @Override
  public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication app) {
    if (!environment.getProperty("eureka.client.enabled", Boolean.class, false)) return;
    Map<String, Object> settings;
    try {
      settings = withoutLogin(environment);
    } catch (IllegalArgumentException unclear) {
      // The cause would repeat the address.
      throw new IllegalStateException(
          "The registry address holds a login that cannot be used safely."
              + " Use an address without a login and set EUREKA_AUTH_PASSWORD.");
    }
    if (!settings.isEmpty())
      environment
          .getPropertySources()
          .addFirst(new MapPropertySource("registryAddressWithoutLogin", settings));
  }

  private static Map<String, Object> withoutLogin(ConfigurableEnvironment environment) {
    var address = environment.getProperty(ADDRESS, "");
    if (!address.contains("@")) return Map.of();
    var logins = new HashSet<String>();
    var clean =
        Arrays.stream(address.split(",", -1))
            .map(String::strip)
            .map(
                url -> {
                  var uri = URI.create(url);
                  logins.add(String.valueOf(uri.getUserInfo()));
                  var bare = url.replaceFirst("//[^/@]*@", "//");
                  RegistryAuthAutoConfiguration.Origin.configured(bare);
                  return bare;
                })
            .collect(Collectors.joining(","));
    var login = logins.iterator().next();
    var password = login.startsWith(USER) ? login.substring(USER.length()) : "";
    var separate =
        environment.getProperty(
            "eureka.auth.password", environment.getProperty("EUREKA_AUTH_PASSWORD", ""));
    if (logins.size() != 1
        || password.isEmpty()
        || !(separate.isEmpty() || separate.equals(password))) throw new IllegalArgumentException();
    return Map.of(ADDRESS, clean, "EUREKA_DEFAULT_ZONE", clean, "eureka.auth.password", password);
  }
}
