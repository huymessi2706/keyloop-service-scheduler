package com.keyloop.scheduler.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.OffsetDateTime;

import org.junit.jupiter.api.Test;

class BookingCommandTest {

    private static final Instant START = Instant.parse("2031-03-03T02:00:00Z");

    @Test
    void theHashIsA64CharacterHexSha256() {
        assertThat(new BookingCommand(1, 2, 3, 4, START).requestHash()).matches("[0-9a-f]{64}");
    }

    @Test
    void theSameRequestHashesTheSameWhateverOffsetItsStartWasWrittenWith() {
        Instant fromSaigon = OffsetDateTime.parse("2031-03-03T09:00:00+07:00").toInstant();
        Instant fromUtc = OffsetDateTime.parse("2031-03-03T02:00:00Z").toInstant();

        assertThat(new BookingCommand(1, 2, 3, 4, fromSaigon).requestHash())
                .isEqualTo(new BookingCommand(1, 2, 3, 4, fromUtc).requestHash());
    }

    @Test
    void changingAnyFieldChangesTheHash() {
        String base = new BookingCommand(1, 2, 3, 4, START).requestHash();

        assertThat(new BookingCommand(9, 2, 3, 4, START).requestHash()).isNotEqualTo(base);
        assertThat(new BookingCommand(1, 9, 3, 4, START).requestHash()).isNotEqualTo(base);
        assertThat(new BookingCommand(1, 2, 9, 4, START).requestHash()).isNotEqualTo(base);
        assertThat(new BookingCommand(1, 2, 3, 9, START).requestHash()).isNotEqualTo(base);
        assertThat(new BookingCommand(1, 2, 3, 4, START.plusSeconds(900)).requestHash()).isNotEqualTo(base);
    }

    @Test
    void fieldsDoNotBleedIntoEachOther() {
        // 1|23 versus 12|3: the separator keeps these apart
        assertThat(new BookingCommand(1, 23, 3, 4, START).requestHash())
                .isNotEqualTo(new BookingCommand(12, 3, 3, 4, START).requestHash());
    }
}
