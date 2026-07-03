package com.alarina.model.enums;

/**
 * What an uploaded evidence file is asserting, set SERVER-SIDE from the
 * return's report state at upload time — never trusted from the form.
 *
 * <p>DELIVERY_PROOF        — buyer's proof the returned item was delivered
 *                            (answers the seller's not-arrived report).
 * <p>WRONG_ITEM_PROOF      — seller's proof the returned item is wrong or
 *                            not as described (supports their wrong-item report).
 * <p>RETURN_CONTENTS_PROOF — buyer's proof of what they actually sent back
 *                            (answers the seller's wrong-item report).
 * <p>FEE_TRANSFER_PROOF    — either party's bank evidence in a CONTESTED fee
 *                            state (won't-confirm or amount-dispute). Never
 *                            offered for a never-sent fee stall: there is no
 *                            transfer to prove (feeSentAt == null is dispositive
 *                            non-performance, not a contested fact).
 * <p>ITEM_CONDITION_PROOF  — buyer's forward-leg dispute evidence: the problem
 *                            with what arrived (wrong, damaged, missing parts).
 * <p>DISPATCH_CONDITION_PROOF — seller's forward-leg dispute evidence: what was
 *                            actually dispatched (item condition, packing).
 */
public enum EvidencePurpose {
    DELIVERY_PROOF,
    WRONG_ITEM_PROOF,
    RETURN_CONTENTS_PROOF,
    FEE_TRANSFER_PROOF,
    ITEM_CONDITION_PROOF,
    DISPATCH_CONDITION_PROOF
}