package com.paiban.scheduling.solver;

import ai.timefold.solver.core.api.domain.solution.PlanningEntityCollectionProperty;
import ai.timefold.solver.core.api.domain.solution.PlanningScore;
import ai.timefold.solver.core.api.domain.solution.PlanningSolution;
import ai.timefold.solver.core.api.domain.solution.ProblemFactCollectionProperty;
import ai.timefold.solver.core.api.domain.valuerange.ValueRangeProvider;
import ai.timefold.solver.core.api.score.buildin.hardsoft.HardSoftScore;
import com.paiban.scheduling.solver.CourseFixedSlotResolver.FixedCourseSlotFact;
import java.util.List;

/**
 * Annotations are placed on the getters because Timefold resolves solution
 * properties through the bean property accessor.
 */
@PlanningSolution
public class TimetableSolution {

    private List<Lesson> lessons;
    private List<PeriodSlot> periods;
    private List<FixedCourseSlotFact> fixedCourseSlots;
    private HardSoftScore score;

    public TimetableSolution() {}

    public TimetableSolution(List<Lesson> lessons, List<PeriodSlot> periods) {
        this(lessons, periods, List.of());
    }

    public TimetableSolution(
            List<Lesson> lessons,
            List<PeriodSlot> periods,
            List<FixedCourseSlotFact> fixedCourseSlots) {
        this.lessons = lessons;
        this.periods = periods;
        this.fixedCourseSlots = fixedCourseSlots == null ? List.of() : fixedCourseSlots;
    }

    @PlanningEntityCollectionProperty
    public List<Lesson> getLessons() {
        return lessons;
    }

    public void setLessons(List<Lesson> lessons) {
        this.lessons = lessons;
    }

    @ProblemFactCollectionProperty
    @ValueRangeProvider(id = "periodRange")
    public List<PeriodSlot> getPeriods() {
        return periods;
    }

    public void setPeriods(List<PeriodSlot> periods) {
        this.periods = periods;
    }

    @ProblemFactCollectionProperty
    public List<FixedCourseSlotFact> getFixedCourseSlots() {
        return fixedCourseSlots == null ? List.of() : fixedCourseSlots;
    }

    public void setFixedCourseSlots(List<FixedCourseSlotFact> fixedCourseSlots) {
        this.fixedCourseSlots = fixedCourseSlots;
    }

    @PlanningScore
    public HardSoftScore getScore() {
        return score;
    }

    public void setScore(HardSoftScore score) {
        this.score = score;
    }
}
