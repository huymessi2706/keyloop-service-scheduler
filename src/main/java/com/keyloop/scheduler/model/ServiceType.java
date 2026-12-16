package com.keyloop.scheduler.model;

public record ServiceType(long id, String code, String name, int durationMinutes, int bufferMinutes,
                          long requiredBayTypeId) {
}
