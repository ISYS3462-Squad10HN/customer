# Web application composition

## Inputs

- [Web workspace](../../CONTEXT.md), [feature boundaries](../features/CONTEXT.md) and [shared code](../shared/CONTEXT.md).

## Process

Own the React entry, page composition, top-level providers and route setup here. Route modules render feature UI.

## Outputs

A browser entry point and route wiring in the web application.

## Check

Run the web build and verify the rendered page and its accessible landmark.

## Shared portal routes (#173)

`CustomerPortal.tsx` registers Discovery, Trips, order details and Inbox in the shared shell. A verified login can also supply `reviews: { service, eligibility }` to register the four owned Reviews routes. Missing review ports leave those pages unavailable; no fixture transport is installed by the production entry. The entry stays signed out until #14 supplies a verified session, a non-secret per-login key and stable authenticated services. Replace the key when the login changes. Pass only event suggestions authorized for that login. Missing data shows an unavailable message and an empty array shows the empty state. Booking updates remain under #28.

The portal places Reviews under the same per-login boundary as Trips. An unauthorized Reviews/eligibility or booking list/detail/recent read closes private views and calls optional `onUnauthorized` once for the session owner. Aborted or replaced-login/source operations cannot refuse the replacement session. A new verified login key is required to reopen private views. These local guards do not replace server authorization or implement #14's transport.

Acknowledged review writes discard retained Trips pages and revalidate a mounted list/order. The selected group and route remain intact; retained controls keep focus and a removed control falls back to the Trips heading. A list already open no longer replays a stale Back-focus intent after invalidation. An order's normal Back handoff is retained. The booking service remains authoritative for groups, review IDs and projection freshness. Owned order details use the typed presentation slot to render the review entry only after the supplied eligibility source responds; a date never grants permission.

For a combined review flow, run `npm run dev -- --config examples/reviews/vite.portal.config.ts --host 127.0.0.1 --port 5192 --strictPort`. This explicit synthetic entry supports held writes, replacement accounts and next-read refusal. After changing a refusal scenario, refresh the active feature to issue a new read. It does not proxy a live API.

For a local integration check, run `npm run dev -- --config examples/portal/vite.config.ts --host 127.0.0.1 --port 5188 --strictPort` from `apps/web`. This separate development entry uses synthetic accounts, orders and suggestions with no live API proxy.

1. Visit `/trips` as Guest, follow Sign in and switch the fixture to Premium. Open an order and use Back to return to Trips.
2. Open Inbox and press Enter on the Seoul link. Check that Search retains `country=KR&cityCode=KR-SEL` and that Back returns to the Inbox. The fixture deliberately returns no matching rooms.
3. Switch to Member to hide Premium content, then to Guest to verify protected routes. Check at 320, 360 and 1280 px. Reload resets the example to Guest.

`PortalLayout` renders the header, main landmark and one footer. Both bars share the RoomScanner Home link and the five destinations from `primaryNavigation`. Keep feature-specific links and role checks inside their routes. Pages should not add a second portal footer.

