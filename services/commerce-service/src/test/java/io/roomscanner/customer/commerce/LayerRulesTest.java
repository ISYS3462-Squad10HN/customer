package io.roomscanner.customer.commerce;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/** Hexagonal rule from the C4: the core depends on ports, never on adapters. */
class LayerRulesTest {
  private static final Path ROOT = Path.of("src/main/java/io/roomscanner/customer/commerce");

  @Test
  void applicationAndDomainNeverImportAdapters() throws IOException {
    try (Stream<Path> files =
        Stream.concat(
            Files.walk(ROOT.resolve("application")), Files.walk(ROOT.resolve("domain")))) {
      var offenders =
          files
              .filter(file -> file.toString().endsWith(".java"))
              .filter(LayerRulesTest::importsAdapters)
              .map(Path::getFileName)
              .toList();
      assertThat(offenders).isEmpty();
    }
  }

  @Test
  void domainHasNoFrameworkImports() throws IOException {
    try (Stream<Path> files = Files.walk(ROOT.resolve("domain"))) {
      assertThat(
              files
                  .filter(file -> file.toString().endsWith(".java"))
                  .filter(LayerRulesTest::importsSpring))
          .isEmpty();
    }
  }

  private static boolean importsAdapters(Path file) {
    return read(file).contains("import io.roomscanner.customer.commerce.adapters.");
  }

  private static boolean importsSpring(Path file) {
    return read(file).contains("import org.springframework.");
  }

  private static String read(Path file) {
    try {
      return Files.readString(file);
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
  }
}
