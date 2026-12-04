package com.paiban.scheduling.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.paiban.ai.AiGateway;
import com.paiban.ai.AiMessage;
import com.paiban.ai.AiOptions;
import com.paiban.ai.AiRequest;
import com.paiban.ai.AiResult;
import com.paiban.ai.AiTaskType;
import com.paiban.common.settings.SettingsService;
import com.paiban.common.web.ApiException;
import com.paiban.foundation.domain.AdminClass;
import com.paiban.foundation.domain.AdminClassRepository;
import com.paiban.foundation.domain.Course;
import com.paiban.foundation.domain.CourseRepository;
import com.paiban.foundation.domain.Grade;
import com.paiban.foundation.domain.GradeRepository;
import com.paiban.foundation.domain.Period;
import com.paiban.foundation.domain.PeriodRepository;
import com.paiban.foundation.domain.StaffType;
import com.paiban.foundation.domain.Teacher;
import com.paiban.foundation.domain.TeacherRepository;
import com.paiban.foundation.service.SemesterService;
import com.paiban.identity.domain.AppUser;
import com.paiban.identity.domain.Permissions;
import com.paiban.identity.service.UserService;
import com.paiban.scheduling.domain.Assignment;
import com.paiban.scheduling.domain.AssignmentRepository;
import com.paiban.scheduling.domain.ConstraintGenerationRun;
import com.paiban.scheduling.domain.ConstraintGenerationRunRepository;
import com.paiban.scheduling.domain.ConstraintRunCompletion;
import com.paiban.scheduling.domain.ConstraintType;
import com.paiban.scheduling.domain.RuleGroup;
import com.paiban.scheduling.domain.RuleGroupMember;
import com.paiban.scheduling.domain.RuleGroupMemberRepository;
import com.paiban.scheduling.domain.RuleGroupRepository;
import com.paiban.scheduling.domain.RuleGroupType;
import com.paiban.scheduling.service.ConstraintProposalNormalizer.ClassRef;
import com.paiban.scheduling.service.ConstraintProposalNormalizer.Context;
import com.paiban.scheduling.service.ConstraintProposalNormalizer.CourseGroupRef;
import com.paiban.scheduling.service.ConstraintProposalNormalizer.CourseRef;
import com.paiban.scheduling.service.ConstraintProposalNormalizer.ExistingRuleRef;
import com.paiban.scheduling.service.ConstraintProposalNormalizer.GradeRef;
import com.paiban.scheduling.service.ConstraintProposalNormalizer.PeriodRef;
import com.paiban.scheduling.service.ConstraintProposalNormalizer.SlotRef;
import com.paiban.scheduling.service.ConstraintProposalNormalizer.TeacherGroupRef;
import com.paiban.scheduling.service.ConstraintProposalNormalizer.TeacherRef;
import com.paiban.scheduling.service.ConstraintProposalNormalizer.TimeGroupRef;
import com.paiban.scheduling.solver.ConstraintParams;
import com.paiban.scheduling.solver.ConstraintSettings;
import com.paiban.scheduling.solver.ConstraintSettings.Requirement;
import com.paiban.scheduling.solver.CourseFixedSlotResolver;
import com.paiban.scheduling.solver.CourseFixedSlotResolver.ClassCourse;
import com.paiban.scheduling.web.ConstraintProposalDtos.AvailabilityDto;
import com.paiban.scheduling.web.ConstraintProposalDtos.ConstraintProposalDto;
import com.paiban.scheduling.web.ConstraintProposalDtos.GenerateRequest;
import com.paiban.scheduling.web.ConstraintProposalDtos.RunDetailDto;
import com.paiban.scheduling.web.ConstraintProposalDtos.RunDto;
import com.paiban.scheduling.web.ConstraintProposalDtos.ResolveProposalRequest;
import com.paiban.scheduling.web.ConstraintProposalDtos.RunSummaryDto;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.StringUtils;

/**
 * Ticket 14/08: read-only natural-language proposals.
 *
 * <p>The run row is the whole business record: the user's text, the exact context sent,
 * the provider's complete answer and the normalized proposals. The model call runs
 * outside any transaction; completion is a conditional update on {@code RUNNING}, so a
 * cancelled request records the late answer without changing the page's result.
 */
@Service
public class ConstraintProposalService {

    static final int TASK_TIMEOUT_SECONDS = 60;
    static final int MAX_INPUT_LENGTH = 2000;
    private static final int MAX_PAGE = 50;
    private static final DateTimeFormatter TIME_FORMAT = DateTimeFormatter.ofPattern("HH:mm");

    private final AiGateway gateway;
    private final ConstraintGenerationRunRepository runs;
    private final ConstraintProposalParser parser;
    private final ConstraintProposalPrompt prompt;
    private final SemesterService semesters;
    private final TeacherRepository teachers;
    private final CourseRepository courses;
    private final GradeRepository grades;
    private final AdminClassRepository adminClasses;
    private final PeriodRepository periods;
    private final RuleGroupRepository ruleGroups;
    private final RuleGroupMemberRepository groupMembers;
    private final AssignmentRepository assignments;
    private final ConstraintConfigService constraintConfigs;
    private final SettingsService settings;
    private final UserService users;
    private final ObjectMapper mapper;
    /** The provider call is outside a transaction; the record writes are inside one. */
    private final TransactionTemplate transactions;

