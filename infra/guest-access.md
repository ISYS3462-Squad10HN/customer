# Private guest access

This runbook covers the named guest accounts in [#245](https://github.com/ISYS3462-Squad10HN/customer/issues/245).
Use it with the [guest isolation task](https://github.com/ISYS3462-Squad10HN/customer/issues/206)
and [five-VM layout](five-vm-layout.md). Keep identities, public keys, private
endpoints and invitation details in the approved private channel.

## Access matrix

| Role | Intended access | Verification and recovery |
|---|---|---|
| Owner | Approved private guest administration and recovery | Keep an independently verified recovery path before changing access. Confirm guest health after a change |
| Teammate | Named account and per-device key on the approved Testing and Production guests | Verify the account, guest identity and approved guest role with the owner. Guest administration and Docker access confer guest-level control. Application releases and activation remain subject to reviewed CI/CD |
| Uninvited or revoked identity | No guest login or continuing affected access | The owner verifies denial for the designated rehearsal identity. For actual revocation, verify the required removals and denial separately across every affected approved guest, including the end of previously established access |
| Host management and storage | No teammate access to TrueNAS, NAS shares or the home LAN | The owner verifies the external isolation boundary under #206. Do not share private test destinations with teammates |

Private Tailscale access must remain limited to the approved guest path. Do
not expose SSH publicly or advertise the home subnet. A successful guest login
does not prove isolation from the host or other networks.
Guest administration does not authorize manual application releases or
activation. Use the reviewed CI/CD process for application deployment.

## Add or rotate access

1. The owner verifies the teammate's identity and receives the device's public
   key through the private channel. Verify the guest host key through the
   existing trusted channel before the first login.
2. The owner grants the intended private guest path and named guest account
   with the approved role. Keep the guest's administrative privileges separate
   from host management and storage access.
3. The teammate verifies their own login and expected guest role. The owner
   records the role, environment and result in the private record. Publish only
   a sanitized outcome and revision on #245.
4. For a planned key rotation, verify the replacement key first, then remove the
   old key from every affected approved guest and confirm it no longer grants
   login. Preserve unrelated keys and sessions. The owner keeps recovery
   access available throughout.

## Revoke and rehearse recovery

1. With the owner's approval, rehearse with a designated disposable identity.
   Confirm its intended login and the owner's independent recovery path first.
   Keep this rehearsal separate from planned key rotation and actual device
   or identity revocation.
2. In the rehearsal, apply the approved revocation procedure only to the
   disposable identity. For actual device or identity revocation, identify
   every affected approved guest, remove or disable both guest authorization
   and the private access grant, and end affected established sessions.
   Preserve unrelated accounts, keys and sessions in both cases.
3. Through the owner-approved procedure, verify guest authorization removal
   and private grant removal separately across the affected guests. A denied
   connection after both removals alone can mask stale guest authorization.
   Verify that previously established access has ended and new sessions cannot
   start. Confirm the owner's recovery access and guest health remain intact.
   Stop and use the protected recovery path if the owner loses access.
4. Record the separate outcomes, scope, environment, reviewer and recovery
   result without publishing keys, private addresses, identities or invitation
   links. Keep the rehearsal and remaining teammate checks open until the
   owner has performed them and an independent reviewer has verified the
   evidence.

The procedure describes required verification, not completed work. It does
not establish that any account, network grant or key has been changed. Keep
actual owner-approved revocation evidence and outstanding teammate access
open under #245, and workload and host isolation open under #206.
