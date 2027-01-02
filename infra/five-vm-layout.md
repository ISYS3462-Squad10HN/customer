# Five-VM bootstrap layout

Placement follows the Ultimo allocation (DEP-U01–U05) and the [M1 C4 views](../docs/design/C4-Views.md#deployment-ultimo-five-machines), with the current [M2 deployment view](../docs/design/M2-C4-Views.md#deployment-ultimo-five-machines) and [Notification boundary](../architecture/notification-boundary.md).

For individual guest access, key rotation and revocation, use the
[private guest access runbook](guest-access.md).

| VM | Workloads to start | Stores on this VM | Replica placement |
|---|---|---|---|
| 1 · Backend A | Identity, Discovery, Commerce, Reviews | PostgreSQL (identity shard A, discovery, commerce, review shard 1), Redis for Identity sessions, Discovery, Commerce and Reviews | First Identity and Reviews instances |
| 2 · Backend B | Identity, Regional Engagement (`event-service`), Notification, Reviews | PostgreSQL (event and notification; the account directory, identity shard B and review shard 2 arrive with sharding), Redis for Regional Engagement and Notification | Second Identity and Reviews instances |
| 3 · Frontend | Nginx HTTPS ingress and the web app | none | Two web containers behind the local ingress if capacity allows |
| 4 · Infrastructure | Kafka, Eureka service registry and API gateway (DEP-U04) | Kafka log | Single broker, registry and gateway |
| 5 · PMS | Shared PMS | PMS stores | Deployed with its own stack and partner configuration |

The account directory, second account and review shards and Identity's route Redis join VM 2 with the features that need them (CP-REG-U03, CP-LOGIN-U04, CP-RATING-U02). Avatars are rows in the account shards and need no store of their own (CP-PROFILE-M01, [ADR-005](../docs/decisions/ADR-005-profile-pictures-in-account-shards.md)).

## Local replica check

Use Docker Engine 28.1 or newer (active daemon API 1.49+) and Docker Compose 2.36 or newer. From the repository root, start the local stack with two Commerce instances. Bring your own gitignored local environment file with the registry password.

```bash
docker compose --env-file infra/.env.dev -f infra/compose.dev.yml up -d --build --scale commerce-service=2
```

The local app network supplies each instance's own address to Eureka. Each container has a distinct instance ID. The manual PR E2E checks that Eureka sees both Commerce replicas, stops one, and checks HTTPS routing to the remaining replica through the gateway. The E2E route uses `lb://commerce-service` and the business route allowlist stays explicit.

## Configure the VM network

1. Give each VM a routable private address. Use Docker Engine 28.1+ (active daemon API 1.49+), Compose 2.36+ and a separate `.env.vm` on each VM based on [the example](.env.vm.example). Fill in pinned image references and the connection settings for its assigned services. Use separate deployment credentials.
2. Set `ROOMSCANNER_EUREKA_URLS` on clients to the credential-free private registry URL on VM 4 (no userinfo). Set the existing registry password separately in each authorized client environment as `REGISTRY_PASSWORD`; the Eureka HTTP client sends it only to a configured registry endpoint. An address that still holds the password works too, until [#477](https://github.com/ISYS3462-Squad10HN/customer/issues/477) removes it. Set `ROOMSCANNER_KAFKA_ADVERTISED_HOST` on VM 4 to the broker's private name and point `ROOMSCANNER_KAFKA_ENDPOINTS` on every client at it. For each service, configure its shared authoritative Postgres and Redis endpoints from the table above. Each Redis has its own host port (Identity 6379, Discovery 6380, Commerce 6381, Engagement 6382, Reviews 6383, Notification 6384). Replicas of one service must use the same state endpoints. Provision those endpoints and their credentials before starting the clients.
3. Set `ROOMSCANNER_GATEWAY_ENDPOINT` on the frontend to a private DNS name and port. Give that name an A record for VM 4. The web proxy re-resolves the name and retries eligible requests, but never `/api/auth/`, where a link, code or cookie works once. Nginx on VM 3 balances its local web containers. On VM 4, set `GATEWAY_TRUSTED_PEERS` to VM 3's private address and the address of its nginx container on the `edge` network, so that each customer gets a separate [sign-in limit](api-gateway/CONTEXT.md). On VM 3, set `ROOMSCANNER_TUNNEL_ADDRESS` as described [below](#cloudflare-tunnel). Never list a whole network, because every caller on it could then choose the address that is counted. If either value is missing or out of date, all customers share one limit.
4. Use a dedicated guest network with default-deny access to NAS management, shares and the home LAN. Use an encrypted private transport for cross-VM endpoints that carry credentials or customer data without application-layer TLS. Allow the gateway to reach the application ports and allow discovery clients to reach private Eureka on 8761. Limit data traffic to the relevant database, cache and broker endpoints. Apply the allowlist at the network boundary and verify the published Docker ports from allowed and denied clients. Start with private HTTPS ingress.

Commerce and Reviews run in a safe mode for now, set in [compose.vm.yml](compose.vm.yml). Neither service creates or changes tables at startup, and Reviews does not read partner ratings. Commerce also has its demo, Kafka listeners and event relay off, and every database session it opens is read-only. To take one of them live, change these settings in the same reviewed pull request that sets up its database.

The proposed [fixed Gmail submission source](testing-cd/gmail-smtp-egress.md) remains disabled and has separate operator and rollback prerequisites.

### Turn on sign-in

Customer accounts and sign-in are off until `ROOMSCANNER_IDENTITY_SIGN_IN_ENABLED` is `true` in `.env.vm` on VMs 1 and 2. `ROOMSCANNER_IDENTITY_PROFILE_ENABLED` turns on `/customers/me` and needs sign-in. [Identity's guide](../services/identity-service/README.md) says what each part needs first.

1. Deploy a version of Identity, the gateway and web that has sign-in, with both switches off.
2. Back up PostgreSQL on both VMs. Use the empty `identity` database on VM 2 as the account directory. As the PostgreSQL administrator, create `identity_a` on VM 1 and `identity_b` on VM 2, owned by `identity`, and revoke `CONNECT` on both from `PUBLIC`.
3. As the `identity` role, apply the files in [`db/directory`](../services/identity-service/src/main/resources/db/directory) to the directory and those in [`db/shard`](../services/identity-service/src/main/resources/db/shard) to both shards, in version order. Use `psql --single-transaction --set ON_ERROR_STOP=1`. Stop if a table already exists.
4. Let both Identity instances reach PostgreSQL on VMs 1 and 2, and the one Identity Redis they share. `IDENTITY_PASSWORD` must be the same on both VMs. Each instance opens up to 34 PostgreSQL connections, and PostgreSQL allows 100 by default, so keep the databases on two VMs as above.
5. On both VMs, set the three database addresses and the same two keys. Back the keys up outside the servers. Without the sealing key, stored passport numbers cannot be read again. A new access key signs everyone out.
6. Set `ROOMSCANNER_TUNNEL_ADDRESS` on VM 3 and recreate nginx. Then read nginx's new address, set `GATEWAY_TRUSTED_PEERS` on VM 4 and recreate the gateway. Its log must not say that `GATEWAY_TRUSTED_PEERS is empty`. While sign-in is off, verify readiness and the disabled route; successful sign-in and customer rate-limit verification belong after the coordinated enablement in step 7.
7. Keep both switches off until the [prerequisites for the first manual rollout in #207](https://github.com/ISYS3462-Squad10HN/customer/issues/207#issuecomment-8211862518) (steps 1–7 before the manual rollout) and responsible reviews are satisfied and the owner separately authorizes coordinated sign-in enablement on both Identity instances. The profile remains separately gated. Identity will not start with a required key or database address missing. During the coordinated change, some sign-in requests can return `404` while only one instance has sign-in enabled. Check readiness and service registration on both before assessing customer behavior. If either is unready, stop and follow the approved recovery procedure; do not treat an incomplete rollout as acceptance.
8. As agreed in the [independent infrastructure review on #207](https://github.com/ISYS3462-Squad10HN/customer/issues/207#issuecomment-8244283518), the separately authorized one-time manual bootstrap uses the reviewed account-free service/dependency and portal/gateway checks with the timer off, because a Production test account cannot exist yet. This is not automatic-delivery acceptance. Once sign-in and activation work and the test account is ready, verify the successful signed-in journey and rate-limit behavior from two independent customer connections. Both local and public authenticated journeys gate automatic delivery and must pass before and after every automatic deployment and after rollback. With the timer still off, carry out the separately authorized release and rollback rehearsal; successful recovery and actual Production acceptance are prerequisites for enabling the timer, not for starting that rehearsal. The account-free check is supplemental only outside the agreed one-time bootstrap.

Customers cannot activate an account until Identity can send mail. These servers cannot reach a mail server yet, so do not announce sign-in before that is solved.

The VM overlay passes the default-off `ROOMSCANNER_IDENTITY_MAIL_*` settings from its existing protected `.env.vm` to Identity only. Native deployment selects [the optional SMTP authentication overlay](compose.production-mail-auth.yml) only for a validated ordinary Identity release, prerequisite check or rollback on either backend; install that file with the same reviewed deployer and Compose revision. Unrelated releases and store initialization do not require it. The temporary Stripe sandbox never selects it and uses only its own unauthenticated synthetic sink. Do not combine the two overlays. Keep mail disabled on both backend VMs until an approved relay and its STARTTLS server identity, sender, sending client's DNS name and this environment's HTTPS portal origin are verified. Configure both replicas with the same accepted Production settings, not Testing settings. For an authenticated relay provide both optional credentials in the protected file; for an unauthenticated relay omit both entries entirely. The portal origin has no path and also supplies customer avatar links when the profile is enabled, even if mail is off. It is not a relay or OAuth setting. See [Identity's mail requirements](../services/identity-service/README.md#local-registration-18). Verify receipt of a private one-time activation link and the existing resend/recovery behavior with an approved test mailbox before opening registration to customers. Do not put links or secrets in evidence. SMTP acceptance alone is not mailbox receipt. No network or relay changes are authorized by this configuration template.

Google sign-in (#20) has its own settings in the same `.env.vm`: `ROOMSCANNER_IDENTITY_SSO_ENABLED` and `ROOMSCANNER_IDENTITY_GOOGLE_*`. Only Identity gets them, and they are off by default. Use the Production client and the same values on both backend VMs. The current native release path refuses normal Production Google enablement until a separately reviewed configuration transition and rollback is implemented. After that review, turn it on only when:

- sign-in is on;
- both VMs have the separately accepted [normal Production Google-only egress path](production-cd/google-oauth-egress.md) to the fixed Google token provider, because Identity exchanges Google's code there;
- the redirect address in Google is exactly `ROOMSCANNER_IDENTITY_GOOGLE_REDIRECT_URI`;
- the same journey passed on Testing with the Testing client.

To go back, choose what to turn off. Then recreate Identity on both VMs. Keep the databases and the keys.

- **Only Google sign-in:** set `ROOMSCANNER_IDENTITY_SSO_ENABLED=false`. Customers with a password are not affected. Google customers have no password, so they cannot sign in until it is on again.
- **All sign-in and the profile:** set `ROOMSCANNER_IDENTITY_SIGN_IN_ENABLED`, `ROOMSCANNER_IDENTITY_PROFILE_ENABLED` and `ROOMSCANNER_IDENTITY_SSO_ENABLED` to `false` in the same change. Identity does not start with Google sign-in on and sign-in off.

### Replace the saved Compose files

Before you replace the saved Compose files on a backend VM, copy the ones that the running containers were verified with. `deploy.sh` can restore an earlier image, but not an earlier Compose file. If a service does not become ready with the new files:

1. Put the copied files back, and check that the rendered `docker compose config` still has the settings above.
2. Deploy the last verified image of that service again with `deploy.sh`, on this VM only.
3. Check that `/actuator/health/readiness` reports `UP` and that Eureka lists the instance. For Commerce, also check on a new connection of the service that PostgreSQL refuses a write.
4. Update the second Reviews instance only after the first one passes these checks. Until then, leave the second one running as it is.

Initialize stateful dependencies through the deployment script. It rejects missing and development-default credentials before it contacts Docker. Generate a separate data administrator password for each store VM. On VM 4, configure every service's broker principal. Use matching credentials on the applicable application, PostgreSQL and Redis guests. For unused PostgreSQL roles on VMs 1 and 2, use distinct local values. The web guest's Compose file needs a unique local registry placeholder because Compose interpolates the full service model. Keep the real registry credential on the registry and its clients.

```bash
# Run on VM 4 first, then on VMs 1 and 2, with the configured vm-role and .env.vm.
bash "$ROOMSCANNER_DEPLOY_ROOT/scripts/release/deploy.sh" init-stores
```

Copy only the broker's public CA certificate, `infra/.kafka-tls/ca/ca.crt`, to VMs 1 and 2. Verify broker initialization before starting clients. Use the [verified release procedure](../scripts/release/CONTEXT.md) to deploy the registry and gateway on VM 4, the application services on VMs 1 and 2, and a web instance on VM 3. From the deployment root on VM 3, create the tunnel network once with `docker network create --internal roomscanner-ingress`. Then start TLS ingress after configuring the certificate in `.env.vm`.

```bash
docker compose --project-name roomscanner-customer-deploy --env-file .env.vm -f infra/compose.dev.yml \
  -f infra/compose.deploy.yml -f infra/compose.vm.yml -f infra/compose.ingress.yml \
  -f infra/compose.tunnel.yml up -d --no-build --no-deps nginx
```

### Cloudflare tunnel

Visitors reach the portal through the Cloudflare tunnel, then nginx, then the web container. All three run as containers on VM 3.

- The tunnel container joins two networks: its own network for the outbound connection to Cloudflare, and `roomscanner-ingress`, which [compose.tunnel.yml](compose.tunnel.yml) shares with nginx. It stays off the `edge` network, so it cannot reach web directly.
- The published application in Cloudflare points at `https://nginx:8443`, with Access required. Certificate checks stay on. The CA pool in the tunnel container holds nginx's certificate, which must name `nginx`.
- Set `ROOMSCANNER_TUNNEL_ADDRESS` in `.env.vm` to the tunnel container's own address on `roomscanner-ingress`. Nginx then takes the visitor's address from Cloudflare's `CF-Connecting-IP`, and only from the tunnel. Requests to the published HTTPS port and from other containers keep their own address. Nginx does not start if the value is a network. Only nginx and the tunnel may be on that network.
- Docker can give a recreated container another address. After you recreate the tunnel or its network, read its address again, update `ROOMSCANNER_TUNNEL_ADDRESS` and recreate nginx. After you recreate nginx, update `GATEWAY_TRUSTED_PEERS` on VM 4 and recreate the gateway. Read them with `docker network inspect roomscanner-ingress` and `docker network inspect roomscanner-customer-deploy_edge`.
- The tunnel container runs outside Compose. After you recreate it, join it again with `docker network connect roomscanner-ingress <tunnel container>`.
- To replace the certificate, add the new one to the CA pool next to the old one and restart the tunnel container. Then replace the certificate and key, and run `nginx -s reload` in the nginx container. Once the check below passes, remove the old certificate from the CA pool and restart the tunnel container again.
- To check the path without a public request, call `https://nginx:8443/healthz` from the tunnel container's network namespace with that CA pool.

Test guest resource headroom before increasing replica counts.

Use one replica per published application port. Replicas running on separate VMs must share authoritative state endpoints. Replace one instance at a time and verify Eureka and HTTPS before replacing the second instance.

## Bootstrap availability

Replica routing can tolerate the loss of an application replica while another instance and its dependencies are reachable. VM 3 remains the only HTTPS ingress, and VM 4 the only broker, registry and gateway, so VM 4 is a shared single point of failure. Services authenticate to Kafka with SASL/SCRAM-SHA-512 over TLS, so passwords and messages are encrypted between machines and clients verify the broker against the squad CA. Shared stores and the broker retain their own failure boundaries. Verify process failover and host loss separately.
