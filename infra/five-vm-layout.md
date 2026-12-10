# Five-VM bootstrap layout

Placement follows the Ultimo allocation (DEP-U01–U05) and the [M1 C4 views](../docs/design/C4-Views.md#deployment-ultimo-five-machines), with the current [M2 deployment view](../docs/design/M2-C4-Views.md#deployment-ultimo-five-machines) and [Notification boundary](../architecture/notification-boundary.md).

| VM | Workloads to start | Stores on this VM | Replica placement |
|---|---|---|---|
| 1 · Backend A | Identity, Discovery, Commerce, Reviews | PostgreSQL (identity shard A, discovery, commerce, review shard 1), Redis for Identity sessions, Discovery, Commerce and Reviews | First Identity and Reviews instances |
| 2 · Backend B | Identity, Regional Engagement (`event-service`), Notification, Reviews | PostgreSQL (event and notification; the account directory, identity shard B and review shard 2 arrive with sharding), Redis for Regional Engagement and Notification | Second Identity and Reviews instances |
| 3 · Frontend | Nginx HTTPS ingress and the web app | none | Two web containers behind the local ingress if capacity allows |
| 4 · Infrastructure | Kafka, Eureka service registry and API gateway (DEP-U04) | Kafka log | Single broker, registry and gateway |
| 5 · PMS | Shared PMS | PMS stores | Deployed with its own stack and partner configuration |

The account directory, second account and review shards, Identity's route Redis and avatar storage (MinIO) join VM 2 with the features that need them (CP-REG-U03, CP-LOGIN-U04, CP-RATING-U02, CP-PROFILE-M01).

## Local replica check

Use Docker Engine 28.1 or newer (active daemon API 1.49+) and Docker Compose 2.36 or newer. From the repository root, start the local stack with two Commerce instances. Bring your own gitignored local environment file with the registry password.

```bash
docker compose --env-file infra/.env.dev -f infra/compose.dev.yml up -d --build --scale commerce-service=2
```

The local app network supplies each instance's own address to Eureka. Each container has a distinct instance ID. The manual PR E2E checks that Eureka sees both Commerce replicas, stops one, and checks HTTPS routing to the remaining replica through the gateway. The E2E route uses `lb://commerce-service` and the business route allowlist stays explicit.

## Configure the VM network

1. Give each VM a routable private address. Use Docker Engine 28.1+ (active daemon API 1.49+), Compose 2.36+ and a separate `.env.vm` on each VM based on [the example](.env.vm.example). Fill in pinned image references and the connection settings for its assigned services. Use separate deployment credentials.
2. Set `ROOMSCANNER_EUREKA_URLS` on clients to the authenticated private registry URL on VM 4. Set `ROOMSCANNER_KAFKA_ADVERTISED_HOST` on VM 4 to the broker's private name and point `ROOMSCANNER_KAFKA_ENDPOINTS` on every client at it. For each service, configure its shared authoritative Postgres and Redis endpoints from the table above. Each Redis has its own host port (Identity 6379, Discovery 6380, Commerce 6381, Engagement 6382, Reviews 6383, Notification 6384). Replicas of one service must use the same state endpoints. Provision those endpoints and their credentials before starting the clients.
3. Set `ROOMSCANNER_GATEWAY_ENDPOINT` on the frontend to a private DNS name and port. Give that name an A record for VM 4. The web proxy re-resolves the name and retries eligible requests. Nginx on VM 3 balances its local web containers.
4. Allow the gateway VM to reach the private HTTP ports of the application VMs and allow discovery clients to reach Eureka on 8761. Allow data traffic only to the relevant private database, cache or broker endpoints. The overlay binds the application and registry ports only to each VM's private IP. Publish Nginx HTTPS on the frontend VM through the agreed HTTPS entry point.

From the repository root on each host, set `stack` once and select the workloads assigned to that host. Start VM 4 first: the registry and broker must be up before discovery clients start.

```bash
stack=(docker compose --env-file infra/.env.vm -f infra/compose.dev.yml -f infra/compose.deploy.yml -f infra/compose.vm.yml)
# VM 4: broker and topic ACLs first, then the registry and gateway.
# kafka-tls creates infra/.kafka-tls once; copy infra/.kafka-tls/ca/ca.crt to the same path on VMs 1 and 2.
"${stack[@]}" up -d --no-build kafka kafka-init service-registry api-gateway
# VM 1: stores, then services
"${stack[@]}" up -d --no-build postgres redis-identity redis-discovery redis-commerce redis-review
"${stack[@]}" up -d --no-build identity-service discovery-service commerce-service review-service
# VM 2: stores, then services
"${stack[@]}" up -d --no-build postgres redis-event redis-notification
"${stack[@]}" up -d --no-build identity-service event-service notification-service review-service
# VM 3, with the portal TLS certificate configured in .env.vm
"${stack[@]}" -f infra/compose.ingress.yml up -d --no-build --scale web=2 web nginx
```

On a private VM, use one replica per published application port. To split a service across VMs, start it once on each assigned host and point both instances at the same state endpoints. Update replicated services one VM at a time and verify Eureka and HTTPS before replacing the second instance. The existing [release workflow](../scripts/release/CONTEXT.md) targets a single Compose host.

## Bootstrap availability

Replica routing can tolerate the loss of an application replica while another instance and its dependencies are reachable. VM 3 remains the only HTTPS ingress, and VM 4 the only broker, registry and gateway, so VM 4 is a shared single point of failure. Services authenticate to Kafka with SASL/SCRAM-SHA-512 over TLS, so passwords and messages are encrypted between machines and clients verify the broker against the squad CA. Shared stores and the broker retain their own failure boundaries. Verify process failover and host loss separately.
