package com.alarina.model.enums;

/**
 * The Know-Your-Customer verification state of a user.
 *
 * <p>NOT_SUBMITTED — user has not yet provided identity documents.
 * <p>PENDING       — documents submitted, awaiting admin/automated review.
 * <p>VERIFIED      — identity confirmed; user may transact without limits.
 * <p>REJECTED      — verification failed; user must resubmit.
 *
 * <p>A user begins life as NOT_SUBMITTED. Certain actions (e.g. high-value
 * transactions) will later require VERIFIED status — that enforcement is
 * built in Phase 4.3 service logic, not here.
 */
public enum KycStatus {
    NOT_SUBMITTED,
    PENDING,
    VERIFIED,
    REJECTED
}