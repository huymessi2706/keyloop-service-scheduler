package com.keyloop.scheduler.dto.response;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * The one envelope every endpoint answers with, for success and for failure.
 *
 * <pre>
 * success: { "success": true,  "data": { ... }, "meta": { "correlationId": "...", "timestamp": "..." } }
 * failure: { "success": false, "error": { "code": "...", ... },  "meta": { ... } }
 * </pre>
 *
 * {@code T} is the endpoint's response DTO, so a controller's signature states its contract:
 * {@code ResponseEntity<ApiResponse<AvailabilityResponse>>}. Unused members are omitted from the JSON.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ApiResponse<T>(boolean success, T data, ApiError error, ApiMeta meta) {

    public static <T> ApiResponse<T> ok(T data) {
        return new ApiResponse<>(true, data, null, ApiMeta.now());
    }

    public static ApiResponse<Void> failure(ApiError error) {
        return new ApiResponse<>(false, null, error, ApiMeta.now());
    }
}
