# Alarina — Project Status

This is the living status of the build. It is updated as part of closing
every branch, so the plan versions alongside the code. The Phase 1-10
`.docx` specs are historical planning artifacts and have drifted from the
codebase; where they disagree with the code, the code wins.

## Current position

- **Phase 6 — Security.** In progress.
- **Last completed:** Stage 6.4 (`security/stage-6.4-error-pages`, merged) —
  styled HTML error pages replacing the JSON handler that was left over from
  the retired REST API, plus an auth-aware landing route (logged-in users go
  to their dashboard; a shared RoleDashboards helper serves both the login
  handler and the landing controller).
- **Next:** Stage 6.5 — secrets & dependency audit, Lombok removal headline.

## Phase checklist

- [x] Phase 1 — Requirements & problem definition
- [x] Phase 2 — Design (architecture, schema, UML, API/security)
- [x] Phase 3 — Environment setup (Java 17, Spring Boot, MySQL)
- [x] Phase 4 — Core backend (entities, services, JWT, AES)
- [x] Phase 4.5 — Addenda (fees, invitations, ratings)
- [x] Phase 5 — Thymeleaf UI (all pages, admin dashboard)
- [x] **Trust / moderation phase — DONE.** Bilateral ratings, fraud
  reporting, and admin moderation (warn / restrict / suspend /
  deactivate / reactivate) are built and merged. Enforcement is the
  per-request `ModerationEnforcementFilter` (deactivated users logged
  out immediately, suspended users confined) plus the moderation-aware
  login failure handler. This corrects an earlier plan that listed this
  phase as still upcoming; the plan had drifted from the code.
- [~] Phase 6 — Security. In progress (see below).
- [ ] Phase 7 — Paystack integration
- [ ] Phase 8 — Testing
- [ ] Phase 9 — Deployment
- [ ] Phase 10 — Post-launch

## Phase 6 — Security: stage detail

- [x] 6.0 Security reality audit (28-item gap table)
- [x] Secrets rotation & AES key versioning
- [x] REST API retirement (`/api/**` now deny-by-default)
- [x] 6.1 Security headers (incl. CSP Report-Only)
- [x] 6.2 Security audit log (logins, failed logins, admin seeding)
- [x] R2 — Record wrong attempts on all verification paths
  (`VERIFICATION_FAILED`)
- [x] R1 — Login/registration rate limiting (Bucket4j + Caffeine)
- [x] Fix broken CDN integrity hashes → self-hosted WebJars
- [x] 6.3 Password policy (single PasswordPolicy at all 3 set-points) +
  token revocation (`tokenVersion` stamped at login, compared per request,
  bumped on password change; null-reads-as-0 so existing sessions survived
  the deploy). Also excised the dead REST auth service (AuthService + DTOs +
  refresh-token machinery) - the fourth retired-REST control removed.
- [x] 6.4 — Re-scoped: the MVC/REST error-separation target was moot (REST
  gone). Real fix delivered: converted GlobalExceptionHandler from
  @RestControllerAdvice (JSON) to @ControllerAdvice returning styled error
  views; four convention templates (error/403, 404, 4xx, 5xx); deleted the
  dead handlers (auth trio, MethodArgumentNotValid, AccessDeniedException -
  each verified dead); auth-aware landing route + shared RoleDashboards
  helper. Catch census showed local catches dominate, so templates-via-error-
  dispatch is the headline and the converted advice is a rare-residual net.
- [ ] 6.5 — Secrets & dependency audit, including Lombok removal from the
  classpath (the build still runs a Lombok agent though no code uses
  it). Now also covers the Bootstrap / Bootstrap-Icons / Chart.js
  WebJars and the Caffeine dependency.
- [ ] 6.6 — IDOR & money-path audit (see findings register).
- [ ] 6.7 — Corrected Phase 6 checklist.

## Findings register (open, tracked — fix in their proper stage)

- Remove the now-stale `cdn.jsdelivr.net` entry from the Report-Only CSP
  (nothing loads from it after the WebJar migration).
- CSP inline-`<script>` extraction (Report-Only flags dashboard inline
  scripts) — Phase 7/8 template work; enforcement is a Phase 8 gate.
- `failed_attempts` on the delivery-confirmation entity is a
  counter-without-trigger (incremented, never enforced) — enforcement is a
  6.6 item; count from authoritative state, never from the best-effort
  audit log.
- Legacy tx 28: a PICKUP dispatched before the code feature has no code row
  and cannot complete through code entry (dev data).
- Pickups have no return path by design — verify the server also *rejects*
  return creation for pickups, not just a missing button (6.6).
- Stale test returns 31/33 (tx 77/79) sit IN_TRANSIT and spam the stale-
  return monitor every 30s — dev-data cleanup.
- Change-email may not redirect with `?emailChanged`, though the login page
  already renders that message — verify the redirect.
- Register `fullName` has no character constraint at all (accepts digits/
  symbols) — product decision, not security; noted only.
- Sliding session expiry: active users are logged out ~15 min after login
  regardless of activity (fixed absolute access-token expiry, no refresh in
  use). Expected behaviour is "stay logged in while active, log out on
  inactivity." Pre-existing since project start. Fix: sliding expiry —
  reissue the cookie with a fresh expiry per authenticated request, carrying
  the current `tokenVersion` so revocation still holds; review the 15-min
  value (aggressive for a marketplace). Own branch; verify against real code
  first. Not urgent.
- Excision greps must cover `src/test/` too, not just `src/main/` — the
  AuthService excision compiled clean on main but broke a test that
  referenced a deleted setter (caught by `test-compile`). Standing rule for
  any future dead-code removal.
- Consolidate per-request user work: the moderation filter and the JWT
  filter's version check each load/parse independently. Target one fresh
  user-read and one token-parse per request. Same family as the next item.
- Fix the `ModerationEnforcementFilter` javadoc: its "login-time snapshot"
  claim is false under stateless JWT (the principal is rebuilt fresh each
  request), so its fresh re-read is redundant — fold into the consolidation
  above when that file next opens.
- Admin force-logout lever: an admin action that bumps a user's
  `tokenVersion` to revoke all their sessions on demand. The mechanism now
  exists (revocation via version bump); only the admin-facing trigger is
  unbuilt. Register-only for now.
- Phase 8 MockMvc advice-proof test: the converted GlobalExceptionHandler
  (EntityValidation -> 400, InvalidState -> 409 -> error/4xx.html) is
  review/compile/regression-verified but has no live trigger - every
  entity-lookup path probed (admin users, notifications) guards the miss
  locally. Add a MockMvc test with a stubbed throwing controller as the
  deterministic proof. Manufactured trigger paths belong in tests, not prod.
- UI observation #5 (brand logo -> login) re-characterized: the navbar brand
  fragment in common/chrome.html is ALREADY role-aware inside the logged-in
  shells (BUYER/SELLER/ADMIN -> correct dashboards via sec:authorize). So the
  "logo sends logged-in users to login" symptom, if still reproducible, is a
  non-shell edge case to pin down during the UI-observations pass - not a
  blanket bug. Now that / is auth-aware, a brand link pointing at / would
  also resolve correctly.