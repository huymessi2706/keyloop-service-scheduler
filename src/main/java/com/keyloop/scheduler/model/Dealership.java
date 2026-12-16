package com.keyloop.scheduler.model;

import java.time.ZoneId;

public record Dealership(long id, String name, ZoneId timeZone) {
}
