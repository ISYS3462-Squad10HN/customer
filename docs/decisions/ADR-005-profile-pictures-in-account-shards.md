# ADR-005: Profile pictures in the account shards

- **Status:** accepted when the pull request that adds this record is approved and merged
- **Date:** 2026-12-31
- **Deciders:** @mpe1903, @Vinhle1710, @ncpz, @khoile4058565, @s4045608
- **Tracking issue:** [#102](https://github.com/ISYS3462-Squad10HN/customer/issues/102). The code is in [PR #487](https://github.com/ISYS3462-Squad10HN/customer/pull/487)

## Context

A customer can upload a profile picture, and the server resizes it (CP-PROFILE-M01). The contract asks for a 256×256 WebP of at most 51,200 bytes and a short-lived link to it. The M1 design keeps these pictures in a private MinIO bucket. No MinIO runs in any environment of this portal, and nothing else in the design stores files: room photos and logos come from the web addresses that their owners publish.

An account lives in one of two shards and moves when its country belongs to the other one (CP-PROFILE-U02). Whatever belongs to the account has to move, fail and be deleted with it.

## Options considered

| | A table in the account shards | A private MinIO bucket (M1 design) |
| --- | --- | --- |
| **Owner** | Identity, in the databases it already owns | Identity, in a new store |
| **Moving an account** | one more table in the existing move, covered by its journal and recovery | a copy between a database and a bucket, with its own recovery |
| **Deleting an account** | the foreign key removes the picture | a separate cleanup, and a check for files without an account |
| **Capacity** | about 3 KB for a photo: 100,000 customers need about 300 MB, and never more than about 5 GB | the same bytes, outside PostgreSQL |
| **Backup and restore** | part of the shard's backup, always as old as the account | a second backup that can differ from the account |
| **Running it** | nothing new on the five machines | one more service, credentials and health check on VM 2. Its image can no longer be downloaded without an account |
| **Larger or more files later** | does not fit | fits |

## Decision

Identity stores the converted picture in the table `avatar`, in the same shard as the account. It never stores the uploaded file. `AvatarStore` is the only code that knows where pictures are kept.

MinIO is removed from the M2 design.

## Consequences

- Moving, deleting and restoring an account need no extra step for its picture.
- Pictures make the shards and their backups larger. A profile read does not load the picture: it only checks whether there is one.
- A photo passes through Identity. Each instance converts one at a time, so uploads cannot use up its memory.
- **Before the upgrade,** apply `db/shard/V8__avatar.sql` to both shards. The version before it works with the table.
- **Before going back,** turn the profile off and wait until no move is open. The older version does not know the table. If it moves an account, the picture of that account is deleted.
- Change this decision if pictures get larger than the contract allows today, or if another feature needs file storage. `AvatarStore` then gets a second implementation, and the existing rows are copied once.

## Affected requirements / contract entries

- CP-PROFILE-M01, CP-PROFILE-U02, BE-U03.
- `uploadMyAvatar` and `CustomerProfile.avatarUrl` in the merged Customer contract. They do not change.
- [M2 C4 views](../design/M2-C4-Views.md), [data model](../design/Customer-Data-Model.md), [five-VM layout](../../infra/five-vm-layout.md) and [Identity README](../../services/identity-service/README.md). The [M1 views](../design/C4-Views.md) stay as they were reviewed.
