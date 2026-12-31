# Discovery preview markets

The browser and the Spring Boot test application use the same UTF-8 tab-separated snapshot. Its columns are the RoomScanner preview code, display name, region, local name, source area ID and local region. Preserve assigned codes when updating the snapshot so saved links continue to resolve. Use the country and source area ID to reconcile names. Codes other than JP-TYO and KR-SEL are provisional and stay in the preview until partner registration.

Japan uses the [Code for Fukui local government CSV](https://github.com/code4fukui/localgovjp/blob/232edc3ae7b6e58d7cc931df6ee09dc7ce2c2257/localgovjp-utf8.csv) under [CC0](https://github.com/code4fukui/localgovjp/blob/232edc3ae7b6e58d7cc931df6ee09dc7ce2c2257/README.md#license). The snapshot includes 1,741 municipalities plus the Tokyo search market. Match the first five digits of lgcode to the area ID. Use the city and pref fields for the native names. English search labels use romanized kana with spelling and district overrides to keep saved searches stable. Six previous entries absent from this source are retired. Reserve JP-CAB, JP-CAE, JP-CDX, JP-CED, JP-CEV and JP-CNV so an old link cannot point to a different destination.

South Korea uses [tidycensuskr district data](https://github.com/cran/tidycensuskr/blob/00e0958c25a2ac9d482502f593a7c996ce8ba3b8/inst/extdata/lookup_district_code.csv). The snapshot uses the 2020-base rows, folds city subdivisions into their parent city, retains metropolitan districts and adds citywide markets. Gunwi appears under Daegu once. A catalogue entry identifies a place. Each provider still determines inventory.

## Discovery demo for #91 and #89

The seventh column sets a base nightly rate in USD. The 29 rows with a rate provide 356 synthetic providers, 445 branches and 619 room listings without dates. Tokyo has 20 providers, Yokohama in Kanagawa has 13 and the other 27 cities have 12 each. The preview reuses sample images. A city without a rate normally returns an empty result with links to sample markets in the same country.

Availability covers stays from today through one year ahead in Japan and South Korea. January 2027 remains available for the pinned API tests. A Friday or Saturday night reduces stock at the eight additional properties in each city. Checkout does not count as a night. Prices are estimates until Checkout obtains a quote.

### Branches and maps for #89

The test-only `branches.tsv` contains tab-separated market code, provider UUID, comma-separated room types, branch UUID, public address, latitude and longitude. The room types identify the current fixtures within a provider and market. The wire response identifies rooms by their own IDs. The address and pin are synthetic and may point near real buildings. A dash means no published address or pin.

The fixture returns the optional `branchId` and `branchAddress` fields from the shared Room schema. Sample coordinates stay out of API responses and production builds. The preview requests visible map tiles from [OpenStreetMap](https://www.openstreetmap.org/copyright). Google Maps opens only on user action. Outside the fixture, the link searches for the public address and the UI does not infer coordinates.

- Open Tokyo Akasaka Hotel. The double and twin rooms have different addresses. Select a bed type to put its branch first. Reload a detail link and change the dates. The branch stays selected.
- Tokyo Bay Hotel operates in Tokyo and Yokohama, Kanagawa. Moving its Tokyo room link to Yokohama returns a missing room. Substituting a different branch UUID in a detail link prevents Checkout.
- Tokyo Yanaka House omits its address. The room remains usable without a map or copy button.
- Block map tiles and check that the address and external link remain usable. Retry the map after restoring access. If clipboard permission is denied, the address is selectable.

### Reproduce the local demo

Run these PowerShell commands from the customer repository in separate terminals with Java 25 and Node 26. The two failure flags are optional. They apply only to the test application. Restarting the fixture resets its one-time failures.

```powershell
mvn -pl services/registry-client-security -am -DskipTests install
mvn -pl services/discovery-service spring-boot:test-run "-Dspring-boot.run.main-class=io.roomscanner.customer.discovery.fixtures.FixtureDiscoveryApplication" "-Dspring-boot.run.arguments=--server.port=18429 --eureka.client.enabled=false --fixture.retry-market=JP-AMX --fixture.outage-market=JP-AAB"
```

```powershell
$env:WEB_DISCOVERY_FIXTURE_TARGET = 'http://127.0.0.1:18429'
npm --prefix apps/web run dev -- --host 127.0.0.1 --port 4329 --strictPort
```

### Acceptance checks

| Scenario | Expected outcome |
| --- | --- |
| Tokyo without dates, then Load more | Ten providers per page, no duplicate IDs. Changing filters starts a new first page. |
| Tokyo, double bed, Wi-Fi and kitchen | Akasaka's amenities are split across rooms, so it drops out. Bay Hotel starts at USD 58 for four qualifying rooms, even though a cheaper twin exists. |
| Tokyo, double bed and all four services | Hikari Suites and Aoi Residence match. The matching room stays highlighted on reload. |
| Yokohama in Kanagawa, provider name `kUmO` | A Thursday night matches Kumo House. Extending checkout to Saturday removes it. A saved detail link for the longer stay shows zero availability and no Checkout link. |
| Change only the room link's city to Yokohama in Aomori | A missing listing (404) stays distinct from an empty stay. |
| Abashiri | Successful empty search with alternative cities. |
| Abiko with the outage flag | An upstream failure (503) shows a reference and Retry. Repeated attempts continue to fail. |
| Hakone with the retry flag | The first search, first Load more, first room list and first detail request each fail once per server process. Retry each step. The first page stays visible when Load more fails. |
| Invalid city and code, past check-in or more rooms than guests | Correct the criteria before continuing. A mismatched city and code sent to the API return 400. |
| Browser request stalls | Discovery stops waiting after ten seconds and offers retry. Navigating away cancels silently. |

Run `mvn -pl services/discovery-service -am verify` and `npm --prefix apps/web run coverage`. These cases exercise CP-SEARCH-S01/S02/S03 and M02/M03 locally. Real Provider Portal requests, the gateway and deployment still require separate evidence.

## MIT licence for tidycensuskr

Copyright (c) 2026 tidycensuskr authors

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
