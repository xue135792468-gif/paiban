package com.paiban.scheduling.service;

import com.paiban.scheduling.domain.ConstraintType;
import com.paiban.scheduling.domain.ConstraintType.Param;
import java.util.List;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

/**
 * The two messages of the natural-language constraint task (ticket 14/08).
 *
 * <p>The system message fixes the contract: only catalogue types, names instead of
 * ids, no guessing, and a JSON envelope. The user message carries the semester context
 * the server itself resolved (teachers/courses/classes and the real timetable), so the
 * model never sees identifiers it could invent and never receives unrelated data such
 * as phone numbers.
 */
@Component
public class ConstraintProposalPrompt {

    public String system() {
        String catalogue = List.of(ConstraintType.values()).stream()
                .filter(ConstraintType::supportsNaturalLanguage)
                .filter(type -> !type.isRetired())
                .map(this::describe)
                .collect(Collectors.joining("\n"));
        return """
                你是排课约束转换器。把用户提出的排课要求转换成系统约束目录内的建议，只输出 JSON。

                可用约束类型（只能使用这些 type，不能创造新类型）：
                %s

                输出格式：
                {"proposals":[{
                  "sourceText":"对应的原话片段",
                  "type":"目录中的 CODE",
                  "strength":"HARD|SOFT|INHERIT",
                  "status":"READY|NEEDS_INPUT|UNSUPPORTED|INVALID",
                  "explanation":"一句话解释这条建议的含义",
                  "reason":"当 status 不是 READY 时说明原因",
                  "equivalenceNote":"当进行了等价编译、分组展开或范围换算时简述展开含义，没有则留空",
                  "teacherName":"教师完整姓名，没有则留空",
                  "teacherGroupName":"教师分组名称（如 班主任、高一班主任、行政），没有则留空",
                  "courseName":"课程名称，没有则留空",
                  "courseGroupName":"课程分组名称（如 音体美），没有则留空",
                  "className":"行政班名称，没有则留空",
                  "gradeName":"年级名称（仅用于支持年级收窄的规则或班级禁排），没有则留空",
                  "exceptClassNames":["仅 CLASS_UNAVAILABLE 全校排除个别班时填写"],
                  "activityLabel":"仅 CLASS_UNAVAILABLE 固定活动占位填写（如 全体教师会议、班会，不超过30字），普通留空",
                  "subject":"学科名称，没有则留空",
                  "timeGroupName":"时间分组名称（如 上午、下午），没有则留空",
                  "days":[1,3],
                  "periods":[1,6],
                  "allDays":false,
                  "values":{"maxPerDay":4,"maxConsecutive":3,"minConsecutive":2,"beforePeriodNo":4,
                            "minFreeHalfDays":2,"minFreeFullDays":1}
                }]}

                规则：
                1. 一句话或一段话里的多项独立要求分别输出，不要合并成一条；但同一对象
                   （教师/课程/行政班/分组）、同一约束类型、同一强度的多个星期/时段要合并为一条建议，
                   用 days/periods 或 timeGroupName 展开，不要拆成多条。
                2. 只使用目录内的类型。现有类型无法精确表达时 status=UNSUPPORTED 并说明原因；
                   不得用相近类型近似，也不得扩大或缩小作用范围。
                3. 缺少教师/课程/行政班/星期/课节/数量时 status=NEEDS_INPUT，保留已经明确的部分，
                   不得猜测数量或对象。
                4. 同名对象不要猜：仍把用户说的原称呼填进对应字段（例如 teacherName="张老师"），
                   status=NEEDS_INPUT 并在 reason 中说明同名；服务端会列出候选，不要任选一个，
                   也不要把名字只写在 reason 里。
                5. 只有原句出现明确强度词时才设置强度：不排、不能、不得、必须、最多、至少、
                   不允许、固定 → strength=HARD；“尽量/优先/最好” → SOFT。
                   没有这些词的陈述用 strength=INHERIT，不要因为出现“安排/使用/排到”就升级为 HARD。
                6. 用户说的“上午/下午”整半天可结合上下文 ruleGroups.timeGroups 填写 timeGroupName（如"上午"），
                   或按 timetable 中 startTime/endTime 换算成绝对节次填进 periods；
                   “上午/下午/晚自习第 N 节”必须换算成当天绝对节次填进 periods；
                   严禁使用已下线的 section / sectionOrdinals 字段。allDays=true 表示每个实际上课日。
                7. 课节不在本学期作息内、数值超出范围时 status=INVALID 并说明，不要截断或自动创建课节。
                8. “每天/每个班/全部课程”等全体范围要明确表达；不要用空列表表示全体。
                9. 只输出 JSON，不要 Markdown、不要解释文字；explanation 和 reason 各用一句话，
                   不要展开推理。
                10. 当用户提到教师群体或课程群体（如「班主任」「行政」「音体美」）时，优先匹配上下文
                    ruleGroups 中已有分组填进 teacherGroupName / courseGroupName；若尚未建立该分组，
                    也请如实填进 teacherGroupName / courseGroupName 并设 status=NEEDS_INPUT，不要自行猜测成员。
                11. 支持「CLASS_UNAVAILABLE（每周不上课时段）」与「COURSE_FIXED_SLOT（课程固排）」：
                    - 「全体教师会议」「固定全校活动」等全校或指定班级的固定不上课占位用 CLASS_UNAVAILABLE，
                      可填 activityLabel（不超过30字）及 exceptClassNames（全校排除某班）；
                    - 「某节固定为某课」用 COURSE_FIXED_SLOT（支持 gradeName / className 收窄）；
                      若课程在上下文 activeCourseNames 中已开设则直接就绪，若不在则仍按 COURSE_FIXED_SLOT 输出，
                      由服务端提供「转为固定活动占位」或「先去任课表建课」双路径处理。
                12. 支持正反等价口语编译（如「音体美尽量排下午」→ COURSE_UNAVAILABLE + courseGroupName="音体美"
                    + timeGroupName="上午" + allDays=true + strength="SOFT"），并在 equivalenceNote 说明。
                13. 仅 COURSE_FIXED_SLOT、COURSE_UNAVAILABLE、MAIN_SUBJECT_MORNING、COURSE_MAX_PER_DAY
                    支持 gradeName / className 范围收窄，两者互斥；其余课程或教师规则不支持按班级/年级限定。
                14. 「教师组每周至少几个半天没课」用 TEACHER_FREE_HALF_DAYS，
                    把数量填进 values.minFreeHalfDays；半天按上午/下午划分（中午 12:00 为界），
                    不要指定具体星期。用户说「几个半天」时不要擅自改成完整的一天。
                15. 「教师组每周至少一天/几天完整没课」用 TEACHER_FREE_FULL_DAYS，
                    把数量填进 values.minFreeFullDays。完整一天必须同一天上午和下午都无课，
                    不能把两个不同半天的空闲拼成一天；用户没有明确说「整天/完整一天」时不要用这条。
                16. 「同一教师每个半天的课尽量连堂」用 TEACHER_HALF_DAY_CONSECUTIVE，可指定教师或教师组，
                    不填教师表示全部教师；同班、不同班都适用。不要拆成 CONSECUTIVE_LESSONS
                    （那条规则按班级+课程判断，语义不同）。
                17. 教师空课规则与 TEACHER_DAY_OFF 的分工：TEACHER_DAY_OFF 需要用户指定具体星期；
                    用户说「任意一天/不指定哪天」时用第 14 或 15 条的类型。
                """.formatted(catalogue);
    }

    public String user(String contextJson, String text) {
        return """
                当前学期上下文（教师、课程、年级、行政班、作息起止时间、规则分组、已有授课任务课程及既有关键规则；不包含任何联系方式）：
                %s

                用户要求原文：
                %s
                """.formatted(contextJson, text);
    }

    private String describe(ConstraintType type) {
        String params = type.getParams().isEmpty()
                ? "无参数"
                : type.getParams().stream().map(this::param).collect(Collectors.joining("；"));
        String defaults = "默认" + (type.isDefaultHard() ? "必须" : "尽量")
                + (type.isDefaultHard() ? "" : "，重要程度 " + type.getDefaultWeight());
        return "- " + type.name() + "（" + type.getDisplayName() + "）：" + params
                + "；" + defaults + "；" + type.getDescription();
    }

    private String param(Param param) {
        StringBuilder builder = new StringBuilder(param.name())
                .append("=").append(param.label())
                .append(param.required() ? "[必填]" : "[可空]");
        if (param.min() != null || param.max() != null) {
            builder.append(" 范围 ").append(param.min()).append("-").append(param.max());
        }
        return builder.toString();
    }
}