    public ConstraintProposalService(
            AiGateway gateway,
            ConstraintGenerationRunRepository runs,
            ConstraintProposalParser parser,
            ConstraintProposalPrompt prompt,
            SemesterService semesters,
            TeacherRepository teachers,
            CourseRepository courses,
            GradeRepository grades,
            AdminClassRepository adminClasses,
            PeriodRepository periods,
            RuleGroupRepository ruleGroups,
            RuleGroupMemberRepository groupMembers,
            AssignmentRepository assignments,
            ConstraintConfigService constraintConfigs,
            SettingsService settings,
            UserService users,
            ObjectMapper mapper,
            PlatformTransactionManager transactionManager) {
        this.gateway = gateway;
        this.runs = runs;
        this.parser = parser;
        this.prompt = prompt;
        this.semesters = semesters;
        this.teachers = teachers;
        this.courses = courses;
        this.grades = grades;
        this.adminClasses = adminClasses;
        this.periods = periods;
        this.ruleGroups = ruleGroups;
        this.groupMembers = groupMembers;
        this.assignments = assignments;
        this.constraintConfigs = constraintConfigs;
        this.settings = settings;
        this.users = users;
        this.mapper = mapper;
        this.transactions = new TransactionTemplate(transactionManager);
    }

    /** The entry stays visible in the page even when it cannot call a model yet. */
    @Transactional(readOnly = true)
    public AvailabilityDto availability() {
        if (!settings.aiNaturalLanguageConstraints()) {
            return new AvailabilityDto(false, "FEATURE_DISABLED",
                    "自然语言生成约束未开启。请在「设置」中开启该特性并绑定模型；手动配置始终可用。");
        }
        if (!gateway.configured(AiTaskType.NATURAL_LANGUAGE_CONSTRAINTS)) {
            return new AvailabilityDto(false, "NOT_CONFIGURED",
                    "自然语言约束任务还没有可用的 AI 供应商与模型。请先在「AI 供应商」中配置；手动配置始终可用。");
        }
        return new AvailabilityDto(true, null, null);
    }

    public RunDto generate(Long semesterId, GenerateRequest request) {
        Long resolved = semesters.require(semesterId).getId();
        String text = request.text() == null ? "" : request.text().trim();
        if (text.isEmpty()) {
            throw ApiException.badRequest("请先输入排课要求");
        }
        if (text.length() > MAX_INPUT_LENGTH) {
            throw ApiException.badRequest("要求原文最多 " + MAX_INPUT_LENGTH + " 字");
        }
        AppUser user = users.current();
        // A repeated click is the same run: return it instead of paying for a second call.
        var existing = runs.findByUserIdAndClientRunId(user.getId(), request.clientRunId());
        if (existing.isPresent()) {
            return toDto(existing.get());
        }
        AvailabilityDto availability = availability();
        if (!availability.available()) {
            throw ApiException.badRequest(availability.message());
        }

        Context context = buildContext(resolved);
        String contextJson = toJson(contextJson(context));
        ConstraintGenerationRun run = new ConstraintGenerationRun();
        run.setClientRunId(request.clientRunId());
        run.setUserId(user.getId());
        run.setSemesterId(resolved);
        run.setTaskType(AiTaskType.NATURAL_LANGUAGE_CONSTRAINTS.value());
        run.setStatus(ConstraintGenerationRun.RUNNING);
        run.setInputText(text);
        run.setContextJson(contextJson);
        run.setStartedAt(Instant.now());
        try {
            run = runs.saveAndFlush(run);
        } catch (DataIntegrityViolationException race) {
            // Two clicks with the same identity in flight: the first one owns the call.
            return runs.findByUserIdAndClientRunId(user.getId(), request.clientRunId())
                    .map(this::toDto)
                    .orElseThrow(() -> ApiException.conflict("同一生成请求正在处理中，请稍后查看结果"));
        }

        long started = System.nanoTime();
        AiResult result;
        try {
            result = gateway.chat(new AiRequest(
                    AiTaskType.NATURAL_LANGUAGE_CONSTRAINTS,
                    List.of(AiMessage.system(prompt.system()),
                            AiMessage.user(prompt.user(contextJson, text))),
                    List.of(),
                    new AiOptions(null, 8192, true)
                            .withLimits(TASK_TIMEOUT_SECONDS, 1))
                    .withSubject("CONSTRAINT_GENERATION", run.getId()));
        } catch (RuntimeException ex) {
            // The gateway contract already turns provider failures into results; this is
            // a last guard so a bug cannot leave the run RUNNING forever.
            finishFailure(run.getId(), "PROVIDER_ERROR", ex.getMessage(), null, null,
                    elapsedMs(started));
            return reload(run.getId());
        }
        long latencyMs = elapsedMs(started);
        return complete(run.getId(), result, context, latencyMs);
    }

