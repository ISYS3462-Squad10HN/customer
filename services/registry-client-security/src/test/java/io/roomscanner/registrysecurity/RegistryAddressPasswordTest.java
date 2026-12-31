package io.roomscanner.registrysecurity;

import static org.junit.jupiter.api.Assertions.*;

import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;

class RegistryAddressPasswordTest {
  private static final String ADDRESS = "eureka.client.service-url.defaultZone";
  private static final String PASSWORD = "eureka.auth.password";

  /** The settings as the services read them: application.yml points at two variables. */
  private static StandardEnvironment environment(String address, String password, String enabled) {
    var settings = new HashMap<String, Object>();
    settings.put(ADDRESS, "${EUREKA_DEFAULT_ZONE}");
    settings.put("eureka.client.enabled", enabled);
    settings.put("EUREKA_DEFAULT_ZONE", address);
    if (password != null) settings.put("EUREKA_AUTH_PASSWORD", password);
    var environment = new StandardEnvironment();
    environment.getPropertySources().addFirst(new MapPropertySource("test", settings));
    return environment;
  }

  private static StandardEnvironment processed(String address, String password) {
    var environment = environment(address, password, "true");
    new RegistryAddressPassword().postProcessEnvironment(environment, new SpringApplication());
    return environment;
  }

  @Test
  void takesThePasswordOutOfAnOldAddress() {
    for (var password : new String[] {null, "", "a%b:c@d"}) {
      var environment =
          processed(
              "http://registry:a%25b%3Ac%40d@one:8761/eureka/, https://registry:a%25b%3Ac%40d@two/eureka/",
              password);
      assertEquals("http://one:8761/eureka/,https://two/eureka/", environment.getProperty(ADDRESS));
      assertEquals(
          "http://one:8761/eureka/,https://two/eureka/",
          environment.getProperty("EUREKA_DEFAULT_ZONE"));
      assertEquals("a%b:c@d", environment.getProperty(PASSWORD));
    }
  }

  @Test
  void leavesANewAddressAndADisabledRegistryAlone() {
    var current = processed("http://one:8761/eureka/", "separate");
    assertEquals("http://one:8761/eureka/", current.getProperty(ADDRESS));
    assertNull(current.getProperty(PASSWORD));

    var old = "http://registry:synthetic@one/eureka/";
    var disabled = environment(old, null, "false");
    new RegistryAddressPassword().postProcessEnvironment(disabled, new SpringApplication());
    assertEquals(old, disabled.getProperty(ADDRESS));
    var empty = new StandardEnvironment();
    empty
        .getPropertySources()
        .addFirst(new MapPropertySource("test", Map.of("eureka.client.enabled", "true")));
    new RegistryAddressPassword().postProcessEnvironment(empty, new SpringApplication());
    assertNull(empty.getProperty(ADDRESS));
  }

  @Test
  void refusesAnUnclearAddressWithoutRepeatingIt() {
    for (var address :
        new String[] {
          "http://registry:synthetic@one/eureka/,http://registry:synthetic2@two/eureka/",
          "http://registry:synthetic@one/eureka/,http://two/eureka/",
          "http://someone:synthetic@one/eureka/",
          "http://registry:@one/eureka/",
          "http://registry@one/eureka/",
          "http://registry:synthetic%zz@one/eureka/",
          "http://registry:synthe tic@one/eureka/",
          "http://registry:synthe/tic@one/eureka/",
          "http://registry:${synthetic}@one/eureka/",
          "http://registry:synthetic@one/eureka/?synthetic",
          "http://registry:synthetic@one/other/"
        }) refuses(address, null);
    refuses("http://registry:synthetic@one/eureka/", "synthetic-other");
  }

  private static void refuses(String address, String password) {
    var failure = assertThrows(IllegalStateException.class, () -> processed(address, password));
    assertEquals(
        "The registry address holds a login that cannot be used safely."
            + " Use an address without a login and set EUREKA_AUTH_PASSWORD.",
        failure.getMessage());
    assertNull(failure.getCause());
  }

  @Test
  void runsWheneverAServiceStarts() {
    var application = new SpringApplication(Object.class);
    application.setWebApplicationType(WebApplicationType.NONE);
    try (var context =
        application.run(
            "--eureka.client.enabled=true",
            "--" + ADDRESS + "=http://registry:synthetic@one/eureka/")) {
      assertEquals("http://one/eureka/", context.getEnvironment().getProperty(ADDRESS));
    }
  }
}
