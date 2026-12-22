package com.keyloop.scheduler.model;

import java.util.List;

/**
 * What the booking may try: the validated timing and, in the order to try them, the bays and technicians that were
 * free when the plan was made. Free "when the plan was made" is only a hint; the database decides.
 */
public record BookingPlan(com.keyloop.scheduler.service.BookingRules.Timing timing, List<Long> freeBayIds,
                          List<Long> freeTechnicianIds) {
}
