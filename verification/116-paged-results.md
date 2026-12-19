# Discovery and Trips paging check (#116)

On 13 December 2026 I tested web commit `6930541edd8f4bc5d2385100e6191da781aedee3` locally in Chrome. The base was [Trips #166](https://github.com/ISYS3462-Squad10HN/customer/pull/166) at `d486805`, including the [Discovery #195](https://github.com/ISYS3462-Squad10HN/customer/pull/195) UI. Search used synthetic responses and Trips used its portal fixture. No deployment or partner access was involved.

## What to show

| Component | Check | Reason |
| --- | --- | --- |
| Common dialog (#115) | Open Filters by keyboard, press Escape and check focus returns to Filters. | User control and freedom. Closing the dialog returns the user to the task. |
| Common multi-select (#115) | Select two feedback options with Space. The third disables until one is cleared. | Error prevention. The maximum is visible before submission. |
| Discovery (#91) | Keep the first card on a failed continuation. Retry with the same cursor. Focus moves to the first new provider. | Visibility of system status and recovery. A failed request cannot imply zero availability. |
| Trips (#99) | Append bookings, change sessions, then try unavailable, empty and unauthorized states. | Consistency and privacy. Paging works the same way across views while the booking list remains session-specific. |

The two common examples are local demonstrations. The business views both use [usePagedResults](../apps/web/src/shared/headless/usePagedResults.ts) for cancellation, cursor handling, duplicate IDs and retry. [Discovery](../apps/web/src/features/discovery/providerPaging.ts) supplies the search client and invalid-cursor handling. [Trips](../apps/web/src/features/trips/hooks/useTrips.ts) supplies its service, group and session memory. The hook owns no markup, global store or API URLs.

## Original check on 13 December

From `apps/web` with the locked Node 24 dependencies run `npm run format:check`, `npm run lint`, `npm run typecheck`, `npm run coverage` and `npx --no-install vite build`. All passed. Vitest ran 192 tests across 21 files. The repository coverage script measured 65/65 changed executable lines against `d486805`.

Start `npm run dev -- --config examples/trips/vite.portal.config.ts`. Repeat at 320, 360 and 1280 CSS pixels. All four checks above passed at all three widths without horizontal page overflow.

1. Open `/examples/headless-ui/` for the dialog and multi-select checks.
2. In a browser test intercept only `/api/providers/search` and open `/search?city=Tokyo&country=JP&cityCode=JP-TYO&checkInDate=2027-01-12&checkOutDate=2027-01-15&roomQuantity=1&adults=2&children=0`. Use the [paging test](../apps/web/src/features/discovery/providerPaging.test.ts) response shape. Return provider A with cursor `two`, then HTTP 503 on the first continuation. Press Enter on **Load more** and **Retry loading more**. Return A and B with a null cursor. The two continuation requests both used `two`, A appeared once and B received focus.
3. Open `/trips`. Use Enter on **Load more**. Focus moved to the first appended **View order status** button. Replacing the synthetic session restored the initial row count. The unavailable fixture offered Retry, empty showed no bookings and unauthorized hid every order. Returning to normal restored the first page.

## Recheck on 15 December after #196

The branch now includes [main at `4f4ba66`](https://github.com/ISYS3462-Squad10HN/customer/commit/4f4ba66e5c66c0add1322c49a983a6f5d1cd68bd). Discovery records how many pages loaded successfully and which provider the user opened. On Back it fetches those pages with fresh cursors. The [regression test](../apps/web/src/features/discovery/SearchInteractions.test.tsx) checks that a failed request followed by a retry counts as one page and that focus returns to the selected room link.

Codex ran the following checks locally in Chrome 159 at 320, 360 and 1280 CSS pixels. Search and room responses were synthetic. Trips used the portal fixture. All four checks passed at each width without horizontal page overflow.

1. Start `npm run dev` in `apps/web`. Open and reload the Tokyo search URL above. Intercept the search and provider room requests. Fail the first continuation with HTTP 503. The first card stays visible. Retry with Enter and return the first provider again plus a second provider with a valid UUID. Both requests use the same cursor, the first card appears once and the second card receives focus.
2. Open the second provider's rooms. Use browser Back, changing the first page's continuation cursor in the response. The browser requests page two with the new cursor, stops before page three and restores the selected provider's position and **View rooms** focus.
3. Hold the next Tokyo continuation while changing the search to Seoul. Release the Tokyo response. Seoul starts without a cursor and only the Seoul result remains.
4. Use the Trips fixture command above. Load more by keyboard. The list grows from six orders to seven and focuses the new order's status button. Replace the synthetic session. The new session starts with six orders. The unauthorized view shows none.

Formatting, lint, type checking, 354 tests in 36 files and the production build passed locally. Line coverage was 97.41%. The [issue](https://github.com/ISYS3462-Squad10HN/customer/issues/116) links the reviewed changes and CI runs.

## Node 26 migration check on 18 December 2026

At [2e1f9ee](https://github.com/ISYS3462-Squad10HN/customer/pull/253), Node 26.15.1 and npm 11.21.3 passed a clean install, formatting, lint, type checking and the production build. Vitest passed 670 tests across 47 files with 98.4% line coverage. [Required CI and image verification](https://github.com/ISYS3462-Squad10HN/customer/actions/runs/50318155499) and [Docker smoke](https://github.com/ISYS3462-Squad10HN/customer/actions/runs/50318155466) passed. The builder reported v26.15.1 and nginx served the health endpoint and application HTML.

This run covered the toolchain. The Chrome observations above belong to the original checks.

## Evidence still needed

For FE-L01–L05, FE-M02 and FE-U01–U02, attach review and deployed evidence to [#116](https://github.com/ISYS3462-Squad10HN/customer/issues/116) and [#117](https://github.com/ISYS3462-Squad10HN/customer/issues/117). The [C4 design](../docs/design/M2-C4-Views.md) also describes automatic paging on scroll. These views retain their explicit keyboard-accessible Load more control. Confirm the automatic trigger with the feature owners before claiming it.
