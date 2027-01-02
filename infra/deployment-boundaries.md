# Deployment boundaries

This matrix records the intended access and storage boundaries for the
[five-VM layout](five-vm-layout.md). The [VM overlay](compose.vm.yml) binds
service ports to the private guest address. Network policy must enforce the
allowed peers at the guest network boundary. Compose alone does not establish
that a remote connection is denied.

The isolated [Testing stack](testing-cd/README.md) runs separately.
Its [ingress overlay](compose.testing-ingress.yml) exposes nginx on loopback.
Its fixture and relay access is limited to the separately approved Testing
configuration. Do not copy Production credentials or enable a fixture to
verify this matrix.

## Network and storage matrix

The roles below describe the target layout. Record the actual result, revision
and reviewer separately for each environment.

| Source role | Destination and purpose | Intended access | Storage boundary |
|---|---|---|---|
| Visitor | Approved tunnel and nginx, then Web | Allow the approved ingress path | No access to guest storage or private service ports |
| Web | Gateway on Infrastructure | Allow application requests | No database, Redis or broker access |
| Gateway | Registered application services and private registry | Allow the configured service routes and discovery | Session revocation access is limited to the configured Identity Redis permissions |
| Backend A and Backend B services | Private registry on Infrastructure | Allow authenticated registration and discovery | Each service uses its own database role, Redis and broker principal |
| Each service | Its assigned PostgreSQL databases and Redis | Allow only the service's own stores | Identity replicas share the approved directory, shards and session store. Other services cannot read those stores |
| Services with a broker exchange | Kafka on Infrastructure | Allow authenticated TLS and the approved topics and consumer groups | Restrict each principal to its assigned topics and groups |
| Deployment operator | Assigned guest and approved release inputs | Allow the scoped deployment identity and verified host key | Deployment root and environment files are operator-owned. Keep release records and backups private |
| Guest or workload | Host management, NAS shares, home LAN, unrelated service stores | Deny | No host shares or unrelated mounts |
| Unapproved client | Private service, data, broker, registry or ingress ports | Deny | No access to runtime settings or deployment records |
| Customer Portal | Shared PMS | Only the separately agreed partner interface | PMS storage and credentials remain with its owner |

The [local data ownership and networks](CONTEXT.md#local-data-ownership)
describe the Compose model. The five-VM layout places Identity and Reviews
replicas on both backend guests, with their respective shared state. Confirm
the actual placement and network rules with the operator before recording
acceptance. The PMS role is independently provisioned.

## Credentials and rotation

- Provision separate environment files and credentials on each guest using the
  [release runbook](../scripts/release/CONTEXT.md#roll-out-on-a-private-guest).
  Restrict the role and environment files to the operator. Keep the deployment
  identity separate from runtime identities and verify the guest host key.
- Give each service only its database role, Redis credentials and Kafka
  principal. Keep bootstrap administrator credentials with the operator.
  Replicas that share an authoritative store must use the matching approved
  settings. Keep the broker's private key with the broker and distribute only
  the public CA certificate to clients.
- Rotate credentials through an approved change with the store and service
  owners. Keep a protected recovery copy of the prior configuration, coordinate
  the store and dependent clients, and verify readiness and the permitted
  operations before retiring the old credential. Record the result without
  recording values. Follow the Identity key guidance in the
  [VM runbook](five-vm-layout.md#turn-on-sign-in). Do not replace the sealing
  key as an ordinary password rotation.

## Acceptance record

- Record guest OS and Docker/Compose readiness for each assigned role. Obtain
  separate evidence from the PMS owner.
- Record the scoped deployment identity and host-key verification, the allowed
  application paths and the denied guest, share and unrelated network paths.
  Verify the actual guest and workload boundaries through the approved
  operator procedure. A missing mount alone does not establish network denial.
- Record credential ownership, rotation and recovery verification without
  publishing addresses, keys, passwords, logs or customer data.
- Link the reviewed revision, independent feedback and environment result to
  [#206](https://github.com/ISYS3462-Squad10HN/customer/issues/206). Keep
  unverified checks open. The matrix is a source-level design and does not
  establish a signed deployment or completed rotation.
