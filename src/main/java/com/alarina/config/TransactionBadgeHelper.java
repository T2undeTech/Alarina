package com.alarina.web;

import org.springframework.stereotype.Component;

/**
 * Computes the dispute/return overlay badge for a transaction row (obs 2/3).
 * Display-derived only — it never reads or changes tx.status; the overlay sits
 * ALONGSIDE the base status pill. Centralizes the precedence (Disputed beats
 * Awaiting-return) in one testable place so the four call sites (two dashboards,
 * two detail pages) and the badge fragment stay dumb: callers compute the two
 * booleans from the shared status definitions, the fragment just renders what
 * this returns.
 *
 * <p>Referenced from templates as ${@txBadge.overlay(disputed, awaitingReturn)}.
 */
@Component("txBadge")
public class TransactionBadgeHelper {

    /**
     * The overlay for a row, or null for no overlay. Precedence: an active
     * dispute (Disputed) outranks an in-progress return (Awaiting return) —
     * a dispute is an unresolved conflict that invalidates the premise the
     * return outcome is still settled, so it's the louder signal. At most one
     * overlay shows.
     */
    public BadgeOverlay overlay(boolean disputed, boolean awaitingReturn) {
        if (disputed) {
            return new BadgeOverlay("Disputed", "bg-warning text-dark");
        }
        if (awaitingReturn) {
            return new BadgeOverlay("Awaiting return", "bg-info text-dark");
        }
        return null;
    }

    /** The text and Bootstrap colour class for an overlay pill. */
    public record BadgeOverlay(String text, String cssClass) {}
}