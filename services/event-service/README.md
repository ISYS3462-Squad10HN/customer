# event-service

Regional events, favorites and notifications bounded context (CP SRS §2.5).

- **Events:** admin staff create and manage regional events with information and location (CP-EVENT-S01); content display restricted to active Premium customers.
- **Favorites:** only active Premium customers favorite individual events; favorites are persisted events (CP-EVENT-M01).
- **Notifications (Ultimo):** CP creates the Kafka topics and provides the agreed event and city information to PP (CP-EVENT-U01); a dedicated Kafka consumer receives PP's suggestion messages and displays notifications in the frontend only to eligible active Premium customers who favored that event (CP-EVENT-U02); notification timing coordinates the immediate case and the two-month trigger (CP-EVENT-U03) with duplicate-notification prevention documented in the API contract.
- **Real-time delivery:** in-app notification with event information, location, top-two provider data, and the room-search link for the event city (CP-EVENT-M02/M03).
- **Data stores:** events, favorites, notification dispatch state.
