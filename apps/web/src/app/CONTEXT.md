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

`CustomerPortal.tsx` registers Discovery, Trips, order details and Inbox in the shared shell. Add future feature pages to its route map. The production entry stays signed out until #14 supplies a verified session, a non-secret per-login key and a stable authenticated booking service. Replace the key when the login changes. Pass only event suggestions authorized for that login. Missing data shows an unavailable message and an empty array shows the empty state. Booking updates remain under #28.

For a local integration check, run `npm run dev -- --config examples/portal/vite.config.ts --host 127.0.0.1 --port 5188 --strictPort` from `apps/web`. This separate development entry uses synthetic accounts, orders and suggestions with no live API proxy.

1. Visit `/trips` as Guest, follow Sign in and switch the fixture to Premium. Open an order and use Back to return to Trips.
2. Open Inbox and press Enter on the Seoul link. Check that Search retains `country=KR&cityCode=KR-SEL` and that Back returns to the Inbox. The fixture deliberately returns no matching rooms.
3. Switch to Member to hide Premium content, then to Guest to verify protected routes. Check at 320, 360 and 1280 px. Reload resets the example to Guest.

`PortalLayout` renders the header, main landmark and one footer. Both bars share the RoomScanner Home link and the five destinations from `primaryNavigation`. Keep feature-specific links and role checks inside their routes. Pages should not add a second portal footer.

The [page inventory and wireframes](https://github.com/ISYS3462-Squad10HN/customer/pull/175) describe the screen owners and handoffs. `routes.ts` contains the browser path, selected navigation group and access rule for each page.

| Browser access | Destinations |
| --- | --- |
| Public | Home, Search, provider rooms and room details, Privacy Policy (`/privacy`), Terms of Service (`/terms`), sign-in, registration, activation, recovery and SSO completion |
| Signed in | Checkout, Trips and owned order/review entry, Events list, Inbox, Account, Profile, Premium and My reviews |
| Active Premium | Favourites; event detail also permits an authorized admin |
| Admin | Admin event list and create/edit routes |

The Events list and Inbox are available to signed-in customers. Their feature code renders locked entries and filters restricted content according to the server response. The API owns access, entitlement, booking/review eligibility and data boundaries.

Register each feature page with `App` through `pages` keyed by route ID. Nam supplies `home` and `search` in #91. Pages receive the original in-app `href`, including its query, plus `navigate(href)`. They render inside the shared main landmark. Phong’s #14 session provider can pass its verified state as `session` and an optional `retrySession` callback. A successful sign-in resumes a recognized, permitted route from `returnTo` or opens Account.

Check the shell at 360 px and 1280 px, including a direct provider-room URL with its market query, reload and back/forward, keyboard skip and tab order, and a forbidden and missing route. Add real signed-in and partner evidence through the relevant feature PRs and [#117](https://github.com/ISYS3462-Squad10HN/customer/issues/117).