    private RunDto complete(
            Long runId, AiResult result, Context context, long latencyMs) {
        if (!result.success()) {
            String status = "TIMEOUT".equals(result.errorCode())
                    || latencyMs > TASK_TIMEOUT_SECONDS * 1000L
                    ? ConstraintGenerationRun.TIMEOUT
                    : ConstraintGenerationRun.FAILED;
            finish(new ConstraintRunCompletion(
                    runId, status, result.rawResponse(), result.content(), null,
                    result.errorCode() == null ? "AI_ERROR" : result.errorCode(),
                    result.errorMessage() == null ? "AI 调用失败" : result.errorMessage(),
                    result.providerName(), result.modelName(), result.inputTokens(),
                    result.outputTokens(), latencyMs));
            return reload(runId);
        }
        List<ConstraintProposalDto> proposals;
        try {
            List<JsonNode> nodes = parser.parse(result.content());
            proposals = ConstraintProposalNormalizer.normalize(
                    nodes, context, "nl-" + runId);
        } catch (IllegalArgumentException ex) {
            finish(new ConstraintRunCompletion(
                    runId, ConstraintGenerationRun.FAILED, result.rawResponse(), result.content(),
                    null, "INVALID_OUTPUT", ex.getMessage(), result.providerName(),
                    result.modelName(), result.inputTokens(), result.outputTokens(), latencyMs));
            return reload(runId);
        }
        String status = latencyMs > TASK_TIMEOUT_SECONDS * 1000L
                ? ConstraintGenerationRun.TIMEOUT : ConstraintGenerationRun.SUCCEEDED;
        finish(new ConstraintRunCompletion(
                runId, status, result.rawResponse(), result.content(), toJson(proposals),
                null, null, result.providerName(), result.modelName(), result.inputTokens(),
                result.outputTokens(), latencyMs));
        return reload(runId);
    }

    private void finishFailure(
            Long runId, String code, String message, String raw, String provider, long latencyMs) {
        finish(new ConstraintRunCompletion(
                runId, ConstraintGenerationRun.FAILED, raw, null, null, code,
                message == null ? "AI 调用失败" : message, provider, null, null, null,
                latencyMs));
    }

    /**
     * Writes the terminal state only when the run is still RUNNING. A cancelled or
     * timed-out run keeps its status and files the answer as a late response.
     */
    private void finish(ConstraintRunCompletion completion) {
        transactions.executeWithoutResult(tx -> {
            int updated = runs.finishRunning(completion);
            if (updated == 0) {
                runs.recordLateResponse(
                        completion.runId(), completion.rawResponse(), completion.inputTokens(),
                        completion.outputTokens(), completion.latencyMs(), Instant.now());
            }
        });
    }

    /**
     * Re-runs one proposal through the same normalization after the user names a
     * homonym or supplies a missing condition. The model is not called again; the raw
     * run stays untouched and the returned proposal is what the page adds.
     */
    @Transactional(readOnly = true)
    public ConstraintProposalDto resolve(Long runId, ResolveProposalRequest request) {
        ConstraintGenerationRun run = requireReadable(runId);
        if (!ConstraintGenerationRun.SUCCEEDED.equals(run.getStatus())
                || run.getModelContent() == null || !StringUtils.hasText(run.getModelContent())) {
            throw ApiException.badRequest("该生成记录没有可重新校验的模型输出，请重新生成");
        }
        JsonNode root;
        try {
            root = mapper.readTree(run.getModelContent());
        } catch (Exception ex) {
            throw ApiException.badRequest("该生成记录的模型输出无法解析，请重新生成");
        }
        JsonNode array = root.isArray() ? root : root.path("proposals");
        int index = proposalIndex(request.proposalId());
        if (!array.isArray() || index < 0 || index >= array.size()) {
            throw ApiException.badRequest("建议不存在: " + request.proposalId());
        }
        ObjectNode node = array.get(index).deepCopy();
        applyResolve(run.getSemesterId(), node, request);
        List<ConstraintProposalDto> normalized = ConstraintProposalNormalizer.normalize(
                List.of(node), buildContext(run.getSemesterId()), "resolved-" + runId);
        return normalized.get(0);
    }

    private int proposalIndex(String proposalId) {
        if (proposalId == null || !proposalId.startsWith("p")) {
            return -1;
        }
        try {
            return Integer.parseInt(proposalId.substring(1)) - 1;
        } catch (NumberFormatException ex) {
            return -1;
        }
    }

