package com.alarina.controller.dto;

/**
 * Response body for {@code GET /api/info}.
 *
 * <p>Returns static identifying information about the running application:
 * which build, which environment, which Java version. Unlike
 * {@link HealthResponse}, the values here do not change at runtime.
 * Useful for monitoring tools and for a quick "what's deployed here?" check.
 */
public record InfoResponse(
        String application,
        String version,
        String environment,
        String javaVersion,
        String springBootVersion
) {
}