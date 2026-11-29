package com.paiban.timetable.overlay;

import static org.assertj.core.api.Assertions.assertThat;

import com.paiban.timetable.overlay.TimetableOverlay.BaselineSlot;
import com.paiban.timetable.overlay.TimetableOverlay.OverlayRow;
import com.paiban.timetable.overlay.TimetableOverlay.PeriodCoord;
import com.paiban.timetable.overlay.TimetableOverlay.ResolvedSlot;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class TimetableOverlayTest {

    private static final LocalDate MON_W1 = LocalDate.of(2025, 9, 1);
    private static final LocalDate WED_W1 = MON_W1.plusDays(2);
    private static final LocalDate FRI_W1 = MON_W1.plusDays(4);
    private static final LocalDate MON_W2 = MON_W1.plusDays(7);
    private static final LocalDate WED_W2 = WED_W1.plusDays(7);
    private static final LocalDate FRI_W2 = FRI_W1.plusDays(7);
    private static final LocalDate MON_W3 = MON_W1.plusDays(14);

    private static final Map<Long, PeriodCoord> PERIODS = Map.of(
            101L, new PeriodCoord(101L, 1, 1),
            301L, new PeriodCoord(301L, 3, 1),
            302L, new PeriodCoord(302L, 3, 2),
            501L, new PeriodCoord(501L, 5, 1));

    private static final BaselineSlot WED_CHINESE = new BaselineSlot(10L, 1L, 100L, 1L, 301L, 3, 1);
    private static final BaselineSlot FRI_MATH = new BaselineSlot(20L, 1L, 200L, 2L, 501L, 5, 1);
    private static final BaselineSlot MON_ENGLISH = new BaselineSlot(30L, 1L, 300L, 3L, 101L, 1, 1);

    @Test
    void sameDaySwapMovesSlotWithoutDroppingLesson() {
        OverlayRow sameDay = new OverlayRow(
                1L, 10L, WED_W1, WED_W1, WED_W1, WED_W1, Instant.EPOCH,
                302L, 3, 2, 1L, "SWAP");

        List<ResolvedSlot> day = TimetableOverlay.resolveDay(
                WED_W1, MON_W1, List.of(WED_CHINESE), List.of(sameDay), PERIODS);

        assertThat(day).singleElement().satisfies(slot -> {
            assertThat(slot.periodId()).isEqualTo(302L);
            assertThat(slot.dayOfWeek()).isEqualTo(3);
            assertThat(slot.periodNo()).isEqualTo(2);
            assertThat(slot.teacherId()).isEqualTo(1L);
        });
    }

    @Test
    void crossWeekSwapClearsSourceWeekAndPlacesTargetWeekWithoutCorruptingOtherDays() {
        List<BaselineSlot> baseline = List.of(MON_ENGLISH, FRI_MATH);
        OverlayRow friToNextMon = new OverlayRow(
                1L, 20L, FRI_W1, FRI_W1, FRI_W1, MON_W2, Instant.EPOCH,
                101L, 1, 1, 2L, "SWAP");
        OverlayRow nextMonToFri = new OverlayRow(
                2L, 30L, MON_W2, MON_W2, MON_W2, FRI_W1, Instant.EPOCH,
                501L, 5, 1, 3L, "SWAP");

        // 第 1 周：周一仍是英语（不被第 1 周周五移走的数学盖掉），周五变成移入的英语（数学不出现）。
        List<ResolvedSlot> week1 = TimetableOverlay.resolveWeek(
                FRI_W1, MON_W1, baseline, List.of(friToNextMon, nextMonToFri), PERIODS);
        assertThat(week1).hasSize(2);
        assertThat(week1.stream().filter(s -> s.dayOfWeek() == 1)).singleElement()
                .satisfies(s -> assertThat(s.baseline().entryId()).isEqualTo(30L));
        assertThat(week1.stream().filter(s -> s.dayOfWeek() == 5)).singleElement()
                .satisfies(s -> {
                    assertThat(s.baseline().entryId()).isEqualTo(30L);
                    assertThat(s.teacherId()).isEqualTo(3L);
                });

        // 第 2 周：周一变成移入的数学（英语已移出），周五照常是基线数学。
        List<ResolvedSlot> week2 = TimetableOverlay.resolveWeek(
                MON_W2, MON_W1, baseline, List.of(friToNextMon, nextMonToFri), PERIODS);
        assertThat(week2).hasSize(2);
        assertThat(week2.stream().filter(s -> s.dayOfWeek() == 1)).singleElement()
                .satisfies(s -> {
                    assertThat(s.baseline().entryId()).isEqualTo(20L);
                    assertThat(s.teacherId()).isEqualTo(2L);
                });
        assertThat(week2.stream().filter(s -> s.dayOfWeek() == 5)).singleElement()
                .satisfies(s -> {
                    assertThat(s.baseline().entryId()).isEqualTo(20L);
                    assertThat(s.applied()).isNull();
                });

        // 第 3 周：全部恢复基线。
        List<ResolvedSlot> week3 = TimetableOverlay.resolveWeek(
                MON_W3, MON_W1, baseline, List.of(friToNextMon, nextMonToFri), PERIODS);
        assertThat(week3).hasSize(2).allSatisfy(s -> assertThat(s.applied()).isNull());
    }

    @Test
    void crossWeekSameWeekdayMovePreservesTargetWeekOwnBaseline() {
        // 第 1 周周三第 1 节调到第 2 周周三第 2 节；第 2 周周三第 1 节基线继续存在。
        OverlayRow wed1ToWed2P2 = new OverlayRow(
                1L, 10L, WED_W1, WED_W1, WED_W1, WED_W2, Instant.EPOCH,
                302L, 3, 2, 1L, "SWAP");

        List<ResolvedSlot> wed1 = TimetableOverlay.resolveDay(
                WED_W1, MON_W1, List.of(WED_CHINESE), List.of(wed1ToWed2P2), PERIODS);
        assertThat(wed1).isEmpty();

        List<ResolvedSlot> wed2 = TimetableOverlay.resolveDay(
                WED_W2, MON_W1, List.of(WED_CHINESE), List.of(wed1ToWed2P2), PERIODS);
        assertThat(wed2).hasSize(2);
        assertThat(wed2).anySatisfy(s -> {
            assertThat(s.periodId()).isEqualTo(301L);
            assertThat(s.applied()).isNull();
        });
        assertThat(wed2).anySatisfy(s -> {
            assertThat(s.periodId()).isEqualTo(302L);
            assertThat(s.applied()).isNotNull();
        });
    }

    @Test
    void consecutiveAdjustmentsInheritOriginAndNeverReviveOriginalSlot() {
        // 混合链：周三语文 → 调课至第 2 周周一 → 代课给教师 99（继承 originalLessonDate = WED_W1）。
        OverlayRow swapThenCover = new OverlayRow(
                2L, 10L, MON_W2, WED_W1, MON_W2, null, Instant.EPOCH.plusSeconds(10),
                101L, 1, 1, 99L, "COVER");

        assertThat(TimetableOverlay.resolveDay(
                WED_W1, MON_W1, List.of(WED_CHINESE), List.of(swapThenCover), PERIODS)).isEmpty();
        assertThat(TimetableOverlay.resolveDay(
                MON_W2, MON_W1, List.of(WED_CHINESE), List.of(swapThenCover), PERIODS))
                .singleElement()
                .satisfies(s -> {
                    assertThat(s.periodId()).isEqualTo(101L);
                    assertThat(s.teacherId()).isEqualTo(99L);
                });

        // 连续三跳调课回到原始日期：WED_W1 → FRI_W1 → WED_W1，origin == landing == WED_W1。
        OverlayRow swappedBack = new OverlayRow(
                3L, 10L, FRI_W1, WED_W1, FRI_W1, WED_W1, Instant.EPOCH.plusSeconds(20),
                301L, 3, 1, 1L, "SWAP");
        assertThat(TimetableOverlay.resolveDay(
                WED_W1, MON_W1, List.of(WED_CHINESE), List.of(swappedBack), PERIODS))
                .singleElement()
                .satisfies(s -> assertThat(s.periodId()).isEqualTo(301L));
        assertThat(TimetableOverlay.resolveDay(
                FRI_W1, MON_W1, List.of(WED_CHINESE), List.of(swappedBack), PERIODS)).isEmpty();
    }

    @Test
    void semesterStartAndLegacyCompatibility() {
        // 学期从周三开始，周一查询不应命中 effectiveDate=周三 的旧格式行。
        OverlayRow legacy = new OverlayRow(
                1L, 10L, WED_W1, null, null, null, Instant.EPOCH,
                null, null, null, 88L, "COVER");

        List<ResolvedSlot> beforeStart = TimetableOverlay.resolveDay(
                MON_W1, WED_W1, List.of(WED_CHINESE), List.of(legacy), PERIODS);
        assertThat(beforeStart).isEmpty();

        List<ResolvedSlot> onStart = TimetableOverlay.resolveDay(
                WED_W1, WED_W1, List.of(WED_CHINESE), List.of(legacy), PERIODS);
        assertThat(onStart).singleElement().satisfies(s -> assertThat(s.teacherId()).isEqualTo(88L));
    }
}
