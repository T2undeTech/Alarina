# Alarina — Project Status

This is the living status of the build. It is updated as part of closing
every branch, so the plan versions alongside the code. The Phase 1-10
`.docx` specs are historical planning artifacts and have drifted from the
codebase; where they disagree with the code, the code wins.

## Current position

- **Phase 6 — Security.** In progress.
- **Active work:** Stage 6.3, split into two sequential branches:
    - Branch 1: `security/password-policy` (this branch) — password rules at
      every set-point.
    - Branch 2: `security/token-revocation` — next, `tokenVersion` so a
      password change kills a stolen session.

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
- [~] 6.3 Password policy (Branch 1, in progress) + token revocation
  (Branch 2, next)
- [ ] 6.4 — RE-SCOPE FIRST: the MVC/REST error-separation target was
  deleted with the REST API; re-scope before executing.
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