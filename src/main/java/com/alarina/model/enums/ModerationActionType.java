package com.alarina.model.enums;

/**
 * The kind of admin moderation action recorded in a moderation_events row.
 * The type is genuinely non-derivable (a warn and a restrict are different
 * events even if both carry a reason), so it is stored, not computed.
 */
public enum ModerationActionType {
    WARN,
    RESTRICT,
    RESTRICTION_LIFTED,
    SUSPEND,
    SUSPENSION_LIFTED,
    DEACTIVATE,
    REACTIVATE
}