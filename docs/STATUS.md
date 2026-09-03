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
- **Recently merged (this arc):** the inspection-window feature (Stages 1-6,
  PRs through #73); return-evidence confirmed already-complete (PR #74); the
  sidebar now shows the user's name not their email (PR #75); a live navbar
  clock showing day-date-year-time on all three bars (PR #76); and a KYC
  verification-status column on the admin User Management table, colour-coded
  Verified / Pending / Rejected / Not submitted, distinct from the moderation
  Status column (PR #78). Then phone numbers made unique like email addresses,
  with graceful duplicate rejection at signup and profile-edit
  (`fix/unique-phone-number`). Then the erasure tombstone's phone placeholder
  made unique per user (`fix/erasure-unique-placeholder`) — closing a collision
  that the phone-uniqueness constraint had armed. Then phone numbers normalised
  to one canonical E.164 form (`fix/phone-number-normalisation`) — so 08012345678
  and +2348012345678 are treated as the one number they are, at every write and
  lookup site. Suite 185.
- **Last completed:** the WebSocket foundation is in — a secured real-time pipe that
  status updates (next) and support chat (later) will both ride
  (`feature/websocket-foundation`) — this is infrastructure, not a user-facing feature
  yet. It adds a single `/ws` endpoint that a logged-in browser connects to, so the
  server can push updates to a user without the page reloading. The handshake is
  authenticated by the existing security chain (the same `alarina_jwt` cookie and full
  JWT validation, including the token-version revocation check), and it's locked to the
  app's own origin as the defence against cross-site socket hijacking. Messages are
  delivered to per-user queues, so one user can never receive another's data — proven
  by a two-browser test where each user received only their own message. For now the
  socket is receive-only: an inbound guard blocks all client-to-server messages until
  the chat stage needs them. No feature rides it yet; status updates come next on their
  own branch. Suite 218. Just before it, sellers now see a disabled dispatch preview
  before they've paid
  the platform fee (`feature/dispatch-button-hint`) — from user acceptance testing, a
  seller reported hunting for the dispatch button before paying the platform fee,
  because the whole Dispatch card only appears after the fee is paid, so pre-fee there
  was nothing on screen to show that dispatch was the blocked next step. Now the "Pay
  your platform fee" card shows a visible-but-disabled "Mark as dispatched" button
  beneath the Pay button, with a hover note and a lock line explaining that paying the
  fee unlocks dispatch. The tooltip sits on a wrapping span, not the button itself,
  because disabled buttons don't fire hover events — the same pattern the buyer
  dashboard uses for its KYC-gated New Transaction button. It's a hint, not a guard:
  the server-side fee gate remains the real enforcement. Template-only, no migration,
  suite 218. Just before it, the seller dashboard now nudges verified sellers to link a
  payout account (`feature/dashboard-payout-prompt`) — a seller might not know they
  need a payout account until a transaction arrives and the accept gate stops them.
  Now, once a seller finishes identity verification, their dashboard shows a prompt
  to link a payout account (a blue banner, distinct from the KYC banners) that links
  to the Payout Account page. It shows only to a verified seller who hasn't set up
  payout yet, and disappears once they have — so a seller sets up payout before a
  transaction needs it, not after being blocked. This completes the seller's setup
  journey: sign up, verify identity, link payout, ready to accept. Template-only, no
  migration, suite 218. Just before it, only KYC-verified sellers can reach the
  Payout Account page
  (`feature/payout-page-kyc-gate`) — a seller could open the Payout Account page
  and try to add a bank account before completing identity (BVN/NIN) verification.
  Now the page and its actions are gated: a seller whose KYC is not VERIFIED is
  redirected to the verification page with a clear message. One shared check
  (`redirectIfKycNotVerified`) runs at the top of all three handlers — the page
  view, the resolve step, and the confirm step — so a direct POST can't slip past
  the page gate. It mirrors the existing KYC-redirect pattern used for accepting an
  invite, and composes with the explainer panel: an unverified seller is sent to
  KYC first; a verified seller without a payout account sees the explainer; a
  verified seller with one sees their account. Controller-only, no migration, suite
    218. Just before it, the Payout Account page now explains itself to sellers who
         haven't set up payout, and its fee wording was corrected
         (`feature/payout-account-explainer`) — a seller landing on the Payout Account
  page (often sent there by the accept gate) now sees a clear panel explaining why
  a verified payout account is required, what to do, and what happens after, with a
  "Verify account now" button that jumps to the form. The panel shows only to
  sellers who don't yet have a payout account and is hidden for those who do. Same
  change fixed two stale fee lines on that page: they said the payout is the sale
  amount "minus the 1% platform fee," which is no longer true — the seller settles
  the platform fee upfront before dispatch, so the full sale amount is paid out and
  nothing is taken at payout. Template-only (the page already knew whether the
  seller had an account), no migration, suite unchanged at 217. Just before it,
  sellers must have a verified payout account before they can
  accept (`feature/seller-payout-gate`) — a seller could accept a transaction
  (and become the party money is eventually released to) with no bank account set
  up; the payout was only caught later by the hold-and-release safety net. Now the
  accept step is gated: if the seller has no verified payout account (no Paystack
  transfer-recipient code), the accept is refused and they are sent to the Payout
  Account page to add and verify their bank account first. The gate lives in one
  place (`acceptTransaction`) and covers both ways a person becomes a seller — the
  normal accept and the invite-accept path, which delegates to the same method —
  so there is no second copy to drift. Two controllers also pre-empt the gate with
  a friendly redirect (mirroring the existing KYC-redirect pattern), and the
  hold-and-release net is kept as the safety net for any legacy or slipped rows.
  Enforcement only — no new columns, so no migration. Suite 217. Just before it,
  return shipments now carry a tracking number
  (`feature/return-tracking-number`) — the forward leg already had unique
  tracking, but the RETURN leg stored none, though the design calls it "their
  trail." A Standard Courier return now captures a tracking number (required),
  kept globally unique across BOTH the forward and return pools; the buyer also
  enters their own (the sender's) phone, which replaces the carrier phone for
  courier returns (Local Dispatch keeps the rider's phone). The
  normalise/format/uniqueness rules moved into one shared `TrackingNumberService`
  that both the forward dispatch and the return ship call, so the two legs cannot
  drift. Suite 214, incl. manual prod migration #8 (a tracking-number and a
  sender-phone column on `return_logistics`, the carrier-phone column relaxed to
  nullable, and a `uk_return_logistics_tracking_number` unique constraint — all
  four proven in dev). One honest note: the revert-proof for the new-record case
  surfaced that the feared null-id trap cannot happen under Spring Data (it
  rewrites a null-argument `IdNot` to `id IS NOT NULL`), so the null-branch is
  kept for clarity while the tests guard duplicate-rejection and pool
  independence. Just before it, courier tracking numbers made unique
  (`fix/unique-tracking-number`) — a Standard Courier tracking number could be
  entered on more than one transaction; it is now unique. At dispatch the number
  is trimmed and uppercased, format-checked (10-20 letters or digits), and
  checked against every other transaction; a seller who reuses one already linked
  to another transaction is told so and cannot proceed. The whole rule lives in
  `confirmDispatch` (the single place a tracking number is set); the uniqueness
  query excludes the transaction itself so re-confirming its own dispatch is not
  a false clash. Suite 209, incl. manual prod migration #7 (resolve existing
  duplicates, then a `uk_transactions_tracking_number` unique constraint —
  invisible to H2, so the tests prove the app check and SHOW INDEX proves the
  constraint). Just before it, seller selection replaced with a private search
  (`feature/seller-by-identifier`) — the New Transaction page no longer shows a
  dropdown of every verified seller (which leaked the whole seller directory,
  names and emails, to any buyer). A buyer now types the exact email or phone of
  a seller they already know; only that one seller is returned, in a confirm
  pop-up showing their name and rating — never a browsable list. Guarded two
  ways: at most 10 searches an hour, and 10 wrong attempts triggers a 24-hour
  pause (warning on the 9th). One shared four-gate rule (SELLER, KYC-verified,
  enabled, not blocked) backs both the search and the final create step, so the
  search can never show a seller the create step would reject, and a tampered
  hidden field cannot bind a non-seller. Built as a JSON search endpoint (the
  app's first), not the originally-planned two-step page flow. Suite 202, incl.
  manual prod migration #6 (two new nullable columns for the wrong-attempt
  lockout). Just before it, phone numbers normalised to E.164
  (`fix/phone-number-normalisation`) — a single canonicaliser converts every
  phone to one +234 form at all write and lookup sites, so the same real number
  is one value however it is typed; closes the 0-vs-+234 gap that made uniqueness
  and phone-lookup format-dependent. Suite 185, incl. manual prod migration #5
  (back-fill of existing local-format rows). Just before it, erasure tombstone
  placeholder made unique (`fix/erasure-unique-placeholder`) — the
  right-to-erasure path wrote a fixed constant phone (`+0000000000000`) for every
  erased user, which collided under the new `uk_users_phone` on the second
  erasure; the placeholder is now derived from the user id
  (`+0000000000003`-style). Just before it,
  phone-number uniqueness (`fix/unique-phone-number`) — a phone number now
  identifies exactly one account (DB constraint `uk_users_phone` + graceful
  duplicate messages at both write sites). Older
  history: the two-code split - identity code (rider's doorstep
  check, shown to both parties, never entered, no lock) added alongside the
  existing delivery/collection code (the receiver's private release key) on the
  forward AND return legs; the return collection code rerouted to go directly
  to the seller (the enterer) instead of relayed via the buyer; and a
  display-scope bug fixed (the forward identity card lingered after a mandated
  return - now retired the moment a return exists).
- **Next:** UAT + performance testing with real participants (the agreed major
  piece; results must be real and measured, never fabricated - thesis integrity;
  needs T2unde's real-world constraints - testers, timeline, rubric - before the
  plan is designed). Other tracked items (admin-dashboard redesign, remaining UI
  observations, the backlog) remain on the register below.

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

### Stage 2: Seller Payout (real transfer out) — [COMPLETE to the Paystack boundary; permanent-failure path live-tested]

The money-out half of escrow. On completion the seller is paid their net
(agreed − 1% seller fee) via a Paystack transfer, recorded and reconciled end
to end. Branch: `feature/paystack-payouts` (merged). Built in three sub-stages:
(a) seller bank-account setup, (b) payout record + sweep + failure handling,
(c) the transfer webhook.

**Buyer-vs-seller asymmetry (design decision, not an omission):** only the
SELLER registers a bank account. The buyer's money came IN as a card charge, so
a REFUND (Stage 3) reverses that charge back to the buyer's original card via
Paystack's refund API — no buyer bank account, and not gated by the Registered
Business requirement below. The seller's money goes OUT as a NEW transfer with
no prior source to reverse to, so the seller alone must register + verify a bank
account and get a transfer recipient. Money-in reverses to source; money-out is
a fresh transfer to a verified destination.

**What shipped:**
- Seller bank-account setup (sub-stage a): `listBanks` (GET /bank, ~24h cache),
  `resolveAccountNumber` (verify the account exists — the verify-before-recipient
  guard), `createTransferRecipient` (→ recipient_code). Two-step resolve-then-
  confirm with a re-resolve-on-confirm guard (the confirm screen is UX; the
  server re-resolves the submitted account+bank and refuses on name mismatch).
  Four new nullable `User` columns; `bankAccountNumber` ENCRYPTED at rest
  (@Convert AES, {v2} keyring, like bvn/nin); bankCode/bankAccountName/
  paystackRecipientCode plaintext. New `BankAccountController` (SELLER-only) +
  `seller/bank-account.html` + a seller-nav link. DB-verified: recipient
  RCP_..., encrypted account ({v2} prefix).
- `Payout` entity + `PayoutStatus` (sub-stage b): lifecycle
  PENDING_SELLER_SETUP → QUEUED → PENDING → SUCCESSFUL/FAILED. Snapshots the
  recipient code + amount; unique `gatewayTransferReference` as the idempotency
  key. `PayoutRepository` with a PESSIMISTIC_WRITE-locked lookup by reference.
- Record-then-sweep (sub-stage b): `completeInternal` only RECORDS a Payout
  (QUEUED if the seller has a recipient — snapshot it; PENDING_SELLER_SETUP if
  not — the hold), never touching HTTP inside the escrow-release transaction.
  Completion is NEVER blocked on the seller's bank setup (the path includes the
  auto-release monitor). The bank-account confirm handler flips this seller's
  held payouts to QUEUED (snapshotting the fresh recipient) — the release half
  of the hold. Amount = `FeeAgreement.getSellerNetAmount()` or the legacy
  fallback (agreed − calculateSellerFee) — the same math, so legacy rows pay
  identically. DB-verified (amount 14355.00 for a ₦14,500 deal).
- Scheduled sweep (`runPayoutSweep`, sub-stage b): selects only QUEUED and
  initiates the transfer OUTSIDE any DB transaction (mirrors
  runInspectionWindowMonitor: find IDs, then per-payout via the self proxy).
  Crash-safe reference sequence: (1) small tx stamps + PERSISTS
  ALARINA-PAYOUT-{8hex} on the row; (2) NO tx does POST /transfer with that
  exact reference; (3) small tx marks PENDING. A crash between (2) and (3) is
  safe — Paystack dedups on the reference, so the retry re-sends the same one
  and gets the same transfer rather than paying twice. DB-verified (the
  reference persisted through a real network failure and did NOT retry-double).
  `initiateTransfer` takes the reference as a PARAMETER (no adapter-side minting,
  which would defeat the dedup). OTP status is surfaced visibly, never coerced
  to success.
- Permanent-vs-transient failure classification (sub-stage b): classify on
  Paystack's error CODE, not the HTTP status. `PaymentGatewayException` now
  carries a nullable `gatewayCode`; `PaystackService.post`/`get` extract
  Paystack's `{code, message}` from a non-2xx body (`extractGatewayError`).
  Transient (no code — network/timeout/5xx) → stay QUEUED and retry; permanent
  (any present code, incl. unrecognized 4xx) → mark FAILED, store `[code]
  message` in `failureReason`, notify admins. FAILED is a REQUEUEABLE DEBT
  (money still owed), never a closed case. **LIVE-TESTED end to end** against the
  sandbox: a real `transfer_unavailable` rejection flipped the payout
  QUEUED→FAILED with the reason, notified the admin (notification confirmed), and
  did NOT retry on subsequent sweeps.
- Transfer webhook (sub-stage c): `verifyTransfer` (GET /transfer/verify/{ref},
  the verifyPayment mirror) + `confirmPayout` routed from the existing HMAC-
  verified WebhookController (a new `transfer.success`/`transfer.failed`/
  `transfer.reversed` case + `confirmPayoutThroughFunnel`, mirroring the funding
  funnel's 4-way response). `confirmPayout` is row-locked, verifies with Paystack
  (source of truth — no amount check, because unlike a charge the transfer amount
  was set by US at initiate, not by an external checkout), then SUCCESSFUL →
  paidAt + notify seller / FAILED → notify admins. Handles REVERSAL AFTER SUCCESS:
  a `transfer.reversed` arriving on an already-SUCCESSFUL payout re-verifies and,
  if REVERSED, flips SUCCESSFUL→FAILED (clears paidAt — the money returned to the
  platform balance, seller owed again).

**Verified:** bank setup + recipient + encrypted storage (DB); payout recording
with the correct net amount (DB); the sweep initiating a real transfer to
Paystack with the right reference (live sandbox); the permanent-failure path end
to end (live sandbox — real rejection → FAILED with reason → admin notified → no
retry).

**Known limitation — LAUNCH-BLOCKING (external compliance dependency):** Paystack
blocks the Transfers API for STARTER businesses (`400 transfer_unavailable`). A
live *successful* transfer requires upgrading to a REGISTERED BUSINESS (submit
CAC docs). The pipeline is verified to this boundary; the success + reversal
webhook paths are built + code-reviewed as line-for-line mirrors of the already-
live-verified funding webhook (same HMAC check, same verify-is-truth, same row-
locked idempotency) and will be live-tested post-upgrade. Action: start the
Registered Business upgrade; also ask Paystack support whether test-mode transfer
access can be granted without full registration (check, don't assume).

**Payout requeue (v1 — documented SQL flip; the future admin "retry payout"
lever inherits this):** a FAILED payout is money still owed — requeue by flipping
to QUEUED. TWO cases:
- Failed at initiate (reference NEVER accepted by Paystack):
  `UPDATE payouts SET status='QUEUED' WHERE id=?;` — KEEP the reference
  (Paystack dedups on re-send).
- Reversed after success (reference WAS accepted):
  `UPDATE payouts SET status='QUEUED', gateway_transfer_reference=NULL WHERE
  id=?;` — NULL the reference so the sweep stamps a FRESH one (re-sending an
  accepted reference returns the old reversed transfer and pays nobody).

**Register (deferred):**
- [LAUNCH-BLOCKING] Payout account-ownership verification: `resolveAccountNumber`
  proves an account EXISTS, not that the seller OWNS it — a seller can currently
  register any resolvable account. Before production: verify the resolved account
  name against the seller's KYC name (BVN-linkage as an upgrade IF Paystack grants
  access — their BVN endpoints are restricted; verify availability, don't assume).
  Must apply RETROACTIVELY to recipients registered before it ships (re-verify or
  force re-setup — no grandfathering). Name-match strength is bounded by KYC name
  quality; note in the hardening design. (Deferred deliberately: a KYC name-match
  built now would reject every sandbox "Test" account and block sandbox payout
  testing; a test-mode bypass is a worse foundation than a loud deferral.)
- Admin "retry payout" lever (FAILED → QUEUED) for the admin dashboard — v1 is
  the documented SQL flip above (both variants). Register-only for now.
- Optional: server-side 10-digit NUBAN format check in BankAccountController
  before resolve (fail-fast convenience only; Paystack's resolve rejects
  malformed input authoritatively).
- Held-payout release query optimization (findByStatusAndTransactionSeller, or a
  seller-scoped query) if payout volume grows — the current release filters
  PENDING_SELLER_SETUP payouts in Java by seller.
- `requireOk`'s `status:false` (200-with-false) path could also carry a
  `gatewayCode` if such a case ever surfaces — currently only 4xx bodies carry
  codes via `extractGatewayError`.

**Dev-workflow notes (no production impact):**
- Disable transfer OTP in the Paystack TEST dashboard before sandbox payout
  testing — otherwise POST /transfer returns `status: otp` and the payout holds
  at OTP instead of advancing (the code surfaces OTP visibly, never fakes success).
- Paystack test transfers/resolve need DESIGNATED test accounts (Zenith
  `0000000000` / bank code `057`); only designated accounts resolve. The test
  balance must be funded ≥ the payout amount (transfers draw from `source:
  balance`).
- A dev machine sleeping/waking or a network transition can make the timed sweep
  hit `UnknownHostException` (DNS fails while offline) — keep the machine awake /
  on a stable network during payout tests. Retry-safe (reuses the same reference).


[FIXED — branch fix/auto-release-skips-mandated-returns, verified] Auto-release monitor released escrow on a live mandated return.

runInspectionWindowMonitor (EscrowEngineService) auto-completes STANDARD_COURIER
transactions past their inspection window, excluding only ACTIVE disputes
(activeDisputeForTransaction(tx).isEmpty()). A dispute-mandated return whose dispute
has RESOLVED passes that filter — the dispute is no longer active, but the return is
still in flight — so the monitor completes the transaction and releases escrow to the
seller BEFORE the return completes. The buyer's mandated refund is then stranded
behind money the seller already has; when the return is later confirmed,
confirmReceived flips the already-RELEASED escrow to REFUNDED and records a refund on
funds already paid out. This is the exact harm the FAVOUR_BUYER+requireReturn design
exists to prevent.

Evidence (real data, tx 79): dispatched 2026-06-27 22:53; dispute 55 resolved
FAVOUR_BUYER by admin id 1 at 22:56 (escrow correctly HELD, mandated return 33 created
+7ms, SELLER_FAULT); delivery_deadline 2026-06-28; tx auto-completed 2026-07-01
11:54:23 with delivered_at/completed_at co-stamped in microseconds (autoCompleteDispatched
signature) — three days past deadline, four days after the resolution, with return 33
still IN_TRANSIT. Only one dispute on the tx, resolved for the BUYER, so no admin
seller-favour resolution is involved: the release is the monitor's.

Reproducible in current code (the filter still lacks a mandated-return exclusion).

Fix direction: add a live-mandated-return exclusion to runInspectionWindowMonitor's
filter, mirroring the existing active-dispute exclusion — skip any tx with an
in-progress mandated return via the query the stale-mandated-return monitor already
uses: findByDisputeIsNotNullAndStatusIn(IN_PROGRESS_RETURN_STATUSES) (verify the
repository method name against real source when the fix branch is scoped —
spec-derived names are references only). Own branch; verify on a clean fixture
(fund -> dispatch -> dispute FAVOUR_BUYER+return -> let the deadline pass -> confirm
the monitor now SKIPS it). Shares a root with the voluntary-return state-truth gap
(both stem from confirmReceived's unconditional escrow flip); consider whether the
two are addressed together or separately when the branch is scoped.
</document_content>

Existing data: tx 79 / return 33 / escrow 70 are left as-is as evidence — do not
"repair" them by hand; the fix branch decides whether/how to reconcile already-stranded
transactions.


## WebSocket foundation (stage 1) — COMPLETE + MERGED

**What this is.** A secured real-time pipe — infrastructure, not a user-facing feature.
It's stage 1 of three: (1) this foundation, (2) auto-updating transaction status
(the UAT finding — both testers wanted the page to refresh itself), (3) support chat
(later). Status updates and chat both ride this same pipe, which is why it was built
first and built to support two-way, user-addressed messaging even though stage 1 is
receive-only.

**The endpoint and how it authenticates.** A single STOMP endpoint at `/ws`. The
handshake is an ordinary HTTP upgrade carrying the `alarina_jwt` cookie, so it lands in
the `@Order(2)` web security chain (chain 1 scopes itself to `/api/**` and
`/actuator/**`) and is authenticated by `JwtAuthenticationFilter` before the endpoint
is reached — the same full validation as every other request, including the
token-version revocation check. There is zero parallel auth code. Spring's default
handshake handler binds the authenticated principal to the socket session, so
`convertAndSendToUser` routes to the right person (verified: the socket principal's
name is the user's email). The moderation filter also screens the handshake for free —
suspended or deactivated users can't open a socket.

**The security decisions.**
- **Origin lock (Cross-Site WebSocket Hijacking defence):** the endpoint's allowed
  origins are restricted to the app's own origin, read from the existing
  `alarina.public-base-url` property (no new property, no hardcoding). Because cookie
  auth means any site a logged-in user visits could try to open a socket, this origin
  list is the load-bearing defence, not optional hardening.
- **Per-user queues, not per-transaction topics:** messages route to per-user
  destinations (`/user/queue/...`) via `convertAndSendToUser`. Cross-user leakage is
  impossible by construction — Spring appends an unguessable session id to resolved
  user destinations. We deliberately never register `/topic`, so broadcast/topic
  routing cannot exist, only per-user delivery. Status updates (stage 2) will be two
  targeted sends per change: one to the buyer, one to the seller.
- **Receive-only for now:** an inbound channel interceptor restricts SUBSCRIBE to the
  caller's own `/user/queue/` destinations (belt-and-braces on top of the unguessable
  session id) and denies **all** SEND frames. The socket cannot carry client-to-server
  messages until the chat stage enables them — at which point SEND-enablement and the
  token-expiry-mid-connection re-decision (below) land together.
- **Option B on CONNECT-CSRF:** Spring Security's messaging integration is NOT enabled
  (so no CSRF token is required in the STOMP CONNECT frame, which would otherwise make
  every connect fail); the inbound interceptor above is the explicit substitute.
- **No SockJS:** native WebSocket only — modern browsers support it, and the fallback
  transports would only widen the attack surface.

**How it was verified.** A manual two-browser isolation gate (an automated
authenticated-handshake test was judged not worth the harness complexity for a
foundation gate). Three assertions, all passed: user A received A's own message; user B
received B's own message (the positive control — proving B's subscription actually
works, so the next assertion isn't hollow); and when A sent repeatedly, B received
none of A's. Per-user isolation proven. The dev-only echo harness used to run the gate
(a controller plus a test page) was deleted in-branch before merge — since this project
has no dev profile, delete-in-branch was its sole control, and the post-deletion
compile confirmed nothing real depended on it.

**On record for later.**
- **Socket-outlives-token:** a socket may keep receiving past token expiry until it
  disconnects. Accepted for stages 1-3, because status pushes are the user's own
  low-sensitivity data and every state-changing action still goes through HTTP auth.
  This MUST be re-decided before chat ships: a compromised-account password change
  (which bumps the token version) does not kill an already-open socket, which is
  trivial for status residue but not for live support chat. The chat stage either
  implements disconnect-on-version-bump or re-accepts this explicitly.
- **CSP `connect-src`:** currently `Content-Security-Policy-Report-Only` (blocks
  nothing), so the socket connects today. When CSP is enforced (Phase 8), the WebSocket
  connection must be allowed in `connect-src` (`'self'` should cover same-origin
  `wss:`, but verify per-browser).

**Scope.** Two new files — `WebSocketConfig` (config) and
`WebSocketSubscriptionInterceptor` (security) — plus two dependencies
(`spring-boot-starter-websocket` and the `stomp__stompjs` WebJar for the client, self-
hosted, never a CDN). No controller change to existing endpoints, no migration, no
change to any existing test. Suite unchanged at 218.

## Dispatch button hint (UAT) — COMPLETE + MERGED

**Where this came from.** User acceptance testing. A seller participant — a phone
vendor — completed every task but reported that when he needed to dispatch, he went
looking for the dispatch button before paying the platform fee and couldn't find it.
This was accurate: the "Pay your platform fee" card and the "Dispatch" card are
mutually exclusive on `sellerPlatformFeePaid`, so before the fee is paid the Dispatch
card is absent entirely — not hidden-and-greyed, simply not on the page — leaving the
seller with no on-screen sign that dispatch was the blocked next step.

**The fix.** Inside the "Pay your platform fee" card, beneath the Pay button, a
visible-but-disabled "Mark as dispatched" button now previews the next step. A hover
note ("Pay your platform fee above to unlock dispatch") and a lock line beneath it
explain why it's disabled and what unlocks it. Once the fee is paid, the whole Pay-fee
card (preview included) is replaced by the real Dispatch card as before — so the
working dispatch flow is untouched.

**The span-wrap detail.** The tooltip sits on a `d-inline-block` span wrapping the
button, not on the button itself, because disabled buttons don't fire hover events —
a `title` on a disabled button would silently never show. This mirrors the existing
pattern in the buyer dashboard, where the KYC-gated New Transaction button is a
disabled button wrapped in a span carrying the tooltip. The lock line underneath
carries the same message where there is no hover (mobile).

**Hint, not guard.** This is a usability cue only. The real enforcement stays on the
server: `confirmDispatch` refuses to dispatch until the platform fee is paid,
regardless of what the UI shows. The button is a static `type="button"` with no form
behind it — it cannot submit anything even if enabled.

**Scope.** Template-only — one file (`seller/transaction-detail.html`). The preview
sits inside the already-gated Pay-fee card, so it inherits that card's conditions
(PAID, viewer is the seller, no active dispute, no pending cancellation, fee unpaid)
with no new logic. No controller change, no migration, no new tests. Suite unchanged
at 218. Verified with two visual checks: a pre-fee seller sees the Pay button plus the
disabled preview with a working hover note; a post-fee seller sees the real Dispatch
card with no preview.

## Dashboard payout prompt — COMPLETE + MERGED

**What & why.** A seller might not learn they need a payout account until a
transaction arrives and the accept gate stops them — a poor first experience. This
surfaces the requirement proactively: once a seller has finished identity
verification, their dashboard prompts them to link a payout account, so they can set
it up before it's needed rather than being blocked mid-flow.

**When it shows.** A banner on the seller dashboard, shown only to a seller who is
KYC-verified AND has no payout account yet
(`th:if="${user.kycStatus.name() == 'VERIFIED' and user.paystackRecipientCode == null}"`).
It links to the Payout Account page. It disappears once the seller has a payout
account, and it never shows before KYC is done — the sequencing is clean:
- Not verified (NOT_SUBMITTED / REJECTED): the KYC banner shows; the payout prompt
  does not (its VERIFIED condition is false).
- Verified, no payout account: the payout prompt shows (the KYC banner renders
  nothing for VERIFIED).
- Verified, with a payout account: neither shows.
- PENDING (under review): neither shows, inherited from the KYC fragment's
  stays-clean-during-review decision.

**Placement and colour.** The prompt sits right after the KYC banner on the
dashboard, so it reads as the next step after verification. It uses Bootstrap's blue
`alert alert-info` — deliberately distinct from the gold and red KYC banners and the
amber action-required strip, so it reads as a helpful next step, not a problem.

**Seller-only by construction.** The buyer and seller dashboards are separate
templates; the prompt is in the seller dashboard only, so a buyer never sees it — no
role branch needed.

**Completes the seller setup journey.** With this, a new seller's path surfaces each
step exactly when it's next: sign up → "verify your identity" (KYC banner) → verify →
"link your payout account" (this prompt) → set up payout → ready to accept. The
earlier accept gate remains the real enforcement; this prompt just means a
well-behaved seller reaches it already set up.

**Scope.** Template-only — one file (`seller/dashboard.html`). The dashboard already
receives `user`, and `kycStatus` / `paystackRecipientCode` are entity getters, so no
controller change. No migration, no new tests (a display change). Suite unchanged at
218.

## KYC gate on the Payout Account page — COMPLETE + MERGED

**What & why.** A seller could open the Payout Account page and start adding a bank
account before completing identity (BVN/NIN) verification. Payout setup should come
after identity is confirmed — you shouldn't be registering where money goes before
we know who you are. This gates the page and its actions to KYC-verified sellers.

**One shared check, all three handlers.** `BankAccountController` has three
handlers: the page view (GET), the resolve step (POST /resolve), and the confirm
step (POST /confirm). A single private helper, `redirectIfKycNotVerified`, runs at
the top of each: if the seller's `kycStatus != VERIFIED` it returns a redirect to
the verification page (`/kyc/submit`) with a clear message, otherwise null and the
handler proceeds. Gating all three — not just the page view — matters because a
direct POST to resolve or confirm would otherwise slip past a view-only gate. The
class was already role-gated (`@PreAuthorize hasRole SELLER`); this adds the
identity gate on top.

**Mirrors the invite pattern.** This is the same shape as the existing
`InviteController` KYC redirect (unverified accepter → friendly redirect to
`/kyc/submit`), so the two places that need a verified identity behave the same way.

**Composes with the explainer panel.** The three seller states now resolve cleanly:
an unverified seller is redirected to KYC first (never reaches the page); a verified
seller without a payout account sees the explainer panel (from the previous branch);
a verified seller with a payout account sees their saved account. Each seller sees
exactly the one thing that applies to them.

**Test (suite 217 → 218, +1).** In `WebSecurityAccessTest` (the web-layer security
suite, real JWT through the full chain): a SELLER whose KYC is `NOT_SUBMITTED` is
redirected from `/seller/bank-account` to `/kyc/submit` — the role check passes but
the identity gate turns them away. The test cleans up its own committed user in a
`finally` (the file isn't `@Transactional`), and a revert-proof (disabling the gate)
reds exactly this test — with the page returning 200 instead of the redirect —
proving the test depends on the gate.

**No migration.** Controller-only — one helper and a check at the top of each
handler. No schema change.

## Payout account page explainer + fee-line fix — COMPLETE + MERGED

**What & why.** After the seller payout gate shipped, a seller with no payout
account gets redirected to the Payout Account page — but that page only showed a
one-line flash and jumped straight to the bank form, with no real explanation of
why they need to link a bank account. Bank/payout setup deserves more than one
line, so the page now carries a full explanation for sellers who haven't set up
payout yet. The same change corrected the page's fee wording, which had gone
stale.

**The explanation panel.** A panel on `bank-account.html`, shown only to a seller
without a payout account (`th:unless="${hasRecipient}"` — the page already receives
`hasRecipient = paystackRecipientCode != null` from the controller, so no controller
change was needed). It explains why a verified payout account is required (escrow
holds the buyer's payment and releases it to the seller on completion, so a
confirmed destination must exist; and the seller can't accept a transaction until
it's set up), what to do (three numbered steps: choose bank + enter account number,
Verify, confirm the resolved name), and what happens after (accept transactions
right away; the full sale amount is paid out). A "Verify account now" call-to-action
links to the bank form below. It is a panel, not a modal, deliberately — an
always-visible explanation above the form, with no popup to dismiss on every visit.
A seller who already has an account doesn't see the panel (they came to change their
account, not to be told why).

**Fee wording corrected (two lines, same page).** Both the new panel and the
pre-existing "Your payout account" card said the payout is the sale amount "minus
the 1% platform fee." That is no longer how the fee works: the seller settles the
platform fee upfront before dispatch, so the full sale amount is paid out and
nothing is deducted at payout. Both lines now say the full amount is paid out and
explain that the fee is settled upfront before dispatch.

**Scope.** Template-only — one file (`bank-account.html`), no controller/service
change, no migration, no new tests (a display/content change; the funded/unfunded
distinction was already a model attribute). Suite unchanged at 217.

**Known follow-up (logged, not done here).** The stale "minus 1% platform fee"
wording (or the older fee model generally) may appear elsewhere — other templates,
notifications, or the thesis docs — from before the upfront-fee change. This branch
fixed only the two instances on the Payout Account page; an app-wide sweep for any
other "1% deducted from payout" claims is worth doing as its own small task so the
whole app describes the fee model consistently.

## Seller payout gate — COMPLETE + MERGED

**What & why.** A seller could accept a transaction — and so become the party the
escrow money is eventually released to — without having set up a payout account
at all. Nothing stopped them at accept time; the missing bank account was only
caught later by the payout hold-and-release edge (a payout parked until a
recipient code appears). This gates it up front: no verified payout account, no
accepting. The rule is "no verified payout account = no selling."

**The gate field.** A seller "has a verified payout account" means
`paystackRecipientCode != null`. That code (a Paystack transfer-recipient handle,
`RCP_...`) is created only after the seller resolves their account number with the
bank, confirms the resolved name, and has the recipient created — so it is the
right single signal that a real, verified payout destination exists.

**One lock, both doors.** The gate lives in `TransactionService.acceptTransaction`
only, placed after the authorization and state checks (so it never reveals a
seller's payout state to anyone but the seller, on an otherwise-acceptable deal)
and before the transition to ACCEPTED. It covers both ways a user becomes the
seller of a live transaction: the normal accept, and the invite-accept path —
`InviteService.acceptInvite` materialises the transaction then calls the very same
`acceptTransaction`, so the gate is inherited by delegation, not duplicated.
Because both are `@Transactional`, a gate-throw on the invite path also unwinds
the freshly-created transaction.

**Two friendly pre-flights.** Both `SellerController` (the seller's console accept)
and `InviteController` (the invite accept) check the same condition before calling
the service and, if the seller has no payout account, redirect to the Payout
Account page (`/seller/bank-account`) with a clear message instead of surfacing the
service's raw error. This mirrors the existing KYC-redirect pattern (the service
stays the real guard behind the friendly redirect).

**The hold-and-release net is intentionally retained.** `PayoutRepository`'s
no-recipient hold-and-release edge (payouts parked awaiting bank setup, swept when
a recipient code appears) is NOT removed. The gate is prevention up front; the net
remains the safety net for any legacy or slipped rows. Two layers, on purpose.

**Tests (suite 214 → 217, +3).** In `TransactionAuthorizationTest`: a seller with
no verified payout account is blocked from accepting (`InvalidStateException`), and
a seller with one accepts normally (INITIATED → ACCEPTED). In `InviteServiceTest`:
an accepter with no payout account is blocked when accepting an invite, and the
invite is left unconsumed — proving the gate carries through the delegation. That
last test asserts the ordering fact (the gate throws before the invite-consume
step, so the invite is never touched); in a shared-transaction test the production
rollback is real but not separately observable, so the assertion is written to the
ordering, not to rollback. A revert-proof (disabling the gate) reds exactly the two
blocked-accept tests while the succeeds test stays green — proving both doors are
covered and the invite test reds only because the gate reaches it by delegation.

**Naming cleanup rode along.** The three affected test fixtures used a single-letter
`u` for the `User`; renaming it to `user` (with the seller-branch that funds fixture
sellers) was folded into the same change, so no bad name was propagated.

**No migration.** The payout fields (`paystackRecipientCode`, `bankAccountNumber`,
`bankCode`, `bankAccountName`) already existed on `users` from the payout-setup
work; this feature adds no columns and only enforces on accept — so there is
nothing to migrate.

## Return tracking numbers — COMPLETE + MERGED

**What & why.** The forward (dispatch) leg already had unique tracking, but the
RETURN leg stored no tracking number at all — the return-ship flow issued a
collection code for Local Dispatch returns but captured nothing for Standard
Courier returns, though the design refers to their tracking number as "their
trail." A Standard Courier return now captures a tracking number (required), and
the buyer also gives their own (the sender's) phone.

**Where it lives — `ReturnLogistics`, not `ReturnRequest`.** The tracking number
and the sender phone are columns on `ReturnLogistics` (which already held the
return's carrier name/phone), NOT on `return_requests`. This is deliberate:
`return_requests` has previously hit InnoDB's row-size ceiling, so adding columns
there is risky; `ReturnLogistics` is lean, so plain `varchar` columns fit with
room to spare.

**Sender phone vs carrier phone (two legs, two concepts).** A Standard Courier
return has no single rider, so the useful contact is the SENDER's (buyer's)
phone — a new `senderPhone`, prefilled from the buyer's profile, required for
courier returns. A Local Dispatch return is carried by a rider, so it keeps the
CARRIER's (rider's) phone in `carrierPhone` (unchanged). `markShipped` validates
by leg: Standard Courier requires carrier name + sender phone + tracking number;
Local Dispatch (and legacy/NONE) requires carrier name + carrier phone. Each
branch sets its phone and NULLs the other, so a reused legacy row can't carry a
stale phone from the wrong leg. (The `carrierPhone` column was relaxed to
nullable to allow this — courier returns leave it null.)

**One shared rule — `TrackingNumberService`.** The normalise (trim + uppercase),
format (10-20 letters/digits), and uniqueness checks moved out of the forward
`confirmDispatch` into a single `TrackingNumberService` that BOTH the forward
dispatch and the return ship call. This is the same one-source-of-truth
principle as `UserIdentifierResolver`: two hand-maintained copies of one rule
would drift. The forward flow's behaviour is unchanged (its existing tests stayed
green through the extraction).

**Global uniqueness across both pools.** A tracking number is unique across
forward transactions AND return shipments together — `isTakenAnywhere` queries
both `transactions.tracking_number` and `return_logistics.tracking_number`. A DB
constraint can't span two tables, so this cross-pool rule is enforced in the
application; each table also has its own unique constraint as a per-table
backstop. The forward duplicate message changed from "another transaction" to
"another shipment" to reflect that a forward number can now clash with a return.

**One honest note on the null-branch.** `isTakenAnywhere` uses a plain exists
check when the exclude-id is null (a brand-new record) and the id-excluding check
otherwise. The revert-proof for the brand-new-record case surfaced that the
feared null-id trap (`id <> NULL` = UNKNOWN, letting a duplicate slip) cannot
actually happen through Spring Data derived queries — Spring Data rewrites a
null-argument `IdNot` to `id IS NOT NULL`, which still matches a saved duplicate.
So the null-branch is kept as explicit, self-documenting code, not as a bug fix;
the tests genuinely guard duplicate-rejection and that the two pools are checked
independently (breaking the return-pool check reds exactly the two return-pool
tests while the forward-pool test stays green).

**Buyer & seller UI.** The return-ship form's Standard Courier branch now has a
"Your phone number" field (prefilled from the buyer's profile) and a "Tracking
number / waybill" field, both fee-gated like the carrier fields; the review modal
shows the phone and the tracking number before submit. The seller's return view
shows the right phone for the leg (sender's for courier, rider's for local
dispatch) and the tracking number.

**!! DEPLOY-BLOCKING — manual DB migration #8 (run on the live server; all four
proven in dev):**

    -- ddl-auto adds new nullable columns on startup, so check first and add
    -- only if missing:
    SHOW COLUMNS FROM return_logistics
        WHERE Field IN ('tracking_number', 'sender_phone', 'carrier_phone');

    ALTER TABLE return_logistics ADD COLUMN tracking_number VARCHAR(30) NULL;  -- if missing
    ALTER TABLE return_logistics ADD COLUMN sender_phone VARCHAR(20) NULL;     -- if missing

    -- These two ddl-auto can NEVER do (it never relaxes NOT NULL, never adds a
    -- unique constraint to an existing column), so they are always required:
    ALTER TABLE return_logistics MODIFY carrier_phone VARCHAR(20) NULL;
    ALTER TABLE return_logistics
        ADD CONSTRAINT uk_return_logistics_tracking_number UNIQUE (tracking_number);

The `MODIFY carrier_phone ... NULL` matters because courier returns now leave
carrier_phone null; without it, saving a courier return would fail the old NOT
NULL. The unique constraint is invisible to H2, so the tests prove the
application check while SHOW INDEX proves the constraint — same position as the
phone and forward-tracking constraints.

**Tests (suite 209 → 214, +5).** All in `ReturnFlowTest`: a brand-new return
cannot reuse a taken number; a return cannot reuse a forward transaction's number
and a return's number blocks a forward dispatch (cross-pool, both directions); a
Local Dispatch return ships on the rider's phone with no tracking; and a
malformed return tracking number is refused (the shared service's format gate
applies on the return side too).

## Unique tracking numbers — COMPLETE + MERGED

**What & why.** A Standard Courier tracking number could be entered on more
than one transaction — the same number reused across different deals, with
nothing to stop it. A tracking number is now unique: a seller who enters one
already linked to another transaction is told so and cannot proceed with it.

**Where it lives.** `confirmDispatch` in `EscrowEngineService` is the single
place that sets a tracking number (at Standard Courier dispatch), so the whole
rule lives there. When the seller submits a number, it is: (1) normalised —
trimmed and uppercased; (2) format-checked — 10 to 20 letters or digits only
(real courier numbers like UPS "1Z..." are alphanumeric, so digits-only would
wrongly block them); (3) uniqueness-checked against every OTHER transaction. If
the number is already in use, the seller gets "This tracking number is already
linked to another transaction." — a field-level message, same mechanism as the
other dispatch validations.

**Uppercasing is the case-insensitivity mechanism.** Because the number is
uppercased before both the application check and storage, and MySQL's default
collation is case-insensitive, "ab12..." and "AB12..." are treated as the one
number at both the application layer and the database constraint — the two
enforcement layers apply exactly the same rule.

**Self-exclusion.** The uniqueness query is `existsByTrackingNumberAndIdNot`
(this number on a DIFFERENT transaction id), so re-confirming dispatch on the
SAME transaction with its own number is not a false clash.

**!! DEPLOY-BLOCKING — manual DB migration #7 (run on the live server, in
order):**

    -- 1. Resolve existing duplicates FIRST (the constraint cannot be added
    --    while duplicate tracking numbers exist). On dev this was test data,
    --    so all tracking numbers were nulled; production must resolve real
    --    duplicates appropriately before step 2.
    UPDATE transactions SET tracking_number = NULL WHERE tracking_number IS NOT NULL;

    -- 2. Add the unique constraint.
    ALTER TABLE transactions
        ADD CONSTRAINT uk_transactions_tracking_number UNIQUE (tracking_number);

Nullable-safe: MySQL allows multiple NULLs under a unique constraint, so
transactions without a tracking number yet are unaffected — only real numbers
must be unique. Verify:

    SHOW INDEX FROM transactions WHERE Key_name = 'uk_transactions_tracking_number';

The constraint is invisible to H2 (tests run against H2, which does not see
this manually-applied MySQL constraint), so the tests prove the APPLICATION
check; the constraint itself is proven by SHOW INDEX and this migration —
same position as the phone `uk_users_phone` constraint.

**Tests (suite 202 → 209, +7).** All in `EscrowDispatchCompletionTest`: a
lowercase input is stored uppercased; a number reused on another transaction is
refused with the exact message; the same number in a different case is still a
duplicate; the format boundaries (9 rejected, 10 accepted, 20 accepted, 21
rejected); a non-alphanumeric number is refused; and `existsByTrackingNumberAndIdNot`
excludes the transaction itself (the sole guard that reds if the self-exclusion
is dropped, since the plain duplicate test stays green without it).

**Known gap — return tracking (next feature).** The forward (dispatch) leg now
has unique tracking, but the RETURN leg stores no tracking number at all: the
return-dispatch flow issues a collection code for Local Dispatch returns but
captures nothing for Standard Courier returns, though the design refers to their
tracking number as "their trail." This is a green-field add (new column, buyer-
side capture at return-dispatch, seller-side display, then uniqueness against
the same pool), scheduled as `feature/return-tracking-number`. The
`return_requests` table has previously hit InnoDB's row-size ceiling, so the new
column must be TEXT, not another inline varchar.

## Seller-by-identifier — COMPLETE + MERGED

**What & why.** The New Transaction page used to show a dropdown listing every
verified seller — their names and emails — to any buyer. That exposed the whole
seller directory. It is replaced with a search: the buyer types the exact email
or phone of a seller they already know, and only that one seller comes back, in
a confirm pop-up showing the seller's name and rating. There is no browsable
list to harvest.

**The flow.** Buyer types an identifier → clicks Find seller → if an eligible
seller matches, a confirm modal shows their name and rating → Confirm locks the
seller in and enables the (until-then disabled) "Send to Seller" button → the
buyer fills the rest of the form and sends. The search box shows exactly what
the buyer types; emails are lowercased only behind the scenes for the lookup.

**Built as a JSON search endpoint (not the originally-planned two-step page
flow).** The original plan noted a two-step server-side flow with no probe
endpoint; during the build we chose instead a single locked-down JSON endpoint
(the app's first `@ResponseBody`), because it gives the smoother type → confirm
→ lock-in experience while still being exact-match-only and rate-limited. The
directory-probe risk the two-step flow was avoiding is instead handled by the
two-part rate limit below.

**One shared eligibility rule (the core invariant).** All lookups go through
`UserIdentifierResolver.resolveVerifiedSellerOrNull`, which enforces four gates:
the user must be a SELLER, KYC-VERIFIED, enabled, and not blocked (the last
derived from the real moderation fields, via `currentlyBlockedReason`). The
final create step re-resolves the identifier through this same rule, so a
tampered hidden field cannot bind a non-seller, and the search can never show a
seller the create step would reject. Email matching is case-insensitive
(lowercased inside the resolver's lookup only), matching how registration stores
emails — confirmed against real data (no mixed-case rows existed, so no data
migration was needed for casing).

**Two-part rate limit.** (1) A ceiling of 10 searches per hour per buyer
(Bucket4j, in its own 65-minute cache so it never resets early). (2) A
wrong-attempt lockout: 10 wrong searches trigger a 24-hour pause, with a warning
on the 9th (DB-backed, on the user row). Malformed input (a typo that is neither
a valid email nor phone shape) is not counted as a wrong attempt. Check order is
deliberate: a blocked buyer is refused before a ceiling token is spent.

**The endpoint.** `POST /buyer/transactions/seller-search` — the app's first
JSON endpoint. It always returns HTTP 200 with a status field (found /
not_found / invalid / rate_limited / blocked), so the browser has one response
shape to handle. CSRF is carried by the existing XSRF-TOKEN cookie echoed in an
X-XSRF-TOKEN header.

**!! DEPLOY-BLOCKING — manual DB migration #6 (run on the live server):**

    ALTER TABLE users ADD COLUMN seller_search_wrong_count INT NULL;
    ALTER TABLE users ADD COLUMN seller_search_blocked_until DATETIME(6) NULL;

Both columns are nullable (required, since ddl-auto=update runs on a live
dataset). Dev and H2 created them automatically; production needs this manual
step. Verify after running:

    SHOW COLUMNS FROM users LIKE 'seller_search_%';

(expect two rows: seller_search_wrong_count, seller_search_blocked_until).

**Removed.** The old `verifiedSellers()` helper and its repository method
`findByRoleAndKycStatus` — both dead once the dropdown was gone. The repo method
checked only two gates (role + KYC) while the real bar is four, and its comment
invited reuse, so it was a latent footgun; removed rather than left.

**Tests (suite 190 → 202, +12).** A new `UserIdentifierResolverTest` (8) proves
each of the four gates rejects independently and that eligible sellers resolve
by email, by cross-format phone, and by mixed-case email (the last two are
genuine firing tests — reverting phone canonicalisation or email-lowercasing
reds them). A new `TransactionServiceTest` (3) proves the create wrapper binds a
valid cross-format identifier and rejects a non-seller or unknown identifier
with a `sellerIdentifier` field error. One added `InviteServiceTest` case proves
accepting an invite still materialises a correct ACCEPTED transaction through
the split create method.

**Residual on record.** The endpoint's check-order (a blocked buyer spends no
ceiling token) has only the manual browser walkthrough as proof — no automated
test, since this codebase has no controller tests and one was not introduced for
this. The risky half of that logic (the wrong-attempt counting) is fully
covered by `SellerSearchLimitServiceTest`.

## Phone numbers normalised to E.164 — COMPLETE + MERGED

Branch `fix/phone-number-normalisation`. One real phone number can be typed many
ways — `08012345678`, `+2348012345678`, `2348012345678`, with spaces or dashes —
and before this each spelling was a different stored string. So `uk_users_phone`
treated `08011112222` and `+2348011112222` as two different numbers (the same
person could register both), and phone lookup only matched the exact stored
format. This was empirically confirmed on the previous branch: signing up
`08011112222` succeeded despite `+2348011112222` already existing. Normalisation
is the fix, and it was a PREREQUISITE for the seller-by-identifier feature (a
buyer finding a seller by phone) to work at all, since 0-first is how most people
type.

**The one authoritative gate:** a new `PhoneNumberCanonicalizer` (util, pure, no
Spring) converts any input to canonical E.164 (`+234` + exactly 10 digits) or
rejects it. It strips whitespace and separators (dashes, parens) first, then
maps the three accepted prefixes (`0...`, `234...`, `+234...`) to `+234...`, and
validates the result is exactly `+234` + 10 ASCII digits (a tight rule — bare
10-digit, foreign, wrong-length, and Unicode-digit inputs are all rejected). Two
entry points from one implementation: `canonicalizeOrThrow` (write sites — throws
`EntityValidationException.forField("phoneNumber", ...)` so the message renders
under the input) and `tryCanonicalize` (mixed email-or-phone lookup sites —
returns null for a non-phone, never throws).

**Five call sites wired:** three write sites store canonical —
`UserService.register`, `UserService.updateOwnProfile` (so uniqueness is now
SEMANTIC: a local submission is caught against a canonical row, and the
self-exclusion compares canonical-to-canonical), and the admin seeder
(`DataInitializer` — a misconfigured `alarina.admin.phone` now fails boot loudly
rather than seeding a malformed row). Two lookup sites canonicalise at comparison
time — `InviteService.findUserByIdentifierOrNull` (a buyer typing `0...` resolves
a seller stored `+234...`) and `InviteService.identifierMatchesUser` (late-bind
matches across formats, both sides canonicalised). Because matching canonicalises
at comparison time, stored invite `recipient_identifier` values need NO migration.

**Tombstone exemption:** the erasure path (`UserPrivacyService.eraseUserData`)
never calls the canonicaliser — its `+0...` placeholder is invalid-by-design and
must not be normalised. Structural (the code simply doesn't call it), and it
would fail validation anyway (`+0` has no accepted prefix).

**Tests (suite 168 -> 185, all revert-proven):** 15 `PhoneNumberCanonicalizer`
unit tests (every accepted format, every rejection incl. Unicode digits, both
throw-path assertions); the 3 `UserServiceTest` tests reseeded canonical +
submitting local (cross-format signup duplicate rejected; unchanged-phone save
allowed; change-to-another's rejected); 2 new `InviteServiceTest` tests
(cross-format lookup resolves; cross-format late-bind matches). Five edits are
protected by firing tests — verified by reverting the write-site canonicalisation
and watching `UserServiceTest` go red (duplicate slipped through), then restoring
to green.

**!! DEPLOY-BLOCKING — manual DB migration (no Flyway/Liquibase; the code now
assumes every stored phone is canonical, but existing rows were typed in mixed
formats):** before the new code boots in production, back-fill the existing
local-format rows to E.164. Convert only non-tombstone rows currently in `0...`
form (already-`+234...` rows and `erased-%` tombstones are excluded):

    UPDATE users
    SET phone_number = CONCAT('+234', SUBSTRING(REPLACE(REPLACE(REPLACE(phone_number,' ',''),'\t',''),'\n',''), 2))
    WHERE email NOT LIKE 'erased-%'
      AND REPLACE(REPLACE(REPLACE(phone_number,' ',''),'\t',''),'\n','') LIKE '0%';

This is safe only if no two rows collide once canonicalised; a read-only audit
(canonicalise in a SELECT, GROUP BY the canonical form, HAVING COUNT > 1) must
return empty first, and a validity audit (flag anything not matching
`^[+]234[0-9]{10}$`) must also return empty. On the dev DB both audits returned
empty, the UPDATE changed 14 rows, and the after-check confirmed 0 rows still
local-format and 0 non-tombstone rows non-canonical. This is manual prod
migration #5. (Invite `recipient_identifier` values are deliberately NOT
migrated — comparison-time canonicalisation handles format differences live.)

## Erasure placeholder made unique per user — COMPLETE + MERGED

Branch `fix/erasure-unique-placeholder`. A bug INTRODUCED by PR #79
(`fix/unique-phone-number`) and closed here. Making `phone_number` unique
(`uk_users_phone`) armed a previously-latent collision in the right-to-erasure
path: `UserPrivacyService.eraseUserData` anonymised every erased user's phone to
the SAME fixed constant `+0000000000000`. With one erased account that was fine;
the SECOND erasure ever performed would write a duplicate constant and throw
`DataIntegrityViolation` mid-erasure — a partial-scrub failure in a data-
protection path, the worst place for one.

**Fix:** the placeholder is now derived from the user id -
`String.format("+%013d", user.getId())` -> `+0000000000003`-style. It starts
`+0` (an impossible real country code, so it can never collide with a genuine
E.164 number), is unique per user, is fixed 14 chars, and cannot overflow the
20-char column (`%013d` on a Long maxes at 19 digits). This mirrors how the
email tombstone two lines up already embeds the id (`erased-<id>@alarina.local`).

**Test:** new `UserPrivacyServiceTest` erases TWO users and asserts both succeed
with distinct placeholders and both disabled. It calls `entityManager.flush()`
inside each erasure assertion - without the flush, the UPDATEs stay in the
persistence context under `@Transactional` rollback, never reach H2, and the
constraint is never checked (the test would pass even with the bug present). The
firing case was verified by reverting the fix to the constant and watching the
test go red with a `uk_users_phone` violation on the second row.

**Dev data migration (not deploy-blocking - a single legacy row):** the one
pre-existing tombstone (user 3) still held the old constant. Migrated in dev:
`UPDATE users SET phone_number = '+0000000000003', enabled = 0 WHERE id = 3;`
(before: `+0000000000000`, enabled=1 - itself legacy data written outside the
current method, which correctly sets enabled=false). The row now matches what the
fixed code produces and remains excluded from phone normalisation by its
`erased-%` email. In production, any erased rows still holding `+0000000000000`
should be migrated the same way (one UPDATE per row, id-derived value).

## Phone numbers made unique, like email addresses — COMPLETE + MERGED

Branch `fix/unique-phone-number`. A phone number now identifies exactly one
account. Before this, `email` was unique but `phone_number` had no constraint at
all (verified: `SHOW INDEX` showed the email unique key and NOTHING on phone), so
two users could hold the same number. This mattered because the invite resolver
(`InviteService.findByPhoneNumber`) — and the upcoming seller-by-identifier
feature — look a user up BY phone, which is only safe if a phone belongs to one
person. The invite feature was already standing on that assumption; this makes it
a database guarantee.

**What changed (code):** `User.phoneNumber` gained `unique = true`;
`UserRepository` gained `existsByPhoneNumber`; `UserService.register` and
`UserService.updateOwnProfile` now check for a duplicate phone and throw a
friendly `EntityValidationException` ("An account with phone number ... already
exists.") BEFORE the DB constraint would fire. The profile-edit guard excludes
the caller's OWN current number, so an ordinary save with an unchanged phone is
not wrongly rejected. First direct tests for both methods added in
`UserServiceTest` (3 tests: duplicate-phone signup rejected; unchanged-phone
profile save allowed; change-to-another's-phone rejected). Suite 164 -> 167.

**Verified (live):** signing up a fresh email with an already-registered number
(exact stored string) shows the on-page banner "An account with phone number ...
already exists." — not a 500. (One false alarm during testing was a leading
whitespace in the typed value tripping the `@Pattern` format validator before the
guard; with a clean value the friendly message rendered correctly.)

**!! DEPLOY-BLOCKING — manual DB migration (no Flyway/Liquibase; ddl-auto=update
does NOT reliably add a UNIQUE constraint to an existing populated column):**
before the new code boots in production, run this against the production DB
(the local prod-analogue was verified — see below):

    ALTER TABLE users ADD CONSTRAINT uk_users_phone UNIQUE (phone_number);

This succeeds only if no two existing rows already hold the same phone string; a
pre-check (`SELECT phone_number, COUNT(*) c FROM users GROUP BY phone_number
HAVING c > 1;`) must return empty first. On the dev DB this migration was applied
and verified: the pre-check returned empty, the ALTER reported 0 duplicates, and
`SHOW INDEX FROM users WHERE Column_name = 'phone_number'` then showed
`uk_users_phone` with `Non_unique = 0` (mirroring email's auto-generated unique
key). This is manual prod migration #4.

**Known-gap follow-up — now the immediate next branch, `fix/phone-number-
normalisation`:** uniqueness here is EXACT-STRING only. `08011112222` and
`+2348011112222` are the same real number but different strings, so the constraint
allows both — empirically confirmed during this branch's live testing. Phone
lookup (invite resolver, and the upcoming seller-by-identifier feature) therefore
matches the exact stored format only. Normalising to a canonical E.164 form at
every write and lookup site is the fix, and it is a PREREQUISITE for the
seller-by-identifier feature to work (0-first is how most users type). That branch
starts with a read-only collision audit (does any organic row collide once
canonicalised?) before any data migration.

## Auto-release monitor mandated-return fix — COMPLETE + MERGED

Branch: fix/auto-release-skips-mandated-returns

The inspection-window auto-release monitor (runInspectionWindowMonitor in
EscrowEngineService) was releasing escrow to the seller on transactions that had
a live dispute-mandated return. It excluded ACTIVE disputes but a mandated
return's dispute is RESOLVED (so it passed that filter), and nothing excluded the
in-progress return itself — so a FAVOUR_BUYER "refund after return" transaction,
once its delivery deadline passed, was auto-completed and paid to the seller while
the buyer's return was still in transit, stranding the mandated refund.

Fix (three edits, forward-only): a new derived boolean on ReturnRequestRepository,
existsByTransactionAndDisputeIsNotNullAndStatusIn(Transaction, List<ReturnStatus>);
ReturnRequestRepository injected directly into EscrowEngineService (repositories
can't form bean cycles); and one filter predicate added to the monitor,
!existsBy...(tx, ReturnService.IN_PROGRESS_RETURN_STATUSES), mirroring the existing
active-dispute exclusion. The monitor now skips any transaction with an in-progress
mandated return until the return completes through confirmReceived.

Forward-only: stops NEW transactions falling into the hole. Does not retroactively
reconcile already-stranded transactions (e.g. tx 79, left as evidence) — reconciling
already-released escrow is a separate question this branch does not touch.

Verified end to end on clean fixtures: a live mandated-return transaction (STANDARD_
COURIER, DISPATCHED, escrow HELD, ACCEPTED mandated return) past its backdated
deadline was SKIPPED by the monitor (stayed DISPATCHED, escrow HELD) while a control
transaction with no return past the same deadline was auto-completed normally
(COMPLETED, escrow RELEASED) — proving the fix excludes only mandated returns and
leaves happy-path auto-release intact. Compile clean, boot clean.

## Phase 7 Stage 3 — Buyer Refund — COMPLETE + MERGED

Branch: feature/paystack-refunds

The refund engine exists end to end: RECORD (recordRefundFor at each refund-owed
decision site), SWEEP (crash-safe claim -> POST -> store, out of band), RECONCILE
(amount-checked recovery of claims stranded by a crash), and CONFIRM (settle from the
Paystack refund webhook, verify-is-truth). Plus the charged-but-not-funded auto-refund
in confirmPayment (a real charge landing on a no-longer-ACCEPTED transaction records a
full auto-refund atomically).

Origin-charge allowlist: a refund is issued only against a SUCCESSFUL funding payment
whose reference starts ALARINA-; a SIM- reference or the LEGACY-NO-CHARGE-TX sentinel
(no funding payment) records NEEDS_MANUAL and is never POSTed. The unique
gatewayReference constraint structurally enforces one automated refund per transaction
(a second recordRefundFor throws and rolls the resolution back atomically — deliberate).

Wire-ins (8 escrow->REFUNDED decision sites, 7 refund records): DisputeService
FAVOUR_BUYER refund-now (computedRefundAmount, fault-adjusted) and CANCEL_REFUND
(heldAmount); CancellationService acceptCancellation (agreed + buyer fee);
ReturnService confirmReceived (mandated branch only), adminForceCompleteReturn,
adminKeepBothForSellerNonAcceptance, adminRuleFeeNeverSentForfeiture,
adminRuleFeeForfeiture (all tx.getAgreedAmount()). confirmReceived's voluntary-return
branch records NO refund (a registered state-truth gap — the escrow flip there is
unconditional; see backlog). RefundService injected into all three services; boot
confirmed no dependency cycle (Cancellation->Dispute->Refund and Return->Dispute->Refund
stay acyclic).

Verification: compile clean, boot clean (Started in 10.482s). Refund-record branches
covered by code review; the live mandated-return refund test was deferred because the
only available mandated-return fixture (return 33 / tx 79) is in an inconsistent state
from a separate confirmed monitor bug (see backlog) and is preserved as evidence rather
than consumed. A clean-fixture end-to-end refund test runs at the fee-restructure
branch's verification.

Deferred / registered (see backlog): PARTIAL_REFUND split settlement; the auto-release
monitor mandated-return bug; the voluntary-return state-truth gap; refund pending-payout
funding constraint (Registered-Business-gated); fraud-REPORT evidence upload (distinct
from return evidence, which is done -- see the inspection-window section); payout
account-ownership verification.


## Phase 7 — Seller platform fee charged at dispatch (fee restructure) — COMPLETE + VERIFIED

Branch: feature/seller-dispatch-fee-at-dispatch

Restructured how the seller's 1% platform fee is collected. Previously the fee
was deducted from the seller's payout at completion (netted). Now it is a real
inbound Paystack charge the seller pays BEFORE they can dispatch, webhook-
confirmed, and at completion the seller receives the FULL agreed amount. The
buyer side is unchanged (their 1% is still baked into the funding payment).

**The per-transaction discriminator (the core):** completeInternal decides per
transaction which model applies. A confirmed SELLER_PLATFORM_FEE charge exists ->
pay the seller the full agreedAmount (bypassing FeeAgreement.sellerNetAmount, the
legacy fee-deducted figure). No such charge -> the legacy net-of-fee branch
(agreedAmount - sellerFee). The legacy branch STAYS: transactions already
DISPATCHED/DELIVERED before this feature are past the pay-fee gate, never charged
a dispatch fee, and correctly settle net. It self-retires as those deals drain;
deleting it would pay them full while the platform never collected their 1%. At
close, three such in-flight legacy deals exist (tx 28, 77, 113).

**What shipped (Part 1-4):**
- PaymentPurpose enum gained SELLER_PLATFORM_FEE (was DISPATCH_FEE — see the
  rename note below). Nullable purpose column; null reads as FUNDING everywhere
  (every pre-column Payment is a funding charge).
- confirmPayment routing fork: a SELLER_PLATFORM_FEE reference routes to
  confirmSellerPlatformFeePayment; everything else is funding. The fee row
  (transaction_fees, payer SELLER) is written ONCE at charge-confirmation with
  paid_at set, NOT at completion — completeInternal asserts the invariant and
  ERROR-logs "SELLER-PLATFORM-FEE INVARIANT BROKEN" if a SUCCESSFUL fee payment
  exists without its SELLER fee row (it never fired in verification).
- initiateSellerPlatformFee (EscrowEngineService): gates (seller, PAID, no
  confirmed fee already), abandons stale PENDING fee rows, creates a PENDING
  SELLER_PLATFORM_FEE Payment, returns the hosted-checkout URL. Charges from PAID
  (not ACCEPTED like funding). Reference prefix ALARINA-SELLERFEE- going forward.
- confirmDispatch gained a fee gate: the seller cannot dispatch until
  hasConfirmedSellerPlatformFee(tx) is true — the ONE shared predicate read by
  the gate, the completion discriminator, AND the UI (button visibility and
  write-guard call the same logic, so they cannot drift).
- Seller endpoint POST /transactions/{id}/pay-platform-fee -> checkout redirect
  (mirrors the buyer's fund endpoint). Callback GET /payments/{txId}/platform-
  fee/callback -> same idempotent confirmPayment -> seller page + outcome flash.
  WebSecurityConfig permitAll matcher /payments/*/platform-fee/callback (the
  funding callback's single-segment matcher does not cover the 4-segment fee
  path — omitting this would 403 the seller after checkout).
- Seller transaction-detail: a "Pay your platform fee" card (shown PAID + seller
    + no active dispute/cancel + fee unpaid); the Dispatch card gated on the fee
      being paid.

**Item & Amount card — three-case truthful framing (Part 4b, both templates):**
The seller card's fee framing is now keyed on sellerPlatformFeePaid + status, so
no seller ever reads a false statement about their money:
- Case 1 (fee paid): "You receive" = full agreed amount; green confirmation
  "you've paid your 1% at dispatch, nothing further deducted." Persists after
  completion (still true).
- Case 2 (fee unpaid, pre-dispatch INITIATED/ACCEPTED/PAID): "You receive" =
  full agreed amount; amber "you pay your 1% separately before you dispatch."
- Case 3 (fee unpaid, DISPATCHED-or-later = legacy in-flight): the old net-of-fee
  wording ("your 1% is deducted from your payout at completion"), muted — the
  truth for the pre-feature deals that settle via the legacy branch.
  A shared "2% total, split evenly — 1% from the buyer, 1% from you" line sits
  above all three (true in every case). The BUYER card's stale "the seller pays 1%
  from their payout" line was corrected to "the seller pays their own 1%
  separately" (the buyer's own cost is unchanged and correct in every state), and a
  green "you've paid your 1% platform fee, included when you funded the escrow"
  confirmation was added, shown once funded (tx.paidAt != null).

**Internal rename DISPATCH_FEE -> SELLER_PLATFORM_FEE (done pre-merge, so
production never sees the old name):** the fee was first built under the name
DISPATCH_FEE (it is charged at the dispatch step). Renamed everywhere to the more
descriptive SELLER_PLATFORM_FEE before merge — enum value, all methods
(initiate/confirm/hasConfirmed/abandonStale/createPending SellerPlatformFee, plus
paySellerPlatformFee / sellerPlatformFeeCallback / addSellerPlatformFeeOutcome-
Flash), the sellerPlatformFeePaid model attribute, the two route strings, the
WebSecurityConfig matcher, the template th:action, log text, and all comments.
grep -riE "dispatch.?fee|dispatchfee" src/ returns zero. The one pre-existing
dev-DB fee payment (row 94, tx 111) keeps its original ALARINA-DISPATCHFEE-
gateway_reference — deliberately: it is a settled charge Paystack also holds,
rewriting it would break the DB<->Paystack link, and nothing matches the
DISPATCHFEE substring (the refund lookup keys on the purpose COLUMN, the allowlist
on the bare ALARINA- prefix). A fresh charge gets ALARINA-SELLERFEE-.

**!! DEPLOY-BLOCKING — manual DB migration (no Flyway/Liquibase; ddl-auto=update
does NOT migrate data or rename enum values):** before the new code boots in
production, run these two statements against the production DB IN THIS ORDER (the
ALTER must widen the enum before the UPDATE, or strict mode rejects the UPDATE):

    ALTER TABLE payments MODIFY COLUMN purpose
        ENUM('DISPATCH_FEE','FUNDING','SELLER_PLATFORM_FEE');
    UPDATE payments SET purpose='SELLER_PLATFORM_FEE' WHERE purpose='DISPATCH_FEE';

On next boot Hibernate narrows the column to ENUM('FUNDING','SELLER_PLATFORM_FEE')
(dropping the now-unused DISPATCH_FEE) — which only succeeds because the UPDATE
already relabelled the rows. Skipping this crashes on any production row still
holding purpose='DISPATCH_FEE' (PaymentPurpose.valueOf has no such constant). This
is the production analogue of the local row-94 migration, which was verified: dev
row 94 relabelled cleanly, column narrowed to two values on boot, app started
clean.

**Verified end to end (live sandbox, tx 111, via ngrok):** buyer funded 10,100.00
(item 10,000 + buyer 1%), escrow HELD at 10,000; seller paid the 100.00 platform
fee via real Paystack checkout -> SUCCESSFUL SELLER_PLATFORM_FEE payment + SELLER
fee row with paid_at (webhook path fired); seller dispatched; buyer confirmed
receipt -> COMPLETED. Final DB assertion: payout = 10,000.00 EXACTLY (not 9,900 =
fee double-deducted, not 10,100 = buyer fee leaked), exactly one SELLER fee row
(100.00), escrow RELEASED, payments = FUNDING 10,100.00 + SELLER_PLATFORM_FEE
100.00 both SUCCESSFUL, no INVARIANT BROKEN log. The three card cases were each
verified live: case 1 (tx 111 paid, green), case 2 (fresh tx 115 unpaid, amber),
case 3 (legacy in-flight, muted net); buyer confirmation verified funded (tx 114,
green) vs unfunded (tx 115, absent). Payout QUEUED (not disbursed) — blocked on
the Registered Business upgrade, the amount is the assertion.

**Register (deferred, no code change):**
- Automated seller-fee refund for the charged-but-fee-not-usable case (fee paid,
  then the deal dies before dispatch): currently admin-manual via the Paystack
  dashboard. The confirmSellerPlatformFeePayment path logs a grep-able
  "SELLER-PLATFORM-FEE CHARGED BUT NOT USABLE" marker + notifies admins; auto-
  refund wiring deferred.
- Full external rename of the ALARINA-DISPATCHFEE- prefix on row 94 — declined as
  cosmetic (see the rename note); no action.

## Phase 7 — Dispute refunds pay held amount; cancellations make the buyer whole — COMPLETE + VERIFIED

Branch: feature/seller-dispatch-fee-at-dispatch (the dispute-and-cancellation
refund follow-on to the fee restructure above; two commits — the flat dispute
refund, and the CANCEL_REFUND fairness fix).

### The refund policy (the governing rule)

Two kinds of refund event, two bases — intentionally different, do NOT harmonise:

- **Cancellation OUTCOMES make the buyer WHOLE** — refunded their full original
  funding charge (agreed amount + their 1% buyer fee). No deal happened and no
  service was rendered, so the platform keeps no fee. This covers BOTH routes to
  a cancellation: an accepted mutual cancellation (CancellationService
  .acceptCancellation) AND an admin-granted CANCEL_REFUND after a declined
  request was escalated to a dispute. Same event, same amount, whichever route.
- **Merit VERDICTS pay what escrow HELD** — a FAVOUR_BUYER dispute refunds
  escrow.getHeldAmount() (the item value). That deal DID use the platform's
  escrow/arbitration service, so the 1% is retained.
- **Unfunded cancellations refund nothing** — no money moved, so there is nothing
  to refund (INITIATED/ACCEPTED cancels are unilateral and free).

The seller's dispatch fee never enters any cancellation: a cancellation happens
at PAID, before dispatch, so the seller never paid it — the fee restructure and
the cancellation path do not interact.

### Change 1 — dispute FAVOUR_BUYER refund is now the full held amount

The fault-based reduction retired. Previously a FAVOUR_BUYER refund was shrunk by
a fee based on fault (BUYER_FAULT deducted the buyer's 1%, SHARED the seller's
1%; SELLER_FAULT paid full). Now it is a flat escrow.getHeldAmount() in every
case.

**Why it retired:** the deduction was the old fee model's way of clawing the
seller's uncollected 1% out of the buyer's refund. Now that the seller pays their
1% as its own charge at dispatch (the fee restructure above), shrinking the
refund would collect it twice; the buyer's own 1% was never escrowed, so there is
nothing to deduct there either.

**faultType is unchanged and still required for a mandated (refund-after-return)
resolution** — it drives the return-shipping fee handshake (Section 4.3); it just
no longer affects the refund amount. "(fault: X)" still appears in the resolution
notes as a factual record when a fault is set. The now-unused FeeAgreement
dependency (import, field, constructor param) was removed from DisputeService;
grep confirms zero remaining references.

**Legacy deals (no seller fee charge) also pay the full held amount** — there is
deliberately no discriminator in the dispute path; the platform forgoes the
seller's 1% on that draining cohort.

**Fixed a pre-existing promise-vs-payment mismatch (found during verification):**
on a refund-after-return resolution the dispute layer told the buyer their refund
would be the fault-reduced figure (in the notes and the "your refund of NGN X"
notification), but the money is actually released later by ReturnService, whose
refund sites all record tx.getAgreedAmount() — the full amount, no fault
deduction. So on SHARED and BUYER_FAULT mandated returns the buyer was quoted LESS
than they were actually paid. Making the dispute figure flat fixes the quote to
match what ReturnService has always paid. ReturnService itself needed no change —
grep -n "recordRefundFor" ReturnService.java shows five sites (lines 995, 1185,
1928, 2069, 2241), every one at tx.getAgreedAmount(); it was already flat, only
the dispute layer's promise was wrong.

### Change 2 — admin-granted cancellations refund the full original charge

An admin granting CANCEL_REFUND used to pay only escrow.getHeldAmount() (the item
amount), while an accepted mutual cancellation paid agreed + buyer fee. Same event
(a pre-dispatch cancellation), different route, and the buyer forced to escalate
(because their counterparty declined) got LESS than the buyer whose counterparty
simply agreed. CANCEL_REFUND now pays tx.getAgreedAmount() + calculateBuyerFee
(agreedAmount) — character-for-character the same computation as acceptCancellation,
so the two cancellation routes are verifiably identical. TransactionFeeService was
injected into DisputeService for this. The amount is anchored to agreedAmount (not
heldAmount) because it means "the original charge" — held merely equals agreed
today. This completes the buyer-fee refund mechanics the old CANCEL_REFUND comment
explicitly deferred to Phase 7.

**Code-only, no data footprint:** unlike the fee restructure (which needs the
enum migration) this fix changes no schema, needs no data migration, and adds
NOTHING to the deploy runbook. It governs future CANCEL_REFUND resolutions only;
any historical CANCEL_REFUND rows that recorded the old held-amount figure remain
as settled history and are not retro-edited (same principle as row 94's preserved
gateway reference — settled records reflect what was actually paid).

### Verified end to end (live sandbox, tx 115 — a genuine new-model transaction)

Buyer funded 20,200 (item 20,000 + buyer 1%), escrow HELD at 20,000; seller paid
the 200 platform fee at dispatch (SELLER_PLATFORM_FEE SUCCESSFUL, SELLER fee row
with paid_at); seller dispatched; buyer raised a dispute; admin resolved
FAVOUR_BUYER refund-now (fault left unset). The refund recorded at the FULL held
amount — refunds.amount = 20,000.00 — and the refund row's gateway reference is
the FUNDING charge (ALARINA-115-FAF67585), live-proving the purpose-filtered
origin lookup selected the buyer's funding charge even with a second SUCCESSFUL
(fee) payment on the transaction. Escrow REFUNDED, tx REFUNDED, resolution notes
and the buyer's notification both quote the full NGN 20,000.00 — the promise
matching the payment. The fault-independence of the amount is proven at the code
level: the fault switch is deleted outright, so no fault-dependent amount
computation exists; "(fault: X)" still appears in notes as a factual record when
set. (Refund status PENDING; the Paystack POST itself is the starter-tier/CAC
concern, immaterial to the amount assertion.)

The CANCEL_REFUND fix (change 2) rests on code-level correctness: its expression
is now character-for-character identical to acceptCancellation's, which was
live-verified in real use, and recordRefundFor's machinery was proven on tx 115
above — so no separate decline-then-escalate fixture was run.

### Register (deferred, no code change)

- Held-vs-agreed dual accessor: the dispute path reads escrow.getHeldAmount()
  while ReturnService and both cancellation sites read tx.getAgreedAmount(). They
  are equal today (escrow holds exactly the agreed amount), so this is cosmetic —
  but a latent trap if the two ever diverge (e.g. partial escrow holds). It is
  also the reason CANCEL_REFUND anchors on agreedAmount ("the original charge"),
  not heldAmount. Noted, not fixed.

## Pre-wiring — InviteLink renamed to ReferralLink — DONE

Branch: refactor/rename-invitelink-to-referrallink (a small cleanup landed before
the transaction-invite and referral feature branches).

The `InviteLink` entity was misnamed: it models a shareable link that brings a
NEW person to the platform (a referral), not a link into a specific transaction
as its old name and javadoc implied. Renamed the entity, its repository, the
`generateReferralLink` method, all variables and references (`InviteLink` →
`ReferralLink`), and the table (`invite_links` → `referral_links`). No column
names, no data, and no behaviour changed — this is naming only, so the two
upcoming invite feature branches build on honest names.

(Note: `TransactionInvite`, `InviteService`, `InviteStatus`, and `InviteIntent`
were deliberately NOT renamed — only the `InviteLink`/`invite_links` pair.)

**DEPLOY-RUNBOOK — manual table rename owed on prod:** `ddl-auto=update` does not
rename tables, so the table rename was done by hand in dev:

    RENAME TABLE invite_links TO referral_links;

This preserved the four existing rows (a DROP would have lost them). Any
environment that already has an `invite_links` table must run this same statement
BEFORE this code boots there — otherwise the app maps to a table that no longer
exists and ddl-auto creates a fresh empty `invite_links` alongside the real data.
This is now the second manual pre-boot DB step owed at the next prod deploy,
alongside the SELLER_PLATFORM_FEE enum migration recorded above.

## Login "Bad Request" after logout — FIXED + MERGED

Branch: fix/login-csrf-graceful-failure (merged to main, PR #57).

Logging out cleared the CSRF cookie, but the login page that logout redirects to
could still be holding a CSRF token minted before the wipe. Submitting that stale
form failed the CSRF check and the browser showed a bare "Bad Request"; a reload
re-synced the token, which is why it looked intermittent. Root cause: the logout
handler was expiring the XSRF-TOKEN cookie. A CSRF token is an anti-forgery value,
not a credential, so persisting it across logout is safe — and wiping it only
desynced the just-rendered form from the cookie. Token rotation was already off
(NullAuthenticatedSessionStrategy), so the wipe was not complementing any rotation;
it simply contradicted the stateless design.

Fix (two edits in WebSecurityConfig + one template alert): removed the XSRF-TOKEN
wipe from the logout handler (the JWT auth cookie is still cleared, as it must be);
added a narrowly-scoped AccessDeniedHandler that, for a CsrfException on the
POST /auth/login path ALONE, redirects to /auth/login?expired=true with a friendly
"your sign-in page had gone stale" notice — every other access-denied case keeps
today's 403. login.html shows the notice on ?expired=true. Verified: normal login
OK; repeated logout->login with no Bad Request; a manufactured mismatch (delete the
XSRF-TOKEN cookie, submit) redirects gracefully; a logged-in buyer hitting /seller/**
still gets the normal 403 (the handler did not overreach).

Code-only, no schema change, nothing owed at deploy.

NOTE (separate, still OPEN): a DIFFERENT "Bad Request" was later observed on an
authenticated GET to /buyer/dashboard (status 400, GET not POST, so NOT a CSRF
failure — GETs skip CSRF). The request carried a large Cookie header (alarina_jwt
JWT + JSESSIONID + XSRF-TOKEN). Working hypothesis: a cookie/header-size or
malformed-header rejection at the container level, possibly aggravated by the stray
JSESSIONID (which should not exist under STATELESS — likely ngrok's interstitial,
not app session state). Intermittent, reload-fixable, unrelated to the invite work.
Own branch when tackled; first step is the Tomcat/IntelliJ log line at the moment of
the 400 (it names the reason), then check maxHttpHeaderSize and the JSESSIONID
source. Registered here so it is not lost.

## Transaction Invite feature — COMPLETE + MERGED

Branch: feature/transaction-invite (backend rework, seller-accept materialisation,
unregistered signup-binding, and a KYC gate on acceptance — merged).

A buyer can invite a specific counterparty (by email or phone) into a deal that is
created only when the invited person accepts. Distinct from the referral link
(?token=, which brings a new person to the platform generally); this invite
(?invite=) carries a specific deal and materialises it on acceptance. The two are
deliberately separate and never share a token.

**What shipped:**
- The invite carries the full deal (item, amount, delivery mode + address,
  deadline, message). On acceptance the real transaction is created through the
  normal createTransaction path with buyer = the sender and seller = the accepter,
  runs INITIATED -> ACCEPTED, and the invite's proposedAmount becomes the
  transaction's agreedAmount. An accepted invite becomes an ordinary transaction
  with nothing special bolted on. Declining notifies the sender and creates nothing.
- The public landing page (GET /invite/{token}, permitAll for GET only) forks by
  viewer: logged-out -> a short summary + login/sign-up CTAs; not-the-recipient ->
  "not for you"; the invited seller -> the review page (accept/decline). Invites
  expire 24h after creation, checked when the link is opened (read-time, no sweep).
- For LOCAL_DISPATCH the review page requires a consent tick before the Accept
  button enables, AND the server refuses acceptance without that consent, so the
  delivery mode cannot be accepted unconsented (UI is never the sole guard).
- Sellers reach invites from an Invitations page in the sidebar; buyers get
  separate Send Invite (the form) and Sent Invites (the list, with each invite's
  shareable link + copy button) links.
- Unregistered recipient: an invite to an email/phone with no account travels with
  recipient_id NULL. That person can sign up THROUGH the link (?invite=): the account
  is forced to SELLER (accepting makes them the seller), and is bound to the invite
  ONLY if the email/phone they register with matches the recipientIdentifier — a
  different address registers normally and leaves the invite unclaimed; a stale/used/
  fake token forces nothing and binds nothing. The same identifier match also runs as
  a late-bind when an already-logged-in person opens a link addressed to an identifier
  they later registered independently. The match rule (trim both sides; email
  case-insensitive; phone trimmed) lives in ONE shared helper used by both the signup
  bind and the late-bind, so it cannot drift.
- Send-time and accept-time SELLER checks: a registered recipient must be a seller at
  send time; acceptance re-checks the accepter is a seller (a bound BUYER can VIEW the
  review page but acceptance is refused with "only a seller can accept" — bind is
  identity-based, the accept gate is role-based, and the two are correctly separate).
- KYC gate on acceptance: the service (validateBothKycVerified, called by
  validateAll inside createTransaction) already refused to create a transaction
  unless BOTH parties are VERIFIED — so an unverified seller could never actually
  accept. Made that graceful and clear: the review page shows a "verify your account"
  prompt with a Verify-now link (to /kyc/submit) instead of an Accept button when the
  viewer is unverified, and the accept POST redirects an unverified accepter to the
  verification form rather than surfacing the raw validation error. Decline stays
  available to an unverified viewer. No service change — the guard was already there.

**Verified end to end (live, via ngrok):** registered-recipient accept -> transaction
materialises (STANDARD_COURIER and LOCAL_DISPATCH with seller_dispatch_consented=1);
decline; the logged-out/not-for-you/review landing forks; unregistered signup with a
MATCHING email -> forced seller + bound + invite in inbox -> (verify -> admin approve)
-> accept -> materialises; NON-matching signup -> registers, invite stays NULL/unclaimed;
garbage ?invite= -> normal form both roles; late-bind BOTH flavors (seller-registered
match -> bound -> accept works; buyer-registered match -> bound, review shows, accept
refused). DB-confirmed recipient_id populates on bind and stays NULL when unmatched.

**!! DEPLOY-RUNBOOK — third manual pre-boot DB step (no Flyway; ddl-auto=update does
NOT relax an existing NOT NULL constraint):** an unregistered recipient's invite stores
recipient_id NULL, so the column must be nullable. Done by hand in dev; owed on prod
BEFORE this code boots:

    ALTER TABLE transaction_invites MODIFY recipient_id BIGINT NULL;

This is the THIRD manual pre-boot step owed at the next prod deploy, joining the two
already recorded above: the SELLER_PLATFORM_FEE payments-enum migration (Phase 7 fee
restructure section) and the invite_links -> referral_links table rename (InviteLink
rename section). All three must run, in any order relative to each other, before the
new code boots on prod.

**Register (deferred, no code change):**
- Sent-invites "registered / not yet registered" badge reflects the invite's BIND
  state, not live account existence: an invite to an address that later registers
  independently (but has not yet opened the link to late-bind) still shows "not
  registered." Technically correct (the invite is not linked to that account yet) but
  arguably misleading to the sender. Consider a live lookup vs. leaving it as bind-state.
  Design decision, not a bug.
- Automatic invite EMAIL to unregistered recipients: currently the buyer copies the
  link and shares it out-of-band (WhatsApp/SMS/etc.); registered recipients get an
  in-app notification. Whether to also send the link by email (the Mailtrap mailer is
  wired) is an enhancement, not a gap.
- [RESOLVED on feature/referral-invites] The referral register banner (?token=)
  mislabelled the referral link as a "transaction invite" — fixed as Slice 3 of the
  referral sending-side branch (see the Referral section below).

## Referral sending side — COMPLETE + MERGED

Branch: feature/referral-invites (merged).

The referral feature's backend (generateReferralLink, the signup-time consume)
existed but was DEAD — no UI or endpoint called it, so no user could actually
create a referral link. This branch built the sending side and made it a real,
usable feature. A referral is a "come join Alarina" link, distinct from a
transaction invite (which carries a specific deal and creates a transaction); a
referral carries no deal — it just brings a new person to the platform and
credits the referrer when they sign up.

**What shipped (four slices):**
- A Refer-a-friend page (GET /referrals) where any signed-in user generates a
  referral link with an optional private note, and sees their existing links with
  a shareable URL, a copy button, and a status badge (Joined / Expired / Pending).
  New ReferralController — deliberately NOT role-gated and NOT KYC-gated (referring
  someone to join is open to every authenticated user; access is the anyRequest
  authenticated default, no @PreAuthorize). InviteService helpers referralUrl (the
  /auth/register?token= URL) and listReferralsBy (newest-first via a new repo
  ordering query), plus a ReferralLink.isExpired() helper for the badge.
- A Refer-a-friend sidebar link, visible to every signed-in user (placed outside
  the role-specific sections, key 'referrals').
- Fixed the sign-up banner that wrongly called a ?token= referral link a
  "transaction invite linked to that transaction" — it now accurately says the
  person was invited to JOIN Alarina and the referrer will be notified on signup.
- Relabelled the referral backend that still carried transaction-invite wording in
  its comments, logs, and the notification title (now "Someone joined via your
  referral"), and renamed two methods: generateUniqueToken to
  generateUniqueReferralToken, and processExternalInviteOnSignup to
  processReferralOnSignup (both fully propagated — clean compile confirms).

**Two behaviour decisions:**
- Referral links now last 30 days (REFERRAL_LINK_EXPIRY_HOURS = 720, was 72h) — a
  general join-the-platform link is not time-sensitive like a specific deal.
- The join notification shows only the new user's NAME, deliberately NOT their
  email — the new user didn't consent to sharing contact details with whoever's
  link they clicked; the name serves the notice without leaking the email. (The
  transaction-invite acceptance flow was checked and does not have this pattern.)

**Verified end to end (live, via ngrok):** generate a referral link (with a note)
-> row appears with a Pending badge and a copy button; open the link logged-out ->
the corrected join banner; register a fresh user -> the referrer gets the
"Someone joined via your referral" notification (name only, no email) and the row
flips to Joined; the 30-day expiry confirmed in the DB (expires_at ~30 days out);
the Expired badge confirmed on a past-expiry unused link; list filtering confirmed
correct (a user sees only their own referrals). Clean compile, clean boot.

**No schema change, nothing owed at deploy** — the referral_links table already
existed (from the earlier InviteLink -> ReferralLink rename); this slice added only
a page, an endpoint, comments, and method renames.

**Register (deferred, no code change):**
- Referral REWARD system (points/credit for successful referrals) — v1 only
  NOTIFIES the referrer that someone joined; any actual reward is a separate future
  feature. (This is also why "Joined" referrals are hideable-not-deletable in the
  sent-list hide feature: the Joined row is proof of a completed referral.)
- Created/Joined DATES on the referral rows — dropped from v1 because the codebase
  has no verified Instant-format template pattern to copy (the invite templates
  don't display timestamps either); add once a zone-aware format helper exists.
- Revoke a PENDING referral/invite (invalidate a still-live link) — distinct from
  hiding a settled row; not built. See the hide-feature note below.
- Old test referral rows (alice's rows 1-2, charlie's row 4) left as-is as dev data.

## Sent-list hide feature — COMPLETE + MERGED

Branch: feature/hide-settled-invites (merged).

Users can now hide settled rows from their Sent Invites and Sent Referrals
lists, so the lists stop growing forever. Soft delete only — the row is kept,
never destroyed — because an ACCEPTED invite is a live transaction's origin
record and a Joined referral is proof of a completed referral (and the basis of
any future reward system).

**What shipped:**
- A nullable Boolean `hidden` column on both ReferralLink and TransactionInvite
  (null = not hidden; ddl-auto added both columns automatically on boot — DB-
  confirmed both exist). The list queries filter with a NULL-safe @Query
  (hidden IS NULL OR hidden = false) so pre-column rows (NULL) stay visible;
  the invite query keeps its @EntityGraph so the "registered" badge still loads
  under open-in-view=false.
- Only SETTLED rows are hideable: invites ACCEPTED/REJECTED/EXPIRED, referrals
  Joined/Expired. A live PENDING invite or referral is NOT hideable — its link
  still works and it could still become a real deal, so hiding it would be a lie.
- Stale-PENDING seam (the read-time expiry rule's third call site): a PENDING
  invite already PAST its expiry is flipped to EXPIRED first, then hidden, in one
  transaction — the same flip the invite landing page does on read. A live
  pending invite (not yet expired) is still refused with a clear message.
- Both guards enforced SERVER-SIDE in InviteService.hideReferral / hideSentInvite
  (ownership: viewer == inviter/sender; state: settled only). Button visibility
  is UI courtesy only — the disabled/absent button is never the guard. The
  controllers catch the guard exceptions and surface a flash.

**Refinements added during the build:**
- A pending invite past its expiry now shows a grey EXPIRED badge instead of
  amber PENDING on the sent-invites list — explaining why an aged pending invite
  can be hidden while a live one can't.
- Both lists show how long a link stays valid: invites "Expires in about N hours"
  (24h window, via TransactionInvite.getHoursUntilExpiry), referrals "Expires in
  N days" (30-day window, rounded up, via ReferralLink.getDaysUntilExpiry). Shown
  only on live/pending rows.
- The seller's transaction-invite notification was rewritten: multi-line (renders
  via the notification-detail page's white-space:pre-line), no raw invite link
  (the seller opens it from their Invitations inbox), amount formatted with the
  naira sign and thousands separators (whole naira or two decimals, chosen by
  stripTrailingZeros().scale()), the accept-or-decline deadline shown in WAT
  (Africa/Lagos, formatted Java-side), and the accurate "this invitation will
  expire and no transaction will be created" wording (no transaction exists to
  "cancel" pre-acceptance).
- The Hide confirm uses the app's shared styled data-confirm modal (the one
  cancellation and confirm-receipt already use) instead of the plain browser
  confirm() popup.

**Verified end to end:** hide a settled (ACCEPTED) invite -> styled app modal ->
row gone, DB hidden=1; aged-pending invites (ids 9, 7) show grey EXPIRED + a Hide
button; live pending (ids 10, 3) show amber PENDING + "Expires in about N hours"
+ NO Hide button (a fresh invite confirmed the live-pending case has no button); a
  crafted POST against a live pending invite refused with the message; referrals
  hide Joined + Expired, Pending shows "Expires in N days" + no button; a fresh
  invite to charlie shows the new multi-line notification on the detail page. Clean
  compile, clean boot.

**No manual migration owed** — the two `hidden` columns are nullable, so ddl-auto
adds them on boot (confirmed: both present in INFORMATION_SCHEMA). Nothing added
to the deploy runbook.

**Register (deferred, no code change):**
- Revoke a PENDING invite/referral (invalidate a still-live link) — distinct from
  hiding a settled row; still not built. A dismissed-then-hidden pending invite
  has no re-surface channel, which is fine (hiding a live pending is refused
  outright), but a true "cancel this pending invite" action remains future work.

## Phase 8 — Testing: foundation established

Branch: test/phase8-foundation.

The existing test suite was run as-is (Batch 0 baseline): 21 tests, but 2
failed and 1 could not start — the suite was partially broken. Priority 1 was
to fix or honestly delete the broken tests before writing any new ones. All
fixed; the suite is now 21/21 green (Batch 1).

**What was wrong and what was fixed:**
- EscrowConstantsTest — two money-limit assertions compared BigDecimals with
  scale-sensitive assertEquals (5000 vs 5000.00 read as unequal). Switched all
  FIVE BigDecimal assertions to compareTo (matching the pattern
  TransactionFeeServiceTest already used), so none can break on scale later.
- The test profile was never activated. application-test.properties existed
  (H2 MySQL-mode, create-drop, some dummies) but no test declared
  @ActiveProfiles("test"), so tests ran against the real application.properties
  and failed on the missing CLOUDINARY_URL. Added @ActiveProfiles("test") to
  AlarinaApplicationTests. (Dead-config-activated — same "built but not wired"
  pattern as the audit log and the referral backend.)
- CloudinaryConfig read CLOUDINARY_URL via System.getenv, which Spring
  properties cannot override, so a test dummy could never satisfy it. Converted
  to @Value("${cloudinary.url:}") — the env var still wins in production via
  Spring's relaxed binding and precedence; tests supply a dummy. Same fail-fast,
  same message.
- application-test.properties had a dead AES line (alarina.aes.secret-key —
  wrong name; the real AesKeyHolder reads alarina.crypto.keys.<version> and
  needs base64 of 32 bytes). Removed it; added alarina.crypto.keys.v2 as valid
  base64-of-32-bytes (test-only).
- The JWT dummy was plain text with underscores; JwtService base64-decodes the
  secret, and '_' is not valid base64, so it threw at startup. Replaced with a
  valid base64-of-64-bytes dummy (HS512-sized, test-only).
- Completed the missing dummies (cloudinary.url, alarina.admin.password) so the
  full context loads.

**Test infrastructure now works:** integration tests run against H2 in MySQL-
compatibility mode via the 'test' profile. LIMITATION (recorded in the thesis):
H2 is not actually MySQL, so MySQL-specific behaviours (dialect quirks, the
InnoDB row-size ceiling, enum storage) are verified manually against the real
database, not in these tests. If faithfulness ever matters more than speed,
Testcontainers (real MySQL in Docker) is the upgrade — deferred for deadline and
hardware reasons.

**Production note:** ALARINA_JWT_SECRET is base64-encoded. Rotate with
`openssl rand -base64 64`. (The test dummy is base64 for the same reason — a
plain-text secret with non-base64 characters fails JwtService's decode at boot.)

**Thesis:** every test batch is recorded as a dated, plain-language .docx with
the verbatim run output. Batch 0 (baseline) and Batch 1 (foundation fixed) are
done. This doubles as the honest fix for the flagged evaluation-integrity
findings (evaluation figures that previously had no completed evaluation behind
them).

**Batch 2 — fee computation (DONE).** Branch test/phase8-money-and-auth.
Extended TransactionFeeServiceTest from 8 to 17 tests (suite 21 -> 30, all
green). Added: boundary amounts at the exact NGN 5,000 and NGN 50,000,000
limits (fee split + full breakdown at each); odd-kobo cases proving the
invariant-preserving split (seller = total - buyer, so buyer+seller is always
exactly total even when the half doesn't divide into kobo) — NGN 12,500.50 ->
total 250.01 = buyer 125.00 + seller 125.01, and NGN 5,002.50 -> 100.05 =
50.02 + 50.03; reconciliation at both extremes (buyer+seller == total, and
buyer-payment - seller-receipt == total). The real service rounds with
HALF_EVEN (banker's rounding), scale 2; the 12,500.50 buyer-half is a HALF_EVEN
tie (125.005 -> 125.00). These tests also pin the production defaults (2% rate,
5,000/50,000,000 limits): any future change to the rate or the limits will fail
them deliberately. Recorded as Batch 2 docx (plain language, verbatim output).

**Batch 3 — error-handler safety net (DONE).** Branch test/phase8-money-and-auth.
Added GlobalExceptionHandlerTest (3 tests; suite 30 -> 33, all green). The
GlobalExceptionHandler was a control built but never triggered (every controller
catches these business exceptions locally and re-renders its form, so the advice
never fired in normal use — the flagged "no live trigger"). Proved it via
standalone MockMvc (standaloneSetup(stub).setControllerAdvice(new
GlobalExceptionHandler())) with a test-only throwing stub controller: (1)
EntityValidationException -> 400 + view error/4xx + errorMessage passthrough;
(2) InvalidStateException -> 409 + view error/4xx + errorMessage passthrough;
(3) EntityValidationException.forField("amount", ...) -> still 400 + error/4xx +
message (the field variant degrades gracefully — the handler reads only
getMessage(), not the field). Fully test-only, no production change. (Note: the
file was first created under src/main by mistake — test-scoped MockMvc classes
aren't visible there — then moved to src/test/java/com/alarina/controller/ with
the package line corrected to match.)

**Batch 4 — transaction lifecycle state guards, EARLY lifecycle only (DONE).**
Branch test/phase8-money-and-auth. Added TransactionLifecycleStateTest (12
tests; suite 33 -> 45, all green). THE FIRST DB-BACKED INTEGRATION TESTS:
@SpringBootTest + @ActiveProfiles("test") + @Transactional per-test rollback,
booting the whole app against H2 — proving the test foundation carries
integration testing, not just pure unit tests (run time ~44s vs ~19s for the
unit-only runs). A persistUser helper makes KYC-VERIFIED, enabled, un-moderated
buyer+seller; a persist(status, mode) helper writes a Transaction in an exact
state (all 10 required fields; escrowFee = 2% HALF_EVEN; deadline = today+7)
directly via the repository, bypassing createTransaction's validation. Covers
the guards TransactionService itself owns: accept (INITIATED->ACCEPTED succeeds
via STANDARD_COURIER; ACCEPTED/PAID throw InvalidStateException; buyer-accept
throws AccessDeniedException), reject (INITIATED->REJECTED; ACCEPTED throws),
cancel (INITIATED buyer no-reason succeeds; ACCEPTED+reason succeeds;
ACCEPTED-no-reason throws EntityValidationException — the reason-required rule;
PAID throws), consent (LOCAL_DISPATCH INITIATED succeeds; DISPATCHED throws).
Each assertion matches the real throw type in the method bodies. Notification
side effects are safe in tests (sendEmailAsync is @Async and swallows
MailException). Recorded as Batch 4 docx.

**OBSERVATION (register, deferred) — the transaction FSM is enforced inline,
not through a central guard.** TransactionService checks state with scattered
`if (status != X) throw new InvalidStateException(...)` in accept/reject/cancel/
consent, and the remaining transitions live in other services. A central guard
(e.g. TransactionStatus.canTransitionTo(next), or a small TransactionStateMachine)
would be one source of truth and cleanly unit-testable — same "shared predicate,
one source of truth" principle as the rating/moderation eligibility work. NOT
done: it's a production refactor across multiple methods. Batch 4 (and 4b) are
the safety net that makes that refactor safe to attempt later. This joins the
error-rendering-standardization item as a named "correct-but-deferred" design
improvement.

**Batch 4b (registered, not built) — LATER-lifecycle state guards.** The
transitions NOT owned by TransactionService: PAID (payment/escrow engine),
DISPATCHED, DELIVERED, COMPLETED (dispatch/escrow), DISPUTED and REFUNDED
(dispute/refund services). Each enforced inline in its own service. Testing
these needs reading those services first and heavier setup (a PAID transaction
needs a payment + escrow record). Deferred to after the money+auth milestone.

**Batch 5 — authorization / party gates (DONE).** Branch test/phase8-money-and-auth.
Added TransactionAuthorizationTest (11 tests; suite 45 -> 56, all green). Proves
the authorization model on TransactionService, three locks: (A) a STRANGER (a
real user, role BUYER, neither party nor admin) is refused on every action —
view/accept/reject/cancel/consent all throw AccessDeniedException, because each
method calls findById(txId, actor) first and its isParticipantOrAdmin gate
(admin always allowed; else viewer.id == buyer.id or seller.id) refuses
non-parties before any action logic runs; (B) buyer, seller, and an ADMIN each
findById successfully (the gate's two allow-paths); (C) an insider is still
bounded by role — seller-cancel-INITIATED and buyer-reject both throw
AccessDeniedException (complementing Batch 4's buyer-accept). Plus a list-scoping
test: findForUser is the one path NOT behind the findById gate (a direct
findByBuyerOrSeller query), so its safety rests on the query — proven the buyer's
list contains the tx and a stranger's does not. Assertions on exception TYPE, not
message. Recorded as Batch 5 docx.

## Phase 8 — MILESTONE: money + auth complete

Branch test/phase8-money-and-auth carried four batches (2-5), taking the suite
from 21 (foundation) to 56, all green:
- Batch 2 — fee computation (boundary amounts, odd-kobo, reconciliation): +9
- Batch 3 — error-handler safety net (the flagged no-live-trigger control): +3
- Batch 4 — transaction lifecycle state guards, early lifecycle: +12
- Batch 5 — authorization / party gates: +11
  The money maths and the who-can-do-what rules are now both under test. This
  branch merges to main at this point.

**Remaining Phase 8 work (registered):**
- Batch 4b — later-lifecycle state guards (PAID/DISPATCHED/DELIVERED/COMPLETED/
  DISPUTED/REFUNDED, in the payment/escrow/dispatch/dispute services). Needs
  reading those services + heavier setup (a PAID tx needs payment + escrow rows).
- Other Phase 8 test types from the guide's roadmap not yet covered: broader
  integration (controller-to-DB via MockMvc with security), database/rollback
  behaviour, frontend/security specifics, UAT, performance. Scope per the guide's
  8-type structure, written against real code as always.
- The central-guard observation (Batch 4) and error-rendering-standardization
  remain named, deferred design improvements.
- Direct-return refund half-flip (registered — FIX AFTER PHASE 8; connected to
  the inspection-window gap below). When a DIRECT (no-dispute) buyer-raised return
  completes (ReturnService.confirmReceived, the dispute == null branch, ~line
  980), only the EscrowRecord flips to REFUNDED — the transaction stays COMPLETED
  and NO Refund row is created, so no money actually moves back to the buyer even
  though the escrow record reads REFUNDED (the seller was already paid at forward
  completion). The code itself admits it: "a known registered inconsistency
  pending its own fix." Contrast the MANDATED return (dispute != null, from a
  FAVOUR_BUYER-with-return dispute resolution): tx flips to REFUNDED AND a Refund
  row is recorded, so the refund engine moves the money. Net effect of the bug: a
  buyer who raises a direct return, ships the item back, and has the seller
  confirm receipt gets NO refund — item gone, money stayed with the seller. Batch
  4d stage 1 asserts this AS-IS (the honest current behaviour, not the desired
  one). NOTE: "direct return" here is what raiseReturnRequest creates — it is
  MEANT to be the buyer's post-delivery inspection-window return (see the next
  entry), but that window is not wired, so the path is currently reachable on any
  COMPLETED tx with no time bound. Fix owed: as part of wiring the inspection
  window properly, record a real refund on direct-return completion (or redesign
  the path so it cannot leave this inconsistent state).
- Post-delivery inspection window for returns (INCOMPLETE FEATURE — design +
  build owed; connected to the half-flip above). Intended lifecycle (product
  design): buyer confirms receipt -> a 48-hour inspection window opens, with a
  visible countdown on the buyer's transaction page -> within that window the
  buyer may raiseReturnRequest if the item is defective/damaged/incorrect/
  not-as-described -> if no return is raised, the window expires and the
  transaction completes. Current state — the pieces exist but are not wired for
  this: (a) the 48-hour constant EXISTS (EscrowConstants.INSPECTION_WINDOW_HOURS,
  config alarina.escrow.inspection-window-hours:48, validated 1-720); (b) the
  deliveredAt anchor EXISTS on Transaction; (c) BUT the existing inspection window
  governs a DIFFERENT stage — runInspectionWindowMonitor auto-completes a
  DISPATCHED transaction whose buyer never confirms receipt (the "buyer went
  silent" path), it does NOT open a post-confirmation window for inspecting a
  received item; (d) raiseReturnRequest is NOT time-bounded — it only checks
  status == COMPLETED, so a return can be raised on ANY completed transaction
  indefinitely; (e) today confirmReceipt completes the transaction immediately
  (DELIVERED -> COMPLETED in one step), so there is no lasting "DELIVERED,
  inspecting, not yet COMPLETED" state. Build owed: insert a 48-hour DELIVERED
  hold before COMPLETED (a real lifecycle change, not just a gate); gate
  raiseReturnRequest to that window (open at deliveredAt, closed at deliveredAt +
  INSPECTION_WINDOW_HOURS); add the countdown UI on the buyer template; add the
  expiry -> COMPLETED transition; and fix the half-flip refund (above) as part of
  wiring this path properly. FIX AFTER PHASE 8.

  INSPECTION-WINDOW FEATURE — PLAN APPROVED, DECISIONS LOCKED (build next session):
  Plan doc: Inspection_Window_Feature_Plan.docx. Built on the complete 131-test
  baseline. NOTE: this supersedes the "raiseReturnRequest gated to the window"
  build-owed line above — per the decisions below, the inspection return goes
  through a DISPUTE (relabelled button), not raiseReturnRequest; the half-flip is
  therefore NOT part of this feature. Confirmed by reading real code:
    - DELIVERED already IS the "inspecting" state (enum comment: "goods received;
      inspection window running"). NO new status. confirmReceipt sets DELIVERED then
      immediately calls completeInternal (comment: "skip the inspection window") --
      THE Stage-1 edit spot.
    - Return-during-inspection = raise a delivered_but_... DISPUTE behind a
      relabelled "Request a Return/Refund" button (reuses the tested dispute ->
      resolve -> mandated-return chain). The direct-return half-flip (above) is NOT
      the mechanism and NOT part of this feature -- stays a separate cleanup.
    - Evidence upload ALREADY BUILT (Cloudinary). Anchors exist: dispatchedAt (grace),
      deliveredAt (inspection).
      LOCKED DECISIONS:
    1. Seller's report/dispute option after day 3 = the EXISTING seller-raised
       dispute ("buyer won't confirm"). Stage 4 = mostly the TIMING gate.
    2. Timing: 72h delivery grace + 48h inspection (add DELIVERY_GRACE_HOURS=72
       alongside the existing INSPECTION_WINDOW_HOURS=48; configurable).
    3. Stage order: 1 (stop completing at confirm) -> 2 (two time settings) ->
       3 (inspection-expiry monitor) -> 4 (grace + seller-report gate) ->
       5 (relabelled button raises the dispute) -> 6 (countdown UI).
       SCOPE REFINEMENTS from reading the monitor code (corrects the plan):
    - Stage 3 is NOT all-new. runInspectionWindowMonitor already auto-completes
      past-window transactions AND already has the exclusions Stage 3 needs -- it
      skips ACTIVE disputes (activeDisputeForTransaction(tx).isEmpty()) AND in-flight
      mandated returns (existsByTransactionAndDisputeIsNotNullAndStatusIn, from the
      merged fix/auto-release-skips-mandated-returns). BUT it watches the wrong state:
      it governs DISPATCHED/buyer-silent, NOT post-confirm DELIVERED. Stage 3 =
      a SIBLING monitor watching DELIVERED-past-inspection, REUSING those two proven
      exclusion filters (so a dispute raised in inspection, per Stage 5, pauses
      auto-completion for free).
    - Stage 4 specifically reshapes the EXISTING runInspectionWindowMonitor: today it
      auto-completes a DISPATCHED/buyer-silent tx; Stage 4 changes that expiry to
      activate the seller's dispute option after the 3-day grace instead of
      auto-completing. So Stage 4 targets a named, existing method -- not a vague
      "reconcile old behaviour."
      BACKBONE (STAGES 1-3) DONE + MERGED -- branch feature/inspection-window-hold,
      suite 134 -> 140. Stage 1: confirmReceipt opens the window (DELIVERED); no
      completion/release at confirm; the seller/on-hold dispute still closes at
      confirm (clears the one-dispute slot for a Stage-5 return); truthful confirm
      message. Stage 2: DELIVERY_GRACE_HOURS=72 added alongside
      INSPECTION_WINDOW_HOURS=48 (validated 1-720). Stage 3: new
      runPostConfirmationInspectionMonitor completes DELIVERED deals past
      deliveredAt + INSPECTION_WINDOW_HOURS, reusing the two proven exclusions
      (active dispute via activeDisputeForTransaction; in-flight mandated return via
      existsByTransactionAndDisputeIsNotNullAndStatusIn); the old
      runInspectionWindowMonitor swapped INSPECTION_WINDOW_HOURS ->
      DELIVERY_GRACE_HOURS (grace now 72h, bracketed by tests 5-6); dispatch
      notification hours/wording corrected. Tests: InspectionWindowHoldTest (2),
      InspectionWindowMonitorTest (6).
      DELIVERY-MODE NOTE (do not "fix"): the new monitor has NO delivery-mode filter
      by design -- every deal it sees was explicitly buyer-confirmed (the confirm IS
      the proof). PICKUP never reaches DELIVERED-held: confirmPickupCollection still
      completes immediately, correct because the collection code is handed over only
      after in-person inspection at handover. Only STANDARD_COURIER + LOCAL_DISPATCH
      confirms enter the hold.
      REMAINING (STAGES 4-6, own branches):
        - Stage 4: DONE + MERGED (PR #72, suite 148 -> 157). The old
          runInspectionWindowMonitor became a TWO-STAGE flow. Stage A: when the
          delivery grace lapses (past autoReleaseThreshold) with neither party
          acting, WARN both parties and stamp graceExpiryWarnedAt (fires once) --
          applies to BOTH warned modes (STANDARD_COURIER + LOCAL_DISPATCH); PICKUP
          excluded (no grace). Stage B: 24h after the warning (graceExpiryWarnedAt +
          AUTO_COMPLETE_WARNING_HOURS), auto-complete STANDARD_COURIER ONLY -- the
          courier-only filter RELOCATED from the top of the old monitor to Stage B;
          LOCAL_DISPATCH is warned but stays held until someone acts (preserves the
          "never automatically" promise). Both stages carry the same exclusions
          (active dispute, in-flight mandated return). Mode-aware warning text:
          courier hears the 24h auto-complete; local-dispatch hears funds-stay-held.
          New nullable Transaction.graceExpiryWarnedAt does TRIPLE DUTY: fires-once
          marker, 24h anchor, AND the seller-dispute unlock. SELLER GATE (new, added
          to createDispute -- was never enforced before; the line-304 comment
          referenced a gate that did not exist): a seller may NOT raise their own
          dispute from DISPATCHED on a warned mode while graceExpiryWarnedAt is null
          (they may only RESPOND to a buyer's dispute); the gate opens when the
          warning fires. PICKUP sellers ungated; the buyer is never gated. New
          constant AUTO_COMPLETE_WARNING_HOURS=24 (four-part pattern + three-window
          constants-test). Dispatch notification tail rewritten to the warn-then-24h
          truth. Tests: GraceExpiryWarningTest (4), +4 seller-gate in
          DisputeCreationTest, +1 constants; the two old-monitor tests in
          InspectionWindowMonitorTest rewritten for the two-stage flow (now 8 there).
          DEFERRED TO STAGE 6 (design points 6-7): the on-screen grace-expiry warning
          BANNER + the visible countdown -- the LOCAL_DISPATCH banner carries NO timer
          (it never auto-completes); plus the SELLER template money-copy truth audit.
      - Stage 5: DONE + MERGED (PR #71, suite 146). The "Request a Return/Refund"
        button during inspection (DELIVERED, within window) raises a
        delivered_but_... dispute via raiseInspectionReturn (buyer-only, DELIVERED,
        within-window, NOT_DELIVERED refused, delegates to createDispute -- does
        NOT touch createDispute or DISPUTABLE_STATUSES, DELIVERED was already
        disputable). The existing raise-dispute card became two state-variants in
        one card (return wording + /request-return + three delivered-but types in
        DELIVERED; original dispute wording + /dispute + all four types before
        confirm -- no duplicate buttons). The confirm-receipt card's stale "funds
        released / transaction complete" copy was corrected everywhere to the
        truth (confirm opens the window; funds stay held). Evidence attaches
        post-creation via the existing /dispute-evidence upload (two-step, no file
        on the raise form). The active-dispute exclusion (Stage 3) pauses the
        monitor for it. Tests: InspectionReturnTest (6).
        FOLLOW-ONS carried to Stage 6: (a) an inspectionWindowOpen flag (controller-
        supplied) to hide the return form once the window has expired -- until
        then a late request is server-refused by raiseInspectionReturn's window
        check; (b) the SELLER template's own money-copy truth audit (parallel to
        the buyer-template fixes just done).
          - Stage 6: DONE + MERGED (PR #73, suite 164). The countdown UI, delivered
            as FIVE items. Item 0: aligned SellerController.sellerMayRaiseDispute with
            the Stage-4 service gate (was deadline-based, diverged -- the seller saw a
            working-looking dispute button ~3 days before the service allowed it, every
            press an error; now graceExpiryWarnedAt-based for the warned modes, PICKUP
            keeps its deadline rule, DELIVERED hidden -- two documented safe-direction
            mismatches). Item 1: countdownFor(tx) on EscrowEngineService returning a
            CountdownInfo record (grace/inspection text+millis, autoCompleteMillis,
            graceWarned, inspectionWindowOpen) plus a CountdownPhase enum
            (GRACE/WARNED_COURIER/WARNED_NO_TIMER/INSPECTION/NONE) and a cardLabel --
            ONE shared computation both detail handlers call, reusing the private
            autoReleaseThreshold so the WAT math is never re-derived in a controller or
            the browser. Two catches: PICKUP gets no grace countdown (no grace
            machinery); an active dispute suppresses the grace countdown AND the
            auto-complete timer (the monitor skips disputed deals, so a countdown then
            would be false). 7 CountdownInfoTest tests. Items 2-3: ONE prominent
            state-aware card placed after the Parties card on BOTH templates, switching
            on phase(), with buyer + seller wording (the seller's grace message explains
            the clock counts down to when they may file a dispute), amber styling, an
            fs-3 fw-bold live timer ticked by a shared data-countdown-deadline script on
            both templates. Removed the old grace banner + grace line above the confirm
            card and the duplicate inspection countdown inside the return card; KEPT the
            inspectionWindowOpen guard on the return block (hides the return form once
            the window expires -- the follow-on (a) above, now built). Item 4: the seller
            money-copy audit (follow-on (b)) -- corrected two now-false "the buyer
            confirms receipt to release the escrow" claims (the STANDARD_COURIER dispatch
            card and the DEFERRED-dispute banner), left PICKUP untouched (it genuinely
            releases at in-person collection -- no window) and the return-leg untouched
            (the seller confirming a returned item does release the buyer's refund).
            FULLY LIVE-VERIFIED via DB-backdate + restart (monitors are @Scheduled
            fixedRate + initialDelay 60s, so a restart fires them ~60s after boot): the
            grace warning fired and notified both parties, a courier deal auto-completed
            after 24h (COMPLETED / escrow RELEASED / fee rows written), an inspection
            window completed a deal on its own, and a local-dispatch deal correctly
            stayed DISPATCHED + HELD past 24h (the never-auto-completes promise). THE
            INSPECTION-WINDOW FEATURE IS COMPLETE (Stages 1-6, all merged).
            RETURN-EVIDENCE-AT-FILING: INVESTIGATED, FOUND ALREADY COMPLETE (PR #__).
            The perceived gap did not exist. A buyer's "Request a Return/Refund" is
            raised via raiseInspectionReturn, which delegates to createDispute (L286)
            -- so filing a return CREATES A DISPUTE. The dispute card renders on
            ${dispute != null} regardless of the dispute's origin (buyer template
            L801), so filing a return surfaces the SAME dispute card as the ordinary
            Raise-Dispute button, carrying the dispute-evidence upload for BOTH parties
            (uploadDisputeEvidence, not the mandated-return return-evidence path --
            which is guarded to dispute-mandated returns by EvidenceService L86 and is
            a DIFFERENT, later phase). Both controllers already have both endpoints
            (buyer + seller return-evidence AND dispute-evidence). LIVE-VERIFIED on
            tx 122: filed a return through the inspection-window card, the dispute card
            appeared on BOTH the buyer and seller pages with a working evidence upload,
            and a real image uploaded to Cloudinary. The ONLY change made: one line of
            buyer-discoverability copy on the Request-a-Return card ("After you submit,
            you'll be able to attach photos or documents as evidence...") so the buyer
            knows the upload comes after filing. No backend, no logic, no new endpoint.
            NOTE: this is distinct from the fraud-report evidence upload (still
            launch-blocking, see backlog) -- that is a separate feature on fraud
            reports, not returns.

**Next:** merge test/phase8-money-and-auth to main. Then pick up Batch 4b or the
remaining Phase 8 types on a fresh branch.

## Phase 8 — Definition of Done (full remaining roadmap)

Enumerated so nothing is deferred out of existence. Done so far: foundation
(21) + Batches 2-5 (money + auth, -> 56 tests), all on main. Remaining, in order:

- [x] Batch 4b — EscrowEngineService, FULL escrow lifecycle (DONE). Branch
  test/phase8-escrow-lifecycle. Suite 56 -> 72 (16 tests, all green). FIRST USE
  OF MOCKITO (@MockitoBean PaystackService — the Spring Boot 3.5 override, not
  the deprecated @MockBean). Two files:
    - EscrowFundingTest (stage 1, 5 tests): confirmPayment(reference), Paystack
      verify mocked. Verified success -> tx PAID + EscrowRecord HELD holding
      agreedAmount + payment SUCCESSFUL; FAILED verify -> payment FAILED, stays
      ACCEPTED, no escrow; amount mismatch -> stays PENDING, no escrow;
      already-SUCCESSFUL -> no-op (idempotency); unknown reference ->
      PermanentPaymentException. Stub: PaystackVerifyResponse("SUCCESSFUL"|
      "FAILED", ref, amount, Instant.now(), "card"). Buyer total 20,200.00 (agreed
      20,000 + 1% buyer fee); escrow holds agreed 20,000, not total.
    - EscrowDispatchCompletionTest (stage 2, 11 tests): confirmDispatch /
      confirmReceipt / completeTransaction / autoCompleteDispatched (Paystack NOT
      stubbed — these don't call it; completion only records a Payout row, the
      transfer is a separate sweep). Dispatch: PAID+fee+tracking -> DISPATCHED;
      ACCEPTED -> InvalidState (state guard precedes fee gate); PAID no-fee ->
      InvalidState (the hasConfirmedSellerPlatformFee gate); PAID+fee no-tracking
      -> EntityValidation; buyer -> AccessDenied. Receipt/complete
      (STANDARD_COURIER, legacy path, HELD escrow): DISPATCHED+HELD -> COMPLETED +
      escrow RELEASED + payout row created; PAID -> InvalidState; seller ->
      AccessDenied; completeTransaction DELIVERED -> COMPLETED, DISPATCHED ->
      InvalidState; autoCompleteDispatched DISPATCHED -> COMPLETED.
      Recorded as the Batch 4b docx (both stages). OUT OF SCOPE, deferred to a later
      stage (recorded, not forgotten): the charged-but-not-fundable auto-refund
      branch of confirmPayment (a charge landing on a no-longer-ACCEPTED tx), and
      SELLER_PLATFORM_FEE payment routing/confirmation.
- [x] Batch 4c — DisputeService (DONE). Branch test/phase8-dispute. Suite 72 ->
  85 (13 tests, two stages, all green). No Mockito needed — recordRefundFor is
  DB-only (writes a Refund row; the real Paystack refund is a separate sweep), so
  the outcomes test against H2. Two files:
    - DisputeCreationTest (stage 1, 5 tests): createDispute. Buyer/seller raise
      from PAID/DISPATCHED/DELIVERED -> Dispute OPEN, raisedBy recorded, tx status
      UNCHANGED (createDispute does NOT set DISPUTED — the dispute is a separate
      entity); COMPLETED -> InvalidState (escrow gone); stranger -> AccessDenied;
      second active dispute -> InvalidState.
    - DisputeResolutionTest (stage 2, 8 tests): resolve + two cross-entity raise
      guards. FAVOUR_SELLER (tx DISPATCHED) -> escrow RELEASED + tx COMPLETED;
      FAVOUR_BUYER requireReturn=false -> escrow REFUNDED + tx REFUNDED + Refund row
      (NEEDS_MANUAL, the no-funding-payment sentinel branch); non-admin ->
      AccessDenied; PENDING outcome -> EntityValidation; PARTIAL_REFUND no-amount ->
      EntityValidation; dispute OPEN (not UNDER_REVIEW) -> InvalidState. Raise
      guards: an in-flight mandated return (dispute-linked ReturnRequest REQUESTED)
      -> InvalidState; a PENDING CancellationRequest -> InvalidState. Disputes
      persisted directly UNDER_REVIEW with outcome=PENDING + responseDeadline in the
      past (window-elapsed branch, so resolve isn't gated).
      Recorded as the Batch 4c docx (both stages). OUT OF SCOPE, deferred (recorded):
      the PARTIAL_REFUND execution path, the re-judgment/bad-return round, the
      defer/resume/close/nudge admin workflow, and the return-escalation dispute
      entry (createDisputeForEscalatedReturn — 4d's territory).
- [x] Batch 4d — ReturnService, CORE return lifecycle (region A) only (DONE).
  Branch test/phase8-return. Suite 85 -> 100 (15 tests, two stages, all green).
  No Mockito behaviour stubbed (recordRefundFor is DB-only). Two files:
    - ReturnFlowTest (stage 1, 13 tests): the DIRECT (no-dispute) return end to end
        + guards. raiseReturnRequest (buyer-only, COMPLETED-only, no-duplicate) ->
          acceptReturn (seller, address/phone/STANDARD_COURIER) -> markShipped (buyer,
          carrier; no fee gate — null fault means sellerOwesReturnFee is false) ->
          confirmReceived (STANDARD_COURIER, code=null). End-state ASSERTED AS-IS: return
          COMPLETED, escrow REFUNDED, tx STILL COMPLETED, NO Refund row — the registered
          direct-return half-flip (see register). This path is MEANT to be the
          post-delivery inspection-window return, but that window is unwired (see the
          inspection-window register entry). Guards on all four steps.
    - ReturnMandatedTest (stage 2, 2 tests): the MANDATED return payoff (money moves).
      A dispute-linked return (persisted directly: ACCEPTED, SELLER_FAULT,
      feeConfirmedAt set, on a DISPATCHED tx with HELD escrow) -> markShipped ->
      confirmReceived -> tx REFUNDED + Refund row (NEEDS_MANUAL sentinel) + escrow
      REFUNDED. Plus a dispute-mandated return cannot be rejected -> InvalidState.
      The contrast that exposes the direct-return gap.
      Recorded as the Batch 4d docx (both stages, corrected framing). OUT OF SCOPE,
      deferred (recorded): region B the return-shipping fee handshake (~9 methods,
      incl. fault-based fee allocation — responsible party pays, 50:50 for shared,
      other party may volunteer to cover), region C the admin actions (~9 methods),
      region D the report/escalation paths (~10 methods).
- [x] Batch 4e — CancellationService, mutual post-payment cancellation (DONE).
  Branch test/phase8-cancel-refund. Suite 100 -> 113 (13 tests, all green). No
  Mockito behaviour stubbed (acceptCancellation calls recordRefundFor, DB-only).
  File CancellationFlowTest: the request/accept/decline/withdraw flow driven real.
  requestCancellation guards: PAID by buyer -> PENDING; non-PAID -> InvalidState;
  stranger -> AccessDenied; active dispute -> InvalidState; pending request exists
  -> InvalidState; same requester again (prior settled request) -> InvalidState;
  blank reason -> EntityValidation. acceptCancellation (counterparty) -> escrow
  REFUNDED + tx CANCELLED + request ACCEPTED + a single Refund row at 20,200.00
  (agreed 20,000 + 1% buyer fee; the full amount paid comes back, asserted by
  compareTo); requester accepting their own -> AccessDenied. declineCancellation
  (counterparty, reason required) -> DECLINED, tx stays PAID, escrow stays HELD;
  blank reason -> EntityValidation. withdrawCancellation (requester only) ->
  WITHDRAWN, tx stays PAID; counterparty withdrawing -> AccessDenied. The
  20,200.00 in/out symmetry (paid at funding, refunded on cancel) is the batch's
  headline. Recorded as the Batch 4e docx. OUT OF SCOPE, deferred (recorded):
  RefundService's Paystack execution machinery (runRefundSweep,
  initiatePendingRefund, confirmRefund, runRefundReconciler — the out-of-band
  gateway sweep + webhook), the auto-decline monitor (runCancellationRequestMonitor
  / autoDeclineExpired), and pre-payment cancellation (already covered in Batch 4
  via TransactionService.cancelTransaction).
  ** This CLOSES the money sub-batches (4b escrow, 4c disputes, 4d returns, 4e
  cancellation). The checklist now moves to Batch 6 — MockMvc controller-to-DB
  THROUGH the security chain. **
- [x] Batch 6 — MockMvc controller-to-DB THROUGH the security chain (DONE).
  Branch test/phase8-web-security. Suite 113 -> 122 (9 tests, all green, no
  alignment round needed). File WebSecurityAccessTest: real HTTP through the full
  WebSecurityConfig chain via @SpringBootTest + @AutoConfigureMockMvc. NOT
  @Transactional (the JWT filter re-reads the user from the DB via
  CustomUserDetailsService, so users must be committed; @AfterEach deletes the
  three by reference, NOT deleteAll — that would wipe the DataInitializer seed).
  Authentication done for REAL (Option B): a genuine token minted with
  jwtService.generateToken(new UserPrincipal(user)) and attached as the
  alarina_jwt cookie, validated by the live JwtAuthenticationFilter end to end —
  not a mock principal. The access matrix (from WebSecurityConfig): /admin/**
  ROLE_ADMIN, /seller/** ROLE_SELLER, /buyer/** ROLE_BUYER, /auth/** public, else
  authenticated. Verified against real endpoints (/admin/dashboard,
  /seller/dashboard): not signed in -> 302 redirect to login (x2); garbage
  alarina_jwt cookie -> silently ignored -> 302 (invalid token doesn't
  authenticate); admin -> /admin/dashboard 200; seller -> /seller/dashboard 200;
  seller -> /admin/dashboard 403; buyer -> /seller/dashboard 403; admin ->
  /seller/dashboard 403 (role gates exclusive); /auth/login 200 public. The
  feared 500-on-empty-data for the dashboards did NOT occur (they render on an
  empty DB). Recorded as the Batch 6 docx (defence-in-depth story). This is the
  front-door layer complementing the service-layer guards (the vault).
- [x] Batch 7 — database / rollback behavior (DONE). Branch test/phase8-rollback.
  Suite 122 -> 124 (2 tests, all green — both passed first run; only the
  non-transactional cleanup needed a fix). File TransactionRollbackTest: proves
  confirmPayment (escrow funding) is all-or-nothing. Funding writes in order:
  Payment -> SUCCESSFUL, create EscrowRecord, tx -> PAID. The EscrowRecord's
  one-per-transaction unique constraint gives a real mid-operation failure: with a
  pre-existing escrow, the create step throws, the whole @Transactional operation
  rolls back, and — because the Payment write happened FIRST — that write is
  undone too. Asserted end-state (not a flush-sequence claim): Payment still
  PENDING, tx still ACCEPTED, the pre-existing escrow unchanged — no half-written
  state persists. Positive control: clean funding commits all three writes
  (Payment SUCCESSFUL + EscrowRecord HELD holding agreed + tx PAID). Recorded as
  the Batch 7 docx. LESSON (recorded): a rollback test must NOT be @Transactional
  (a test-owned transaction hides the service's own rollback), so it commits its
  setup and re-reads — which means it must clean up its child rows by hand in FK
  order (notifications reference the users, so delete them first via
  NotificationRepository.findByRecipient before the user deletes). This class
  re-inserts the SAME emails per test, so incomplete cleanup would break the
  second test's setup on the unique email constraint — cleanup is mandatory here,
  not optional.
- [x] Batch 8 — web-layer security details (DONE). Branch
  test/phase8-security-details. Suite 124 -> 131 (7 tests, all green — no
  alignment round needed; only the non-transactional cleanup needed the audit_logs
  child-row delete). File WebSecurityHeadersCsrfTest, @SpringBootTest +
  @AutoConfigureMockMvc, mostly unauthenticated. Headers (on GET /auth/login):
  Referrer-Policy = strict-origin-when-cross-origin; Permissions-Policy =
  camera=(), microphone=(), geolocation=(); Content-Security-Policy-Report-Only
  present + contains default-src 'self'. CSRF: POST /auth/register no token -> 403;
  POST /auth/register .with(csrf()) -> not 403 (token passes); POST
  /webhooks/paystack no token -> not 403 (the /webhooks/** exemption; signature
  check handles it instead). Cookie + login leg: a REAL login (user with
  passwordEncoder.encode(pw), POST /auth/login .with(csrf()) + email/password) ->
  3xx + alarina_jwt cookie issued with isHttpOnly() true, SameSite=Lax, Secure
  false (test profile inherits cookie-secure=false; true in prod). This login test
  also covers the one auth leg Batch 6 skipped (formLogin -> success handler ->
  cookie issuance; Batch 6 minted tokens directly). Cleanup deletes the audit_logs
  row (findByActor) before the user, FK order — same lesson as Batch 7. Side
  confirmation: the login writing an audit_logs row confirms item 6.2 (security
  audit log for logins) is wired and working. Recorded as the Batch 8 docx.
  ** This COMPLETES Phase 8's AUTOMATED test suite (131 tests). Remaining Phase 8:
  UAT and performance — real measured activities, real participants/timings, never
  fabricated. **
- [ ] UAT — real user-acceptance testing as a MEASURED activity. Real
  participants, real recorded results. NEVER fabricated numbers; the flagged
  evaluation-integrity findings stand until real data exists.
- [ ] Performance — real measured performance testing. Real timings under real
  conditions, recorded honestly. NEVER fabricated figures.

Each code batch: read real source first, plan for approval, write against real
behavior, verify green, record a plain-language docx (technique named), update
this checklist + commit. Each ticked only when actually done. The two named
design improvements (central transition guard; error-rendering standardization)
remain deferred, not part of this checklist. The Testing Approach overview docx
carries the methodology for all batches.
