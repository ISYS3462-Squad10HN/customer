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

A wrong name stops the script before it looks for Docker. `ROOMSCANNER_IMAGE_TAG` selects another image tag. The script first prints the commit, the versions of Node, Docker and Compose, and the ID, build time and recorded revision of every image. Keep these lines with the result.

### What a run may touch

[identity-failover-stack.mjs](identity-failover-stack.mjs) handles the stack, and [its tests](../scripts/ci/identity-failover.test.mjs) run on every pull request with a stand-in for Docker.

- **Own resources only.** Each run has a random project name and random loopback ports, so two runs can work at the same time. Every container, network and volume carries a label with a second random value, which only this run knows. The script pauses, kills and starts containers by the IDs that it created, and removes only what has its label.
- **Nothing existing.** Before the start, the script asks Compose for the names it will use. It stops without a change if one of them is taken on this computer, also by something that Compose did not make.
- **Checked before anything runs.** The script creates all parts first and starts them only when each one has its label. So a volume that appears in between is not written to, and is not removed.
- **This computer only.** The Docker engine must be a socket or pipe of this computer. An SSH or TCP address is refused, and Docker or Compose settings of the shell are not passed on.
- **Complete cleanup.** If the creation stops halfway, Docker still finishes some containers seconds later. The cleanup then goes on until it has found nothing for 10 seconds.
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

"Back" means that identity-1, identity-2 and the gateway each gave three good answers in a row. The script asks both instances directly for this, so a healthy one cannot hide the other. After the directory was lost, each question uses a new unknown address, which only the directory can answer. A returned instance must also answer sign-ins that come through the gateway. Every recovery has a limit, and a good answer after the limit counts as a failure.

## Result on 1 January 2027

All twelve scenarios passed on one Windows PC with synthetic customers, as two runs at the same time. "Back" lists identity-1, identity-2 and the gateway.

| Lost part | While it was down | Back after |
| --- | --- | --- |
| Shard A, frozen | 503 in 4.0 s, then in 15-143 ms; 16 of 16 sign-ins on shard B worked | 9.5 s, 9.5 s, 9.6 s |
| Shard A, stopped | 503 in 3.0 s, then in 10-17 ms; 12 of 12 sign-ins on shard B worked | 9.0 s, 9.1 s, 9.1 s |
| Directory, frozen, no route in Redis | 503 in 4.0 s | 0.4 s, 0.4 s, 0.4 s |
| Redis, stopped | 503 in at most 6.0 s | 1.0 s, 0.8 s, 3.0 s |
| Both Identity instances, stopped | 503 in 2.0 s | 4.3 s, 5.3 s, 5.7 s |

| Lost instance | Failed sign-ins | Serving through the gateway again |
| --- | --- | --- |
| Stopped | 4 of 177 got 503, the last one sent 2.6 s after the loss | after 19.7 s |
| Frozen | 3 of 110 got 504, the last one sent 0.5 s after the loss | after 34.4 s |

The number of failed sign-ins depends on when the gateway next checks its instances, which it does every 5 seconds. Other runs of the stopped instance lost between 0 and 7 sign-ins, the last one sent 4.4 s after the loss. The return also varies: in three runs the gateway used a stopped instance again after 13 to 27 s and a frozen one after 18 to 39 s.

As a control on 31 December, the stopped instance was also lost with the gateway's health check switched off. The gateway still used it after 18 seconds, and the script failed as it should.

### Ownership on a real Docker engine

Checked on 1 January 2027 with throwaway resources that had the name of a part of the stack:

| Taken name | Taken before the run | Appeared between the check and the creation |
| --- | --- | --- |
| Volume with a file in it | Refused, no changing command sent | Refused before anything started, the file was still there |
| Network | Refused, no changing command sent | Refused before anything started |
| Container | Refused, no changing command sent | Refused before anything started |

Each time the run removed only its own parts. A creation that was cut off after 0.45 seconds also left nothing behind. Without the longer cleanup, four containers appeared 3 to 5 seconds after the failure and stayed.

### What was tested

| Part | Version |
| --- | --- |
| Script | `a8a80686b686c37f108ae5d07ec162d9bcaae6d4`, no local changes |
| Tools | Node 26.15.1, Docker 29.10.1 linux/amd64, Compose 5.8.1 |
| Identity | built from `e9a5a5fd31adcd7839584069569cb81ad58959b3`, image `sha256:70bc63fad47b` |
| Gateway | built from `e9a5a5fd31adcd7839584069569cb81ad58959b3`, image `sha256:dd54e2110845` |
| Registry | built on 29 December, revision not recorded, image `sha256:79cc225e8985` |
| PostgreSQL | `postgres:17-alpine`, `sha256:cc4e2396139b` |
| Redis | `redis:7.4-alpine`, `sha256:7f7d30b7fdd0` |

The code of both services at `e9a5a5fd` is the same as on `main` at `52d81483`. These images were not built with the commands above, because the PC worked without the Maven repository:

- Maven 3.8.5 and JDK 23 compiled the jars for Java 23. They ran on Java 25.
- Identity had `lz4-java` 1.16.0 and `snappy-java` 1.1.10.12, each one version older than on `main`.

## What this does not show

Every part runs on one computer, so there is no network failure between servers, no nginx and no Cloudflare. #95 still needs the same outages on signed Testing, with the two Identity instances on their own servers. The deployment owner stops and starts the parts there. This script must not be pointed at a shared server.
