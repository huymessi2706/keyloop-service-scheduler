package com.keyloop.scheduler.catalog;

import java.time.ZoneId;

public record Dealership(long id, String name, ZoneId timeZone) {
}
