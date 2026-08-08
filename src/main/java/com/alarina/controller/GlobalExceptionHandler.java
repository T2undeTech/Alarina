package com.alarina.controller;

import com.alarina.exception.EntityValidationException;
import com.alarina.exception.InvalidStateException;
import org.springframework.http.HttpStatus;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ResponseStatus;

/**
 * Last-resort handler for business exceptions that a controller did NOT
 * catch locally. Almost every controller action already catches these and
 * re-renders its form with a flash message - that is the preferred UX and
 * takes precedence over this advice (a local catch runs first). This exists
 * so that the rare uncaught case shows a styled error page instead of a raw
 * stack trace or JSON.
 *
 * <p>Scoped to @Controller classes only (like ModerationBannerAdvice), and
 * returns view names, not JSON: the REST API this once served as
 * @RestControllerAdvice was retired, so every request here is a browser
 * request. Authorization errors (AccessDeniedException) are deliberately
 * NOT handled here - they belong to the security layer, which routes them
 * to error/403.html via the servlet error dispatch.
 */
@ControllerAdvice(annotations = org.springframework.stereotype.Controller.class)
public class GlobalExceptionHandler {

    /** Invalid input that reached a service uncaught → 400 with the message. */
    @ExceptionHandler(EntityValidationException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public String handleValidation(EntityValidationException ex, Model model) {
        model.addAttribute("errorMessage", ex.getMessage());
        return "error/4xx";
    }

    /** An operation attempted in the wrong state, uncaught → 409 with the message. */
    @ExceptionHandler(InvalidStateException.class)
    @ResponseStatus(HttpStatus.CONFLICT)
    public String handleInvalidState(InvalidStateException ex, Model model) {
        model.addAttribute("errorMessage", ex.getMessage());
        return "error/4xx";
    }
}