# service-discovery

Service instance registry used by the API Gateway to locate available microservice instances (BE-U06).

- **Responsibilities:** instance registration, health state, credential enforcement on connections so untrusted services cannot query the registry (BE-U06), returning no-instance responses in a controlled manner when no suitable instance is available (BE-U07).
- **Data stores:** registry store (in-memory with persistence, per design decision).
- **Communication:** REST; consumers are the API Gateway and registering services.
- **Technology:** decided per ADR at design stage.
