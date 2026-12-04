package com.paiban.scheduling.domain;

import java.time.LocalTime;

/**
 * The one definition of a half-day: a period starting before noon belongs to the
 * morning, every later period belongs to the afternoon. The prebuilt 「上午」/「下午」
 * time groups use the same boundary, so a rule written in the rule builder and the
 * solver see the same halves.
 *
 * <p>A missing start time (legacy or test data) is not morning, matching the prebuilt
 * time groups; real timetable rows always carry a start time.
 */
public final class HalfDay {

    public static final LocalTime NOON = LocalTime.NOON;

    private HalfDay() {}

    public static boolean isMorning(LocalTime startTime) {
        return startTime != null && startTime.isBefore(NOON);
    }
}