    private void applyResolve(
            Long semesterId, ObjectNode node, ResolveProposalRequest request) {
        Context context = buildContext(semesterId);
        // The user supplied the missing piece: let the normalizer validate the whole
        // proposal again instead of keeping the model's earlier NEEDS_INPUT verdict.
        node.put("status", "READY");
        node.remove("reason");
        if (StringUtils.hasText(request.targetType())) {
            String target = request.targetType().trim().toUpperCase(Locale.ROOT);
            String current = node.path("type").asText("").trim().toUpperCase(Locale.ROOT);
            if (!target.equals(current)) {
                if (!("COURSE_FIXED_SLOT".equals(current) && "CLASS_UNAVAILABLE".equals(target))) {
                    throw ApiException.badRequest("不支持将建议类型从 " + current + " 转换为 " + target);
                }
                String previousCourse = node.path("courseName").asText("").trim();
                node.put("type", target);
                node.remove("courseId");
                node.remove("courseName");
                node.remove("courseNames");
                node.remove("courseGroupId");
                node.remove("courseGroupName");
                if (request.activityLabel() == null
                        && !StringUtils.hasText(node.path("activityLabel").asText(""))
                        && StringUtils.hasText(previousCourse)) {
                    String fallback = previousCourse.length() > 30
                            ? previousCourse.substring(0, 30) : previousCourse;
                    node.put("activityLabel", fallback);
                }
            }
        }
        if (request.teacherGroupId() != null) {
            TeacherGroupRef group = findTeacherGroup(context, request.teacherGroupId());
            node.put("teacherGroupId", group.id());
            node.put("teacherGroupName", group.name());
            node.remove("teacherId");
            node.remove("teacherName");
            node.remove("teacherNames");
        } else if (request.teacherId() != null) {
            node.put("teacherId", request.teacherId());
            node.put("teacherName", teacherName(context, request.teacherId()));
            node.remove("teacherGroupId");
            node.remove("teacherGroupName");
            node.remove("teacherNames");
        }
        if (request.courseGroupId() != null) {
            CourseGroupRef group = findCourseGroup(context, request.courseGroupId());
            node.put("courseGroupId", group.id());
            node.put("courseGroupName", group.name());
            node.remove("courseId");
            node.remove("courseName");
            node.remove("courseNames");
        } else if (request.courseId() != null) {
            node.put("courseId", request.courseId());
            node.put("courseName", courseName(context, request.courseId()));
            node.remove("courseGroupId");
            node.remove("courseGroupName");
            node.remove("courseNames");
        }
        if (request.exceptClassIds() != null) {
            List<String> exceptNames = new ArrayList<>();
            for (Long cid : request.exceptClassIds()) {
                exceptNames.add(className(context, cid));
            }
            node.set("exceptClassIds", mapper.valueToTree(request.exceptClassIds()));
            node.set("exceptClassNames", mapper.valueToTree(exceptNames));
            node.remove("classId");
            node.remove("className");
            node.remove("classNames");
            node.remove("gradeId");
            node.remove("gradeName");
        } else if (request.classId() != null) {
            node.put("classId", request.classId());
            node.put("className", className(context, request.classId()));
            node.remove("gradeId");
            node.remove("gradeName");
            node.remove("exceptClassIds");
            node.remove("exceptClassNames");
        } else if (request.gradeId() != null) {
            node.put("gradeId", request.gradeId());
            node.put("gradeName", gradeName(context, request.gradeId()));
            node.remove("classId");
            node.remove("className");
            node.remove("classNames");
            node.remove("exceptClassIds");
            node.remove("exceptClassNames");
        }
        if (request.activityLabel() != null) {
            String trimmed = request.activityLabel().trim();
            if (StringUtils.hasText(trimmed)) {
                node.put("activityLabel", trimmed);
            } else {
                node.remove("activityLabel");
            }
        }
        if (request.strength() != null && StringUtils.hasText(request.strength())) {
            node.put("strength", request.strength().trim().toUpperCase(Locale.ROOT));
        }
        if (request.timeGroupId() != null) {
            TimeGroupRef tg = findTimeGroup(context, request.timeGroupId());
            node.put("timeGroupId", tg.id());
            node.put("timeGroupName", tg.name());
            if (request.periods() == null) {
                node.remove("periods");
                node.remove("periodNo");
                node.remove("section");
                node.remove("sectionOrdinals");
                node.remove("halfDay");
                node.remove("timeWindow");
            }
            if (request.days() == null) {
                node.remove("days");
                node.remove("dayOfWeek");
                node.remove("allDays");
            }
        }
        if (request.days() != null) {
            node.set("days", mapper.valueToTree(request.days()));
            node.put("allDays", false);
        }
        if (request.periods() != null) {
            node.set("periods", mapper.valueToTree(request.periods()));
            node.remove("periodNo");
            node.remove("section");
            node.remove("sectionOrdinals");
            node.remove("timeGroupId");
            node.remove("timeGroupName");
            node.remove("halfDay");
            node.remove("timeWindow");
        }
        if (request.values() != null) {
            ObjectNode mergedValues = node.path("values").isObject()
                    ? ((ObjectNode) node.path("values")).deepCopy()
                    : mapper.createObjectNode();
            request.values().forEach((k, v) -> mergedValues.set(k, mapper.valueToTree(v)));
            node.set("values", mergedValues);
        }
    }

    private String teacherName(Context context, Long id) {
        return context.teachers().stream().filter(teacher -> teacher.id() == id)
                .map(TeacherRef::name).findFirst()
                .orElseThrow(() -> ApiException.badRequest("教师不存在: " + id));
    }

    private String courseName(Context context, Long id) {
        return context.courses().stream().filter(course -> course.id() == id)
                .map(CourseRef::name).findFirst()
                .orElseThrow(() -> ApiException.badRequest("课程不存在: " + id));
    }

