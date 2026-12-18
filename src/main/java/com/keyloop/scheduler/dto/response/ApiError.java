package com.keyloop.scheduler.dto.response;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * The error half of {@link ApiResponse}. {@code code} is the stable, machine-readable part clients switch on;
 * {@code title} and {@code detail} are for humans. The member names deliberately mirror RFC 7807
 * ({@code title}, {@code detail}) so moving to problem details later is a small change.
 *
 * @param errors per-field problems; present only for input validation errors
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ApiError(String code, String title, String detail, String path, List<FieldIssue> errors) {
}
