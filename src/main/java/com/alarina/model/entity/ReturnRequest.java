package com.alarina.model.entity;

import com.alarina.model.enums.FaultType;
import com.alarina.model.enums.ReturnShippingMethod;
import com.alarina.model.enums.ReturnStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * A buyer's request to return an item for a transaction.
 *
 * <p>The buyer raises it; the seller accepts or rejects. If accepted,
 * a ReturnLogistics record handles the physical movement of the item
 * back to the seller. If the parties can't agree, it escalates to a
 * dispute.
 *
 * <p>negotiationRounds tracks how many back-and-forth offers have been
 * made on return cost — capped by EscrowConstants.MAX_NEGOTIATION_ROUNDS,
 * after which it auto-escalates.
 */
@Entity
@Table(name = "return_requests")
public class ReturnRequest {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** The transaction the buyer wants to return. */
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "transaction_id", nullable = false)
    private Transaction transaction;

    /**
     * The dispute that mandated this return, if any. NULL for ordinary
     * buyer-raised returns; non-null marks a return created by an admin's
     * FAVOUR_BUYER "refund after return" resolution. This is the single flag
     * that distinguishes a mandated return from a voluntary one — it drives
     * the reject/propose/escalate guards, the deadlock-monitor skip, and the
     * tx → REFUNDED flip on confirmReceived. Nullable: it is a new column on
     * an existing table, and existing rows predate it.
     */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "dispute_id")
    private Dispute dispute;

    /**
     * Fault attribution carried over from the resolving dispute, for a
     * dispute-mandated return. Determines who bears the return shipping fee in
     * the out-of-band handshake (Section 4.3): SELLER_FAULT — seller owes the
     * full fee; SHARED — half; BUYER_FAULT — buyer pays their own, handshake
     * skipped. NULL for ordinary buyer-raised (voluntary) returns, which carry
     * no fault and skip the handshake naturally. Nullable: a new column on an
     * existing table, and voluntary returns legitimately have no value.
     */
    @Enumerated(EnumType.STRING)
    @Column(name = "fault_type", length = 20)
    private FaultType faultType;

    // ── Return-fee handshake (Section 4.3) ──────────────────────────────
    // The return shipping fee settles out-of-band (consistent with the Path X
    // forward-fee model): the parties agree a figure, the seller transfers it
    // directly to the buyer, and the buyer confirms receipt — which is the gate
    // that unlocks markShipped. Only meaningful for mandated returns where the
    // seller owes a contribution (SELLER_FAULT full, SHARED half); BUYER_FAULT,
    // null-fault voluntary returns, and PICKUP returns skip the handshake. All
    // nullable: unset until the parties move through the steps, and never set
    // for returns that skip it. Money movement is recorded, never intermediated
    // (Phase 7 leaves the refund payout item-price-only).

    /** The return-shipping fee the parties agreed on, recorded on-platform. */
    @Column(name = "agreed_fee", precision = 15, scale = 2)
    private BigDecimal agreedFee;

    /** When the seller marked the fee as transferred to the buyer. */
    private Instant feeSentAt;

    /** The seller's transfer reference for the fee (bank ref / free text). */
    @Column(name = "fee_reference", length = 200)
    private String feeReference;

    /**
     * When the buyer confirmed receipt of the fee. Non-null is the gate that
     * unlocks markShipped for a return that requires a seller contribution.
     */
    private Instant feeConfirmedAt;

    /**
     * #16b — when the seller reported the returned item was wrong / not as
     * described, instead of confirming receipt. Only meaningful on a mandated
     * return in IN_TRANSIT. Non-null does two things: it blocks admin
     * force-complete (an arrived item the seller has OBJECTED to is no longer
     * non-contested — completing the #16 TODO), and it surfaces the "re-open for
     * re-judgment" action to the admin. A single timestamp, not an enum — it
     * records one boolean fact (wrong-item reported / not), mirroring the
     * feeSentAt/feeConfirmedAt style. Nullable: only set when the seller reports.
     */
    private Instant wrongItemReportedAt;

    /** #16b — the seller's optional free-text note describing what arrived. */
    @Column(name = "wrong_item_note", length = 2000)
    private String wrongItemNote;

    /**
     * Non-performance reports (report-window redesign — Stage 1b/2). A SEPARATE
     * mechanism from wrongItemReportedAt above: that one is a CONTESTED report
     * (the seller objects to the item's identity → admin re-judgment, a
     * response-gated path); these are NON-PERFORMANCE reports (a party hasn't
     * performed a mandated-return obligation → a CURE-or-elapse path).
     *
     * <p>THERE ARE TWO non-performance report slots, and this is a SCHEMA-CAPACITY
     * CONSTRAINT, not a stylistic choice — DO NOT collapse them into one shared
     * timestamp. Both assertions can legitimately coexist on a single return via
     * the cure-then-stall path: the seller reports buyer-never-shipped at ACCEPTED
     * (record 1) → the buyer cures by shipping → IN_TRANSIT → the seller then sits
     * on the item → the buyer reports seller-won't-confirm at IN_TRANSIT (record
     * 2). At that point BOTH records exist and BOTH must be retained — each is a
     * party's timestamped, noted assertion that gates a money-forfeiture lever
     * (record 1 gates the void lever; record 2 gates force-complete), and a
     * money-forfeiture precondition must leave an audit trail (e.g. to catch a
     * seller who serially false-reports). A single shared slot cannot hold both:
     * the buyer's IN_TRANSIT report would either overwrite the seller's spent
     * record (audit-erasure — the bug this design exists to prevent) or be blocked
     * by it (a stale prior-state report wrongly vetoing a legitimate new one).
     * Two persisted fields is the only shape that honours persist-both without a
     * separate report-history table. (An earlier Stage-1b draft used ONE shared
     * field with "type derived from status at the lever" — that breaks precisely
     * because a persisted report read at a LATER state can no longer be
     * disambiguated by status; this is the corrected design.)
     *
     * <p>Neither field clears on cure. The cure is a STATUS transition (ship →
     * IN_TRANSIT; confirm → COMPLETED), and each lever already gates on the status
     * its report belongs to (void on ACCEPTED, force-complete on IN_TRANSIT), so
     * the cure makes the lever unreachable WITHOUT nulling anything — the record
     * persists as audit, the gate follows state. Each lever and each idempotence
     * guard reads ONLY its own field, so a spent prior-state report is inert in
     * the new state and cannot cross-talk.
     *
     * <p>nonPerformanceReportedAt: the SELLER's "buyer never shipped" assertion.
     * Set at ACCEPTED; gates the void lever (adminVoidReturnForNonPerformance).
     * The name is generic for historical reasons (it shipped in Stage 1b before
     * the second slot existed) but it means buyer-never-shipped SPECIFICALLY —
     * not a shared slot. All nullable: only set when the relevant report is made.
     */
    private Instant nonPerformanceReportedAt;

    /** The seller's optional free-text note for the buyer-never-shipped report. */
    @Column(name = "non_performance_report_note", length = 2000)
    private String nonPerformanceReportNote;

    /**
     * sellerWontConfirmReportedAt: the BUYER's "seller won't confirm receipt"
     * assertion (report-window redesign — Stage 2). Set at IN_TRANSIT when the
     * buyer has shipped the return and the seller is sitting on it without
     * confirming; gates admin force-complete (adminForceCompleteReturn) once the
     * seller's cure window elapses. The IN_TRANSIT counterpart to
     * nonPerformanceReportedAt's ACCEPTED buyer-never-shipped report — see the
     * two-slot rationale above. Nullable: only set when the buyer reports.
     */
    private Instant sellerWontConfirmReportedAt;

    /** The buyer's optional free-text note for the seller-won't-confirm report. */
    @Column(name = "seller_wont_confirm_report_note", length = 2000)
    private String sellerWontConfirmReportNote;

    /**
     * notArrivedReportedAt (Stage 2c hardening) — the SELLER's "the returned item
     * hasn't reached me" assertion, set at IN_TRANSIT. This is the TRIGGER that
     * unlocks the admin delivery-hold lever: the hold closes the courier-delay
     * hole (force-completing a seller who never received the item), and only the
     * seller can signal non-arrival — the buyer's sellerWontConfirmReportedAt
     * asserts the OPPOSITE ("you have it"). The two coexist write-once and that
     * contradiction is the signal an admin weighs (force-complete vs hold).
     *
     * <p>MUTUALLY EXCLUSIVE with wrongItemReportedAt, bidirectionally: wrong-item
     * presupposes the item ARRIVED ("what arrived is wrong"), so it cannot coexist
     * with a non-arrival assertion. reportReturnNotArrived refuses if wrongItem is
     * set, and reportWrongItem refuses if this is set — both halves, or a seller
     * could assert one then the other incoherently. NOT mutually exclusive with
     * sellerWontConfirmReportedAt (that coexistence is the core contention).
     *
     * <p>Serves both the proactive report (seller reports unprompted) and the
     * response to a buyer's won't-confirm report (seller answers "it hasn't
     * arrived") — one slot, because nothing reads one by reference to the other;
     * the assertion is identical and the won't-confirm report is independently
     * persisted. Nullable: only set when the seller reports non-arrival.
     */
    private Instant notArrivedReportedAt;

    /** The seller's optional free-text note for the return-not-arrived report. */
    @Column(name = "not_arrived_note", length = 2000)
    private String notArrivedNote;

    /**
     * sellerWontConfirmCureDeadline (Stage 2c) — the absolute, MUTABLE instant
     * at which the seller's cure window for a seller-won't-confirm report closes.
     * The return-leg analogue of Dispute.responseDeadline: a first-class deadline
     * field, distinct from the write-once sellerWontConfirmReportedAt audit above.
     *
     * <p>WHY A SEPARATE FIELD (Stage 2c Q4): pre-2c the cure deadline was COMPUTED
     * on the fly (sellerWontConfirmReportedAt + RETURN_CURE_WINDOW_HOURS) at both
     * the force-complete gate and the seller-side countdown. Stage 2c's delivery
     * hold must be able to RESTART the cure window fresh on lift (the hold mustn't
     * consume the seller's action time), which means moving the deadline — and
     * re-stamping sellerWontConfirmReportedAt to move it would violate the
     * write-once/report-is-audit rule (the same rule that killed clear-on-cure).
     * So the deadline is promoted to its own persisted, mutable field: set at
     * report time (= reportedAt + RETURN_CURE_WINDOW_HOURS), and re-set fresh when
     * a hold is lifted. SINGLE SOURCE — the force-complete gate AND the seller
     * countdown's data-until both read THIS field; the old inline computation is
     * retired at both sites, so a hold-shift can't make them drift (obs-19 rule).
     *
     * <p>Asymmetry with nonPerformanceReportedAt is deliberate: the buyer's
     * ACCEPTED-state never-shipped clock gets NO hold lever in v1, so its deadline
     * never needs to shift and stays computed — adding a never-mutated deadline
     * field there would be ceremony. Only the clock a hold can move is promoted.
     *
     * <p>Nullable: only set when a seller-won't-confirm report is made; moves in
     * lockstep with sellerWontConfirmReportedAt (both null, or both set).
     */
    private Instant sellerWontConfirmCureDeadline;

    /**
     * returnHoldUntil (Stage 2c) — a reverse-logistics delivery hold an admin
     * places on an IN_TRANSIT mandated return, the return-leg analogue of
     * Dispute.deferredUntil. Closes a correctness hole: a buyer's
     * seller-won't-confirm cure clock can elapse and let an admin force-complete
     * a seller who never actually received the item (courier delay), refunding
     * the buyer for goods the seller doesn't have. While non-null this field
     * BLOCKS adminForceCompleteReturn (the money lever) exactly as a DEFERRED
     * dispute blocks resolve — the difference being that a return can't leave
     * IN_TRANSIT (force-complete and every template branch key on it), so the
     * forward flow's status-flip is mirrored here as a field-gate instead of a
     * ReturnStatus.HELD member. Display-hint only: nothing auto-fires when it
     * passes; an admin explicitly lifts the hold (liftReturnHold), which clears
     * this and restarts the cure window fresh. Imposable on any IN_TRANSIT
     * mandated return, with or without a won't-confirm report already filed.
     * Nullable (ddl-safe); only set while a hold is active.
     */
    private Instant returnHoldUntil;

    /**
     * Seller-never-accepts channel (Stage 2c hardening) — a buyer's report that
     * the seller never provided the return address, leaving the buyer stuck at
     * REQUESTED (they can't ship to an address they don't have). Built as a
     * return-side RESPONSE-GATE mirroring the #16b dispute re-judgment shape (NOT
     * a re-entry into the dispute's obs-19 fields — the responder here is the
     * seller, not a dispute non-raiser; reusing dispute fields would inherit a
     * counterparty-derivation meaningless in the return frame).
     *
     * <p>The outcome it can reach is the system's ONLY punitive non-zero-sum
     * terminal: ReturnStatus.SELLER_FORFEITED — buyer keeps the item AND the
     * refund (the seller's penalty for stonewalling return logistics). Because
     * that outcome is irreversible and unbounded, it is RESPONSE-GATED, not
     * cure-or-elapse: the seller must get a real accept-or-contest chance first.
     *
     * <p>sellerNeverAcceptedReportedAt: the BUYER's report, write-once audit.
     * sellerAcceptResponseDeadline: MUTABLE; the seller's accept-or-contest window
     *   close (= reportedAt + responseWindowHours — the SAME config key the dispute
     *   response-gate reads, a contested-matter response window; deliberately NOT
     *   RETURN_CURE_WINDOW_HOURS, which is the cure clock).
     * sellerAcceptContestedAt: set iff the seller FORMALLY CONTESTS. This is a
     *   ROUTE DISCRIMINATOR, never a permanent gate-off: null → keep-both reachable
     *   via Route 1 (willful silence, once the deadline elapses); non-null → keep-
     *   both reachable via Route 2 (admin adjudicates the contest, can still impose
     *   keep-both if meritless, or let the return proceed if the seller is believed).
     *   Contest buys a hearing, not a veto — mirrors Dispute.reJudgmentOpenedAt
     *   switching resolve()'s gate rather than locking it.
     *
     * <p>All nullable (ddl-safe); only set once the buyer reports.
     */
    private Instant sellerNeverAcceptedReportedAt;

    /** The seller's accept-or-contest window close (mutable; reads responseWindowHours). */
    private Instant sellerAcceptResponseDeadline;

    /** When the seller formally contested the never-accepted report (route discriminator). */
    private Instant sellerAcceptContestedAt;

    /** The buyer's optional free-text note for the seller-never-accepted report. */
    @Column(name = "seller_never_accepted_note", length = 2000)
    private String sellerNeverAcceptedNote;

    /**
     * Fee-handshake stall report (Obs 11 — Stage 2c hardening follow-on). The
     * BUYER's report that the seller accepted the return (provided an address)
     * but is stalling the out-of-band return-fee handshake — so the buyer STILL
     * can't ship (markShipped hard-blocks on feeConfirmedAt for a fee-owed
     * return). The ACCEPTED-state sibling of sellerNeverAcceptedReportedAt's
     * REQUESTED-state "no address" report: both are buyer-raised "the seller is
     * blocking my return" assertions, in the two different states where a seller
     * can strand the buyer.
     *
     * <p>Deliberately a LIGHTER mechanism than the never-accepted channel (Obs 11
     * design, Option B): an admin-attention TRIGGER only — it records the report
     * and notifies, but does NOT open a response window, support a contest, or arm
     * the keep-both forfeiture terminal. The fee world has murkier fault than the
     * clean "no address" case (a fee stall could be the seller never sending, OR
     * the buyer not confirming a fee that did arrive, OR an out-of-band payment
     * failure neither controls), so it must NOT auto-arm an irreversible
     * double-loss terminal. The admin weighs it on evidence — this report is the
     * signal that feeds the (parked) proof-upload stage's resolution path.
     *
     * <p>GATED to the seller-blocks sub-states only: shown/valid when the return
     * is ACCEPTED, the seller owes a fee, and feeSentAt IS NULL (i.e. the seller
     * hasn't even marked the fee sent). Once feeSentAt is set the ball is in the
     * BUYER's court (they must confirm receipt), so a stall there is the buyer's,
     * not the seller's — the report must not appear then (unfairness guard).
     * Write-once audit; nullable (ddl-safe), only set when the buyer reports.
     */
    private Instant feeStallReportedAt;

    /** The buyer's optional free-text note for the fee-handshake-stall report. */
    @Column(name = "fee_stall_note", length = 2000)
    private String feeStallNote;

    /**
     * Fee never-sent terminal — the seller-court-time-only cure clock armed by
     * reportFeeStall. Pause/resume via re-arm-with-remaining. POST-REPORT XOR
     * INVARIANT: exactly one of these two is non-null once a report exists.
     *   feeStallCureDeadline — the clock is RUNNING (ball in the seller's
     *     court); the forfeiture gate and the seller countdown read THIS one
     *     absolute instant (Stage 2c single-source rule).
     *   feeStallCureRemainingSeconds — the clock is PAUSED (ball in the
     *     buyer's court); the unconsumed remainder, CLAMPED AT ZERO — an
     *     already-elapsed window pauses to 0 and re-arms immediately elapsed,
     *     so a late decline refunds no consumed stall time.
     * Pause fires on seller-initiated court transfers (declineProposedFee,
     * requestBuyerFeeCover); resume fires on return to seller-court
     * (proposeFee re-proposal; respondBuyerFeeCover-decline, iff the resulting
     * state derives as seller-court). Cures kill the gate without clock
     * bookkeeping (markFeeSent via feeSentAt; cover-accept via
     * sellerOwesReturnFee). Both null before any report; the one legacy
     * pre-clock report row (COMPLETED) stays doubly inert. Plain Instant/Long
     * columns — the TEXT row-size rule covers note columns only.
     */
    private Instant feeStallCureDeadline;

    private Long feeStallCureRemainingSeconds;

    /**
     * Fee-confirm stall report (Obs 11 follow-on / item C) — the mirror of
     * feeStallReportedAt. The SELLER's report that they've sent the return fee
     * (feeSentAt set) but the buyer won't confirm receiving it (feeConfirmedAt
     * still null), so the return can't progress: the buyer's confirm is the gate
     * that unlocks markShipped, and the seller is now stuck having transferred
     * money with nothing moving.
     *
     * <p>The exact inverse of feeStallReportedAt's gating: that one is valid only
     * while feeSentAt IS NULL (seller hasn't sent — buyer's grievance); this one
     * only while feeSentAt IS NOT NULL and feeConfirmedAt IS NULL (seller has sent,
     * buyer hasn't confirmed — seller's grievance). The two are gated on mutually
     * exclusive fee sub-states and can never both be validly raisable at once.
     *
     * <p>A SEPARATE field from feeStallReportedAt, deliberately — NOT because the
     * two coexist (they can't), but because each is a distinct party's distinct
     * assertion gating a distinct admin view, and each idempotence guard must read
     * ONLY its own field. A shared field would let the buyer's earlier fee-stall
     * report (set while feeSentAt was null) linger and collide with the seller's
     * later fee-confirm report — a stale-report-blocks-new-report bug. Two fields,
     * each gated on its own sub-state, each idempotent against itself.
     *
     * <p>Lighter mechanism (Option B), exactly like feeStallReportedAt: an
     * admin-attention trigger only — no response window, no contest, no terminal.
     * Fee-world fault is murky (buyer genuinely didn't receive it? received it but
     * won't confirm? out-of-band failure?), too murky to auto-arm anything; the
     * admin weighs it on evidence (the proof-upload stage's resolution path).
     * Write-once audit; nullable (ddl-safe), only set when the seller reports.
     */
    private Instant feeNotConfirmedReportedAt;

    /**
     * The seller's optional free-text note for the fee-confirm-stall report.
     * Mapped TEXT (not varchar) because return_requests has accumulated enough
     * varchar(2000) note columns to hit InnoDB's 65,535-byte inline row-size
     * limit — a plain varchar add for this column fails at DDL time. TEXT is
     * stored off-page, so it doesn't count against the inline budget.
     */
    @Column(name = "fee_not_confirmed_note", columnDefinition = "TEXT")
    private String feeNotConfirmedNote;

    /**
     * Fee-amount dispute (fee-shortfall stuck-state fix) -- the BUYER reports that
     * the amount that actually arrived doesn't match the agreed fee the seller
     * marked sent. The buyer's counterpart to the seller's feeNotConfirmedReportedAt,
     * in the same feeSentAt != null, feeConfirmedAt == null window.
     *
     * <p>Closes a real dead-end: when a seller marks the fee sent but transfers
     * less than agreed (or nothing), the buyer can't honestly confirm (confirming
     * asserts the agreed amount was received) and previously had no other action,
     * while the seller could file feeNotConfirmedReportedAt against them. This flag
     * is the buyer's voice in that window.
     *
     * <p>The handshake captures no sent-amount (markFeeSent records only feeSentAt
     * plus a free-text feeReference, no figure), and there is no payment rail, so a
     * shortfall is irreducibly the buyer's claim against the seller's: testimony
     * an admin weighs, not a discrepancy the system can compute. Hence a report
     * flag, not an automatic check.
     *
     * <p>A SEPARATE field from feeNotConfirmedReportedAt, and here the separation
     * is at its strongest: the two GENUINELY COEXIST. "Seller says buyer won't
     * confirm" and "buyer says the amount is wrong" are both true at once in the
     * contested stuck-state -- that is the contention itself -- so the admin must
     * see both halves. Each idempotence guard reads only its own field.
     *
     * <p>Does NOT require the seller's report to exist: the buyer may notice a
     * short transfer and flag it immediately, before the seller files anything. It
     * stands alone on feeSentAt != null and feeConfirmedAt == null, and composes
     * with the seller's report when both are present.
     *
     * <p>Lighter mechanism (Option B), like the sibling fee reports: an
     * admin-attention trigger only, with no response window, no contest, no
     * terminal. Write-once audit; nullable (ddl-safe).
     */
    private Instant feeAmountDisputedReportedAt;

    /**
     * The buyer's optional free-text note for the fee-amount dispute. TEXT (not
     * varchar) per the return_requests row-size rule -- the table is at InnoDB's
     * inline 65,535-byte ceiling, so all note columns here are off-page TEXT.
     */
    @Column(name = "fee_amount_disputed_note", columnDefinition = "TEXT")
    private String feeAmountDisputedNote;

    /**
     * Contested-fee terminal, Ruling A audit: an ADMIN ruled the fee settled
     * (weighing the evidence), rather than the buyer confirming. feeConfirmedAt
     * is ALSO set (so every existing gate reads through unchanged); this pair
     * distinguishes the admin ruling from a genuine buyer confirm for display
     * and audit. Write-once. TEXT note (return_requests row-size ceiling).
     */
    @jakarta.persistence.Column(name = "fee_settled_by_admin_at")
    private Instant feeSettledByAdminAt;

    @jakarta.persistence.Column(name = "fee_settled_by_admin_note", columnDefinition = "TEXT")
    private String feeSettledByAdminNote;

    /**
     * Contested-fee terminal, Ruling B audit: an ADMIN ruled the seller
     * defaulted on the return fee — SELLER_FORFEITED via the fee route.
     * Discriminates this forfeiture flavor from the never-accepted route for
     * party-facing copy. Write-once. TEXT note.
     */
    @jakarta.persistence.Column(name = "fee_forfeiture_ruled_at")
    private Instant feeForfeitureRuledAt;

    @jakarta.persistence.Column(name = "fee_forfeiture_ruled_note", columnDefinition = "TEXT")
    private String feeForfeitureRuledNote;

    public Instant getFeeSettledByAdminAt() { return feeSettledByAdminAt; }
    public void setFeeSettledByAdminAt(Instant v) { this.feeSettledByAdminAt = v; }
    public String getFeeSettledByAdminNote() { return feeSettledByAdminNote; }
    public void setFeeSettledByAdminNote(String v) { this.feeSettledByAdminNote = v; }
    public Instant getFeeForfeitureRuledAt() { return feeForfeitureRuledAt; }
    public void setFeeForfeitureRuledAt(Instant v) { this.feeForfeitureRuledAt = v; }
    public String getFeeForfeitureRuledNote() { return feeForfeitureRuledNote; }
    public void setFeeForfeitureRuledNote(String v) { this.feeForfeitureRuledNote = v; }

    /**
     * Fee never-sent terminal, audit stamp: an ADMIN ruled the seller forfeited
     * because the return fee was NEVER SENT (feeSentAt null) after the buyer's
     * stall report and an elapsed seller-court cure window. The THIRD
     * SELLER_FORFEITED route discriminator — distinct from the never-accepted
     * route (no stamp) and the contested-fee route (feeForfeitureRuledAt); one
     * stamp per route, so party-facing copy names the right reason. Write-once.
     * TEXT note (return_requests row-size ceiling).
     */
    @jakarta.persistence.Column(name = "fee_never_sent_forfeiture_ruled_at")
    private Instant feeNeverSentForfeitureRuledAt;

    @jakarta.persistence.Column(name = "fee_never_sent_forfeiture_note", columnDefinition = "TEXT")
    private String feeNeverSentForfeitureNote;

    public Instant getFeeNeverSentForfeitureRuledAt() { return feeNeverSentForfeitureRuledAt; }
    public void setFeeNeverSentForfeitureRuledAt(Instant v) { this.feeNeverSentForfeitureRuledAt = v; }
    public String getFeeNeverSentForfeitureNote() { return feeNeverSentForfeitureNote; }
    public void setFeeNeverSentForfeitureNote(String v) { this.feeNeverSentForfeitureNote = v; }

    /**
     * Contested-fee terminal, cure-before-forfeiture: an ADMIN formally ordered
     * the seller to settle the contested fee within the cure window, naming the
     * forfeiture consequence. Ruling B (fee forfeiture) is gated on this notice
     * existing AND its deadline elapsing uncured — bringing the fee terminal in
     * line with every other irreversible lever (report + chance to cure +
     * elapse). The cure is observable: feeConfirmedAt set (buyer confirms after
     * the balance arrives, or an admin rules settled). noticeAt is write-once
     * audit; the deadline is the gate's single source. TEXT note.
     */
    @jakarta.persistence.Column(name = "fee_cure_notice_at")
    private Instant feeCureNoticeAt;

    @jakarta.persistence.Column(name = "fee_cure_deadline")
    private Instant feeCureDeadline;

    @jakarta.persistence.Column(name = "fee_cure_note", columnDefinition = "TEXT")
    private String feeCureNote;

    public Instant getFeeCureNoticeAt() { return feeCureNoticeAt; }
    public void setFeeCureNoticeAt(Instant v) { this.feeCureNoticeAt = v; }
    public Instant getFeeCureDeadline() { return feeCureDeadline; }
    public void setFeeCureDeadline(Instant v) { this.feeCureDeadline = v; }
    public String getFeeCureNote() { return feeCureNote; }
    public void setFeeCureNote(String v) { this.feeCureNote = v; }

    /**
     * Fee-agreement attestation: the BUYER proposes the fee agreed off-platform;
     * the SELLER explicitly accepts (writes agreedFee + feeAgreedAt, write-once)
     * or declines with a reason (clears the proposal for re-proposal). The
     * proposal fields are a MUTABLE negotiation surface; feeAgreedAt is the
     * write-once attestation lock. TEXT note (row-size ceiling).
     */
    @jakarta.persistence.Column(name = "proposed_fee", precision = 15, scale = 2)
    private BigDecimal proposedFee;

    @jakarta.persistence.Column(name = "fee_proposed_at")
    private Instant feeProposedAt;

    @jakarta.persistence.Column(name = "fee_proposal_declined_at")
    private Instant feeProposalDeclinedAt;

    @jakarta.persistence.Column(name = "fee_proposal_decline_note", columnDefinition = "TEXT")
    private String feeProposalDeclineNote;

    @jakarta.persistence.Column(name = "fee_agreed_at")
    private Instant feeAgreedAt;

    /**
     * Responsibility transfer: the seller asks the buyer to cover the return
     * shipping fee; the buyer explicitly accepts (fee machinery dissolves —
     * sellerOwesReturnFee reads this) or declines (default flow resumes).
     * One request per return; all write-once. faultType is NEVER touched —
     * it stays the dispute's audit record.
     */
    @jakarta.persistence.Column(name = "buyer_fee_cover_requested_at")
    private Instant buyerFeeCoverRequestedAt;

    @jakarta.persistence.Column(name = "buyer_fee_cover_accepted_at")
    private Instant buyerFeeCoverAcceptedAt;

    @jakarta.persistence.Column(name = "buyer_fee_cover_declined_at")
    private Instant buyerFeeCoverDeclinedAt;

    public BigDecimal getProposedFee() { return proposedFee; }
    public void setProposedFee(BigDecimal v) { this.proposedFee = v; }
    public Instant getFeeProposedAt() { return feeProposedAt; }
    public void setFeeProposedAt(Instant v) { this.feeProposedAt = v; }
    public Instant getFeeProposalDeclinedAt() { return feeProposalDeclinedAt; }
    public void setFeeProposalDeclinedAt(Instant v) { this.feeProposalDeclinedAt = v; }
    public String getFeeProposalDeclineNote() { return feeProposalDeclineNote; }
    public void setFeeProposalDeclineNote(String v) { this.feeProposalDeclineNote = v; }
    public Instant getFeeAgreedAt() { return feeAgreedAt; }
    public void setFeeAgreedAt(Instant v) { this.feeAgreedAt = v; }
    public Instant getBuyerFeeCoverRequestedAt() { return buyerFeeCoverRequestedAt; }
    public void setBuyerFeeCoverRequestedAt(Instant v) { this.buyerFeeCoverRequestedAt = v; }
    public Instant getBuyerFeeCoverAcceptedAt() { return buyerFeeCoverAcceptedAt; }
    public void setBuyerFeeCoverAcceptedAt(Instant v) { this.buyerFeeCoverAcceptedAt = v; }
    public Instant getBuyerFeeCoverDeclinedAt() { return buyerFeeCoverDeclinedAt; }
    public void setBuyerFeeCoverDeclinedAt(Instant v) { this.buyerFeeCoverDeclinedAt = v; }

    /**
     * The return collection code for a LOCAL_DISPATCH return — the return-leg
     * analogue of the forward PICKUP collection code. Generated when the buyer
     * marks the return shipped; the buyer conveys it to the seller, who enters
     * it on confirm-receipt to verify the right parcel arrived before the refund
     * flips. Bare 8-char, uppercase, ambiguous chars excluded. Null for Standard
     * Courier returns (the tracking number is their trail) and any non-Local-
     * Dispatch return. A parallel small generator mirrors the forward design
     * without the DeliveryConfirmation entity coupling (deliberate asymmetry —
     * one string, no failed-attempt counter, so no dedicated entity warranted).
     */
    @Column(name = "return_collection_code", length = 8)
    private String returnCollectionCode;

    /**
     * The return identity code — a doorstep identity check the dispatch rider
     * matches offline for a LOCAL_DISPATCH return. Roles are flipped vs the
     * forward leg: the BUYER (the sender in the return direction) gives it to
     * the rider, and the SELLER (the receiver) shows it at the door; the rider
     * checks they match before handing the returned item over. NEVER entered on
     * the platform — display only, no verification, no counter, no lock. Bare
     * 8-char, uppercase, ambiguous chars excluded, mirroring returnCollectionCode.
     * Null for Standard Courier returns and any non-Local-Dispatch return. Four
     * fixed bytes — no bearing on the return_requests row-size ceiling.
     */
    @Column(name = "return_identity_code", length = 8)
    private String returnIdentityCode;

    // Wrong-guess counter for the return collection code (return-leg analogue
    // of DeliveryConfirmation.failedAttempts). Nullable for ddl-auto=update on
    // existing rows; read as 0 when null. Four fixed bytes - no bearing on the
    // return_requests row-size ceiling that the TEXT note columns must respect.
    @Column(name = "return_code_failed_attempts")
    private Integer returnCodeFailedAttempts;

    // Set when the locked-out seller taps "Request unlock" on the return leg,
    // cleared when an admin resets. Nullable (ddl-safe); read as false when null.
    @Column(name = "return_unlock_requested")
    private Boolean returnUnlockRequested;

    /** Why the buyer wants to return the item. */
    @Column(nullable = false, length = 2000)
    private String reason;

    /**
     * Where the buyer should ship the item back to — set by the seller when
     * accepting the return. The buyer is the shipper in the return direction,
     * so the seller's contribution at accept is the destination. A single
     * generous free-text field: address plus contact number and preferred
     * shipping method. Nullable: new column on an existing table, and unset
     * until the seller accepts. 4.3 may structure phone/method into fields.
     */
    @Column(length = 500)
    private String returnAddress;

    /**
     * The seller's contact phone for the return, set at accept. Promoted out of
     * the old composite returnAddress string (Section 4.3) so it's queryable and
     * can surface as the destination contact on the buyer's Local Dispatch ship
     * form. Nullable: new column on an existing table; legacy returns keep their
     * phone inside the old returnAddress blob and read null here.
     */
    @Column(name = "return_contact_phone", length = 20)
    private String returnContactPhone;

    /**
     * The seller's preferred return shipping method, set at accept. Drives the
     * buyer's ship-form branch (and, in 4.3's next step, the Local Dispatch
     * collection code). Promoted out of the old composite returnAddress string
     * into a typed field so the branch is typo-proof. Nullable: new column on an
     * existing table; legacy returns read null (their method is historical text
     * in the old blob, and they're all COMPLETED).
     */
    @Enumerated(EnumType.STRING)
    @Column(name = "return_shipping_method", length = 20)
    private ReturnShippingMethod shippingMethod;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private ReturnStatus status;

    /** How many cost-negotiation rounds have happened so far. */
    @Column(nullable = false)
    private int negotiationRounds;

    private Instant respondedAt;
    private Instant completedAt;

    @Column(name = "force_completed_at")
    private Instant forceCompletedAt;

    @Column(nullable = false, updatable = false)
    private Instant createdAt;

    @Column(nullable = false)
    private Instant updatedAt;

    @PrePersist
    protected void onCreate() {
        Instant now = Instant.now();
        this.createdAt = now;
        this.updatedAt = now;
        if (this.status == null) {
            this.status = ReturnStatus.REQUESTED;
        }
        // negotiationRounds defaults to 0 (Java int default) — correct.
    }

    @PreUpdate
    protected void onUpdate() {
        this.updatedAt = Instant.now();
    }

    // ── GETTERS AND SETTERS ──────────────────────────────────────────────

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public Transaction getTransaction() { return transaction; }
    public void setTransaction(Transaction transaction) { this.transaction = transaction; }

    public Dispute getDispute() { return dispute; }
    public void setDispute(Dispute dispute) { this.dispute = dispute; }

    public FaultType getFaultType() { return faultType; }
    public void setFaultType(FaultType faultType) { this.faultType = faultType; }

    public BigDecimal getAgreedFee() { return agreedFee; }
    public void setAgreedFee(BigDecimal agreedFee) { this.agreedFee = agreedFee; }

    public Instant getFeeSentAt() { return feeSentAt; }
    public void setFeeSentAt(Instant feeSentAt) { this.feeSentAt = feeSentAt; }

    public String getFeeReference() { return feeReference; }
    public void setFeeReference(String feeReference) { this.feeReference = feeReference; }

    public Instant getFeeConfirmedAt() { return feeConfirmedAt; }
    public void setFeeConfirmedAt(Instant feeConfirmedAt) { this.feeConfirmedAt = feeConfirmedAt; }

    public Instant getWrongItemReportedAt() { return wrongItemReportedAt; }
    public void setWrongItemReportedAt(Instant wrongItemReportedAt) { this.wrongItemReportedAt = wrongItemReportedAt; }

    public String getWrongItemNote() { return wrongItemNote; }
    public void setWrongItemNote(String wrongItemNote) { this.wrongItemNote = wrongItemNote; }

    public Instant getNonPerformanceReportedAt() { return nonPerformanceReportedAt; }
    public void setNonPerformanceReportedAt(Instant nonPerformanceReportedAt) { this.nonPerformanceReportedAt = nonPerformanceReportedAt; }

    public String getNonPerformanceReportNote() { return nonPerformanceReportNote; }
    public void setNonPerformanceReportNote(String nonPerformanceReportNote) { this.nonPerformanceReportNote = nonPerformanceReportNote; }

    public Instant getSellerWontConfirmReportedAt() { return sellerWontConfirmReportedAt; }
    public void setSellerWontConfirmReportedAt(Instant sellerWontConfirmReportedAt) { this.sellerWontConfirmReportedAt = sellerWontConfirmReportedAt; }

    public String getSellerWontConfirmReportNote() { return sellerWontConfirmReportNote; }
    public void setSellerWontConfirmReportNote(String sellerWontConfirmReportNote) { this.sellerWontConfirmReportNote = sellerWontConfirmReportNote; }

    public Instant getNotArrivedReportedAt() { return notArrivedReportedAt; }
    public void setNotArrivedReportedAt(Instant notArrivedReportedAt) { this.notArrivedReportedAt = notArrivedReportedAt; }

    public String getNotArrivedNote() { return notArrivedNote; }
    public void setNotArrivedNote(String notArrivedNote) { this.notArrivedNote = notArrivedNote; }

    public Instant getSellerWontConfirmCureDeadline() { return sellerWontConfirmCureDeadline; }
    public void setSellerWontConfirmCureDeadline(Instant sellerWontConfirmCureDeadline) { this.sellerWontConfirmCureDeadline = sellerWontConfirmCureDeadline; }

    public Instant getReturnHoldUntil() { return returnHoldUntil; }
    public void setReturnHoldUntil(Instant returnHoldUntil) { this.returnHoldUntil = returnHoldUntil; }

    public Instant getSellerNeverAcceptedReportedAt() { return sellerNeverAcceptedReportedAt; }
    public void setSellerNeverAcceptedReportedAt(Instant sellerNeverAcceptedReportedAt) { this.sellerNeverAcceptedReportedAt = sellerNeverAcceptedReportedAt; }

    public Instant getSellerAcceptResponseDeadline() { return sellerAcceptResponseDeadline; }
    public void setSellerAcceptResponseDeadline(Instant sellerAcceptResponseDeadline) { this.sellerAcceptResponseDeadline = sellerAcceptResponseDeadline; }

    public Instant getSellerAcceptContestedAt() { return sellerAcceptContestedAt; }
    public void setSellerAcceptContestedAt(Instant sellerAcceptContestedAt) { this.sellerAcceptContestedAt = sellerAcceptContestedAt; }

    public String getSellerNeverAcceptedNote() { return sellerNeverAcceptedNote; }
    public void setSellerNeverAcceptedNote(String sellerNeverAcceptedNote) { this.sellerNeverAcceptedNote = sellerNeverAcceptedNote; }

    public Instant getFeeStallReportedAt() { return feeStallReportedAt; }
    public void setFeeStallReportedAt(Instant feeStallReportedAt) { this.feeStallReportedAt = feeStallReportedAt; }

    public String getFeeStallNote() { return feeStallNote; }
    public void setFeeStallNote(String feeStallNote) { this.feeStallNote = feeStallNote; }

    public Instant getFeeStallCureDeadline() { return feeStallCureDeadline; }
    public void setFeeStallCureDeadline(Instant feeStallCureDeadline) { this.feeStallCureDeadline = feeStallCureDeadline; }

    public Long getFeeStallCureRemainingSeconds() { return feeStallCureRemainingSeconds; }
    public void setFeeStallCureRemainingSeconds(Long feeStallCureRemainingSeconds) { this.feeStallCureRemainingSeconds = feeStallCureRemainingSeconds; }

    public Instant getFeeNotConfirmedReportedAt() { return feeNotConfirmedReportedAt; }
    public void setFeeNotConfirmedReportedAt(Instant feeNotConfirmedReportedAt) { this.feeNotConfirmedReportedAt = feeNotConfirmedReportedAt; }

    public String getFeeNotConfirmedNote() { return feeNotConfirmedNote; }
    public void setFeeNotConfirmedNote(String feeNotConfirmedNote) { this.feeNotConfirmedNote = feeNotConfirmedNote; }

    public Instant getFeeAmountDisputedReportedAt() { return feeAmountDisputedReportedAt; }
    public void setFeeAmountDisputedReportedAt(Instant feeAmountDisputedReportedAt) { this.feeAmountDisputedReportedAt = feeAmountDisputedReportedAt; }

    public String getFeeAmountDisputedNote() { return feeAmountDisputedNote; }
    public void setFeeAmountDisputedNote(String feeAmountDisputedNote) { this.feeAmountDisputedNote = feeAmountDisputedNote; }

    public String getReturnCollectionCode() { return returnCollectionCode; }
    public void setReturnCollectionCode(String returnCollectionCode) { this.returnCollectionCode = returnCollectionCode; }

    public String getReturnIdentityCode() { return returnIdentityCode; }
    public void setReturnIdentityCode(String returnIdentityCode) { this.returnIdentityCode = returnIdentityCode; }

    public Integer getReturnCodeFailedAttempts() { return returnCodeFailedAttempts; }
    public void setReturnCodeFailedAttempts(Integer returnCodeFailedAttempts) { this.returnCodeFailedAttempts = returnCodeFailedAttempts; }

    public Boolean getReturnUnlockRequested() { return returnUnlockRequested; }
    public void setReturnUnlockRequested(Boolean returnUnlockRequested) { this.returnUnlockRequested = returnUnlockRequested; }

    public String getReason() { return reason; }
    public void setReason(String reason) { this.reason = reason; }

    public String getReturnAddress() { return returnAddress; }
    public void setReturnAddress(String returnAddress) { this.returnAddress = returnAddress; }

    public String getReturnContactPhone() { return returnContactPhone; }
    public void setReturnContactPhone(String returnContactPhone) { this.returnContactPhone = returnContactPhone; }

    public ReturnShippingMethod getShippingMethod() { return shippingMethod; }
    public void setShippingMethod(ReturnShippingMethod shippingMethod) { this.shippingMethod = shippingMethod; }

    public ReturnStatus getStatus() { return status; }
    public void setStatus(ReturnStatus status) { this.status = status; }

    public int getNegotiationRounds() { return negotiationRounds; }
    public void setNegotiationRounds(int negotiationRounds) { this.negotiationRounds = negotiationRounds; }

    public Instant getRespondedAt() { return respondedAt; }
    public void setRespondedAt(Instant respondedAt) { this.respondedAt = respondedAt; }

    public Instant getCompletedAt() { return completedAt; }
    public void setCompletedAt(Instant completedAt) { this.completedAt = completedAt; }

    // Discriminates HOW a mandated return reached COMPLETED: set ONLY by
    // adminForceCompleteReturn (the seller-won't-confirm force path), left null
    // by the natural confirmReceived path. The COMPLETED-state alert on both
    // transaction-detail pages branches on this to show admin-completed wording
    // ("an admin confirmed on the seller's behalf") vs natural-confirm wording
    // ("you/the seller confirmed receipt") — without it the alert wrongly claims
    // the seller confirmed when an admin force-completed. Nullable (ddl-safe);
    // a minimal presence-flag, not a completedBy enum — there are exactly two
    // return-terminal paths to distinguish.
    public Instant getForceCompletedAt() { return forceCompletedAt; }
    public void setForceCompletedAt(Instant forceCompletedAt) { this.forceCompletedAt = forceCompletedAt; }

    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }

    public Instant getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }
}