    private String className(Context context, Long id) {
        return context.classes().stream().filter(adminClass -> adminClass.id() == id)
                .map(ClassRef::name).findFirst()
                .orElseThrow(() -> ApiException.badRequest("行政班不存在: " + id));
    }

    private String gradeName(Context context, Long id) {
        return context.grades().stream().filter(grade -> grade.id() == id)
                .map(GradeRef::name).findFirst()
                .orElseThrow(() -> ApiException.badRequest("年级不存在: " + id));
    }

    private TeacherGroupRef findTeacherGroup(Context context, Long id) {
        return context.teacherGroups().stream().filter(group -> group.id() == id)
                .findFirst()
                .orElseThrow(() -> ApiException.badRequest("教师分组不存在: " + id));
    }

    private CourseGroupRef findCourseGroup(Context context, Long id) {
        return context.courseGroups().stream().filter(group -> group.id() == id)
                .findFirst()
                .orElseThrow(() -> ApiException.badRequest("课程分组不存在: " + id));
    }

    private TimeGroupRef findTimeGroup(Context context, Long id) {
        return context.timeGroups().stream().filter(group -> group.id() == id)
                .findFirst()
                .orElseThrow(() -> ApiException.badRequest("时间分组不存在: " + id));
    }

    @Transactional
    public RunDto cancel(Long runId) {
        ConstraintGenerationRun run = requireReadable(runId);
        if (ConstraintGenerationRun.RUNNING.equals(run.getStatus())) {
            runs.cancelRunning(runId, Instant.now());
        }
        return reload(runId);
    }

    /**
     * Cancels the click that is still waiting. The page does not know the numeric id
     * until the synchronous generate call returns, so the browser-generated identity
     * is the only handle it has while the provider is still answering.
     */
    @Transactional
    public RunDto cancelByClientRunId(String clientRunId) {
        AppUser user = users.current();
        ConstraintGenerationRun run = runs
                .findByUserIdAndClientRunId(user.getId(), clientRunId)
                .orElseThrow(() -> ApiException.notFound("生成记录不存在: " + clientRunId));
        if (ConstraintGenerationRun.RUNNING.equals(run.getStatus())) {
            runs.cancelRunning(run.getId(), Instant.now());
        }
        return reload(run.getId());
    }

    @Transactional(readOnly = true)
    public List<RunSummaryDto> list(Long semesterId, boolean all) {
        Long resolved = semesters.require(semesterId).getId();
        AppUser user = users.current();
        if (all && !isAdmin()) {
            throw ApiException.forbidden("只有设置管理员可以查看全局生成记录");
        }
        var page = PageRequest.of(0, MAX_PAGE);
        List<ConstraintGenerationRun> rows = all
                ? runs.findBySemesterIdOrderByStartedAtDesc(resolved, page)
                : runs.findByUserIdAndSemesterIdOrderByStartedAtDesc(
                        user.getId(), resolved, page);
        return rows.stream().map(this::toSummary).toList();
    }

    @Transactional(readOnly = true)
    public RunDetailDto detail(Long runId) {
        ConstraintGenerationRun run = requireReadable(runId);
        return new RunDetailDto(toDto(run), run.getRawResponse(), run.getModelContent(),
                run.getLateResponse(), run.getContextJson());
    }

    // ------------------------------------------------------------------ records

    private ConstraintGenerationRun requireReadable(Long runId) {
        ConstraintGenerationRun run = runs.findById(runId)
                .orElseThrow(() -> ApiException.notFound("生成记录不存在: " + runId));
        AppUser user = users.current();
        if (!isAdmin() && !user.getId().equals(run.getUserId())) {
            throw ApiException.forbidden("不能查看或操作他人的生成记录");
        }
        return run;
    }

    private RunDto reload(Long runId) {
        ConstraintGenerationRun run = runs.findById(runId)
                .orElseThrow(() -> ApiException.notFound("生成记录不存在: " + runId));
        // A run left RUNNING by a process restart is reported as timed out once the
        // grace window has passed, instead of looking alive forever.
        if (ConstraintGenerationRun.RUNNING.equals(run.getStatus())
                && run.getStartedAt() != null
                && Duration.between(run.getStartedAt(), Instant.now()).getSeconds()
                > TASK_TIMEOUT_SECONDS + 60L) {
            transactions.executeWithoutResult(tx ->
                    runs.expireRunning(runId, "生成超时，请重试", Instant.now()));
            run = runs.findById(runId).orElseThrow();
        }
        return toDto(run);
    }

    private RunDto toDto(ConstraintGenerationRun run) {
        return new RunDto(
                run.getId(), run.getClientRunId(), run.getSemesterId(), run.getStatus(),
                run.getInputText(), run.getErrorCode(), run.getErrorMessage(),
                run.getProviderName(), run.getModelName(), run.getInputTokens(),
                run.getOutputTokens(), run.getLatencyMs(), run.getStartedAt(),
                run.getFinishedAt(), proposalsOf(run));
    }

