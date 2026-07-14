package com.alarina.controller;

import com.alarina.security.UserPrincipal;
import com.alarina.service.ModerationService;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ModelAttribute;

/**
 * Adds the logged-in user's current moderation block reason (if any) to every
 * page's model, so the shared layout can show a restriction/suspension banner
 * consistently without each controller having to pass it. Reads the single
 * shared predicate — the same one the transaction gates use — so the banner and
 * the enforcement can't disagree. Null (the common case) renders no banner.
 *
 * Scoped to @Controller (Thymeleaf) handlers; the REST controllers don't render
 * views, so this is a no-op for them.
 */
@ControllerAdvice(annotations = org.springframework.stereotype.Controller.class)
public class ModerationBannerAdvice {

    private final ModerationService moderationService;

    public ModerationBannerAdvice(ModerationService moderationService) {
        this.moderationService = moderationService;
    }

    @ModelAttribute("myBlockReason")
    public String myBlockReason(@AuthenticationPrincipal UserPrincipal principal) {
        if (principal == null) {
            return null;
        }
        return moderationService.currentlyBlockedReason(principal.getUser());
    }
}