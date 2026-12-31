# Discovery rehearsal for Customer

Nam owns the demo through the Checkout link. [#91](https://github.com/ISYS3462-Squad10HN/customer/issues/91), [#89](https://github.com/ISYS3462-Squad10HN/customer/issues/89), [#79](https://github.com/ISYS3462-Squad10HN/customer/issues/79), [#92](https://github.com/ISYS3462-Squad10HN/customer/issues/92), [#113](https://github.com/ISYS3462-Squad10HN/customer/issues/113) and [#108](https://github.com/ISYS3462-Squad10HN/customer/issues/108) share this evidence. Full-text decisions stay in the [ranked search acceptance guide](discovery-full-text.md).

Use a clean checkout, Java 25 and the pinned Node 26 release. The loopback-only route uses Spring Cloud Gateway with a static service list, health checks and a synthetic Discovery catalogue. It does not use Eureka, real PP, PMS, customer accounts or payments. Never load this override in a deployment.

## Reproduce locally

From the Customer repository root, build and verify the services.

```sh
mvn -Pengineering-format -pl services/discovery-service,infra/api-gateway -am spotless:check verify
npm --prefix apps/web ci --ignore-scripts --no-audit --no-fund
```

Start each command in a separate terminal. Leave WEB_DISCOVERY_FIXTURE_TARGET unset to avoid bypassing the gateway. The default Vite API proxy must point to port 18430 for this exercise.

```powershell
mvn -pl services/registry-client-security -am -DskipTests install
mvn -pl services/discovery-service spring-boot:test-run "-Dspring-boot.run.main-class=io.roomscanner.customer.discovery.fixtures.FixtureDiscoveryApplication" "-Dspring-boot.run.arguments=--server.port=18429 --server.address=127.0.0.1 --eureka.client.enabled=false --fixture.outage-market=KR-SEL"

java -jar infra/api-gateway/target/api-gateway.jar --spring.config.additional-location=file:./verification/discovery-gateway.yml

$env:WEB_API_PROXY_TARGET = 'http://127.0.0.1:18430'
npm --prefix apps/web run dev -- --host 127.0.0.1 --port 4329 --strictPort
```

After both services are ready run `node verification/discovery-gateway.mjs`. For the optional desktop and phone replay use an existing Playwright installation with Chromium available to Node. Set NODE_PATH to its node_modules folder if installed outside the project. PLAYWRIGHT_CHROMIUM_EXECUTABLE can select a compatible local browser. Set ND_OUT to an existing local folder for screenshots. Run `node verification/discovery-browser.cjs`. The browser test blocks external requests. Stop all three processes when finished.

The gateway runner checks the Tokyo room under the available Busan market (KR-PUS) for a wrong-market 404. Seoul (KR-SEL) stays the outage fixture and returns 503 `SEARCH_UNAVAILABLE` on search. Hanoi (VN-HAN) returns the same 503 with the PMS adapter disconnected. The runner gained the distinct wrong-market assertion in [#432](https://github.com/ISYS3462-Squad10HN/customer/pull/432).

## What to show

1. Open the Tokyo detail in a fresh browser before search. Check the original provider, room, dates, party and quantity at the Checkout link. The browser script stops at the link. Vinh owns the actual quote and order under [#174](https://github.com/ISYS3462-Squad10HN/customer/issues/174).
2. Require Double, Wi-Fi and kitchen in one room. Tokyo Akasaka splits the amenities and must not take the first slot. Tokyo Bay appears first at USD 58 with four qualifying rooms. Page two has a different provider. Confirm no-store caching and distinguish a bad cursor from an invalid market.
3. Compare a successful empty Tokyo search with a simulated Seoul outage. A Hanoi query without the PMS adapter must fail safely. A missing or mismatched local room should never open a different listing.
4. At 390 and 1440 CSS pixels check Home, search, room list, direct detail, empty and outage states. Verify no horizontal overflow, keyboard focus at handoff and reduced motion. The synthetic 429 injects Retry-After for two seconds. No automatic retry should occur. Press Enter to send one new request.
5. Run RoomLookupHttpTest to cover VN-HAN, TH-BKK, FR-PAR and DE-BER with a mocked shared gateway. Each case starts with detail, checks original room and branch identity and omitted address, then verifies list consistency. These local projections cannot prove external credentials, publication or owner stock.

## Assessor walkthrough (#108)

Trace [the #108 checklist](https://github.com/ISYS3462-Squad10HN/customer/issues/108) to CP-SEARCH-S01–S03/M02–M03, Customer SRS v1.2 §§1/3, Common INT-U01–U03 and Canvas M2-P02/P04. [Customer SRS](https://rmit.instructure.com/courses/181252/files/57580397?wrap=1) · [Common Requirements v1.1](https://rmit.instructure.com/courses/181252/files/57580408?wrap=1) · [M2 assignment](https://rmit.instructure.com/courses/181252/assignments/1300957) · [Requirements coverage](../docs/design/Requirements-Coverage.md)

Use the [#81 staging runbook](81-staging-acceptance-package.md#deployment-account-access-and-discovery) for setup and integrated acceptance. DSC-01/02/04/06 cover catalogue and quote, and DSC-07/08 cover deadlines and gateway behavior. [#40](https://github.com/ISYS3462-Squad10HN/customer/issues/40) owns the shared E2E evidence.

| Cue | What Nam demonstrates | What to capture |
| --- | --- | --- |
| 1 · Synthetic happy path, 1440 and 390 CSS px | From Home, search Tokyo (JP-TYO), 12–15 January 2027, 2 adults, 0 children, 1 room. Open Tokyo Bay's room list and detail. Open the same detail in a fresh profile before searching. The browser runner above checks these routes directly. | Both viewport results and the cold detail and Checkout links. Compare city, dates, party, quantity, original provider/room IDs and branch context where available. |
| 2 · Synthetic empty and unavailable, both widths | Search Tokyo with keyword `nomatchingname` to show HTTP 200 with empty items and “No rooms found”. Search Seoul (KR-SEL) with the outage fixture to show HTTP 503 `SEARCH_UNAVAILABLE` and Retry search. Hanoi without a PMS adapter also returns 503. | UI state and sanitized status for each case. The mobile browser runner injects a 429 and checks that Enter sends one retry after the countdown. |
| 3 · Actual shared listing, both systems | In the approved partner window, show the same owner-authorized listing in the owner's system and RoomScanner on desktop and phone. Open its RoomScanner detail in a fresh session. Compare owner, market, provider, branch and room aliases and allowed public fields. Identify catalogue stock and base price before Vinh shows the owner-confirmed stay quote. Use DSC-02/04/06 for withdrawal, scoped refusal and recovery. | Both systems' evidence joined by stable aliases, signed Testing receipt, adopted operations and sanitized matching request/reply evidence. Label the mode of each leg. |

**Inputs for the handoff.** Hùng and the partner owner supply an authorized published listing, original provider/branch/room IDs, market and owning squad, expected public projection, approved stay and party, and seed/reset instructions with a withdrawal case. Vinh supplies the approved Testing window, gateway build, signed receipt, running digests and approved test-account path. Record the actual partner builds and adopted operations with Nam and the respective owners. Start with the [Customer contract record](../docs/api/M2-Partner-Acceptance.md), its [browser and local PP baseline c00d75c](https://github.com/ISYS3462-Squad10HN/api-contract/tree/c00d75cceb22726cd63342dfa939ef5b5a34ce52/API%20contracts) and the [PMS Part 1 comparison at 0ebe479c](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/blob/0ebe479cb7032bdf30ed99678cc7bcb2f33afd6e/technical-documents/pms-contract/01-search-operations.md), which is Proposed.

**Pass the link.** Nam hands Vinh the cold detail and Checkout links with city code, original provider and room IDs, branch context where supported, check-in/out, adult/child counts, quantity and the internally resolved owner route. Vinh shows sign-in returning to the same selection and verifies the first authoritative quote and its owner, amount, currency and expiry under [#83](https://github.com/ISYS3462-Squad10HN/customer/issues/83) and [#174](https://github.com/ISYS3462-Squad10HN/customer/issues/174). Use the adopted quote fields. The local quote fixture preserves branch in the browser selection and omits it from the request body. Vinh passes the original order alias and the verified owner outcome to Hùng for Trips and eligible Ratings evidence in [#81](https://github.com/ISYS3462-Squad10HN/customer/issues/81) and [#29](https://github.com/ISYS3462-Squad10HN/customer/issues/29). The loopback browser runner stops at the Checkout link.

### Synthetic replay on 27 December 2026 ICT

On protected main [105c9b4e](https://github.com/ISYS3462-Squad10HN/customer/commit/105c9b4e314865861afba603f92c1503cefdee77), the unmodified gateway runner passed all 13 reads. It observed 404 for the Tokyo room in Busan and 503 `SEARCH_UNAVAILABLE` for the Seoul outage and disconnected Hanoi searches. The browser runner passed Home, search, room list, cold detail, empty and unavailable at 390 and 1440 CSS px, captured 12 screenshots and sent exactly one request after the synthetic 429 keyboard retry. It ended at the Checkout link. Java 25.0.1, Node 26.15.1, Playwright 1.66.1 and Chromium 161.0.8219.4.

The earlier [0ae23488](https://github.com/ISYS3462-Squad10HN/customer/commit/0ae234881558da07b34a37266ee387dee4c5323e) fixture run also passed the browser checks. Its original gateway runner stopped on the 404 assertion when it queried the configured Seoul outage (503). A separately corrected local run passed 13 reads. [Original review record](https://github.com/ISYS3462-Squad10HN/customer/pull/434#pullrequestreview-6522172023)

### Demo evidence record

Copy [the #81 result record](81-staging-acceptance-package.md#result-record-to-copy) for each cue. Add these details for the assessor and Khôi's independent review.

| Add to the run record | Fill in |
| --- | --- |
| Viewport and state | Browser/version, viewport, expected and observed UI states, sanitized status and screenshot references |
| Shared listing | Stable owner, market and original provider/branch/room aliases, evidence from both systems and matching correlation alias |
| Handoff | Redacted links, stay/party/quantity, Vinh's sign-in and quote evidence, Hùng's Trips and Ratings evidence |
| Actual two-system acceptance | **Not run**. Needs the authorized shared listing, signed Testing evidence for this flow and the correlated partner replay. |

## Evidence still needed

- Vinh supplies the actual gateway revision and approved rate policy on #113. Verify registered service identity, healthy routing, instance removal, 429 scope, window, Retry-After and recovery. With no instances a local test route to lb://missing-discovery returned 503 without topology details but lacked the CP code and traceId. Check the production error mapping before signing off.
- Bảo supplies seeded and existing PP records and correlated Kafka replies under [Provider #103](https://github.com/ISYS3462-Squad10HN/provider/issues/103). Nam checks the same IDs and wrong-market refusal through first quote with Vinh. No partner database access.
- Hùng coordinates an authorized shared listing under [#40](https://github.com/ISYS3462-Squad10HN/customer/issues/40). Show the same owner listing in both systems, then withdrawal, expiry and a cold link. Only the shared owner collects and refunds. Hand Trips and rating evidence back to Hùng.
- Record revisions, environment, sanitized request counts, actual and expected responses, screenshots and the independent reviewer. Use [#85](https://github.com/ISYS3462-Squad10HN/customer/issues/85) for measured timings. Keep exact search enabled independently of any optional proposal. No screenshots or timings from this rehearsal prove a partner run.

## Discovery reply groups on an isolated broker (#113)

Run this opt-in check only from a fresh disposable checkout, with no shared data,
no existing infra/.kafka-tls directory and no deployment environment loaded.
It creates topics and a synthetic peer on the development broker. It never needs
a Testing credential. The normal Maven suite skips this test. Prime the Linux
Java 25 Maven cache first. The replay itself runs on the internal data network.

From the repository root in Bash, with Docker Compose and the local dev images:

```bash
(
  set -euo pipefail
  if [[ -e infra/.kafka-tls || -L infra/.kafka-tls ]]; then
    printf '%s\n' 'Use a fresh checkout without infra/.kafka-tls.' >&2
    exit 1
  fi
  export REGISTRY_PASSWORD="$(openssl rand -hex 24)"
  export SEARCH_CHECK_PASSWORD="$(openssl rand -hex 24)"
  export DISCOVERY_PASSWORD="$(openssl rand -hex 24)"
  export DATA_ADMIN_PASSWORD="$(openssl rand -hex 24)"
  project="discovery113$(openssl rand -hex 6)"
  compose() { docker compose -p "$project" -f infra/compose.dev.yml "$@"; }
  mkdir infra/.kafka-tls
  cleanup() {
    local status=$?
    if compose down -v; then
      # The TLS bootstrap sets the broker directory to read-only and may own files as root.
      if [[ -d infra/.kafka-tls/ca || -d infra/.kafka-tls/broker ]]; then
        docker run --rm --pull never --network none --user 0:0 --entrypoint sh \
          -v "$PWD/infra/.kafka-tls:/tls" alpine/openssl:3.5.9 \
          -ec 'rm -rf -- /tls/ca /tls/broker' || status=1
      fi
      rmdir infra/.kafka-tls || status=1
    else
      status=1
    fi
    exit "$status"
  }
  trap cleanup EXIT
  trap 'exit 130' INT
  trap 'exit 143' TERM
  compose up -d kafka-init
  compose wait kafka-init
  compose run --rm --no-deps --entrypoint bash -e DISCOVERY_REPLAY=disposable \
    -e SEARCH_CHECK_PASSWORD -v "$PWD/verification:/checks:ro" kafka-init /checks/discovery-broker.sh
  docker run --rm --network "${project}_data" -e DISCOVERY_REPLAY=disposable \
    -e SEARCH_CHECK_PASSWORD -e DISCOVERY_PASSWORD \
    -v "$PWD/infra/.kafka-tls/ca:/tls:ro" -v "$HOME/.m2/repository:/root/.m2/repository:ro" \
    -v "$PWD/pom.xml:/src/pom.xml:ro" -v "$PWD/services:/src/services:ro" \
    -v "$PWD/infra/api-gateway:/src/infra/api-gateway:ro" \
    -v "$PWD/infra/service-registry:/src/infra/service-registry:ro" \
    -w /tmp/build maven:3.9.11-eclipse-temurin-25 sh -ec '
      cp /src/pom.xml .
      cp -r /src/services /src/infra .
      mvn -o -ntp -B -pl services/discovery-service -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=DiscoveryBrokerTest test'
)
```

Expect one test executed with zero skips. The exit trap removes the disposable
Compose project and its volumes, then deletes the TLS material it generated.
Discard the temporary checkout after the run. Do not publish credentials or
broker logs.

The replay uses Kafka 4.1.1, TLS with host verification, SCRAM-SHA-512, and
separate Discovery and search-check logins. Each group
(roomscanner.cp.discovery.replay-a and roomscanner.cp.discovery.replay-b)
must own reply partitions 0, 1 and 2. The two simultaneous requests must
receive their own responses when the peer answers in reverse order. Withholding
a reply must preserve the key, correlation ID, idempotency key and sentAt on retry.
While A is stopped, request offsets must stay unchanged after A rejects a
search, and B must complete its own search and retain all three reply partitions.
After A restarts, its first search must stay pending after A commits the
partition offset for a late reply to its earlier search. Publishing the matching
reply must then complete the fresh search with the exact payload.
Kafka must deny a write to the reply topic using Discovery's login.

This tests the transport using two Spring contexts in one process and opaque
test payloads. It does not establish partner schema acceptance, production IDs,
HTTP timing, signed ingress, rate limits or separately deployed replica health.
Keep those checks on #113. The enabled PMS HTTP deadline test has a mocked
producer, so record its live broker replay separately.