    private List<ConstraintProposalDto> proposalsOf(ConstraintGenerationRun run) {
        if (run.getProposalsJson() == null || !StringUtils.hasText(run.getProposalsJson())) {
            return List.of();
        }
        try {
            return mapper.readValue(run.getProposalsJson(),
                    new TypeReference<List<ConstraintProposalDto>>() {});
        } catch (Exception ex) {
            return List.of();
        }
    }

    private RunSummaryDto toSummary(ConstraintGenerationRun run) {
        return new RunSummaryDto(run.getId(), run.getStatus(), run.getInputText(),
                run.getErrorCode(), run.getErrorMessage(), run.getStartedAt(),
                run.getFinishedAt(), proposalsOf(run).size());
    }

    // ------------------------------------------------------------------ context

    private Context buildContext(Long semesterId) {
        List<TeacherRef> teacherRefs = new ArrayList<>();
        Map<Long, String> teacherNames = new LinkedHashMap<>();
        for (Teacher teacher : teachers.findAllByDeletedAtIsNullAndActiveTrueAndStaffTypeOrderByNameAsc(
                StaffType.TEACHER)) {
            teacherRefs.add(new TeacherRef(teacher.getId(), teacher.getName(), teacher.getSubject()));
            teacherNames.put(teacher.getId(), teacher.getName());
        }
        teacherRefs.sort(Comparator.comparing(TeacherRef::id));

        List<CourseRef> courseRefs = new ArrayList<>();
        Map<Long, String> courseNames = new LinkedHashMap<>();
        for (Course course : courses.findAllByDeletedAtIsNullOrderByNameAsc()) {
            if (!course.isActive()) {
                continue;
            }
            courseRefs.add(new CourseRef(course.getId(), course.getName(), course.getSubject()));
            courseNames.put(course.getId(), course.getName());
        }
        courseRefs.sort(Comparator.comparing(CourseRef::id));

        List<GradeRef> gradeRefs = new ArrayList<>();
        Map<Long, String> gradeNames = new LinkedHashMap<>();
        for (Grade grade : grades.findBySemesterIdAndDeletedAtIsNullOrderBySortOrderAscNameAsc(semesterId)) {
            if (!grade.isActive()) {
                continue;
            }
            gradeRefs.add(new GradeRef(grade.getId(), grade.getName()));
            gradeNames.put(grade.getId(), grade.getName());
        }

        List<ClassRef> classRefs = new ArrayList<>();
        Map<Long, String> classNames = new LinkedHashMap<>();
        for (AdminClass adminClass : adminClasses.findBySemesterIdAndDeletedAtIsNullOrderByGradeIdAscNameAsc(semesterId)) {
            if (!adminClass.isActive()) {
                continue;
            }
            String gradeName = adminClass.getGradeId() == null ? null : gradeNames.get(adminClass.getGradeId());
            classRefs.add(new ClassRef(adminClass.getId(), adminClass.getName(), adminClass.getGradeId(), gradeName));
            classNames.put(adminClass.getId(), adminClass.getName());
        }

        Map<Integer, List<PeriodRef>> periodsByDay = new TreeMap<>();
        Set<String> validSlots = new LinkedHashSet<>();
        for (Period period : periods.findBySemesterIdOrderByDayOfWeekAscPeriodNoAsc(semesterId)) {
            periodsByDay.computeIfAbsent(period.getDayOfWeek(), key -> new ArrayList<>())
                    .add(new PeriodRef(period.getDayOfWeek(), period.getPeriodNo(),
                            period.getLabel(), period.getStartTime(), period.getEndTime()));
            validSlots.add(period.getDayOfWeek() + "-" + period.getPeriodNo());
        }
        periodsByDay.values().forEach(list -> list.sort(Comparator.comparingInt(PeriodRef::periodNo)));

        List<RuleGroup> teacherGroupRows = ruleGroups.findByGroupTypeAndDeletedAtIsNullOrderByNameAsc(RuleGroupType.TEACHER);
        List<RuleGroup> courseGroupRows = ruleGroups.findByGroupTypeAndDeletedAtIsNullOrderByNameAsc(RuleGroupType.COURSE);
        List<RuleGroup> timeGroupRows = ruleGroups.findBySemesterIdAndDeletedAtIsNullOrderByNameAsc(semesterId).stream()
                .filter(g -> g.getGroupType() == RuleGroupType.TIME)
                .toList();
        List<Long> allGroupIds = new ArrayList<>();
        teacherGroupRows.forEach(g -> allGroupIds.add(g.getId()));
        courseGroupRows.forEach(g -> allGroupIds.add(g.getId()));
        timeGroupRows.forEach(g -> allGroupIds.add(g.getId()));
        Map<Long, List<RuleGroupMember>> membersByGroup = new LinkedHashMap<>();
        if (!allGroupIds.isEmpty()) {
            for (RuleGroupMember member : groupMembers.findByGroupIdInOrderByIdAsc(allGroupIds)) {
                membersByGroup.computeIfAbsent(member.getGroupId(), key -> new ArrayList<>()).add(member);
            }
        }

        List<TeacherGroupRef> teacherGroupRefs = new ArrayList<>();
        for (RuleGroup group : teacherGroupRows) {
            List<Long> memberIds = new ArrayList<>();
            List<String> memberNames = new ArrayList<>();
            for (RuleGroupMember m : membersByGroup.getOrDefault(group.getId(), List.of())) {
                if (m.getTeacherId() != null && teacherNames.containsKey(m.getTeacherId())) {
                    memberIds.add(m.getTeacherId());
                    memberNames.add(teacherNames.get(m.getTeacherId()));
                }
            }
            teacherGroupRefs.add(new TeacherGroupRef(group.getId(), group.getName(),
                    memberIds, memberNames, group.isAutoFilled()));
        }

        List<CourseGroupRef> courseGroupRefs = new ArrayList<>();
        for (RuleGroup group : courseGroupRows) {
            List<Long> memberIds = new ArrayList<>();
            List<String> memberNames = new ArrayList<>();
            for (RuleGroupMember m : membersByGroup.getOrDefault(group.getId(), List.of())) {
                if (m.getCourseId() != null && courseNames.containsKey(m.getCourseId())) {
                    memberIds.add(m.getCourseId());
                    memberNames.add(courseNames.get(m.getCourseId()));
                }
            }
            courseGroupRefs.add(new CourseGroupRef(group.getId(), group.getName(), memberIds, memberNames));
        }

        List<TimeGroupRef> timeGroupRefs = new ArrayList<>();
        for (RuleGroup group : timeGroupRows) {
            List<SlotRef> slots = new ArrayList<>();
            for (RuleGroupMember m : membersByGroup.getOrDefault(group.getId(), List.of())) {
                if (m.getDayOfWeek() != null && m.getPeriodNo() != null
                        && validSlots.contains(m.getDayOfWeek() + "-" + m.getPeriodNo())) {
                    slots.add(new SlotRef(m.getDayOfWeek(), m.getPeriodNo()));
                }
            }
            timeGroupRefs.add(new TimeGroupRef(group.getId(), group.getName(), slots, group.isAutoFilled()));
        }

        Set<Long> activeCourseIds = new LinkedHashSet<>();
        Set<ClassCourse> offeredCourses = new LinkedHashSet<>();
        for (Assignment assignment : assignments.findBySemesterIdAndDeletedAtIsNull(semesterId)) {
            if (assignment.getWeeklyLessons() > 0
                    && assignment.getCourseId() != null
                    && assignment.getAdminClassId() != null
                    && courseNames.containsKey(assignment.getCourseId())
                    && classNames.containsKey(assignment.getAdminClassId())) {
                activeCourseIds.add(assignment.getCourseId());
                offeredCourses.add(new ClassCourse(assignment.getAdminClassId(), assignment.getCourseId()));
            }
        }

        List<ExistingRuleRef> existingRules = extractExistingRules(
                semesterId, classNames, gradeNames, courseNames);

        return new Context(teacherRefs, courseRefs, gradeRefs, classRefs, periodsByDay,
                teacherGroupRefs, courseGroupRefs, timeGroupRefs,
                activeCourseIds, offeredCourses, existingRules);
    }

