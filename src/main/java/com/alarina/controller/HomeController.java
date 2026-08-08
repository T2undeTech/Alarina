package com.alarina.controller;

import com.alarina.config.EscrowConstants;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;

@Controller
public class HomeController {

    private static final DateTimeFormatter SERVER_TIME_FORMAT =
            DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm 'Lagos'");

    /**
     * Public landing page. Renders templates/home.html with three model
     * attributes the template's environment strip displays:
     *   - serverTime       formatted Lagos timestamp
     *   - inspectionHours  the escrow inspection window (48)
     *   - feePercent       the platform fee as a percentage string ("2%")
     */
    @GetMapping("/")
    public String home(
            @org.springframework.security.core.annotation.AuthenticationPrincipal
            com.alarina.security.UserPrincipal principal,
            Model model) {

        // Logged-in users don't want the marketing landing page - send them
        // to their dashboard. Anonymous users (principal == null) get the
        // landing page. No moderation handling is needed here: the
        // ModerationEnforcementFilter does not skip "/", so suspended or
        // deactivated users are intercepted before reaching this handler.
        if (principal != null) {
            return "redirect:" + com.alarina.security.RoleDashboards.pathFor(
                    principal.getUser().getRole().name());
        }

        model.addAttribute("serverTime",
                ZonedDateTime.now(ZoneId.of("Africa/Lagos")).format(SERVER_TIME_FORMAT));
        model.addAttribute("inspectionHours", EscrowConstants.INSPECTION_WINDOW_HOURS);

        // ESCROW_FEE_RATE is a BigDecimal rate (e.g. 0.02). Display as a
        // human-readable percentage with no trailing zeros (e.g. "2%").
        BigDecimal percent = EscrowConstants.ESCROW_FEE_RATE
                .multiply(BigDecimal.valueOf(100))
                .setScale(0, RoundingMode.HALF_UP);
        model.addAttribute("feePercent", percent.toPlainString() + "%");

        return "home";
    }
}