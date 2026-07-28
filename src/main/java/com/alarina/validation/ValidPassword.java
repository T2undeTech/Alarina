package com.alarina.validation;

import jakarta.validation.Constraint;
import jakarta.validation.Payload;
import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks a field as an acceptable password per {@link PasswordPolicy}. The
 * validation logic lives in PasswordPolicy; this annotation only wires it
 * into Bean Validation for DTO fields (e.g. RegisterRequest).
 */
@Documented
@Constraint(validatedBy = PasswordConstraintValidator.class)
@Target({ElementType.FIELD, ElementType.PARAMETER})
@Retention(RetentionPolicy.RUNTIME)
public @interface ValidPassword {
    String message() default "Password does not meet the requirements.";
    Class<?>[] groups() default {};
    Class<? extends Payload>[] payload() default {};
}