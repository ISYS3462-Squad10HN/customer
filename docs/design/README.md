# M1 Design Deliverables — checklist

Milestone 1 (2026-12-04 18:00). Evidence required by M1-D01/D02, M1-P01…P04, ARCH-D01…D06.

[Review findings and verification](M1-Review-2026-11-24.md) · [Requirements coverage](Requirements-Coverage.md)

[CP–PP integration decisions after PP review](CP-PP-Integration-Decisions.md)

[UX wireframes](UX-Wireframes.md) · [Interview walkthrough](Interview-Walkthrough.md) · [Submission readiness](M1-Submission-Readiness.md)

- [ ] **Design report** covering entities, relationships and feature coverage. Written interview rationale can support the report.
- [ ] **Complete data model** — every CP feature mapped to entities/relationships (registration, login/session, profile, search, premium/events, reviews/ratings, bookings/payments, sharding layout, Redis routing keys)
- [ ] **1 backend container diagram** — microservices, Kafka, API Gateway, service discovery, Redis, databases (per-service), PP boundary, SSO provider, payment gateway, PMS
- [ ] **1 frontend container diagram**
- [ ] **2 backend component diagrams**. Each selected service shows internal components interacting with each other, with PP and with an external system. The draft selects Commerce (PP and Stripe) and Regional Engagement (PP and email).
- [ ] **2 frontend component diagrams** — headless: business-domain component + its headless component (ARCH-D03)
- [ ] **Responsibilities, technology, protocol per channel** on every diagram (REST / Socket / Kafka) — ARCH-D05
- [ ] **Six-quality justification** — 2 advantages + 2 limitations each for maintainability, extensibility, resilience, scalability, security, performance (M1-P03), concrete examples
- [ ] **Project Charter** in docs/charter/ (before M1 — P4)
- [ ] Consistent terminology across report/diagrams/data model (M1-P04)
- [ ] Separate two-squad PMS contract, with a matching copy in each squad's repository
