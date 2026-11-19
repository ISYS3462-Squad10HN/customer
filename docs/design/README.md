# M1 Design Deliverables — checklist

Milestone 1 (2026-12-04 18:00). Evidence required by M1-D01/D02, M1-P01…P04, ARCH-D01…D06.

- [ ] **Design report** — explains entities, relationships, feature coverage; documents decisions (optional but recommended for the interview)
- [ ] **Complete data model** — every CP feature mapped to entities/relationships (registration, login/session, profile, search, premium/events, reviews/ratings, bookings/payments, sharding layout, Redis routing keys)
- [ ] **1 backend container diagram** — microservices, Kafka, API Gateway, service discovery, Redis, databases (per-service), PP boundary, SSO provider, payment gateway, PMS
- [ ] **1 frontend container diagram**
- [ ] **2 backend component diagrams** — chosen microservices must interact with **PP AND an external system** (e.g., Booking Coordination ↔ PP Kafka + payment gateway; Reviews ↔ PP Kafka request/response)
- [ ] **2 frontend component diagrams** — headless: business-domain component + its headless component (ARCH-D03)
- [ ] **Responsibilities, technology, protocol per channel** on every diagram (REST / Socket / Kafka) — ARCH-D05
- [ ] **Six-quality justification** — 2 advantages + 2 limitations each for maintainability, extensibility, resilience, scalability, security, performance (M1-P03), concrete examples
- [ ] **Project Charter** in docs/charter/ (before M1 — P4)
- [ ] Consistent terminology across report/diagrams/data model (M1-P04)
