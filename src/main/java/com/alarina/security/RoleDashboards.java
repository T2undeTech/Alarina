package com.alarina.security;

/**
 * The one place that maps a user's role to their dashboard path. Both the
 * login success handler (where to send a user after login) and the landing
 * controller (where to send an already-logged-in user who hits "/") call
 * this, so the mapping cannot drift between the two.
 */
public final class RoleDashboards {

    private RoleDashboards() {
    }

    /**
     * The dashboard path for a role name (without the ROLE_ prefix:
     * "ADMIN", "SELLER", "BUYER"). Anything unrecognized falls back to the
     * buyer dashboard, matching the login handler's original default.
     */
    public static String pathFor(String role) {
        if (role == null) {
            return "/buyer/dashboard";
        }
        return switch (role) {
            case "ADMIN" -> "/admin/dashboard";
            case "SELLER" -> "/seller/dashboard";
            default -> "/buyer/dashboard";
        };
    }
}