# Ranked full-text search acceptance

[Customer #104](https://github.com/ISYS3462-Squad10HN/customer/issues/104) covers CP-SEARCH-M01, a Medium Milestone 2 requirement in [Customer SRS v1.2 §2.4.2](https://rmit.instructure.com/courses/181252/files/57580397?wrap=1). The [lecturer's clarification](https://rmit.instructure.com/courses/181252/discussion_topics/3293053) applies the bonus designation to M1. [Provider #117](https://github.com/ISYS3462-Squad10HN/provider/issues/117) tracks PP-SEARCH-M01. [API #44](https://github.com/ISYS3462-Squad10HN/api-contract/pull/44) accepted the contract at [119afa0](https://github.com/ISYS3462-Squad10HN/api-contract/commit/119afa0).

## Agreed contract

The browser opts in using `matchMode=FULL_TEXT_V1` for a JP or KR `cityCode`. Discovery sends the raw `q`, mode, market, explicit filters, stay, party, limit and opaque cursor on the existing Provider search exchange. Provider matches any normalized free-text phrase across provider name, category, eligible room name, room type or amenities. Name matching uses whole words or recognized phrases. Wi-Fi, Wi‑Fi and WiFi identify the same amenity. Blank text adds no text constraint. Nonblank punctuation-only text matches nothing.

Provider applies explicit filters and stay eligibility before scoring. A provider must match any selected category. One room with enough availability and capacity must meet any selected room type and all selected amenities together. Only eligible rooms contribute text hits and room summaries. Provider ranks by distinct phrase hits descending, then stable provider ID ascending, and binds each cursor to its mode and search criteria. Customer preserves the ordered IDs and sends the cursor as supplied. Changing filters, stay, text or mode starts at page one.

Discovery validates correlation and the mode echo before interpreting the Kafka reply, including typed failures. A successful ranked HTTP response echoes the mode, including a terminal empty page. A timeout or incompatible echo gives HTTP 503 `SEARCH_UNAVAILABLE`. A correctly echoed `ERR_INVALID_CURSOR` gives HTTP 400 `VALIDATION_FAILED` with `details[].field=cursor`; only this error offers a restart of the same search from page one. Customer never retries in another mode.

The browser and Discovery transport switches default to off. Normal local exact search uses a provider-name substring and explicit filters. An omitted Kafka mode retains its legacy behavior. [PMS ANY](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/blob/bda8dc264/technical-documents/pms-contract/01-search-operations.md) retains its own rules for text, filters and paging past withdrawals. A short nonempty ANY page must be terminal. Discovery accepts a short terminal page and defensively skips empty advancing pages within its guard.

## Disposable Customer rehearsal

The [browser and HTTP script](discovery-full-text.cjs) uses Vite, the [existing loopback gateway](discovery-gateway.yml) and the test-classpath Discovery application. Its scripted Provider port supplies A, B and C in the order from the agreed [API replay](https://github.com/ISYS3462-Squad10HN/api-contract/blob/119afa0/scripts/checks/full-text.cjs). The fixture recognizes the listed states and sends one provider per page so the browser can exercise its normal Load more action. Its stable UUIDs and room records are synthetic. The API repository owns normalization and ranking checks, and the Provider team owns the actual implementation.

| Entry point | Expected result |
| --- | --- |
| Gateway, limit one, and browser Load more | Tokyo, one room, two adults and the raw text `SINGLE   Bed, Free Wi-Fi / WiFi Homestay single bed` give A (Zelkova Homestay), B (Alder Hotel), then C (Cedar Homestay). B has a twin without Wi-Fi and a separate double with Wi-Fi. The last page has no cursor. |
| Apply explicit twin and Wi-Fi | A alone. Adding Homestay at the HTTP boundary still gives A. B cannot combine its two rooms. |
| Extend the stay from 12–13 to 12–14 January 2027 with those filters | A has no stock on the second night. HTTP 200, empty items, terminal cursor and ranked echo. The browser shows its empty state. |
| Search for `Ranked fixture outage` | HTTP 503 with `SEARCH_UNAVAILABLE` and a trace ID. The browser offers Retry and sends no exact fallback. |
| Reuse the first cursor after a mode, filter or party change | HTTP 400 with `ERR_INVALID_CURSOR`. Applying filters or removing the mode in the browser sends a fresh request without a cursor and discards the old pages. |
| Open A's room detail in a fresh browser context | The room link preserves the provider, room and search context. The return link preserves the raw terms, mode and filters. The Checkout link preserves the original market, dates, party, quantity and IDs. The rehearsal stops at that link. |
| Run with the local opt-ins unset | The browser hides the mode and rejects a ranked URL before requesting results. A direct ranked HTTP request fails closed. Ordinary Tokyo provider-name search succeeds in both configurations. |

### Run it

Use an isolated checkout, Java 25, the Node 26 version in [apps/web/.node-version](../apps/web/.node-version) and an existing Playwright installation with compatible Chromium. [The core Discovery rehearsal](discovery-rehearsal.md) documents Playwright setup and the gateway. In a clean shell, without a deployment configuration, build from the Customer root.

```sh
mvn -Pengineering-format -pl services/discovery-service,infra/api-gateway -am spotless:check verify
npm --prefix apps/web ci --ignore-scripts --no-audit --no-fund
```

Start each command in a separate terminal from the root. Leave `WEB_DISCOVERY_FIXTURE_TARGET` unset so browser requests pass through the gateway.

```sh
mvn -pl services/registry-client-security -am -DskipTests install
mvn -pl services/discovery-service spring-boot:test-run \
  -Dspring-boot.run.main-class=io.roomscanner.customer.discovery.fixtures.FixtureDiscoveryApplication \
  '-Dspring-boot.run.arguments=--server.port=18429 --server.address=127.0.0.1 --eureka.client.enabled=false --fixture.full-text=true --discovery.catalogue.enabled=false --discovery.catalogue.full-text=false --discovery.catalogue.rooms=false --discovery.catalogue.pms=false'

java -jar infra/api-gateway/target/api-gateway.jar \
  --spring.config.additional-location=file:./verification/discovery-gateway.yml

WEB_API_PROXY_TARGET=http://127.0.0.1:18430 VITE_PP_FULL_TEXT=true \
  npm --prefix apps/web run dev -- --host 127.0.0.1 --port 4329 --strictPort
```

When Vite prints its local URL, run the enabled rehearsal.

```sh
node verification/discovery-full-text.cjs
```

The script starts by waiting up to 30 seconds for an exact Tokyo search through the loopback gateway to return HTTP 200 with the Tokyo Bay Hotel fixture. This covers the period when Discovery starts or the gateway has yet to discover its instance. A failed readiness check stops the rehearsal and reports the last result. Only this startup probe retries a 503, a transient connection failure, or a timed-out probe. Each acceptance probe, including the expected empty and unavailable results, runs once.

For the disabled rehearsal, restart Discovery without `--fixture.full-text=true` and Vite without `VITE_PP_FULL_TEXT=true`. When Vite prints its local URL, run the disabled command. It performs the same gateway readiness check after the restart.

```sh
node verification/discovery-full-text.cjs --disabled
```

Both commands use a fixed January 2027 browser clock and fresh Chromium contexts at 390 and 1440 CSS pixels. Browser requests are limited to loopback HTTP GETs to the Vite origin. Stop all three services when done.

## Evidence boundary

[#297](https://github.com/ISYS3462-Squad10HN/customer/pull/297) covers the gated browser and Discovery reader. [#364](https://github.com/ISYS3462-Squad10HN/customer/pull/364) adds the gated Kafka transport and validates the echo. Existing web interaction and Discovery HTTP tests cover criteria handling, ordered pages and incompatible replies at their respective seams. [#401](https://github.com/ISYS3462-Squad10HN/customer/pull/401) exercises disposable broker correlation and reply-group recovery with opaque payloads. This replay exercises the Customer browser, static gateway and Discovery HTTP API against scripted replies at Discovery's Provider port.

Keep the actual paired ranking, cursor and failure replay open under [Customer #104](https://github.com/ISYS3462-Squad10HN/customer/issues/104), [Provider #117](https://github.com/ISYS3462-Squad10HN/provider/issues/117) and [Provider #179](https://github.com/ISYS3462-Squad10HN/provider/pull/179). Use both reviewed readers, verify real owner IDs and correlated replies, and record signed gateway and staging evidence separately. Keep Customer sends disabled until the paired replay passes. For rollback, disable browser sends first and let in-flight requests drain before turning off the reader.
