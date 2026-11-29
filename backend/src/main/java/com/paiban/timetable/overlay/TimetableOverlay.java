package com.paiban.timetable.overlay;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Pure, database-free timetable overlay resolver shared by the published timetable
 * read model and the substitution planner snapshot (ADR-0008, ADR-0030).
 *
 * <p>For any concrete date, a baseline lesson can appear in two independent roles:
 * (A) as that date's own baseline instance (kept as-is, modified in-place / same-day
 * swapped, or skipped if moved out to another date), and (B) as an incoming instance
 * moved from another date whose landing date is this date.
 */
public final class TimetableOverlay {

    private static final Comparator<OverlayRow> ROW_ORDER = Comparator
            .comparing(OverlayRow::createdAt, Comparator.nullsFirst(Comparator.naturalOrder()))
            .thenComparingLong(OverlayRow::id);

    private TimetableOverlay() {}

    public record BaselineSlot(long entryId,
                               long classId,
                               long courseId,
                               long teacherId,
                               long periodId,
                               int dayOfWeek,
                               int periodNo) {}

    public record OverlayRow(long id,
                             long entryId,
                             LocalDate effectiveDate,
                             LocalDate originalLessonDate,
                             LocalDate lessonDate,
                             LocalDate targetLessonDate,
                             Instant createdAt,
                             Long newPeriodId,
                             Integer newDayOfWeek,
                             Integer newPeriodNo,
                             Long substituteTeacherId,
                             String type) {}

    public record PeriodCoord(long periodId, int dayOfWeek, int periodNo) {}

    public record ResolvedSlot(BaselineSlot baseline,
                               OverlayRow applied,
                               long teacherId,
                               long periodId,
                               int dayOfWeek,
                               int periodNo) {}

    private record EntryOriginKey(long entryId, LocalDate originDate) {}

    /** Immutable origin date of a dated row, falling back to {@code lessonDate} when unset. */
    public static LocalDate originDate(OverlayRow row) {
        if (row.lessonDate() == null) {
            return null;
        }
        return row.originalLessonDate() != null ? row.originalLessonDate() : row.lessonDate();
    }

    /** Current landing date of a dated row (targetLessonDate for moved rows, else lessonDate). */
    public static LocalDate landingDate(OverlayRow row) {
        if (row.lessonDate() == null) {
            return null;
        }
        return row.targetLessonDate() != null ? row.targetLessonDate() : row.lessonDate();
    }

