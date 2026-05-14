package com.alarina.controller;

import com.alarina.config.EscrowConstants;
import com.alarina.controller.dto.HealthResponse;
import com.alarina.controller.dto.InfoResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringBootVersion;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;

/**
 * Public health and info endpoints for Alarina.
 *
 * <p>{@code GET /api/health} reports live runtime state — fee rates,
 * inspection window — used by both monitoring tools and developers to
 * confirm the running configuration.
 *
 * <p>{@code GET /api/info} reports static identifying information about
 * the running build — version, environment — used by deployment dashboards
 * and "what's running here?" checks.
 *
 * <p>Both endpoints are unauthenticated by design. They expose no
 * sensitive information — only values that any operator would need to
 * monitor the system.
 */
@RestController
@RequestMapping("/api")
public class HealthController {

    @Value("${spring.application.name:alarina}")
    private String applicationName;

    @Value("${alarina.app.version:0.1.0-phase3}")
    private String applicationVersion;

    @Value("${alarina.app.environment:development}")
    private String environment;

    @GetMapping("/health")
    public HealthResponse health() {
        return new HealthResponse(
                "UP",
                applicationName,
                "Phase 3 — Foundation",
                Instant.now(),
                EscrowConstants.ESCROW_FEE_RATE,
                EscrowConstants.INSPECTION_WINDOW_HOURS
        );
    }

    @GetMapping("/info")
    public InfoResponse info() {
        return new InfoResponse(
                applicationName,
                applicationVersion,
                environment,
                System.getProperty("java.version"),
                SpringBootVersion.getVersion()
        );
    }
}