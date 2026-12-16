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
