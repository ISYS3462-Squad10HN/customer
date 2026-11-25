# Infrastructure

## Inputs

- Reference: [architecture and contracts](../architecture/CONTEXT.md), [local usage](../BOOTSTRAP.md), and the [five-VM layout](five-vm-layout.md).
- Working: service or exchange, deployment boundary and required dependencies.

## Process

1. Use [API gateway](api-gateway/CONTEXT.md) and [Eureka](discovery-server/CONTEXT.md) for their respective responsibilities.
2. Keep local development in compose.dev.yml and its images under docker. Keep real partner credentials and configuration outside versioned files.
3. Verify process readiness, discovery and failures. Add messaging and datastore integration under the corresponding feature.

## Outputs

Validated local container or infrastructure changes with bounded health and network checks.

## Check

Build and run the Compose stack and execute smoke-stack.sh in an environment with Docker access.
