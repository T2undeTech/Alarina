package com.alarina.controller.dto;

/**
 * JSON response for the seller-by-identifier search. Always returned with HTTP
 * 200; the {@code status} field carries the outcome, so the browser handles all
 * cases uniformly without treating any as an HTTP error:
 *
 * <ul>
 *   <li>{@code found}        — an eligible seller matched; fullName + rating set.</li>
 *   <li>{@code not_found}    — a well-formed identifier matched no eligible seller
 *                              (counts as a wrong attempt).</li>
 *   <li>{@code invalid}      — the input isn't a valid email or phone shape (a
 *                              typo; no wrong-attempt strike, no lookup).</li>
 *   <li>{@code rate_limited} — the 10-per-hour search ceiling is exhausted.</li>
 *   <li>{@code blocked}      — the buyer is inside the 24h wrong-attempt lockout.</li>
 * </ul>
 *
 * {@code warning} is a human message shown alongside not_found when only one
 * attempt remains before the block; null otherwise. {@code fullName}/{@code rating}
 * are set only for found (rating null when the seller has no ratings yet).
 * {@code message} carries the blocked/rate_limited/invalid explanation.
 */
public record SellerSearchResponse(
        String status,
        String fullName,
        Double rating,
        String warning,
        String message
) {
    public static SellerSearchResponse found(String fullName, Double rating) {
        return new SellerSearchResponse("found", fullName, rating, null, null);
    }
    public static SellerSearchResponse notFound(String warning) {
        return new SellerSearchResponse("not_found", null, null, warning, null);
    }
    public static SellerSearchResponse invalid() {
        return new SellerSearchResponse("invalid", null, null, null,
                "Enter a valid email address or Nigerian phone number.");
    }
    public static SellerSearchResponse rateLimited() {
        return new SellerSearchResponse("rate_limited", null, null, null,
                "You've reached the search limit for now. Please try again later.");
    }
    public static SellerSearchResponse blocked(String message) {
        return new SellerSearchResponse("blocked", null, null, null, message);
    }
}