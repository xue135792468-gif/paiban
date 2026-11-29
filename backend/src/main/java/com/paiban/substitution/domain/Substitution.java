package com.paiban.substitution.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.time.LocalDate;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** Append-only overlay event: the baseline entry is never modified. */
@Entity
@Table(name = "substitution")
@Getter
@Setter
@NoArgsConstructor
public class Substitution {

    public static final String EFFECTIVE = "EFFECTIVE";
    public static final String CANCELLED = "CANCELLED";
    public static final String TYPE_SWAP = "SWAP";
    public static final String TYPE_COVER = "COVER";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "semester_id", nullable = false)
    private Long semesterId;

    @Column(name = "request_id", nullable = false)
    private Long requestId;

    /**
     * 基线条目引用。发布撤回会删除 timetable_entry，外键 ON DELETE SET NULL 让本行
     * 作为历史保留下来，此时 entryId 为空；展示层从关联申请的快照字段取班级/课程。
     */
    @Column(name = "entry_id")
    private Long entryId;

    @Column(name = "effective_date", nullable = false)
    private LocalDate effectiveDate;

    /**
     * 不可变的原始授课实例日期：首次创建新格式调代时等于基线授课日期；
     * 连续代课、连续调课或先调再代均从被退役的生效行继承该值，用于始终识别最初被移出的基线日期。
     * 旧格式历史行（lesson_date 为空）为 NULL。
     */
    @Column(name = "original_lesson_date")
    private LocalDate originalLessonDate;

    /**
     * 新格式：本笔覆盖对应的原始授课日期（实例身份 = 学期 + 条目 + 该日期），
     * 非空表示只影响这一天；NULL 表示旧格式历史行，按「自 effective_date 起持续覆盖」读取。
     */
    @Column(name = "lesson_date")
    private LocalDate lessonDate;

    /** 新格式 SWAP 落点实例日期；COVER 行与旧格式行均为 NULL。 */
    @Column(name = "target_lesson_date")
    private LocalDate targetLessonDate;

    @Column(name = "original_teacher_id", nullable = false)
    private Long originalTeacherId;

    @Column(name = "substitute_teacher_id", nullable = false)
    private Long substituteTeacherId;

    @Column(name = "new_period_id")
    private Long newPeriodId;

    @Column(name = "new_day_of_week")
    private Integer newDayOfWeek;

    @Column(name = "new_period_no")
    private Integer newPeriodNo;

    @Column(nullable = false, length = 20)
    private String type = TYPE_COVER;

    @Column(name = "plan_id")
    private Long planId;

    @Column(nullable = false, length = 20)
    private String status = EFFECTIVE;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt = Instant.now();
}
