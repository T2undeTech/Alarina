package com.alarina.validation;

import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;
import java.util.List;

/**
 * Bridges the @ValidPassword annotation to {@link PasswordPolicy}. Holds no
 * rules of its own - it asks PasswordPolicy and surfaces the first
 * violation as the field-level message, so the register form shows a
 * specific reason rather than a generic one.
 */
public class PasswordConstraintValidator
        implements ConstraintValidator<ValidPassword, String> {

    @Override
    public boolean isValid(String password, ConstraintValidatorContext context) {
        List<String> violations = PasswordPolicy.validate(password);
        if (violations.isEmpty()) {
            return true;
        }
        context.disableDefaultConstraintViolation();
        context.buildConstraintViolationWithTemplate(violations.get(0))
                .addConstraintViolation();
        return false;
    }
}