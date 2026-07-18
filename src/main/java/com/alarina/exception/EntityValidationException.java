package com.alarina.exception;

public class EntityValidationException extends RuntimeException {

    /**
     * The form field this error belongs to, or null when it isn't about one
     * particular field. When set, a web controller can attach the message to
     * that field instead of showing it as a page-level banner — so the rule
     * stays defined in one place (the service) and the display just follows it.
     */
    private final String field;

    public EntityValidationException(String message) {
        this(null, message);
    }

    public EntityValidationException(String message, Throwable cause) {
        super(message, cause);
        this.field = null;
    }

    private EntityValidationException(String field, String message) {
        super(message);
        this.field = field;
    }

    /**
     * A validation failure about one specific form field. The field name must
     * match the property name on the request object the form binds to, so the
     * controller can attach the message to that input.
     */
    public static EntityValidationException forField(String field, String message) {
        return new EntityValidationException(field, message);
    }

    /** The field this error concerns, or null if it isn't field-specific. */
    public String getField() {
        return field;
    }
}