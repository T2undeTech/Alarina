package com.alarina.controller;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.model;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

import com.alarina.controller.GlobalExceptionHandler;
import com.alarina.exception.EntityValidationException;
import com.alarina.exception.InvalidStateException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.stereotype.Controller;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;

/**
 * Proves the GlobalExceptionHandler safety net actually works.
 *
 * <p>Almost every controller catches these business exceptions locally and
 * re-renders its form, so in normal use the advice never fires — which means
 * it was never exercised. This test triggers it on purpose: a tiny stub
 * controller throws each exception, and we check the advice turns it into the
 * right HTTP status, the styled error page (error/4xx), and passes the
 * message through to that page.
 *
 * <p>Standalone MockMvc wires ONLY the stub controller plus a real
 * GlobalExceptionHandler as advice — no Spring context, no database, no
 * security. It tests exactly the handler's decision (status + view name +
 * model), not Thymeleaf rendering. All test-only; no production code changes.
 */
class GlobalExceptionHandlerTest {

    private static final String VALIDATION_MESSAGE =
            "Amount must be a positive number.";
    private static final String INVALID_STATE_MESSAGE =
            "You cannot confirm receipt on a transaction that was never paid.";
    private static final String FIELD_MESSAGE =
            "Amount is below the NGN 5,000 minimum.";

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders
                .standaloneSetup(new ThrowingStubController())
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @Test
    @DisplayName("Uncaught invalid input becomes a 400 with the styled error page and the message")
    void entityValidation_becomes400() throws Exception {
        mockMvc.perform(get("/test/throw-validation"))
                .andExpect(status().isBadRequest())
                .andExpect(view().name("error/4xx"))
                .andExpect(model().attribute("errorMessage", VALIDATION_MESSAGE));
    }

    @Test
    @DisplayName("Uncaught wrong-state action becomes a 409 with the styled error page and the message")
    void invalidState_becomes409() throws Exception {
        mockMvc.perform(get("/test/throw-invalid-state"))
                .andExpect(status().isConflict())
                .andExpect(view().name("error/4xx"))
                .andExpect(model().attribute("errorMessage", INVALID_STATE_MESSAGE));
    }

    @Test
    @DisplayName("A field-specific validation error still becomes a 400 with the styled error page and the message")
    void entityValidationForField_stillBecomes400() throws Exception {
        mockMvc.perform(get("/test/throw-validation-for-field"))
                .andExpect(status().isBadRequest())
                .andExpect(view().name("error/4xx"))
                .andExpect(model().attribute("errorMessage", FIELD_MESSAGE));
    }

    /**
     * A throwaway controller that exists only to throw each business exception
     * so the advice has something to catch. Not a real endpoint — never
     * registered outside this test.
     */
    @Controller
    static class ThrowingStubController {

        @GetMapping("/test/throw-validation")
        public String throwValidation() {
            throw new EntityValidationException(VALIDATION_MESSAGE);
        }

        @GetMapping("/test/throw-invalid-state")
        public String throwInvalidState() {
            throw new InvalidStateException(INVALID_STATE_MESSAGE);
        }

        @GetMapping("/test/throw-validation-for-field")
        public String throwValidationForField() {
            throw EntityValidationException.forField("amount", FIELD_MESSAGE);
        }
    }
}