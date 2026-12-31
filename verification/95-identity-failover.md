# Sign-in while part of Identity is down

Related [#95](https://github.com/ISYS3462-Squad10HN/customer/issues/95). Requirements CP-LOGIN-U03, U04 and U06, and BE-U07 and U08. The limits come from the [Identity guide](../services/identity-service/README.md#local-sign-in-77).

## Local run

[identity-failover.mjs](identity-failover.mjs) starts the stack in [identity-failover.yml](identity-failover.yml), breaks one part at a time and removes the stack again. The stack has the gateway, the registry, two Identity instances, Redis, and separate PostgreSQL servers for the directory, shard A and shard B. It uses random keys and synthetic customers. It needs Docker with about 2 GB free and Node 22 or later.

Build the three images from the repository root, then run every scenario or only the ones you name:

```sh
for module in infra/api-gateway infra/service-registry services/identity-service; do
  name=${module##*/}
  docker build -f infra/docker/service.local.Dockerfile --build-arg MODULE_PATH=$module --build-arg ARTIFACT=$name \
    --label org.opencontainers.image.revision=$(git rev-parse HEAD) -t roomscanner/$name:local .
done
node verification/identity-failover.mjs
node verification/identity-failover.mjs frozenShard killedInstance
```

`ROOMSCANNER_IMAGE_TAG` selects another image tag. The script first prints the commit, the versions of Node, Docker and Compose, and the ID, build time and recorded revision of every image. Keep these lines with the result.

### What a run may touch

[identity-failover-stack.mjs](identity-failover-stack.mjs) handles the stack, and [its tests](../scripts/ci/identity-failover.test.mjs) run on every pull request with a stand-in for Docker.

- **Own resources only.** Each run has a random project name and random loopback ports, so two runs can work at the same time. It pauses, kills and starts containers only by the IDs that it created. It removes only its own project.
- **Nothing existing.** A run stops without a change if its project already has a container, network or volume.
- **This computer only.** The Docker engine must be a socket or pipe of this computer. An SSH or TCP address is refused, and Docker or Compose settings of the shell are not passed on.
- **Kept stacks.** `KEEP_STACK=1` leaves the stack running, so that you can read its logs. The script prints the command that removes it. If a run was cut off, find its project with `docker compose ls -a` and use the same command. Later runs never remove it.

## What it checks

| Scenario | Expected |
| --- | --- |
| `routing` | Sign-in by email and by phone reads one shard, never the other. The directory is read only when Redis has no route. Both instances take part. |
| `refusals` | A wrong password and an unknown account get the same 401. An incomplete request gets 400, a missing or false token 401. No refusal sets a cookie or returns a token. |
| `lockout` | Five wrong passwords, spread over both instances, lock the account on both. |
| `staleRoute` | A route has an expiry time. A route that points to another customer still opens the right account and is replaced. |
| `residenceChange` | After a move to another shard, sign-in reads only the new shard. |
| `frozenShard`, `stoppedShard` | Customers of shard A get 503 within 6 seconds, then at once while the breaker is open, also with a wrong password. Every sign-in on shard B works. Shard A comes back without a restart. |
| `frozenDirectory`, `stoppedRedis` | 503, and never a session. |
| `killedInstance`, `frozenInstance` | The gateway stops using the lost instance within 10 seconds. Until then, some sign-ins fail with 503 or 504 within 13 seconds. The instance serves again when it returns, without a failed sign-in. |
| `noInstance` | 503, then recovery. |

A frozen part accepts connections and never answers. That takes longer to notice than a stopped one.

"Back" means that identity-1, identity-2 and the gateway each gave three good answers in a row. The script asks both instances directly for this, so a healthy one cannot hide the other. After the directory was lost, each question uses a new unknown address, which only the directory can answer. A returned instance must also answer sign-ins that come through the gateway.

## Result on 31 December 2026

All twelve scenarios passed on `main` at `d55d72fd`, on one Windows PC with Docker Desktop. The gateway and Identity were built from that commit and ran on Java 25. The registry image was from 29 December.

| Lost part | While it was down | After it returned |
| --- | --- | --- |
| Shard A, frozen | 503 in 4.0 s, then in 11-14 ms; 16 of 16 sign-ins on shard B worked | steady after 11.2 s |
| Shard A, stopped | 503 in 3.0 s, then in 11-13 ms; 12 of 12 sign-ins on shard B worked | steady after 10.3 s |
| Directory, frozen, no route in Redis | 503 in 4.0 s | steady after 1.2 s |
| Redis, stopped | 503 in at most 6.0 s | steady after 1.5 s |
| One Identity instance, stopped | 4 of 190 sign-ins got 503, the last one sent 1.8 s after the loss | serving again after 15.0 s |
| One Identity instance, frozen | 4 of 84 sign-ins got 504, the last one sent 1.0 s after the loss | serving again after 28.5 s |
| Both Identity instances, stopped | 503 in 2.0 s | steady after 6.1 s |

The number of failed sign-ins depends on when the gateway next checks its instances, which it does every 5 seconds. Other runs of the stopped instance lost between 0 and 7 sign-ins, the last one sent 4.4 s after the loss.

As a control, the stopped instance was also lost with the gateway's health check switched off. The gateway still used it after 18 seconds, and the script failed as it should.

## What this does not show

Every part runs on one computer, so there is no network failure between servers, no nginx and no Cloudflare. #95 still needs the same outages on signed Testing, with the two Identity instances on their own servers. The deployment owner stops and starts the parts there. This script must not be pointed at a shared server.
