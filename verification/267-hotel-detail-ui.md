# Hotel details, room listings and ratings (#267, #89)

Trace: CP-SEARCH-S03 and CP-RATING-S01–S04/M01–M03, [PMS Part 1](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/blob/main/technical-documents/pms-contract/01-search-operations.md), [PMS Part 5](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/blob/main/technical-documents/pms-contract/05-rating-operations.md) and [Customer #267](https://github.com/ISYS3462-Squad10HN/customer/issues/267). The web change is separate from adoption of the PMS rating contract.

## Reproduce the local checks

Use JavaScript runtime Node 26.15.1, the locked web dependencies and Chromium. On a clean checkout:

```powershell
npm --prefix apps/web ci --no-audit --no-fund
npm --prefix apps/web run lint
npm --prefix apps/web run test -- --maxWorkers=4
$env:VITE_PMS_MARKETS='[{"cityCode":"TH-BKK","countryCode":"TH","name":"Bangkok","timeZone":"Asia/Bangkok","squadCode":"SQUAD-9"}]'
npm --prefix apps/web run build
npm --prefix apps/web run preview -- --host 127.0.0.1 --port 4330 --strictPort
```

From another terminal, with a compatible `playwright-core` and Chromium installed, set `NODE_PATH` to the directory containing that package and `PLAYWRIGHT_CHROMIUM_EXECUTABLE` to the executable, then run `node verification/hotel-detail-browser.cjs`. The runner uses synthetic responses, intercepts the API, blocks external traffic and sends no writes. Stop the preview after the check.

## What the checks establish

- At 320, 390 and 1440 CSS pixels, a registered shared hotel appears in Search, opens the existing hotel room list via keyboard, and preserves the exact provider, branch, room and market in a cold room link. Saved dates and party/room quantities stay in navigation but cannot filter the read-only listing lookup; shared rooms never start ordinary Checkout.
- Hotel and Search distinguish a known rating, partial coverage, verified zero and explicit unavailability. An omitted or malformed rating cannot turn into zero or remove the room list. The real Discovery projection is a separate, opt-in server dependency.
- The standard signed-out hotel route never requests public review pages by default. An injected reader exercises the same hotel page with independent source scopes and paging, including a late discarded navigation reply, wrong-scope results, cursor restart, text-only rendering and unavailable versus empty. Private My Reviews is not read for this view.
- Keyboard retry restores the same hotel after an outage. An existing local room and quote handoff, and the separate PMS demo, retain their own behavior.

## Before rollout

Record exact compatible Discovery and portal versions, the accepted browser and PMS wire revisions, validated source/owner addressing, signed paired Testing and both portal directions under #98/#267. Do not turn on a review HTTP reader without the accepted public projection and cursor contract. The synthetic UI evidence does not verify live data, broker access, partner availability, payment or deployed sign-off.
