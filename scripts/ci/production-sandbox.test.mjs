import assert from "node:assert/strict";
import { spawnSync } from "node:child_process";
import { mkdtempSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { after, test } from "node:test";
import { fileURLToPath } from "node:url";

const root = fileURLToPath(new URL("../../", import.meta.url));
const temporary = mkdtempSync(join(tmpdir(), "roomscanner-prod-sandbox-"));
const envFile = join(temporary, "test.env");
writeFileSync(
  envFile,
  [
    "REGISTRY_PASSWORD=fixture",
    "ROOMSCANNER_VM_PRIVATE_IP=10.0.0.2",
    "ROOMSCANNER_EUREKA_URLS=http://registry.example.invalid/eureka/",
    "ROOMSCANNER_KAFKA_ADVERTISED_HOST=kafka.example.invalid",
    "STRIPE_SECRET_KEY=sk_test_fixture",
    "STRIPE_PUBLISHABLE_KEY=pk_test_fixture",
    "COMMERCE_WEBHOOK_SECRET=whsec_fixture",
    "GATEWAY_COMMERCE_SECRET=fixture-gateway",
    "GATEWAY_REDIS_PASSWORD=fixture-redis",
    "ROOMSCANNER_IDENTITY_ACCESS_KEY=fixture-access",
    "ROOMSCANNER_SANDBOX_EMAILS=" + [0, 1, 2, 3].map((n) => "roomscanner-508-" + String(n).repeat(32) + "@example.invalid").join(","),
    "ROOMSCANNER_IDENTITY_REDIS_HOST=10.0.0.2",
    "COMMERCE_CHECKOUT_ENABLED=false",
    "ROOMSCANNER_SANDBOX_COMMERCE_JDBC_URL=jdbc:postgresql://10.0.0.2:5432/commerce_sandbox",
    "ROOMSCANNER_SANDBOX_COMMERCE_DB_PASSWORD=fixture-commerce-db",
    "ROOMSCANNER_SANDBOX_IDENTITY_DB_PASSWORD=fixture-identity-db",
    "ROOMSCANNER_SANDBOX_DIRECTORY_JDBC_URL=jdbc:postgresql://10.0.0.3:5432/identity_sandbox",
    "ROOMSCANNER_SANDBOX_SHARD_A_JDBC_URL=jdbc:postgresql://10.0.0.2:5432/identity_sandbox_a",
    "ROOMSCANNER_SANDBOX_SHARD_B_JDBC_URL=jdbc:postgresql://10.0.0.3:5432/identity_sandbox_b",
  ].join("\n") + "\n",
);
after(() => rmSync(temporary, { recursive: true, force: true }));

function render(sandbox) {
  const files = ["compose.dev.yml", "compose.deploy.yml", "compose.vm.yml"];
  if (sandbox) files.push("compose.production-sandbox.yml");
  const args = [
    "compose",
    "--project-name",
    "roomscanner-customer-deploy",
    "--env-file",
    envFile,
    ...files.flatMap((file) => ["-f", "infra/" + file]),
    "config",
    "--format",
    "json",
  ];
  const result = spawnSync("docker", args, { cwd: root, encoding: "utf8" });
  assert.equal(result.status, 0, result.stderr);
  return JSON.parse(result.stdout);
}

test("Production defaults keep payment and sandbox mail off", () => {
  const { services, networks } = render(false);
  assert.equal(
    services["commerce-service"].environment.COMMERCE_RELAY_ENABLED,
    "false",
  );
  assert.equal(
    services["commerce-service"].environment.SPRING_PROFILES_ACTIVE,
    "local",
  );
  assert.equal(
    services["api-gateway"].environment.SPRING_PROFILES_ACTIVE,
    undefined,
  );
  assert.equal(networks["rs508-prod-mail"], undefined);
});

test("The opt-in confines Stripe credentials and the private mail network", () => {
  const { services, networks } = render(true);
  const commerce = services["commerce-service"];
  const gateway = services["api-gateway"];
  const identity = services["identity-service"];
  assert.equal(commerce.environment.SPRING_PROFILES_ACTIVE, "local,commerce");
  assert.equal(commerce.environment.STRIPE_SECRET_KEY, "sk_test_fixture");
  assert.equal(commerce.environment.COMMERCE_WEBHOOK_SECRET, "whsec_fixture");
  assert.equal(commerce.environment.COMMERCE_PROVIDER_KAFKA_ENABLED, "false");
  assert.equal(commerce.environment.COMMERCE_PMS_KAFKA_ENABLED, "false");
  assert.equal(commerce.networks["rs508-stripe"].ipv4_address, "172.31.252.2");
  assert.equal(networks["rs508-stripe"].external, true);
  assert.equal(networks["rs508-stripe"].name, "roomscanner-prod-stripe");
  assert.equal(commerce.environment.COMMERCE_CHECKOUT_ENABLED, "false");
  assert.equal(commerce.environment.COMMERCE_PREMIUM_CHECKOUT_ORIGIN, "");
  assert.equal(commerce.environment.SPRING_DATASOURCE_USERNAME, "commerce_sandbox");
  assert.equal(identity.environment["roomscanner.identity.directory.username"], "identity_sandbox");
  assert.equal(identity.environment["roomscanner.identity.sandbox-emails"].split(",").length, 4);
  assert.equal(identity.environment["roomscanner.identity.sso.enabled"], "false");
  assert.equal(commerce.environment.ROOMSCANNER_SANDBOX_EMAILS, undefined);
  assert.equal(gateway.environment.SPRING_PROFILES_ACTIVE, "commerce");
  assert.equal(gateway.environment.STRIPE_SECRET_KEY, undefined);
  assert.equal(
    identity.environment["roomscanner.identity.sandbox-only"],
    "true",
  );
  assert.equal(
    identity.environment["roomscanner.identity.mail.enabled"],
    "false",
  );
  assert.equal(
    identity.networks["rs508-prod-mail"].ipv4_address,
    "172.31.251.2",
  );
  assert.equal(networks["rs508-prod-mail"].internal, true);
  assert.equal(
    identity.volumes.find((v) => v.target === "/etc/roomscanner/mail/ca.p12")
      .read_only,
    true,
  );
  for (const [name, service] of Object.entries(services)) {
    if (name !== "identity-service")
      assert.equal(service.networks?.["rs508-prod-mail"], undefined);
    if (name !== "commerce-service")
      assert.equal(service.environment?.STRIPE_SECRET_KEY, undefined);
  }
  const routes = readFileSync(
    join(root, "infra/api-gateway/src/main/resources/application-commerce.yml"),
    "utf8",
  );
  assert.match(
    routes,
    /Path=\/api\/webhooks\/payments\/stripe\s*\n\s*- Method=POST/,
  );
});


test("Production application readiness networks stay named vm-link and edge in both modes", () => {
  const app = ["identity-service", "discovery-service", "commerce-service",
    "event-service", "notification-service", "review-service", "api-gateway", "service-registry"];
  for (const sandbox of [false, true]) {
    const { services, networks } = render(sandbox);
    for (const component of app) {
      assert.ok(Object.hasOwn(services[component].networks, "vm-link"), component);
    }
    assert.ok(Object.hasOwn(services.web.networks, "edge"));
    assert.equal(networks["vm-link"].name, "roomscanner-customer-deploy_vm-link");
    assert.equal(networks.edge.name, "roomscanner-customer-deploy_edge");
  }
});
