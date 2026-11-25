# Infrastructure

## Inputs

- Reference: [architecture and contracts](../architecture/CONTEXT.md), [local usage](../BOOTSTRAP.md), and the [five-VM layout](five-vm-layout.md).
- Working: service or exchange, deployment boundary and required dependencies.

## Process

1. Use [API gateway](api-gateway/CONTEXT.md) and [Eureka](discovery-server/CONTEXT.md) for their respective responsibilities.
2. Keep local development in compose.dev.yml and its images under docker. Keep real partner credentials and configuration outside versioned files.
3. Verify process readiness, Eureka registration and the data boundaries before running the performance profile.

## Local data ownership

Identity, discovery, commerce, event and review each receive an independent PostgreSQL database and role, a Kafka principal with topic and consumer-group ACLs, and a dedicated password-protected Redis instance. PostgreSQL and Kafka use one server or broker each for the local stack. The Kafka seed topics use roomscanner.cp.SERVICE.local and the application consumer groups use the matching prefix.

Each application receives only its own local data password. The administrator credentials are confined to bootstrap and verification. Kafka uses SASL/PLAIN on the private development network. The gateway and Eureka are infrastructure components with readiness and discovery responsibilities.

## Service networks

| Network | Members | Traffic |
|---|---|---|
| edge | Web and API gateway | Web proxies API requests to the gateway using its Compose DNS name |
| app | Gateway, Eureka and business services | Private service discovery and backend calls |
| data | Business services, PostgreSQL, Kafka and Kafka initialization | Private database and broker connections |
| cache-OWNER | One business service and its Redis | Private cache connections for that service |
| diagnostic | Eureka in local development | Loopback access for local checks |

The optional k6 container joins edge and app to reach the HTTP endpoints. The deployment combines the release and [HTTPS ingress overlays](compose.ingress.yml), which publish only Nginx and keep Web, the gateway and Eureka off host ports. Deployments and manual PR validation use the [same HTTPS Nginx template](nginx/https.conf.template). This Compose deployment targets one Docker host. Business services remain on internal networks. Partner connectivity requires a route through the target network when those integrations are added. The [deployment setup](../scripts/release/CONTEXT.md) explains credentials and release bootstrap.

## Outputs

Validated local container or infrastructure changes with bounded health and network checks.

## Check

Build and run the Compose stack. The [manual PR E2E](../scripts/ci/CONTEXT.md#pull-requests-and-releases) starts disposable Nginx HTTPS with a short-lived certificate. It checks the web page and follows an E2E-only gateway route to Commerce readiness through Nginx, then checks Eureka and data boundaries. The [stress suite](../performance/CONTEXT.md) adds k6.
