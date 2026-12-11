package com.hostel.ordering.service;

import com.hostel.ordering.model.KitchenHours;
import com.hostel.ordering.pms.PmsDates;
import com.hostel.ordering.repository.KitchenHoursRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class KitchenHoursServiceTest {

    private final KitchenHoursRepository repository = mock(KitchenHoursRepository.class);
    private final AuditService audit = mock(AuditService.class);

    @ParameterizedTest
    @CsvSource({
        "09:00,17:00,08:59:59,false",
        "09:00,17:00,09:00,true",
        "09:00,17:00,16:59:59,true",
        "09:00,17:00,17:00,false",
        "18:00,02:00,17:59:59,false",
        "18:00,02:00,18:00,true",
        "18:00,02:00,00:00,true",
        "18:00,02:00,01:59:59,true",
        "18:00,02:00,02:00,false"
    })
    void usesTheIstWindowWithAnInclusiveOpenAndExclusiveClose(
            String open, String close, String now, boolean expectedOpen) {
        Instant instant = LocalDate.of(2026, 12, 11).atTime(LocalTime.parse(now)).atZone(PmsDates.IST).toInstant();
        Clock clock = Clock.fixed(instant, ZoneOffset.UTC);
        when(repository.findById("kitchen-hours"))
                .thenReturn(Optional.of(new KitchenHours("kitchen-hours", true, open, close)));

        assertEquals(expectedOpen, new KitchenHoursService(repository, audit, clock).getHours().openNow());
    }

    @Test
    void disabledIsOpenEvenOutsideStoredHours() {
        Clock clock = Clock.fixed(Instant.parse("2026-12-11T00:00:00Z"), ZoneOffset.UTC);
        when(repository.findById("kitchen-hours"))
                .thenReturn(Optional.of(new KitchenHours("kitchen-hours", false, "09:00", "17:00")));

        assertTrue(new KitchenHoursService(repository, audit, clock).getHours().openNow());
    }
}
