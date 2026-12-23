# Infrastructure

## Inputs

- Reference: [architecture and contracts](../architecture/CONTEXT.md), [local usage](../BOOTSTRAP.md), and the [five-VM layout](five-vm-layout.md).
- Working: service or exchange, deployment boundary and required dependencies.

## Process

1. Use [API gateway](api-gateway/CONTEXT.md) and [Eureka](service-registry/CONTEXT.md) for their respective responsibilities.
2. Keep local development in compose.dev.yml and its images under docker. Keep real partner credentials and configuration outside versioned files.
3. Verify process readiness, Eureka registration and the data boundaries before running the performance profile.

## Local data ownership

Identity, discovery, commerce, event and review each receive an independent PostgreSQL database and role, a Kafka principal with topic and consumer-group ACLs, and a dedicated password-protected Redis instance. PostgreSQL and Kafka use one server or broker each for the local stack. The Kafka seed topics use roomscanner.cp.SERVICE.local and the application consumer groups use the matching prefix.

Redis instances have one of two roles, capped by `ROOMSCANNER_REDIS_MAXMEMORY` (default 96mb) below the container limit. Identity's instance is the session store for JWE revocations and lockout counters. It keeps an append-only file and never evicts, so a full store rejects writes instead of forgetting a revocation. The other four instances are caches. They keep no files and evict the least recently used keys when full.

Each application receives only its own local data password. Notification uses its own Postgres role/database, Redis cache and bootstrap Kafka principal. It has no public gateway route or SMTP configuration in this scaffold. The administrator credentials are confined to bootstrap and verification. Each service authenticates to Kafka with SASL/SCRAM-SHA-512 over TLS, so its password never crosses the network and messages are encrypted. The `kafka-tls` job creates a squad CA and the broker certificate once in the git-ignored `infra/.kafka-tls`; clients mount only the public `ca/` folder, and only the broker mounts `broker/`. Only the bootstrap admin uses SASL/PLAIN, and only to create topics, ACLs and SCRAM users. The gateway and Eureka are infrastructure components with readiness and discovery responsibilities.

## Provider Portal stand-in on Testing

The Testing Discovery image carries a synthetic Provider Portal (PP). It receives the room-search and provider-rooms requests from Kafka and sends the contract's replies, so Discovery uses its real adapter. It is off by default. Without it, the Testing image answers from the same data inside its own process. Production images contain neither, and [CI checks this](../scripts/ci/CONTEXT.md#testing-fixtures).

The stand-in signs in to Kafka as `pp-fixture`. Discovery's login can write requests and read replies, but cannot write replies. To turn it on, on Testing only:

1. Choose a new password of at least 16 letters, digits, `-` or `_` and set it as `FIXTURE_PROVIDER_KAFKA_PASSWORD` in the Testing environment file. Keep it out of Git.
2. After `kafka-init` has finished, create the topics, login and permissions. The script is safe to run again:

   `docker compose ... run --rm --no-deps -e FIXTURE_PROVIDER_KAFKA_PASSWORD --entrypoint "bash /bootstrap/provider-fixture.sh" kafka-init`

3. Add `compose.provider-fixture.yml` as the last Compose file and recreate Discovery and the gateway. Discovery refuses to start if a topic or permission is missing.
4. Search Tokyo through the gateway, then check that both room-search topics received a message.

Set `DISCOVERY_CATALOGUE_ROOMS=true` once Discovery has its room-list exchange. That adapter accepts only Tokyo and Seoul, so room lists for other sample cities stop working while it is on.

To roll back, remove the overlay and recreate the two services. The topics and login can stay. Never load the overlay or run the script on Production, where the real PP answers these topics.

## Service networks

| Network | Members | Traffic |
|---|---|---|
| edge | Web and API gateway | Web proxies API requests to the gateway using its Compose DNS name |
| app | Gateway, Eureka and business services | Private service discovery and backend calls |
| data | Business services, PostgreSQL, Kafka and Kafka initialization | Private database and broker connections |
| cache-OWNER | One business service and its Redis | Private cache connections for that service |
| diagnostic | Eureka in local development | Loopback access for local checks |

The optional k6 container joins edge and app to reach the HTTP endpoints. The deployment combines the release and [HTTPS ingress overlays](compose.ingress.yml), which publish only Nginx and keep Web, the gateway and Eureka off host ports. Deployments and manual PR validation use the [same HTTPS Nginx template](nginx/https.conf.template). This Compose deployment targets one Docker host. Business services remain on internal networks. Partner connectivity requires a route through the target network when those integrations are added. The [deployment setup](../scripts/release/CONTEXT.md) explains credentials and release bootstrap.

## Replica routing and resource limits

Nginx resolves multiple Web and gateway addresses. The gateway uses Eureka and Spring Cloud LoadBalancer for service routes declared with lb://. Each app advertises its own app-network address locally or its private VM address with the five-VM overlay.

| Containers | Default CPU and memory limits |
|---|---|
| Java business services, Eureka and gateway | 0.75 CPU and 512 MiB each |
| Web | 0.25 CPU and 128 MiB per replica |
| Edge Nginx | 0.5 CPU and 128 MiB |
| PostgreSQL | 1 CPU and 512 MiB |
| Kafka | 1 CPU and 1 GiB |
| Redis | 0.25 CPU and 128 MiB per instance |

Tiers can be sized per host with the ROOMSCANNER_*_CPUS and ROOMSCANNER_*_MEMORY variables in Compose. See the [five-VM bootstrap and replica check](five-vm-layout.md).

## Outputs

Validated local container or infrastructure changes with bounded health and network checks.

## Check

Build and run the Compose stack. The [manual PR E2E](../scripts/ci/CONTEXT.md#pull-requests-and-releases) starts disposable Nginx HTTPS with a short-lived certificate. It checks the web page and resolves Commerce through Eureka, then stops one Commerce replica and verifies the HTTPS route still responds. It also checks the data boundaries. The [stress suite](../performance/CONTEXT.md) adds k6.
