package com.keyloop.scheduler.exception;

import static org.hamcrest.Matchers.hasItem;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;

/**
 * Every standard Spring MVC failure mode, mapped to the same error envelope. The endpoints implemented so far
 * only use query-parameter DTOs, so a throw-away probe controller exercises the others that the booking and
 * cancel endpoints will need (path variables, headers, JSON bodies).
 */
@WebMvcTest(controllers = GlobalExceptionHandlerTest.ProbeController.class)
@Import(GlobalExceptionHandlerTest.ProbeController.class)
class GlobalExceptionHandlerTest {

    @RestController
    @RequestMapping("/probe")
    static class ProbeController {

        record Body(@NotBlank String name, @Positive Integer quantity) {
        }

        @GetMapping("/limit")
        String limit(@RequestParam @Positive Long limit) {
            return "ok";
        }

        @GetMapping("/required")
        String required(@RequestParam String q) {
            return "ok";
        }

        @GetMapping("/items/{id}")
        String item(@PathVariable java.util.UUID id) {
            return "ok";
        }

        @PostMapping("/header")
        String header(@RequestHeader("Idempotency-Key") String key) {
            return "ok";
        }

        @PostMapping("/body")
        String body(@Valid @RequestBody Body body) {
            return "ok";
        }
    }

    @Autowired MockMvc mvc;

    @Test
    void aConstraintViolationOnASingleParameterIsAnInvalidParameter() throws Exception {
        mvc.perform(get("/probe/limit?limit=0"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.error.code").value("INVALID_PARAMETER"))
                .andExpect(jsonPath("$.error.errors[*].field").value(hasItem("limit")));
    }

    @Test
    void aMissingRequiredParameterNamesIt() throws Exception {
        mvc.perform(get("/probe/required"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("INVALID_PARAMETER"))
                .andExpect(jsonPath("$.error.errors[0].field").value("q"))
                .andExpect(jsonPath("$.error.errors[0].message").value("is required"));
    }

    @Test
    void aPathVariableOfTheWrongTypeNamesIt() throws Exception {
        mvc.perform(get("/probe/items/not-a-uuid"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("INVALID_PARAMETER"))
                .andExpect(jsonPath("$.error.errors[0].field").value("id"))
                .andExpect(jsonPath("$.error.errors[0].message").value("has an invalid format"));
    }

    @Test
    void aMissingRequiredHeaderIs400WithItsOwnCode() throws Exception {
        mvc.perform(post("/probe/header"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("MISSING_HEADER"));
    }

    @Test
    void aJsonBodyThatBreaksValidationIsValidationFailedWithEveryField() throws Exception {
        mvc.perform(post("/probe/body").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"\",\"quantity\":-1}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.error.errors.length()").value(2))
                .andExpect(jsonPath("$.error.errors[*].field").value(hasItem("name")))
                .andExpect(jsonPath("$.error.errors[*].field").value(hasItem("quantity")));
    }

    @Test
    void malformedJsonIs400() throws Exception {
        mvc.perform(post("/probe/body").contentType(MediaType.APPLICATION_JSON).content("{not json"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("MALFORMED_REQUEST"))
                .andExpect(jsonPath("$.error.path").value("/probe/body"));
    }

    @Test
    void anUnsupportedContentTypeIs415() throws Exception {
        mvc.perform(post("/probe/body").contentType(MediaType.TEXT_PLAIN).content("hello"))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.error.code").value("HTTP_ERROR"))
                .andExpect(jsonPath("$.error.title").value("Unsupported Media Type"));
    }
}
