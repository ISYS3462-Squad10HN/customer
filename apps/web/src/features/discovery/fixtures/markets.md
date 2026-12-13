# Discovery preview markets

The browser and the Spring Boot test application use the same UTF-8 tab-separated snapshot. Its columns are the RoomScanner preview code, display name, region, local name, source area ID and local region. Preserve assigned codes when updating the snapshot so saved links continue to resolve. Use the country and source area ID to reconcile names. Codes other than JP-TYO and KR-SEL are provisional and stay in the preview until partner registration.

Japan uses the [Code for Fukui local government CSV](https://github.com/code4fukui/localgovjp/blob/232edc3ae7b6e58d7cc931df6ee09dc7ce2c2257/localgovjp-utf8.csv) under [CC0](https://github.com/code4fukui/localgovjp/blob/232edc3ae7b6e58d7cc931df6ee09dc7ce2c2257/README.md#license). The snapshot includes 1,741 municipalities plus the Tokyo search market. Match the first five digits of lgcode to the area ID. Use the city and pref fields for the native names. English search labels use romanized kana with spelling and district overrides to keep saved searches stable. Six previous entries absent from this source are retired. Reserve JP-CAB, JP-CAE, JP-CDX, JP-CED, JP-CEV and JP-CNV so an old link cannot point to a different destination.

South Korea uses [tidycensuskr district data](https://github.com/cran/tidycensuskr/blob/00e0958c25a2ac9d482502f593a7c996ce8ba3b8/inst/extdata/lookup_district_code.csv). The snapshot uses the 2020-base rows, folds city subdivisions into their parent city, retains metropolitan districts and adds citywide markets. Gunwi appears under Daegu once. A catalogue entry identifies a place. Each provider still determines inventory.

The generated hotel pictures and sample listings are local demo data. The optional seventh column marks cities with sample inventory and supplies the base nightly USD rate for generated stays. Tokyo has its own fixed paging examples. Other markets return an empty result with links to sample cities in the same country.

Search and room availability cover stays from today through one year ahead in Japan and South Korea. January 2027 remains available for the pinned examples. To exercise a search timeout, pass `--fixture.outage-market=KR-SEL` to the fixture application. Omit the flag for normal Seoul results.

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
