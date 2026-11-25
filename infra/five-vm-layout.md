# Five-VM bootstrap layout

| VM | Workloads to start | Replica placement |
|---|---|---|
| 1 · Backend A | Identity, Discovery, Commerce, Reviews | First Identity and Reviews instances |
| 2 · Backend B | Identity, Events, Reviews | Second Identity and Reviews instances. Can also host a second gateway. |
| 3 · Frontend | Nginx HTTPS and the web app | Start two web containers on the same host if capacity allows. |
| 4 · Infrastructure | Eureka and API gateway | Initial registry and primary gateway. |
| 5 · PMS | Shared PMS | Deployed with its own stack and partner configuration. |

## Local replica check

Use Docker Compose 2.36 or newer. From the repository root, start the local stack with two Commerce instances. Bring your own gitignored local environment file with the registry password.

```bash
docker compose --env-file infra/.env.dev -f infra/compose.dev.yml up -d --build --scale commerce-service=2
```

The local app network supplies each instance's own address to Eureka. Each container has a distinct instance ID. The manual PR E2E checks that Eureka sees both Commerce replicas, stops one, and checks HTTPS routing to the remaining replica through the gateway. The E2E route uses `lb://commerce-service` and the business route allowlist stays explicit.

## Configure the VM network

1. Give each VM a routable private address. Use Compose 2.36+ and a separate `.env.vm` on each VM based on [the example](.env.vm.example). Fill in pinned image references and the connection settings for its assigned services. Use separate deployment credentials.
2. Set `ROOMSCANNER_EUREKA_URLS` on clients to the authenticated private registry URL on VM 4. For each service, configure its shared authoritative Postgres and Redis endpoints and the private Kafka endpoint. Replicas of one service must use the same state endpoints. Provision those endpoints and their credentials before starting the clients.
3. Set `ROOMSCANNER_GATEWAY_ENDPOINT` on the frontend to a private DNS name and port. Give that name an A record for VM 4 and another for VM 2 if a gateway runs there. The web proxy resolves the DNS results and retries eligible requests. Nginx on VM 3 balances its local web containers.
4. Allow the gateway VMs to reach the private HTTP ports of the application VMs and allow discovery clients to reach Eureka on 8761. Allow data traffic only to the relevant private database, cache or broker endpoints. The overlay binds the application and registry ports only to each VM's private IP. Publish Nginx HTTPS on the frontend VM through the agreed HTTPS entry point.

From the repository root on each host, set `stack` once and select the workloads assigned to that host. The registry should be up before starting discovery clients.

```bash
stack=(docker compose --env-file infra/.env.vm -f infra/compose.dev.yml -f infra/compose.deploy.yml -f infra/compose.vm.yml)
# VM 4
"${stack[@]}" up -d --no-build service-registry api-gateway
# VM 1
"${stack[@]}" up -d --no-build identity-service discovery-service commerce-service review-service
# VM 2
"${stack[@]}" up -d --no-build identity-service event-service review-service
# VM 3, with the portal TLS certificate configured in .env.vm
"${stack[@]}" -f infra/compose.ingress.yml up -d --no-build --scale web=2 web nginx
```

On a private VM, use one replica per published application port. To split a service across VMs, start it once on each assigned host and point both instances at the same state endpoints. Update replicated services one VM at a time and verify Eureka and HTTPS before replacing the second instance. The existing [release workflow](../scripts/release/CONTEXT.md) targets a single Compose host.

## Bootstrap availability

Replica routing can tolerate the loss of an application replica while another instance and its dependencies are reachable. VM 3 remains the only HTTPS ingress and VM 4 the only registry in this layout. Shared stores and the broker retain their own failure boundaries. Verify process failover and host loss separately.
