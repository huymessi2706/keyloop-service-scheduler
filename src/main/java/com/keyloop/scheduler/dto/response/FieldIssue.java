package com.keyloop.scheduler.dto.response;

/** One invalid input: which field, and what is wrong with it. */
public record FieldIssue(String field, String message) {
}
