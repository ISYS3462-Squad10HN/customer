# Planned five-VM layout

| VM | Customer Portal responsibility | Deployment boundary |
|---|---|---|
| 1 · Backend A | Identity replica 1, Discovery, Commerce and Reviews replica 1, their allocated stores | Private service network. Verify process and data failure separately. |
| 2 · Backend B | Identity replica 2, Regional Engagement and Reviews replica 2, directory and allocated stores | Private service network. Unreplicated store loss can interrupt affected operations. |
| 3 · Frontend | Static customer web app | Publish frontend traffic through the agreed HTTPS entry point. |
| 4 · Infrastructure | CP gateway, CP registry and squad Kafka | Restrict Eureka, Kafka and management connections by service identity. |
| 5 · PMS | Shared PMS runtime and data | Joint configuration and ACLs depend on the squad agreement. |

The local Compose stack validates the CP process boundary on one machine. Its service names and ports are for local use. The [service release workflow](../scripts/release/CONTEXT.md) supports a single Compose host. Use private addressing and environment-specific configuration when implementing this multi-host topology.
