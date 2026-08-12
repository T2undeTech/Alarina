# Alarina — Project Status

This is the living status of the build. It is updated as part of closing
every branch, so the plan versions alongside the code. The Phase 1-10
`.docx` specs are historical planning artifacts and have drifted from the
codebase; where they disagree with the code, the code wins.

## Current position

- **Phase 6 — Security. COMPLETE.** (See the Phase 6 close note below.)
- **Two-code Local Dispatch split. COMPLETE** (`feature/handover-code-local-
  dispatch`, merged). Added the identity code to both legs, corrected the
  delivery-code copy, and routed each code to the party who uses it. Resolves
  the LOCAL_DISPATCH code-recipient finding. See the feature note in the
  register below.
- **Last completed:** the two-code split - identity code (rider's doorstep
  check, shown to both parties, never entered, no lock) added alongside the
  existing delivery/collection code (the receiver's private release key) on the
  forward AND return legs; the return collection code rerouted to go directly
  to the seller (the enterer) instead of relayed via the buyer; and a
  display-scope bug fixed (the forward identity card lingered after a mandated
  return - now retired the moment a return exists).
- **Next:** T2unde's call - the options on the table are Phase 7 (Paystack),
  the trust/moderation + admin-dashboard-redesign track, or the 6 UI
  observations. No default; pick per priority.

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
- [x] Phase 6 — Security. COMPLETE (see stage detail below).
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
- [x] 6.5 — Secrets & dependency audit. Removed Lombok (unused Spring
  Initializr scaffolding): the dependency, the spring-boot-maven-plugin
  exclude, and the whole maven-compiler-plugin block (its versionless Lombok
  processor-paths resolved from Boot's managed list, so a partial removal
  would have kept the agent alive - the Phase-3-era warnings are now gone,
  dependency:tree confirms Lombok is out of the whole graph). Every other
  dependency verified used/scoped (WebJars, jjwt, Bucket4j, Caffeine, Tika,
  Cloudinary, MySQL, H2-test). Secrets: all env-var references, only literals
  are the deliberate Phase-7 Paystack placeholders. Actuator kept - config is
  deliberate (exposure=health,info; details when-authorized; probes on) and
  secured (/actuator/env returns 401).
- [x] 6.6 — IDOR & money-path audit. PASSED, zero authorization findings.
  Tier 1 (money movement - fund/dispatch/receipt/collection in
  EscrowEngineService): all four are true counterparty checks (load THIS
  transaction, compare caller to ITS buyer/seller). Tier 2 (state
  transitions): Cancellation via shared requirePartyAndGetCounterparty /
  requireCounterparty helpers (incl. requester-can't-approve-own); Dispute
  and Return admin families via first-line shared role-guards. Tier 3
  (enumeration-complete across all five money services): every by-id method
  is party-gated, admin-gated, or internal-with-gated-callers -
  createDisputeForEscalatedReturn confirmed internal-only (three ReturnService
  callers, zero controllers). Item 1 (failed_attempts) fixed both legs via
  the delivery-code lockout. Item 2 (pickup-return) was a stale note -
  corrected. Audit surfaced the LOCAL_DISPATCH code-recipient question
  (registered).
- [x] Locked-code admin reset + user request-unlock (`feature/locked-code-
  admin-reset`, merged). Closes the lockout's "contact support" unkept-promise
    - a locked code's message now points at a real capability, not just the
      indirect dispute channel. All THREE lockable surfaces (buyer-forward and
      seller-pickup on the shared DeliveryConfirmation counter, seller-return on
      the ReturnRequest counter) - covering only two would have recreated the
      partial-coverage gap the lockout fixed, since verifyCode serves the pickup
      enterer too. User side: the confirm card morphs to "Request unlock" (nullable
      flag = single source of truth for button state) -> notifies admins -> "Request
      sent"; three server-side guards per request endpoint (party, locked-state,
      not-already-requested - the disabled button is never the guard). Admin side: a
      "Locked Codes" queue showing each locked code's parties + failed-attempt audit
      context (IP + timestamp) as the identity check; reset clears the counter + flag
      (two atomic writes) and writes a best-effort SECURITY_EVENT audit row (reused
      the coarse enum's catch-all, no new value), then notifies the enterer. Verified
      live end to end on all surfaces. LESSON (durable): under
      spring.jpa.open-in-view=false, any new page/notification touching lazy
      associations must load them explicitly - the queue queries use JOIN FETCH (more
      reliable than @EntityGraph on a derived query for a post-write re-render), and
      the reset service resolves the notify-target user INSIDE its transaction (so the
      controller never dereferences a lazy proxy, and enterer-resolution logic lives
      in the service where it belongs). Three lazy-loading spots were found and fixed
      during verification.
- [x] 6.7 — Phase 6 close. Confirmed every stage above (6.0-6.6) and both
  feature branches (delivery-code lockout, admin-reset + request-unlock)
  shipped and verified against real behaviour, not just the spec. The stage
  was scoped as a review/close, not a re-audit: the 6.0 gap table was the
  problem-snapshot at Phase 6's start, and its resolved half is already in
  this checklist while its unresolved half is the register below - so
  re-confirming closed items has no value. One small loose end was closed
  here on its own branch: the stale cdn.jsdelivr.net entry removed from the
  Report-Only CSP (all assets now WebJar-hosted; verified no template
  references it, header confirmed clean, nothing broke). Everything else
  outstanding is consciously deferred with a reason and target phase - see
  the register.

## Findings register (open, tracked — fix in their proper stage)

- [RESOLVED] Stale `cdn.jsdelivr.net` entry removed from the Report-Only CSP
  (`security/csp-stale-entry`, merged). Verified no template references it
  (empty grep of templates), removed the host from script-src/style-src/
  font-src, confirmed the header is clean and pages still render from
  WebJars. Kept Cloudinary in img-src and 'unsafe-inline' in style-src
  (separate concerns).
- CSP inline-`<script>` extraction (Report-Only flags dashboard inline
  scripts) — Phase 7/8 template work; enforcement is a Phase 8 gate.
- [RESOLVED] `failed_attempts` counter-without-trigger — fixed by
  `security/delivery-code-lockout` on BOTH legs (forward via the existing
  DeliveryConfirmation counter; return via a new returnCodeFailedAttempts
  column). Locks at 5, counts from the row field (not the log), increments
  survive rollback via REQUIRES_NEW + self-proxy. Verified at the DB level.
- Legacy tx 28: a PICKUP dispatched before the code feature has no code row
  and cannot complete through code entry (dev data).
- [RESOLVED - STALE NOTE] Pickup-return rejection: not a gap. Pickup returns
  are an intentional, lifecycle-handled case (own fee exemption in
  markShipped, code-based handover, admin-lever refusals). The original
  "pickups have no return path" note predated the return system being
  extended to cover pickups.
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
- Two health front doors: /api/health (static, kept at REST retirement for
  deployment probes) now duplicates /actuator/health (DB-aware, standard,
  probe-grouped, returns UP/DOWN with a real database check). Lean: actuator
  wins; retire HealthController at 6.7 or Phase-9 prep - noting that retiring
  it empties /api/** (reopens the API chain-shape question) and that
  /api/info's version/environment output would need actuator info
  contributors configured, or accept the loss. Deliberate decision, not
  urgent.
- Dependency version / CVE-currency pass before launch: jjwt 0.12.3,
  Bucket4j 8.9.0, Caffeine 3.1.8, Tika 2.9.1, Cloudinary 2.4.0 are pinned.
  Check for newer/patched versions at Phase 8/9.
- [RESOLVED] Admin reset for locked delivery/return codes + one-tap "request
  unlock" (B2) - shipped as `feature/locked-code-admin-reset` (merged).
  Covers all three lockable surfaces; admin "Locked Codes" queue with the
  VERIFICATION_FAILED audit context as the identity check; reset clears the
  counter + flag and writes a SECURITY_EVENT row. Closed the lockout's
  "contact support" unkept-promise. (Full detail in the stage checklist above.)
- [RESOLVED] Two-code split for Local Dispatch and symmetric returns
  (`feature/handover-code-local-dispatch`, merged). Separated an IDENTITY code
  (shown to both parties, matched by the rider at delivery offline, never
  entered on the platform, no lock) from the existing DELIVERY/COLLECTION code
  (the receiver's private release key, entered on the platform, keeping all its
  lockout/reset/request-unlock machinery). Two locks on two doors: the delivery
  code stops a receiver falsely denying receipt; the identity code stops the
  rider handing to the wrong person. Shipped on BOTH legs - forward (seller
  ships, buyer receives: identity to both, delivery-code copy corrected from the
  wrong "give it to the rider" to "your private release key, entered here") and
  return (buyer ships, seller receives, roles flipped: identity to both, and the
  return collection code rerouted to go DIRECTLY to the seller who enters it,
  instead of relayed via the buyer). Naming: kept the internal field
  deliveryCode and user-facing "delivery code" unchanged (only "identity code"
  is new) to avoid churning the lockout machinery. A display-scope bug caught in
  UI verification was fixed in the same feature - see the note two items below.
- [RESOLVED] Code-recipient finding - resolved by the two-code split above.
  PICKUP was already sound (buyer receives the collection code, seller enters
  it). LOCAL_DISPATCH is now fixed on both legs: forward, the delivery-code copy
  no longer says "give it to the rider" (the buyer enters it; the new identity
  code is the rider-facing one); return, the collection code goes directly to
  the seller (the enterer) instead of being relayed via the buyer. Each code now
  reaches the party who uses it.
- [RESOLVED] Lingering forward identity card after a mandated return (caught in
  UI verification of the two-code split, fixed in the same feature). A dispute-
  mandated return leaves the transaction in DISPATCHED, so the forward identity
  card - gated on DISPATCHED - lingered alongside the new return identity card:
  two identity codes visible at once. Fixed by gating the forward card on
  returnRequest == null. The reasoning that makes the simple guard exactly right
  (not merely adequate): a return can only follow a DELIVERED item (a
  NOT_DELIVERED buyer's-favour resolution yields a refund, not a return), so any
  return's existence proves the forward handover already happened and the forward
  identity code is permanently spent - the card retires the moment the return row
  is created (at the admin's resolve click), before the buyer ships. A later-
  voided return does not resurrect the card (correct). The DEFERRED delivery-hold
  case (no return yet; the rider may still arrive) correctly keeps the forward
  card visible. Display-scope fix per the display-scope invariant - the identity
  code has no verification path, so hiding fully retires it; no data nulled
  (verified: identity_code untouched in the DB after resolve).
- [OPEN - THESIS] Algorithm 3.3 (Local Dispatch delivery flow) revision. The
  thesis's delivery-flow algorithm/pseudocode predates the two-code split and
  describes only the single delivery code. Revise it to include the identity
  code (the rider's doorstep identity check on both legs) and the corrected code
  routing (each code to the party who uses it). This is a thesis DOCUMENT edit,
  not a code change - the code is done and merged. Stays open until the thesis
  edit is made; do not surface in any current code deliverable.
- Blank submissions currently count as a wrong delivery-code attempt (a blank
  isn't a guess). Small refinement; not scoped into the lockout branch.
- Carrier-details validation in markShipped is unconditional, but pickups
  have no carrier - verify the pickup return shipping step doesn't demand
  carrier details (UX-only; authorization and money unaffected).
- Free-text support ticketing: deliberately NOT built (a locked-code
  "request unlock" is a structured signal, not a message thread). If real
  ticketing is ever wanted, it needs its own dedicated design.

  ## Phase 7 — Paystack Payments

### Stage 1: Funding (real payment in) — [COMPLETE, VERIFIED]

Replaced the simulated `fundEscrow` flip with real Paystack sandbox funding,
verified end-to-end. Branch: `feature/paystack-payments`.

**What shipped:**
- Paystack config as env-var references (`application.properties`), values
  supplied locally. `webhook-secret` defaults to the secret key (Paystack signs
  webhooks with the secret key — there is no separate webhook secret; the
  scaffolding's `webhookSecret` property was Stripe-shaped drift, confirmed
  against Paystack docs).
- `PaystackService.initializePayment` / `verifyPayment`: real HTTP via
  `RestClient` (bounded 5s/30s timeouts), Bearer secret key, amount in kobo
  (`longValueExact()` out, `movePointLeft(2)` in), Paystack envelope parsed via
  JsonNode, boundary status normalization (Paystack's lowercase `success` →
  canonical `SUCCESSFUL` — nothing outside `service/paystack/` sees Paystack's
  spelling), `PaymentGatewayException` on any non-2xx / `status:false` / empty.
- `EscrowEngineService.initiatePayment(txId, buyer)`: gates (party, ACCEPTED,
  LOCAL_DISPATCH consent), reuse-or-abandon-and-replace the PENDING Payment
  (Paystack references are single-use), one-amount computation (agreed + buyer
  fee, the exact old `fundEscrow` figure) stored on the Payment AND sent to
  Paystack, `ALARINA-{txId}-{shortUuid}` reference, HTTP call outside any DB
  transaction (two `@Transactional` write helpers around it), returns the
  checkout URL. New nullable `Payment.authorizationUrl` column (stored at
  initiate, redirected-to on repeat-click, nulled at every terminal status).
- `EscrowEngineService.confirmPayment(reference)`: the shared IDEMPOTENT funnel
  both the webhook and the callback call. Row-locked lookup
  (`findByGatewayReferenceForUpdate`, PESSIMISTIC_WRITE — serializes the
  webhook/callback race so only one caller funds), PENDING-only gate, Paystack
  verify as source of truth, amount check (verified kobo == Payment amount,
  `compareTo`), then Payment SUCCESSFUL + EscrowRecord HELD (holds agreed amount,
  not the fee) + tx ACCEPTED→PAID + seller notified. Charged-but-not-fundable
  branch (tx no longer ACCEPTED, e.g. cancelled after initiate): records the
  Payment SUCCESSFUL and logs a grep-able `CHARGED-BUT-NOT-FUNDED` marker; no
  escrow; buyer owed a refund (manual reconciliation until Stage 3).
- `WebhookController` (`POST /webhooks/paystack`): raw-body HMAC-SHA512 keyed
  with the secret key, hex, constant-time (`MessageDigest.isEqual`), verify
  BEFORE parse. 4-way response: invalid sig → 401; processed/duplicate → 200;
  `PermanentPaymentException` (reference matches no Payment) → 200 + ERROR log;
  transient → 500 (Paystack redelivers into the idempotent confirm). Both
  charge.success and charge.failed funnel through `confirmPayment` (verify-is-
  truth — never mark FAILED on the event's word, because Paystack allows a
  declined-card retry under the same reference). CSRF-exempt + permitAll, made
  legitimate by the HMAC.
- `PaymentCallbackController` (`GET /payments/{txId}/callback`): cosmetic browser
  return (Pin 4 — webhook is source of truth). Idempotent backup `confirmPayment`,
  then an outcome-aware flash read back from the Payment status (SUCCESSFUL →
  green "escrow is funded"; FAILED/ABANDONED → red "wasn't completed, no money
  taken"; else neutral). Redirects to the buyer transaction page.
- Retired the synchronous `fundEscrow` entirely (its only caller rerouted).

**Verified end-to-end (live sandbox, via ngrok):**
- Success: buyer funds → real Paystack checkout → charge.success webhook (200,
  HMAC-verified) → tx PAID, EscrowRecord HELD at the agreed amount, seller
  notified, buyer lands on the transaction page with the green flash.
- Failure: declined payment → tx stays ACCEPTED, no escrow, no funds moved.

**Known interim (honest):**
- Charged-but-not-funded payments (charged after the deal left ACCEPTED) are
  recorded + marked with the `CHARGED-BUT-NOT-FUNDED` log marker and reconciled
  manually until Stage 3 wires `initiateRefund` to auto-refund them.

**Register (deferred, no code change):**
- Optional NGN currency assertion in the Paystack adapter.
- Stale stored checkout URL → abandon old Payment + fresh reference + new
  initialize (staleness refinement; the reuse path is correct as-is).
- `confirmPayment` holds the row lock across the verify HTTP call (accepted
  trade-off for correctness).
- Two near-simultaneous Fund clicks can both create a PENDING Payment (cosmetic
  orphan; money-safe via the row lock + ACCEPTED gate; future cleanup sweep).
- `/payments/*/callback` is an unauthenticated verify-trigger (nuisance-level;
  future Bucket4j rate-limit sweep if warranted).
- Paystack source-IP allowlisting (production webhook hardening on top of HMAC).

**Dev-workflow notes (no production impact):**
- ngrok free-tier URL changes on restart → re-register the webhook +
  `PUBLIC_BASE_URL` each session.
- Paystack test mode declines large amounts (~₦707k) → use small amounts (~₦10k)
  for test payments.
- Two hostnames in webhook testing (localhost + ngrok); sessions are per-host, so
  browser flows crossing Paystack must be driven through the ngrok host or the
  post-callback redirect bounces to login. One hostname in production.