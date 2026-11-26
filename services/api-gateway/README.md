# api-gateway

Controlled entry point for all external REST traffic; routes requests to backend microservices (BE-U05) using discovered service information (BE-U06).

- **Responsibilities:** request routing, rate limiting with defined scope/threshold/window and rejection response (BE-U04), controlled handling of unavailable destinations (BE-U07), fast-fail circuit breaking on unavailable login destinations with automatic recovery probing (BE-U08, CP-LOGIN-U06), JWE verification for authenticated routes.
- **Data stores:** none (stateless).
- **Communication:** REST to clients; REST toward services via service discovery; Kafka is not routed through the gateway (BE-U02 keeps inter-service traffic on the broker).
- **Technology:** decided per ADR at design stage.