    private List<ExistingRuleRef> extractExistingRules(
            Long semesterId,
            Map<Long, String> classNames,
            Map<Long, String> gradeNames,
            Map<Long, String> courseNames) {
        ConstraintSettings active = constraintConfigs.settings(semesterId);
        List<ExistingRuleRef> refs = new ArrayList<>();
        for (ConstraintType type : List.of(
                ConstraintType.CLASS_UNAVAILABLE,
                ConstraintType.COURSE_FIXED_SLOT,
                ConstraintType.COURSE_UNAVAILABLE)) {
            for (Requirement req : active.requirements(type)) {
                for (Map<String, Object> entry : req.entries()) {
                    Integer day = ConstraintParams.dayOfWeek(entry);
                    Integer periodNo = ConstraintParams.periodNo(entry);
                    if (day == null || periodNo == null) {
                        continue;
                    }
                    Long classId = ConstraintParams.classId(entry);
                    Long gradeId = ConstraintParams.gradeId(entry);
                    Long courseId = ConstraintParams.courseId(entry);
                    Long teacherId = ConstraintParams.teacherId(entry);
                    String activityLabel = ConstraintParams.activityLabel(entry);
                    String summary = summarizeRule(type, req.hard(), classId, gradeId, courseId,
                            day, periodNo, activityLabel, classNames, gradeNames, courseNames);
                    refs.add(new ExistingRuleRef(type, classId, gradeId, courseId, teacherId,
                            day, periodNo, req.hard(), activityLabel, summary));
                }
            }
        }
        for (ConstraintType type : List.of(
                ConstraintType.TEACHER_FREE_HALF_DAYS,
                ConstraintType.TEACHER_FREE_FULL_DAYS,
                ConstraintType.TEACHER_HALF_DAY_CONSECUTIVE)) {
            for (Requirement req : active.requirements(type)) {
                for (Map<String, Object> entry : req.entries()) {
                    Long teacherId = ConstraintParams.teacherId(entry);
                    Long groupId = ConstraintSettings.longValue(entry.get("teacherGroupId"));
                    String target = teacherId != null
                            ? "教师#" + teacherId
                            : groupId != null ? "教师组#" + groupId : "全部教师";
                    String value = switch (type) {
                        case TEACHER_FREE_HALF_DAYS -> "每周至少 "
                                + entry.get("minFreeHalfDays") + " 个半天无课";
                        case TEACHER_FREE_FULL_DAYS -> "每周至少 "
                                + entry.get("minFreeFullDays") + " 天完整无课";
                        default -> "每个半天尽量连堂";
                    };
                    refs.add(new ExistingRuleRef(type, null, null, null, teacherId,
                            0, 0, req.hard(), null,
                            type.getDisplayName() + "：" + target + " " + value
                                    + (req.hard() ? "（必须）" : "（尽量）")));
                }
            }
        }
        return refs;
    }