    /** Resolves all lessons scheduled on a concrete calendar date. */
    public static List<ResolvedSlot> resolveDay(
            LocalDate date,
            LocalDate semesterStart,
            List<BaselineSlot> baseline,
            List<OverlayRow> effectiveRows,
            Map<Long, PeriodCoord> periods) {
        int dayOfWeek = date.getDayOfWeek().getValue();
        List<OverlayRow> sorted = effectiveRows.stream().sorted(ROW_ORDER).toList();

        Map<Long, OverlayRow> legacyByEntry = new HashMap<>();
        Map<Long, OverlayRow> datedOriginByEntry = new HashMap<>();
        Map<EntryOriginKey, OverlayRow> incomingByKey = new LinkedHashMap<>();

        for (OverlayRow row : sorted) {
            if (row.lessonDate() == null) {
                if (row.effectiveDate() != null
                        && !row.effectiveDate().isBefore(semesterStart)
                        && !row.effectiveDate().isAfter(date)) {
                    legacyByEntry.put(row.entryId(), row);
                }
                continue;
            }
            LocalDate origin = originDate(row);
            LocalDate landing = landingDate(row);
            if (date.equals(origin)) {
                datedOriginByEntry.put(row.entryId(), row);
            }
            if (date.equals(landing) && !date.equals(origin)) {
                incomingByKey.put(new EntryOriginKey(row.entryId(), origin), row);
            }
        }

        Map<Long, List<OverlayRow>> incomingByEntry = new HashMap<>();
        for (Map.Entry<EntryOriginKey, OverlayRow> entry : incomingByKey.entrySet()) {
            incomingByEntry
                    .computeIfAbsent(entry.getKey().entryId(), ignored -> new ArrayList<>())
                    .add(entry.getValue());
        }

        List<ResolvedSlot> result = new ArrayList<>();
        for (BaselineSlot slot : baseline) {
            // Branch A: this date's own baseline instance (or legacy continuous override).
            OverlayRow datedOrigin = datedOriginByEntry.get(slot.entryId());
            if (datedOrigin != null) {
                LocalDate landing = landingDate(datedOrigin);
                if (date.equals(landing)) {
                    ResolvedSlot resolved = resolveWithOverlay(slot, datedOrigin, periods);
                    if (resolved.dayOfWeek() == dayOfWeek) {
                        result.add(resolved);
                    }
                }
                // Otherwise moved out to another date: omit from today's original slot.
            } else {
                OverlayRow legacy = legacyByEntry.get(slot.entryId());
                if (legacy != null) {
                    ResolvedSlot resolved = resolveWithOverlay(slot, legacy, periods);
                    if (resolved.dayOfWeek() == dayOfWeek) {
                        result.add(resolved);
                    }
                } else if (slot.dayOfWeek() == dayOfWeek) {
                    result.add(new ResolvedSlot(
                            slot, null, slot.teacherId(), slot.periodId(),
                            slot.dayOfWeek(), slot.periodNo()));
                }
            }

            // Branch B: independent instances moved in from other dates onto this date.
            for (OverlayRow incoming : incomingByEntry.getOrDefault(slot.entryId(), List.of())) {
                ResolvedSlot resolved = resolveWithOverlay(slot, incoming, periods);
                if (resolved.dayOfWeek() == dayOfWeek) {
                    result.add(resolved);
                }
            }
        }

        result.sort(Comparator.comparingInt(ResolvedSlot::dayOfWeek)
                .thenComparingInt(ResolvedSlot::periodNo)
                .thenComparingLong(ResolvedSlot::periodId)
                .thenComparingLong(slot -> slot.baseline().entryId()));
        return List.copyOf(result);
    }

    /** Resolves the Monday-to-Sunday weekly grid containing {@code date}. */
    public static List<ResolvedSlot> resolveWeek(
            LocalDate date,
            LocalDate semesterStart,
            List<BaselineSlot> baseline,
            List<OverlayRow> effectiveRows,
            Map<Long, PeriodCoord> periods) {
        LocalDate monday = date.with(DayOfWeek.MONDAY);
        List<ResolvedSlot> week = new ArrayList<>();
        for (int offset = 0; offset < 7; offset++) {
            week.addAll(resolveDay(
                    monday.plusDays(offset), semesterStart, baseline, effectiveRows, periods));
        }
        week.sort(Comparator.comparingInt(ResolvedSlot::dayOfWeek)
                .thenComparingInt(ResolvedSlot::periodNo)
                .thenComparingLong(ResolvedSlot::periodId)
                .thenComparingLong(slot -> slot.baseline().entryId()));
        return List.copyOf(week);
    }

    private static ResolvedSlot resolveWithOverlay(
            BaselineSlot slot, OverlayRow row, Map<Long, PeriodCoord> periods) {
        long periodId = row.newPeriodId() != null ? row.newPeriodId() : slot.periodId();
        int day = row.newDayOfWeek() != null ? row.newDayOfWeek() : slot.dayOfWeek();
        int no = row.newPeriodNo() != null ? row.newPeriodNo() : slot.periodNo();
        PeriodCoord period = periods.get(periodId);
        if (period != null) {
            day = period.dayOfWeek();
            no = period.periodNo();
        }
        long teacherId = row.substituteTeacherId() != null ? row.substituteTeacherId() : slot.teacherId();
        return new ResolvedSlot(slot, row, teacherId, periodId, day, no);
    }
}
