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

The Testing Discovery image carries a synthetic Provider Portal (PP). It receives the room-search and provider-rooms requests from Kafka and sends the contract's replies, so Discovery uses its real adapter. A second switch makes it answer Commerce's [booking messages](#bookings) too. It is off by default. Without it, the Testing image answers from the same data inside its own process. Production images contain neither, and [CI checks this](../scripts/ci/CONTEXT.md#testing-fixtures).

The stand-in signs in to Kafka as `pp-fixture`. Discovery's login can write requests and read replies, but cannot write replies. To turn it on, on Testing only:

1. Choose a new password of at least 16 letters, digits, `-` or `_` and set it as `FIXTURE_PROVIDER_KAFKA_PASSWORD` in the Testing environment file. Keep it out of Git.
2. On the Testing VM, first copy `data/provider-fixture.sh` into the stack's `data` folder. After `kafka-init` has finished, create the topics, login and permissions. The script is safe to run again:

   `docker compose ... run --rm --no-deps -e FIXTURE_PROVIDER_KAFKA_PASSWORD --entrypoint "bash /bootstrap/provider-fixture.sh" kafka-init`

3. On the Testing VM, copy the settings from `compose.provider-fixture.yml` into the guest's `compose.feature.yml`. The [deployer](../scripts/deploy/testing/README.md) loads only its three fixed Compose files, so a separate overlay would be dropped at the next deployment without an error. Elsewhere, add the overlay as the last Compose file. Then recreate Discovery and the gateway. On the Testing VM, also pass the deployer's generated `images.json` as the last `-f` file and use `--no-deps --no-build --pull never`. Otherwise the running images change and the next deployment stops. Discovery refuses to start if a topic or permission is missing.
4. Check that Kafka is really in use. The deployer's own Tokyo Bay check passes in both modes, so it does not prove this.
   1. Search Tokyo through the gateway. Find the request and the reply with the same `correlationId` on the two room-search topics.
   2. Use `kafka-acls.sh` to remove the `Write` permission of `User:pp-fixture` on `rs.pp.cp.room-search.reply`, then make a search you have not made before. It must answer 503 `SEARCH_UNAVAILABLE` with no hotels. Run `provider-fixture.sh` again to give the permission back.
   3. Roll back as described below and search once more to prove recovery.

Leave the stand-in off on the shared Testing site until this check has passed there. Adding it to the deployer belongs to [issue 229](https://github.com/ISYS3462-Squad10HN/customer/issues/229).

Keep `DISCOVERY_CATALOGUE_ROOMS` off on the shared Testing site. The room adapter accepts only Tokyo and Seoul. With the switch on, the stand-in refuses a search for any other city with `ERR_INVALID_LOCATION`, so the API answers 400 instead of offering hotels whose rooms cannot open. With the switch off, search still covers every sample city. The website offers only those two cities in Japan and Korea, because the contract has no message for a city list, and it refuses a typed link to another one.

Nam and Vinh agreed to turn rooms on for Tokyo and Seoul after the search check has passed on Testing. Check both cities from search to room list to a freshly opened room page with the same hotel and room IDs. Also check that a direct API search for another city, such as `JP-SPK`, is refused, that an outage has no fallback, that the switch is off by default, and that rollback works.

Testers choose when the reply arrives. For a search, type the phrase as the hotel name. For rooms, open the hotel in Tokyo or Seoul, with `DISCOVERY_CATALOGUE_ROOMS` on.

| Case | Search phrase | Hotel, Tokyo / Seoul | Expected result |
| --- | --- | --- | --- |
| No answer | `test no answer` | Mori Retreat / Sori Retreat | Unavailable |
| Slow, 3 seconds | `test slow answer` | None | The city's hotels, after a retry |
| Too late, 10 seconds | `test late answer` | Aoi Residence / Bom Residence | Unavailable, and the late reply is ignored |
| Sent twice | `test repeated answer` | Kumo House / Dalsoop House | Normal, with nothing shown twice |

### Partner cities through the PMS

The same image carries a synthetic PMS with its own switch and login, `pms-fixture`. To add it, also set `FIXTURE_PMS_KAFKA_PASSWORD`, pass it to `provider-fixture.sh` with a second `-e FIXTURE_PMS_KAFKA_PASSWORD`, and set `DISCOVERY_CATALOGUE_PMS` to `true`. It answers the city, hotel and room requests of [PMS Part 1](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/blob/0ebe479c/technical-documents/pms-contract/01-search-operations.md) for Hanoi, Da Nang and Bangkok. The website offers Hanoi; the API reaches all three.

Search Hanoi, then type a phrase as the hotel name or open a hotel:

| Case | Search phrase | Hotel | Expected result |
| --- | --- | --- | --- |
| Normal | `Lake` | Hanoi Lake Hotel | Hotels and rooms, with listed prices and a missing-photo message |
| No match | `no such hotel` | None | An empty result, not an error |
| No answer | `test no answer` | Hanoi Sen Retreat | Unavailable |
| Slow, 1 second | `test slow answer` | None | The city's hotels |
| Too late, 10 seconds | `test late answer` | Hanoi Tre Residence | Unavailable, and the late reply is ignored |
| Sent twice | `test repeated answer` | Hanoi May House | Normal, with nothing shown twice |
| PMS outage | `test unavailable` | Hanoi Offline Inn | Unavailable |
| Hotel withdrawn after the search | None | Hanoi Withdrawn Inn | Not found |
| Room withdrawn after the list | None | Hanoi Changing Inn, Twin Room | Not found |

The stand-in ignores `ANY` searches, because the Customer Portal does not send them.

### Older searches and rollback

A search without `matchMode` gets the contract's older matching, where one matching criterion is enough, and a reply without `matchMode`. `EXACT` requests get exact matching and the echo. `FULL_TEXT_V1` is not supported.

To roll back, turn [bookings](#bookings) and [partner bookings](#partner-bookings-through-the-pms) off first, then remove those settings and recreate the two services the same way. The topics and login can stay. Do this before the real PP connects to the Testing broker: two responders on the same topics would both answer each request. Never load the overlay or run the script on Production, where the real PP answers these topics.

### Bookings

With `FIXTURE_BOOKINGS=true` the stand-in also answers quote, create, status and cancel requests, sends the hotel's decisions and records settlement reports. It records each report once in memory and logs it. A report that is pending, failed or unknown counts as not settled, and no report changes a booking. Turn it on together with Commerce's Provider Portal link, [issue 369](https://github.com/ISYS3462-Squad10HN/customer/issues/369):

1. Run `kafka.sh` from that change, which creates the topics Commerce writes. Then run `provider-fixture.sh` again. It creates the reply topics, which Commerce needs in order to start.
2. Set `FIXTURE_BOOKINGS=true` and recreate Discovery. Its log says `The booking stand-in is ready`. If a topic is missing it logs a warning and tries again, while search and rooms keep working. A missing write permission shows only at the first answer.
3. Switch Commerce to Kafka with its own guide.

Testers choose the result by choosing the hotel. The name is the same in every sample city, after the city's name:

| Hotel in Japan | Hotel in South Korea | What happens |
|---|---|---|
| Nami Hostel | Nabi Hostel | The hotel declines after about 15 seconds. The payment is refunded. |
| Tsubaki Villa | Haebit Villa | The hotel confirms after about 15 seconds and cancels 30 seconds later. The payment is refunded. |
| Hikari Suites | Haneul Suites | The hotel never decides. The booking waits until the customer cancels. |
| Kiri Guesthouse | Nuri Guesthouse | The price arrives after 10 seconds, too late, so no booking can start. |
| Sora Inn | Boram Inn | The replies to the booking and to a cancellation get lost. Commerce recovers from the status and the outcome. |
| Kumo House | Dalsoop House | Every message arrives twice. The booking and the payment must still happen once. |
| Mori Retreat | Sori Retreat | The hotel confirms and then cancels, but the cancellation arrives first and the confirmation second. The payment is refunded and never released. |
| Aoi Residence | Bom Residence | Booking and cancellation replies take 25 seconds and status replies take 5. The hotel's confirmation arrives before them, and the booking must still happen once. |
| Any other | Any other | The hotel confirms after about 15 seconds. |

A customer can cancel while the booking waits or after it is confirmed.

The stand-in stores nothing. After a restart it reads the request topics again and reaches the same prices, booking IDs and decisions. It then sends every decision again, and Commerce ignores the ones it already has. This has limits:

- It forgets a booking when its messages expire after about seven days. A later cancellation may be refused or stay open in Commerce.
- Changing a sample price or a hotel's behaviour also changes how older bookings are read. Settle open bookings on Testing first.
- Bookings do not reduce the number of free rooms.
- Run one instance. A second one would answer every request again.

To turn bookings off, switch Commerce back first. Its guide lists the open orders to settle, because the simulated owner does not know them.

### Partner bookings through the PMS

With `FIXTURE_PMS_BOOKINGS=true` the synthetic PMS also gives prices, books, cancels and sends the outcomes of [PMS Parts 2 and 4](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/tree/0ebe479c/technical-documents/pms-contract). It needs the [partner search settings](#partner-cities-through-the-pms) as well. Turn it on together with Commerce's PMS link, [pull request 379](https://github.com/ISYS3462-Squad10HN/customer/pull/379):

1. Run `kafka.sh` from that change, which creates the topics Commerce reads. Then run `provider-fixture.sh` again. It creates the request topics.
2. Set `FIXTURE_PMS_BOOKINGS=true` and recreate Discovery. Its log says `The booking stand-in is ready to answer on [pms.booking...`.
3. Switch Commerce to the PMS with its own guide.

The partner page books one fixed hotel room, so testers choose the case by the number of rooms and nights. Everything else, such as 4 rooms or 1 room for 1 night, is normal: the hotel confirms after about 15 seconds, and a cancellation refunds the payment about 15 seconds later.

**1 room: the price**

| Nights | What happens |
|---|---|
| 2 | Every message of this order arrives twice. It must still be booked and refunded once. |
| 3 | The price arrives after 15 seconds, when Commerce has asked again. |
| 4 | No price arrives. Commerce gives up after about a minute. |
| 5 | The hotel is busy twice, then gives its price. |
| 6 | The hotel stays busy. Commerce gives up after about 20 seconds. |
| 7, 8, 9, 10, 11, 12 | The price is refused: `ROOM_NOT_FOUND`, `INVALID_DATE_RANGE`, `INVALID_QUANTITY`, `NOT_ENOUGH_ROOMS`, `INVALID_REQUEST`, `QUOTE_MISMATCH`. |
| 13 | A new price for an earlier order fails, because its payment page is still open. The first price is normal. |
| 14 | A new price for an earlier order is refused, because that order was paid. The first price is normal. |

**2 rooms: the result of the booking**

| Nights | What happens |
|---|---|
| 1 | The reply gets lost. The outcome tells the result after about 10 seconds. |
| 2 | The result is unknown, then booked. |
| 3 | The result is unknown, then the payment is refunded and nothing is booked. |
| 4 | The reply gets lost, then the hotel says that it was too late (`DEADLINE_EXPIRED`) and refunds. |
| 5 | The result stays unknown until the customer cancels. |
| 6 | The reply takes 25 seconds and arrives after the hotel's confirmation. |
| 7, 9, 10, 11, 13, 15, 16 | The booking is refused and the payment refunded: `ROOM_NOT_FOUND`, `QUOTE_EXPIRED`, `QUOTE_MISMATCH`, `QUOTE_SUPERSEDED`, `QUANTITY_EXCEEDS_GUESTS`, `PAYMENT_AMOUNT_MISMATCH`, `NOT_ENOUGH_ROOMS`. |
| 8, 12, 14 | The booking is refused without a refund: `QUOTE_NOT_FOUND`, `INVALID_REQUEST`, `PAYMENT_NOT_COMPLETED`. |

**3 rooms: after the booking.** Cancel the stay for 5 nights and more.

| Nights | What happens |
|---|---|
| 1 | The hotel never decides. |
| 2 | The hotel declines after about 15 seconds and refunds. |
| 3 | The hotel confirms, cancels 30 seconds later and refunds. |
| 4 | The same, but the outcomes arrive together with the newest first. |
| 5 | The refund fails. |
| 6 | The refund fails, then the hotel returns the money another way. |
| 7 | The refund succeeds, then the bank sends it back. |
| 8 | The stay is cancelled without a refund. |
| 9, 10, 11, 12 | The cancellation is refused: past check-in, wrong status, `BOOKING_ENDED`, `INVALID_REQUEST`. |
| 13 | The reply to the cancellation gets lost. The outcome arrives after about 10 seconds. |
| 14, 15 | The result of the cancellation is unknown, then cancelled (14) or refused (15). |

No payment page exists. PayPal does not know the test order, so go back to the site yourself. A customer who comes back in time counts as paid, and one who never comes back counts as not paid.

The limits of the [bookings](#bookings) above apply here too: nothing is stored, a restart sends the outcomes again, and bookings do not reduce the free rooms. To turn it off, switch Commerce back first.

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
