# Machine 3 frontend checks (#117)

Use the platform owner's [component release process](../scripts/release/CONTEXT.md) for DEP-M02 and DEP-U03. The [web image](../infra/docker/web.Dockerfile) serves the built SPA. The [HTTPS ingress](../infra/nginx/https.conf.template) fronts [web Nginx](../infra/docker/web.conf), which sends same-origin `/api/` traffic to the configured gateway. Confirm that the deployed gateway endpoint resolves from Machine 3. A successful local Compose run alone cannot establish the physical placement.

## Rerun

Use Node 26 and the exact release artifact. From the repository root run the following commands. For a local rebuild use `npm ci` followed by `npm run build` in `apps/web` first.

```sh
node --test verification/frontend-smoke.test.mjs
node verification/frontend-smoke.mjs apps/web/dist
node verification/frontend-smoke.mjs apps/web/dist "$PORTAL_ORIGIN" search
```

Supply the approved HTTPS origin without a path or credentials. The last command checks health, 16 direct URLs, shell revalidation, matching JS and CSS, each stylesheet the shell links outside `/assets` served for revalidation, an absent asset returning 404, and a public Seoul provider search through the gateway. Use the original build for byte comparison. If a different build is running, check release records before testing the UI. The local scan detects common private key, database URL, payment credential and configuration markers. It cannot prove that all possible secrets are absent. Also review the build inputs and release scan with the platform owner.

Use `e2e` in place of `search` **only** with the disposable [gateway overlay](../infra/e2e/gateway.yml). It probes Commerce readiness there. This does not verify Discovery or a deployed partner. Never put the overlay on the release target.

## Browser checks still required

To check the startup frame locally, run `npm run preview -- --host 127.0.0.1 --port 54331` in `apps/web` after building. With Playwright and Chromium available, run `node verification/web-startup.cjs` from the repository root. The check delays the app bundle and verifies that the frame appears, is replaced by the app, and gives way to the JavaScript-required message when scripting is disabled.

At 320, 360 and 1280 pixels use keyboard and pointer, check the active section and visible focus, reload a deep link, then use Back and Forward. In a test browser intercept one request per area with 503, remove the interception and retry. Do not interrupt a shared gateway. Record the observed message, retained input and resulting state. A returned SPA shell alone does not prove a working route or correct authorization.

| Workflow and owner issue | Observe on success and recovery |
| --- | --- |
| Sign-in, recovery and shared links (#14, #173) | Signed-out and signed-in destinations, sign-out removing private content, focus after a route change and a useful recovery error. |
| Home, search and room details (#91, #89) | Filters, market and dates survive retry. Open a room URL in a clean browser. Distinguish unavailable from zero results. |
| Checkout and Trips (#174, #99) | A failed response cannot cause a second charge. Check booking status separately from payment. Verify group, cursor and opener focus on return. |
| Premium and events (#94, #105, #111) | Check expiry, save and removal, then Inbox to the correct market. Use [#118](https://github.com/ISYS3462-Squad10HN/customer/issues/118) for live payment and partner evidence. |
| Admin (#25) | Test both an administrator and a forbidden customer. Validate unsaved input and recovery after an edit conflict. |
| Reuse (#115, #116) | Show dialog focus return, selection limits and both paged views. For FE-U01–U02 explain user control, error prevention and why retry preserves results. |

## Run record

On 13 December 2026 the local Vite production build from `2b5be5bedf64b48ad4bc41c861831c6a9b710ce0` passed the artifact check. The index SHA-256 was `49f8b596158625c5f550327b564d0db535bc808d7fc62d1ffb527abdb6487f55`. The three Node tests passed with temporary files and a loopback HTTP server. They cover both gateway modes, stale files, missing asset fallback, redirects, unavailable and malformed responses, and credential marker rejection.

No Machine 3 session or release was used. Before closing [#117](https://github.com/ISYS3462-Squad10HN/customer/issues/117), attach the web tag, commit, image digest, deployment configuration revision, machine and gateway confirmation, initial and repeat run logs, browser evidence, SRS mapping and independent review. Compare the final running topology with the C4 view.
