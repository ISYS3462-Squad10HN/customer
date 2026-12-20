package io.roomscanner.customer.commerce;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/** Hexagonal rule from the C4: the core depends on ports, never on adapters. */
class LayerRulesTest {
  private static final String PACKAGE = "io.roomscanner.customer.commerce.";
  private static final Path ROOT = Path.of("src/main/java/io/roomscanner/customer/commerce");

  /** A missing folder fails loudly: renaming a layer must not silently switch a rule off. */
  private static Stream<Path> javaFiles(String layer) throws IOException {
    var dir = ROOT.resolve(layer);
    assertThat(dir).isDirectory();
    return Files.walk(dir).filter(file -> file.toString().endsWith(".java"));
  }

  @Test
  void applicationAndDomainNeverImportAdapters() throws IOException {
    try (Stream<Path> files = Stream.concat(javaFiles("application"), javaFiles("domain"))) {
      var offenders =
          files
              .filter(LayerRulesTest::importsAdapters)
              .map(Path::getFileName)
              .toList();
      assertThat(offenders).isEmpty();
    }
  }

  @Test
  void inboundAdaptersReachOutboundOnesOnlyThroughPorts() throws IOException {
    try (Stream<Path> files = javaFiles("adapters/in")) {
      assertThat(files.filter(file -> read(file).contains(PACKAGE + "adapters.out.")).map(Path::getFileName))
          .isEmpty();
    }
  }

  @Test
  void domainHasNoFrameworkImports() throws IOException {
    try (Stream<Path> files = javaFiles("domain")) {
      assertThat(files.filter(LayerRulesTest::importsSpring))
          .isEmpty();
    }
  }

  private static boolean importsAdapters(Path file) {
    return read(file).contains(PACKAGE + "adapters.");
  }

  private static boolean importsSpring(Path file) {
    return read(file).contains("org.springframework.");
  }

  private static String read(Path file) {
    try {
      return Files.readString(file);
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
  }
}
