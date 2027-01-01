# Testing private engagement handoff

The gateway verifies the Identity token and revocation, removes browser-supplied
private headers and passes only verified claims to the matching service. Event
and Inbox use different credentials. The browser bearer and refresh cookie are
never forwarded on these hops.

## Rollout

1. Obtain independent approval for the Gateway and the session adapters in
   #505. Deploy signed images from main through the Testing controller.
2. Generate two distinct high-entropy credentials in protected storage. Set
   `GATEWAY_EVENT_SECRET` and `GATEWAY_NOTIFICATION_SECRET` in the gateway's
   protected `.env.testing-gateway` file. Set the matching values for the
   receiving services without exposing them in logs or source.
3. Configure Notification's dedicated read-only Identity revocation account.
   Verify that it can check only the required revocation keys and that the
   account cannot write. Enable the receiving session adapters only after
   their private network and credentials have been verified.
4. Test a signed customer, admin catalogue access, customer-only favourites,
   a revoked session and a missing revocation store. Verify that forged headers
   cannot change the identity. Check that the other gateway routes stay healthy.
5. Configure the Event market directory, Commerce entitlement exchange, the
   mutually authenticated Event-to-Notification transport and eligibility
   checks separately. Do not enable suggestion delivery until those checks and
   the signed Testing acceptance have passed.

## Rollback

Disable the receiving adapters and remove the gateway credentials from the
protected Testing configuration. Recreate only the affected services using
their signed image overlay. Preserve database rows and broker offsets.
Production does not receive these Testing credentials.