The [page inventory and wireframes](https://github.com/ISYS3462-Squad10HN/customer/pull/175) describe the screen owners and handoffs. `routes.ts` contains the browser path, selected navigation group and access rule for each page.

| Browser access | Destinations                                                                                                                                                            |
| -------------- | ----------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| Public         | Home, Search, provider rooms and room details, Privacy Policy (`/privacy`), Terms of Service (`/terms`), sign-in, registration, activation, recovery and SSO completion |
| Signed in      | Checkout, Trips and owned order/review entry, Events list, Inbox, Account, Profile, Premium and My reviews                                                              |
| Active Premium | Favourites; event detail also permits an authorized admin                                                                                                               |
| Admin          | Admin event list and create/edit routes                                                                                                                                 |

The signed-in shell reads `GET /api/memberships/me` through the same-origin authenticated transport. Pending or failed checks keep Premium routes locked and preserve the requested URL for retry. A changed session discards outstanding membership reads. The account screen displays the verified period and supports a manual refresh.

The ordinary portal registers local stay checkout and the owned order's bank check. Only the demo can select simulated payment or partner pages. See [customer recovery](../../../../docs/api/M2-Feature-Audit.md#customer-checkout-recovery) for the signed read and rollout order. A missing card configuration keeps Pay unavailable. A failed attempt stays linked to its order until the customer chooses to review fresh terms.

Premium checkout is disabled by default. The normal portal uses the reviewed, environment-specific HTTPS origin from Commerce payment configuration only when it matches this portal and sandbox card input is available. An unavailable card configuration can be retried explicitly without submitting checkout; purchase stays disabled until usable configuration returns. It reuses the card form without the simulator; the same normal web build works in either environment. The separate hosted checkout build flag `VITE_PREMIUM_SANDBOX_ORIGIN` remains for reviewed external hosted builds, not ordinary deployment. Web Locks coordinate attempts across tabs. The browser keeps the attempt key per customer and reuses it after an unknown outcome. Returning from checkout never grants Premium. Verify purchase, decline, retry and expiry with Commerce (#90) before closing #94 or #173.

Profile (`/account/profile`, #102) reads and saves the signed-in customer's details through `GET` and `PATCH /api/customers/me`. Only changed fields are sent. Commerce owns the membership shown there, so a slow or failed membership check never blocks the form. While Identity has the profile switched off, the page says that it is unavailable. It needs no build setting.

Continue with Google is hidden by default (#20). Set `VITE_SSO_GOOGLE=true` only for a build whose Identity service has SSO enabled and a Google client configured. CI selects it independently: protected-main Testing builds require `ROOMSCANNER_TESTING_GOOGLE_SIGN_IN=true`, and only a normal published Web release can request `ROOMSCANNER_PRODUCTION_GOOGLE_SIGN_IN=true` through the verified release caller. Neither flag is shared or enabled by default. Keep the Production option unset until both Identity backends and the separate normal-mode configuration/rollback transition have been independently accepted under #20/#207/#110. The display switch is not a backend-readiness or activation authorization. Google returns the browser to `/sign-in/complete`, which must be the redirect URI registered with Google and set in Identity. There, only `error=access_denied` counts as a cancelled sign-in; any other error is shown as a failure to retry. Neither calls Identity. Each visit to that page redeems a code once and remembers no answer. Leaving the page, or a sign-in or sign-out elsewhere, discards an answer that is still on its way. A build without Google opens the sign-in form at that address and sends nothing.

The event editor supports Seoul and Tokyo. Event detail lacks a saved flag, so Premium customers read it from the paged favourites list. While Inbox is open, authenticated stream hints trigger a fresh notifications read. Standard customers can see booking, refund and expiry updates. Only verified Premium customers can see event suggestions. Trips owns booking details and actions. See the [delivery map](../../../../services/notification-service/Delivery-flows.md). Verify live gateway, Notification, Event and Provider integration before claiming end-to-end coverage.

The Events list and Inbox are available to signed-in customers. Their feature code renders locked entries and filters restricted content according to the server response. The API owns access, entitlement, booking/review eligibility and data boundaries.

Register each feature page with `App` through `pages` keyed by route ID. Nam supplies `home` and `search` in #91. Pages receive the original in-app `href`, including its query, plus `navigate(href)`. They render inside the shared main landmark. Phong’s #14 session provider can pass its verified state as `session` and an optional `retrySession` callback. A successful sign-in resumes a recognized, permitted route from `returnTo` or opens Account. A Premium page also opens for a customer without Premium, because it explains what it needs. An admin page does not. A signed-out visitor to a protected page gets the sign-in form in its place. `openHref` in `routes.ts` decides that before the first render, and the address becomes `/sign-in?returnTo=…`. A returning customer keeps the address while the session is still being checked.

The link in an activation or reset email opens a new tab, so `returnDestination.ts` keeps the destination for it (#18, #19). It saves only the path and known selections of a protected page, in `localStorage`, for one hour. An address with any other parameter, such as a payment reference, is not saved, and the part after `#` never is. The value is checked again when it is read and removed at the next sign-in. Without it, for example on another device, the result page offers plain sign-in and says where to continue. When a protected page gets a new selection, add its name there.

`PortalRoot` restores the session after a page load (#82) through `features/sign-in/sessionKeeper.ts`. It asks Identity only if this browser has signed in before; a `localStorage` marker records that, and holds no token or identity. An expired or refused access token is refreshed once and the request repeated, so pages keep their state. One tab refreshes at a time (Web Locks), and a sign-out closes the session in the other tabs. Sign-out is on the Account page and reports success only after Identity confirms it.

Check the shell at 360 px and 1280 px, including a direct provider-room URL with its market query, reload and back/forward, keyboard skip and tab order, and a forbidden and missing route. Add real signed-in and partner evidence through the relevant feature PRs and [#117](https://github.com/ISYS3462-Squad10HN/customer/issues/117).
