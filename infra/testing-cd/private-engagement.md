# Testing private Event suggestions

This optional overlay enables the signed Event, Commerce, Gateway and
Notification services on the isolated Testing stack. It uses the existing
PP suggestion topics, the Commerce entitlement exchange and a dedicated
mutual TLS network. Production has no corresponding overlay.

## Prerequisites

- Merge and independently review #505, #537 and #538. Deploy their signed
  main images through the Testing controller. The provider fixture must have
  `FIXTURE_EVENTS=true` and the approved event topic ACLs from
  `provider-fixture.sh`.
- Confirm Event migrations V001–V004 and Notification migrations V1–V2 in
  their own databases. Apply missing migrations only to the isolated
  Testing database as its owning role. Stop on partial or unexpected schema.
- Check the signed gateway and Commerce images, the existing Testing
  session and Stripe sandbox checkout, and the dedicated Redis and TLS
  network boundaries. Do not enable Notification mail or external traffic.

## Prepare

On the authorized Testing guest, run `engagement-certs.sh` as root. It
creates a new root-only staging directory and refuses to replace an existing
one. It generates a short-lived CA and distinct workload certificates and
removes the CA private key after signing. Keep all staged environment files
private. Check the certificate expiry and workload URI and DNS names.

Install the reviewed `compose.engagement.yml` as
`/srv/roomscanner-feature-test/compose.engagement.yml`. Install the staged
`gateway.env`, `event.env`, `notification.env` and `redis.env` as
`.env.testing-engagement-gateway`, `.env.testing-engagement-event`,
`.env.testing-engagement-notification` and `.env.testing-engagement-redis`
in that stack directory. Preserve existing environment files. Use root
ownership and mode 0640 with the deployment group for these files.

Install the staged `event.p12` and `notification.p12` under
`/etc/roomscanner-testing/engagement` with root ownership, group 10001 and
mode 0440. Install `ca.crt` there as a root-owned public certificate.
Keep the directory root-owned with mode 0755 so the deployment user can
inspect file metadata. The two workloads receive only their
own key. Install the reviewed Testing controller under its existing
deployment lock before installing the overlay. The controller verifies
the exact mounts and private network.

Install the environment and certificate files before the overlay. Add the
read-only Redis account with `engagement-redis-acl.py --apply` and verify it
without arguments. The script refuses to replace an existing account.
Under the exclusive deployment lock, create
`engagement-config.pending` in the state directory as the deployment user
with the JSON value `{"action":"armed"}` and mode 0600. Install the
root-owned overlay last. The marker blocks ordinary deployments until the
configuration change is verified.

## Activate

1. Validate the Compose configuration without printing it. Verify that
   `engagement-private` is internal and contains only Event and Notification.
   Both listeners bind to their private network aliases and publish no ports.
2. Run the reviewed controller as the deployment user with
   `--engagement-config apply`. It takes the exclusive deployment lock,
   checks the accepted signed image IDs, and recreates only Commerce, Event,
   Notification and Gateway. It verifies live network membership, read-only
   mounts, listener settings and service health. It never recreates Redis.
3. Verify the signed session before testing the suggestion journey. Do not print expanded Compose configuration.
4. As the `event` role in the Testing `event` database, run
   `engagement-seoul-fixture.sql` in a transaction. It inserts only the
   named synthetic event and refuses an identifier collision.
5. With an isolated Premium customer, favourite the fixture through
   `PUT /api/events/50800000-0000-4000-8000-000000000001/favorite`.
   Check the correlated request and PP reply, then poll `GET /api/notifications`.
   Confirm one `EVENT_ROOMS_SUGGESTED` item with the Seoul event and ranked
   providers. Replay the same reply and confirm no duplicate.
6. Check a different customer and a revoked session. Remove the favourite
   and verify the old item is no longer visible in history or the stream.
   Verify an unavailable eligibility service hides the item and retries
   delivery. Record only synthetic IDs and status evidence.

The overlay replaces the default Redis readiness check with the opt-in
`revocationStore` check. It issues only `EXISTS` on a synthetic revocation
key, with a two-second timeout. A missing response or Redis error makes
readiness fail. The reader keeps its restricted ACL and cannot run `INFO`.

