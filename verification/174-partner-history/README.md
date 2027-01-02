# Partner history duplicate orders

The [mobile](mobile.png) and [desktop](desktop.png) captures use a local,
isolated Chromium component harness with synthetic PMS responses. Two entries
identify the same order, and one identifies a separate stay. The ambiguous
order is withheld while the separate stay remains available.

Chrome at 390 and 1280 pixels showed no horizontal overflow. Tab reached
Refresh stays and Enter requested the list again. The captures use the portal
styles and page container. No live partner, signed Testing deployment or
screen reader was involved.

The regression is covered by `PmsStay.test.tsx`, including case variants and
an unreadable duplicate. The existing status message remains available to
assistive technology. [MDN Map](https://developer.mozilla.org/en-US/docs/Web/JavaScript/Reference/Global_Objects/Map)
is widely available. The [WAI status message guidance](https://www.w3.org/WAI/WCAG22/Understanding/status-messages.html)
informed the review.
