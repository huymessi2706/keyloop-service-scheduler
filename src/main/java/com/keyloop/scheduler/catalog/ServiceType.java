package com.keyloop.scheduler.catalog;

public record ServiceType(long id, String code, String name, int durationMinutes, int bufferMinutes,
                          long requiredBayTypeId) {
}
