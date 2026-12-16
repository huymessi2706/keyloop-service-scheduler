package com.keyloop.scheduler.mapper;

import java.time.DayOfWeek;
import java.time.ZoneId;
import java.util.EnumMap;
import java.util.Map;

import com.keyloop.scheduler.entity.DealershipEntity;
import com.keyloop.scheduler.entity.ServiceTypeEntity;
import com.keyloop.scheduler.entity.WorkingHoursEmbeddable;
import com.keyloop.scheduler.model.Dealership;
import com.keyloop.scheduler.model.ServiceType;
import com.keyloop.scheduler.model.WorkingHours;

/**
 * Entities stay inside the service layer; what leaves it are immutable model records. This is the one place
 * that knows both shapes.
 */
public final class CatalogMapper {

    private CatalogMapper() {
    }

    public static Dealership toModel(DealershipEntity entity) {
        Map<DayOfWeek, WorkingHours> schedule = new EnumMap<>(DayOfWeek.class);
        for (Map.Entry<Short, WorkingHoursEmbeddable> day : entity.getWorkingHours().entrySet()) {
            schedule.put(DayOfWeek.of(day.getKey()),        // the schema stores the ISO number, Monday = 1
                    new WorkingHours(day.getValue().getOpenTime(), day.getValue().getCloseTime()));
        }
        return new Dealership(entity.getId(), entity.getName(), ZoneId.of(entity.getTimeZone()), schedule);
    }

    public static ServiceType toModel(ServiceTypeEntity entity) {
        return new ServiceType(entity.getId(), entity.getCode(), entity.getName(), entity.getDurationMinutes(),
                entity.getBufferMinutes(), entity.getRequiredBayTypeId());
    }
}