    private String summarizeRule(
            ConstraintType type,
            boolean hard,
            Long classId,
            Long gradeId,
            Long courseId,
            int day,
            int periodNo,
            String activityLabel,
            Map<Long, String> classNames,
            Map<Long, String> gradeNames,
            Map<Long, String> courseNames) {
        String scope = classId != null
                ? classNames.getOrDefault(classId, "班级#" + classId)
                : (gradeId != null ? gradeNames.getOrDefault(gradeId, "年级#" + gradeId) : "全校");
        String slot = CourseFixedSlotResolver.slotLabel(day, periodNo);
        if (type == ConstraintType.CLASS_UNAVAILABLE) {
            String suffix = StringUtils.hasText(activityLabel) ? "（活动：" + activityLabel + "）" : "";
            return scope + " " + slot + " 不上课" + suffix;
        }
        String course = courseId != null ? courseNames.getOrDefault(courseId, "课程#" + courseId) : "课程";
        String strength = hard ? "必须" : "尽量";
        return scope + " " + course + " " + slot + " " + type.getDisplayName() + "（" + strength + "）";
    }

    /** The model sees names, subjects, groups, timetable times and active courses — never internal ids or PII. */
    private Map<String, Object> contextJson(Context context) {
        Map<String, Object> json = new LinkedHashMap<>();
        json.put("teachers", context.teachers().stream()
                .map(teacher -> Map.of("name", teacher.name(),
                        "subject", teacher.subject() == null ? "" : teacher.subject()))
                .toList());
        json.put("courses", context.courses().stream()
                .map(course -> Map.of("name", course.name(),
                        "subject", course.subject() == null ? "" : course.subject()))
                .toList());
        json.put("grades", context.grades().stream()
                .map(grade -> Map.of("name", grade.name()))
                .toList());
        json.put("classes", context.classes().stream()
                .map(adminClass -> Map.of("name", adminClass.name(),
                        "gradeName", adminClass.gradeName() == null ? "" : adminClass.gradeName()))
                .toList());

        Map<String, List<Map<String, Object>>> timetable = new LinkedHashMap<>();
        context.periodsByDay().forEach((day, dayPeriods) -> {
            List<Map<String, Object>> items = new ArrayList<>(dayPeriods.size());
            for (PeriodRef p : dayPeriods) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("periodNo", p.periodNo());
                item.put("label", p.label() == null ? "" : p.label());
                item.put("startTime", p.startTime() == null ? "" : TIME_FORMAT.format(p.startTime()));
                item.put("endTime", p.endTime() == null ? "" : TIME_FORMAT.format(p.endTime()));
                items.add(item);
            }
            timetable.put(String.valueOf(day), items);
        });
        json.put("timetable", timetable);

        Map<String, Object> groups = new LinkedHashMap<>();
        groups.put("teacherGroups", context.teacherGroups().stream()
                .map(g -> Map.of("name", g.name(), "members", g.memberNames(), "autoFilled", g.autoFilled()))
                .toList());
        groups.put("courseGroups", context.courseGroups().stream()
                .map(g -> Map.of("name", g.name(), "members", g.memberNames()))
                .toList());
        groups.put("timeGroups", context.timeGroups().stream()
                .map(g -> Map.of("name", g.name(),
                        "slots", g.slots().stream()
                                .map(s -> Map.of("dayOfWeek", s.dayOfWeek(), "periodNo", s.periodNo()))
                                .toList(),
                        "autoFilled", g.autoFilled()))
                .toList());
        json.put("ruleGroups", groups);
        json.put("activeCourseNames", context.activeCourseNames());
        json.put("existingConstraintsSummary", context.existingConstraintsSummary());
        return json;
    }

    // ------------------------------------------------------------------ identity

    private boolean isAdmin() {
        return users.hasPermission(Permissions.SETTINGS_MANAGE);
    }

    private long elapsedMs(long startedNanos) {
        return Duration.ofNanos(System.nanoTime() - startedNanos).toMillis();
    }

    private String toJson(Object value) {
        try {
            return mapper.writeValueAsString(value);
        } catch (Exception ex) {
            throw new IllegalStateException("序列化生成记录失败", ex);
        }
    }
}
