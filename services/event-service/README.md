# event-service

Regional events, favorites and notifications bounded context (CP SRS §2.5).

- **Events:** admin staff create and manage regional events with information and location (CP-EVENT-S01); content display restricted to active Premium customers.
- **Favorites:** only active Premium customers favorite individual events; favorites are persisted events (CP-EVENT-M01).
- **Notifications (Ultimo):** CP creates the Kafka topics and provides the agreed event and city information to PP (CP-EVENT-U01); a dedicated Kafka consumer receives PP's suggestion messages and displays notifications in the frontend only to eligible active Premium customers who favored that event (CP-EVENT-U02); notification timing coordinates the immediate case and the two-month trigger (CP-EVENT-U03) with duplicate-notification prevention documented in the API contract.
- **Real-time delivery:** in-app notification with event information, location, top-two provider data, and the room-search link for the event city (CP-EVENT-M02/M03).
- **Data stores:** events, favorites, notification dispatch state.

## Admin event lifecycle

[Issue #25](https://github.com/ISYS3462-Squad10HN/customer/issues/25) implements CP-EVENT-S01 against the [pinned event operations](https://github.com/ISYS3462-Squad10HN/api-contract/blob/c00d75cceb22726cd63342dfa939ef5b5a34ce52/API%20contracts/customer-portal.openapi.yaml#L522). The application use cases require an admin actor and validate the selected catalogue market, time zone and event dates. An event can start and end on the same local date.

A description or name edit changes the event revision and preserves the suggestion schedule. A change to the dates, market or time zone advances the schedule version. Removal records a tombstone and cancels pending work. The storage adapter must apply the event update and its job change in one transaction, conditional on the previous revision.

The [use-case tests](src/test/java/io/roomscanner/customer/event/application/EventAdministrationTest.java) use a synthetic market directory and store. The HTTP adapter still needs a trusted admin identity from the gateway, merge-patch validation and the production market directory. The PostgreSQL adapter, pending-job integration and admin screens remain part of #25. Customer read access is tracked in [#30](https://github.com/ISYS3462-Squad10HN/customer/issues/30).

### Admin HTTP and persistence slice

The opt-in HTTP adapter handles POST, JSON Merge PATCH and DELETE on event resources.
A PATCH omits a field to keep it; explicit null and unknown fields are rejected.
Admin authorization comes from the servlet's authenticated principal and `ADMIN` role, never from a request header.

The JDBC adapter uses the owned event database. A revision-checked update and the
durable schedule transition commit together; a losing concurrent write changes neither.
The migration is in `src/main/resources/db/event/V001__regional_event_administration.sql`.
The adapter does not dispatch jobs or send partner messages.

Keep `roomscanner.event.admin-http.enabled` off until verified gateway identity reaches the
servlet principal, a production `MarketDirectory` is supplied, and the migration is applied
to the event database. The background job adapter still needs to apply persisted schedule changes.
The HTTP tests exercise the servlet adapter; JDBC tests use an in-memory SQL database, not deployed PostgreSQL.