## Rollback

Under the deployment lock, mark the configuration pending and remove the
overlay. Run the reviewed controller as the deployment user with
`--engagement-config revert`. It recreates only the four affected services
with their accepted signed images and clears the marker after verification.
A failed activation restores the base configuration and leaves the marker
in place until this revert completes. Remove the dedicated Redis reader after
Notification is stopped. Preserve Event and Notification records and broker offsets.
Keep the certificate material private until no running workload uses it.
The synthetic fixture may remain for later verification.

## Transport deadlines

The Testing overlay sets JDK HTTPS request and response deadlines at JVM
startup. The private listener refuses to start without bounded deadlines.
Clients bound the entire response body and verify both the certificate chain
and the peer workload URI during the TLS handshake. Hostname verification
remains enabled. Restarting a service without these settings fails closed.

## Optional Testing catalogue for #25 and #114

Only the Testing operator should load these synthetic examples after the signed release checks above. Check the target independently. The transaction setting confirms operator intent and does not identify the host. Run from this directory with psql connected to the Testing event database as the event role.

```sql
\set ON_ERROR_STOP on
BEGIN;
SET LOCAL roomscanner.testing_event_catalogue = 'roomscanner-testing';
\i engagement-catalogue.sql
WITH event_days AS (
  SELECT event_id, city_code, name, time_zone, start_date, end_date,
         statement_timestamp() AT TIME ZONE time_zone AS local_now
  FROM regional_event
  WHERE event_id BETWEEN '50800000-0000-4000-8000-000000000001' AND '50800000-0000-4000-8000-000000000006'
    AND deleted_at IS NULL
)
SELECT city_code, name, time_zone, start_date, end_date, local_now::date AS local_today,
       (start_date - interval '2 months' - interval '1 day') AS cutoff_local,
       CASE
         WHEN local_now::date > end_date THEN NULL
         WHEN greatest(local_now::date, start_date) = end_date THEN end_date + 1
         ELSE end_date
       END AS fixture_checkout,
       CASE
         WHEN local_now::date > end_date THEN 'ended'
         WHEN local_now < start_date - interval '2 months' - interval '1 day' THEN 'deferred'
         ELSE 'due now'
       END AS timing
FROM event_days
ORDER BY event_id;
-- Review six nondeleted examples before choosing COMMIT or ROLLBACK.
```

The original Seoul control stays intact. Repeating the script preserves dates and favourites. An edited, deleted or conflicting fixture aborts the statement. Dates are relative to first insertion in the event city. A later run does not refresh expired examples.

Repeat the SELECT at rehearsal time immediately before favouriting. Six nondeleted rows prove catalogue replay only. Compare each event with its city-local clock, using the [scheduler](../../services/event-service/src/main/java/io/roomscanner/customer/event/domain/FavouriteSuggestionSchedule.java) and the [Testing provider](provider/FixtureEventSuggestions.java).

- Use the Tokyo walk as ongoing only while local_today falls between start_date and end_date inclusive. Check the Seoul market has equal start and end dates and has not ended. For future Tokyo printmaking on 24–26 January, the fixture checks two nights with checkout on 26 January. If first requested on the last event day (or for a one-day event), the fixture checks one night and checks out the following day. An ended event has no stay. These are local fixture checks, not paired Provider Portal evidence.
- Only expect a deferred jazz or garden alert before local midnight one day before the start date minus two calendar months. From that cutoff through the end date an eligible favourite can trigger immediately. After the end date no new suggestion is due. A 3 January 2027 seed puts the jazz cutoff at 23 January 00:00 in Seoul. On 12 January the walk and one-day market have already ended.
- Stop a required scenario if its dates no longer apply. Request a separately approved fresh fixture. Preserve existing IDs, dates, schedules and favourites. Do not reset the catalogue.

Open All events with an isolated Premium account and check the applicable Tokyo and Seoul examples. Check Standard accounts see locked rows only. Favouriting is a separate action. The script sends no messages, grants no access and does not enable admin writes or shared markets.
