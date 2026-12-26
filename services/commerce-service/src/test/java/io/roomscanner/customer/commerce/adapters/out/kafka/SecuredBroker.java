package io.roomscanner.customer.commerce.adapters.out.kafka;

import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.admin.ScramCredentialInfo;
import org.apache.kafka.clients.admin.ScramMechanism;
import org.apache.kafka.clients.admin.UserScramCredentialUpsertion;
import org.apache.kafka.common.acl.AccessControlEntry;
import org.apache.kafka.common.acl.AclBinding;
import org.apache.kafka.common.acl.AclOperation;
import org.apache.kafka.common.acl.AclPermissionType;
import org.apache.kafka.common.resource.PatternType;
import org.apache.kafka.common.resource.ResourcePattern;
import org.apache.kafka.common.resource.ResourceType;

/** The throwaway broker the partner checks run against, with TLS, SCRAM and ACLs on. */
final class SecuredBroker {
  private SecuredBroker() {}

  static String env(String name) {
    return Objects.requireNonNull(System.getenv(name), name);
  }

  static Map<String, Object> client(String mechanism, String user, String password) {
    String module = mechanism.equals("PLAIN") ? "plain.PlainLoginModule" : "scram.ScramLoginModule";
    return Map.of(
        "bootstrap.servers",
        env("KAFKA_BOOTSTRAP"),
        "security.protocol",
        "SASL_SSL",
        "ssl.truststore.type",
        "PEM",
        "ssl.truststore.location",
        env("KAFKA_CA"),
        "sasl.mechanism",
        mechanism,
        "sasl.jaas.config",
        "org.apache.kafka.common.security.%s required username=\"%s\" password=\"%s\";"
            .formatted(module, user, password));
  }

  /** What a partner does on its own side: its login, the topics it creates and its permissions. */
  static void provision(String partner, String password, List<String> topics, String prefix)
      throws Exception {
    try (var admin = Admin.create(client("PLAIN", "admin", env("DATA_ADMIN_PASSWORD")))) {
      admin
          .alterUserScramCredentials(
              List.of(
                  new UserScramCredentialUpsertion(
                      partner,
                      new ScramCredentialInfo(ScramMechanism.SCRAM_SHA_512, 8192),
                      password)))
          .all()
          .get();
      var existing = admin.listTopics().names().get();
      admin
          .createTopics(
              topics.stream()
                  .filter(topic -> !existing.contains(topic))
                  .map(topic -> new NewTopic(topic, 3, (short) 1))
                  .toList())
          .all()
          .get();
      admin
          .createAcls(
              List.of(
                  allow(partner, ResourceType.TOPIC, prefix, AclOperation.READ),
                  allow(partner, ResourceType.TOPIC, prefix, AclOperation.WRITE),
                  allow(partner, ResourceType.GROUP, partner, AclOperation.READ)))
          .all()
          .get();
    }
    awaitPermissions(partner, password, topics);
  }

  /** The broker applies new permissions a moment after it accepts them. */
  private static void awaitPermissions(String partner, String password, List<String> topics)
      throws Exception {
    try (var login = Admin.create(client("SCRAM-SHA-512", partner, password))) {
      long end = System.nanoTime() + Duration.ofSeconds(30).toNanos();
      while (!login.listTopics().names().get().containsAll(topics)) {
        if (System.nanoTime() > end) throw new AssertionError(partner + " cannot see its topics");
        Thread.sleep(50);
      }
    }
  }

  private static AclBinding allow(
      String partner, ResourceType type, String prefix, AclOperation operation) {
    return new AclBinding(
        new ResourcePattern(type, prefix, PatternType.PREFIXED),
        new AccessControlEntry("User:" + partner, "*", operation, AclPermissionType.ALLOW));
  }

  static Map<String, Object> with(Map<String, Object> base, Map<String, Object> extra) {
    var all = new HashMap<>(base);
    all.putAll(extra);
    return all;
  }

  static void await(String what, BooleanSupplier condition) throws InterruptedException {
    long end = System.nanoTime() + Duration.ofSeconds(30).toNanos();
    while (!condition.getAsBoolean()) {
      if (System.nanoTime() > end) throw new AssertionError("Timed out waiting for " + what);
      Thread.sleep(50);
    }
  }
}
