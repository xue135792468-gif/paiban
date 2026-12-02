package com.paiban.integration.org;

import com.paiban.foundation.domain.AdminClass;
import com.paiban.foundation.domain.AdminClassRepository;
import com.paiban.foundation.domain.Grade;
import com.paiban.foundation.domain.GradeRepository;
import com.paiban.foundation.domain.Teacher;
import com.paiban.foundation.domain.TeacherRepository;
import com.paiban.integration.domain.DingHomeSchoolClassRoster;
import com.paiban.integration.domain.DingHomeSchoolDept;
import com.paiban.integration.domain.HomeSchoolDeptType;
import com.paiban.integration.org.HomeSchoolSyncPreview.ClassPreview;
import com.paiban.integration.org.HomeSchoolSyncPreview.GradePreview;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * 家校通讯录的纯规划器：只读本地匹配、产出 CREATE / UPDATE / UNCHANGED 分类，不写任何表。
 *
 * <p>树形归属以真实父子关系为准：{@code GRADE} 节点的整个子树里的 {@code CLASS} 归入该年级，
 * {@code CAMPUS}/{@code PERIOD}/{@code OTHER} 只当容器递归。没有挂到任何年级下的班级进入
 * 「未分年级」虚拟分组并强制不可导入，避免确认时写入没有年级外键的行政班。
 *
 * <p>匹配顺序与同步语义一致：先按 {@code (semesterId, dingtalkDeptId)}，再按
 * {@code (semesterId, name)}；软删除行不参与匹配。新建年级下的班级一律 CREATE，不会
 * 因为本地别处存在同名班级而被误认成更新。
 */
@Component
public class HomeSchoolSyncPlanner {

    public static final String WARNING_HEAD_TEACHER_NOT_FOUND = "HEAD_TEACHER_NOT_FOUND";
    public static final String WARNING_GRADE_NOT_FOUND = "GRADE_NOT_FOUND";
    public static final String WARNING_ROSTER_UNAVAILABLE = "ROSTER_UNAVAILABLE";
    public static final String WARNING_NAME_MISSING = "NAME_MISSING";

    public static final String MESSAGE_HEAD_TEACHER_NOT_FOUND = "班主任尚未导入本地教师库，确认后将暂空班主任";
    public static final String MESSAGE_GRADE_NOT_FOUND = "未找到所属年级，无法导入；请先在钉钉家校通讯录中把班级挂到年级下";
    public static final String MESSAGE_ROSTER_UNAVAILABLE = "未读取到班级花名册，学生人数按 0、班主任按空处理";
    public static final String MESSAGE_NAME_MISSING = "名称为空，无法导入；请先在钉钉家校通讯录中补全年级或班级名称";

    private static final String UNGRADED_NAME = "未分年级";

    private final GradeRepository grades;
    private final AdminClassRepository classes;
    private final TeacherRepository teachers;

    public HomeSchoolSyncPlanner(
            GradeRepository grades, AdminClassRepository classes, TeacherRepository teachers) {
        this.grades = grades;
        this.classes = classes;
        this.teachers = teachers;
    }

    public HomeSchoolSyncPreview plan(
            Long semesterId,
            List<DingHomeSchoolDept> departments,
            Map<Long, DingHomeSchoolClassRoster> rosters) {
        if (semesterId == null) {
            return HomeSchoolSyncPreview.failed("semesterId 不能为空");
        }
        List<DingHomeSchoolDept> nodes = departments == null ? List.of() : departments;
        Map<Long, DingHomeSchoolDept> byId = new LinkedHashMap<>();
        for (DingHomeSchoolDept node : nodes) {
            if (node != null) {
                byId.putIfAbsent(node.deptId(), node);
            }
        }
        Map<Long, List<DingHomeSchoolDept>> children = new HashMap<>();
        List<DingHomeSchoolDept> roots = new ArrayList<>();
        for (DingHomeSchoolDept node : byId.values()) {
            Long parent = node.parentDeptId();
            if (parent == null || !byId.containsKey(parent)) {
                roots.add(node);
            } else {
                children.computeIfAbsent(parent, ignored -> new ArrayList<>()).add(node);
            }
        }

        WalkContext context = new WalkContext(
                semesterId, rosters == null ? Map.of() : rosters, children);
        for (DingHomeSchoolDept root : roots) {
            walk(root, null, context);
        }
        // 防御性：纯环（每个节点都有父节点、但没有根）也要能被遍历到一次，而不是悄悄丢节点。
        for (DingHomeSchoolDept node : byId.values()) {
            if (!context.visited.contains(node.deptId())) {
                walk(node, null, context);
            }
        }
        List<GradePreview> previews = new ArrayList<>();
        for (GradeBuilder builder : context.gradeBuilders) {
            previews.add(builder.build());
        }
        if (!context.ungradedClasses.isEmpty()) {
            previews.add(new GradePreview(
                    null,
                    UNGRADED_NAME,
                    "SKIP",
                    previews.size(),
                    false,
                    null,
                    context.ungradedClasses));
        }
        return new HomeSchoolSyncPreview(
                true,
                null,
                context.gradesScanned,
                context.classesScanned,
                0,
                previews,
                List.copyOf(context.warnings));
    }

    private void walk(DingHomeSchoolDept node, GradeBuilder grade, WalkContext context) {
        if (node == null || !context.visited.add(node.deptId())) {
            return;
        }
        if (node.deptType() == HomeSchoolDeptType.GRADE) {
            GradeBuilder current = planGrade(node, context);
            context.gradeBuilders.add(current);
            context.gradesScanned++;
            for (DingHomeSchoolDept child : context.childrenOf(node.deptId())) {
                walk(child, current, context);
            }
            return;
        }
        if (node.deptType() == HomeSchoolDeptType.CLASS) {
            ClassPreview preview = planClass(node, grade, context);
            context.classesScanned++;
            if (grade == null) {
                context.ungradedClasses.add(preview);
            } else {
                grade.classes.add(preview);
            }
            return;
        }
        for (DingHomeSchoolDept child : context.childrenOf(node.deptId())) {
            walk(child, grade, context);
        }
    }

    private GradeBuilder planGrade(DingHomeSchoolDept node, WalkContext context) {
        String name = node.name() == null ? "" : node.name();
        int sortOrder = context.gradeOrder++;
        if (!StringUtils.hasText(name)) {
            context.warnings.add(WARNING_NAME_MISSING);
            return new GradeBuilder(node.deptId(), name, "SKIP", sortOrder, false, null);
        }
        Grade local = matchGrade(context.semesterId, name, node.deptId());
        String action;
        if (local == null) {
            action = "CREATE";
        } else if (!Objects.equals(local.getName(), name)
                || !Objects.equals(local.getDingtalkDeptId(), node.deptId())) {
            action = "UPDATE";
        } else {
            action = "UNCHANGED";
        }
        return new GradeBuilder(
                node.deptId(),
                name,
                action,
                sortOrder,
                true,
                local == null ? null : local.getId());
    }

    private ClassPreview planClass(DingHomeSchoolDept node, GradeBuilder grade, WalkContext context) {
        DingHomeSchoolClassRoster roster = context.rosters.get(node.deptId());
        int studentCount = roster == null ? 0 : roster.studentCount();
        String headTeacherUserId = firstNonBlank(roster == null ? List.of() : roster.headTeacherUserIds());
        Teacher headTeacher = findHeadTeacher(headTeacherUserId);
        String name = node.name() == null ? "" : node.name();
        String warning = null;
        String warningMessage = null;
        if (!StringUtils.hasText(name)) {
            warning = WARNING_NAME_MISSING;
            warningMessage = MESSAGE_NAME_MISSING;
        } else if (grade == null) {
            warning = WARNING_GRADE_NOT_FOUND;
            warningMessage = MESSAGE_GRADE_NOT_FOUND;
        } else if (roster == null) {
            warning = WARNING_ROSTER_UNAVAILABLE;
            warningMessage = MESSAGE_ROSTER_UNAVAILABLE;
        } else if (headTeacher == null) {
            warning = WARNING_HEAD_TEACHER_NOT_FOUND;
            warningMessage = MESSAGE_HEAD_TEACHER_NOT_FOUND;
        }
        if (warning != null) {
            context.warnings.add(warning);
        }

        // 新建年级下也要继续按 dingtalkDeptId → name 匹配本地班级：同名班更新所属年级，
        // 不能误判 CREATE 而撞 (semester_id, name) 唯一键。
        LocalClassMatch local = grade == null ? null : matchClass(context.semesterId, node);
        String action = classAction(local, node, grade, studentCount, headTeacher);
        return new ClassPreview(
                node.deptId(),
                name,
                action,
                studentCount,
                headTeacherUserId,
                headTeacher == null ? null : headTeacher.getId(),
                headTeacher == null ? null : headTeacher.getName(),
                warning,
                warningMessage,
                local == null ? null : local.record().getId());
    }

    private String classAction(
            LocalClassMatch local, DingHomeSchoolDept node, GradeBuilder grade,
            int studentCount, Teacher headTeacher) {
        if (!StringUtils.hasText(node.name())) {
            return "SKIP";
        }
        if (grade == null) {
            return "SKIP";
        }
        if (local == null) {
            return "CREATE";
        }
        AdminClass existing = local.record();
        Long headTeacherId = headTeacher == null ? null : headTeacher.getId();
        boolean changed = !Objects.equals(existing.getName(), node.name())
                || !Objects.equals(existing.getGradeId(), grade.existingGradeId)
                || existing.getStudentCount() != studentCount
                || !Objects.equals(existing.getHeadTeacherId(), headTeacherId)
                || !Objects.equals(existing.getDingtalkDeptId(), node.deptId());
        return changed ? "UPDATE" : "UNCHANGED";
    }

    private Grade matchGrade(Long semesterId, String name, long deptId) {
        Optional<Grade> byDept = grades.findBySemesterIdAndDingtalkDeptId(semesterId, deptId);
        if (byDept.isPresent() && byDept.get().getDeletedAt() == null) {
            return byDept.get();
        }
        if (!StringUtils.hasText(name)) {
            return null;
        }
        return grades.findBySemesterIdAndName(semesterId, name)
                .filter(grade -> grade.getDeletedAt() == null)
                .orElse(null);
    }

    private LocalClassMatch matchClass(Long semesterId, DingHomeSchoolDept node) {
        Optional<AdminClass> byDept = classes.findBySemesterIdAndDingtalkDeptId(semesterId, node.deptId());
        if (byDept.isPresent() && byDept.get().getDeletedAt() == null) {
            return new LocalClassMatch(byDept.get());
        }
        if (!StringUtils.hasText(node.name())) {
            return null;
        }
        return classes.findBySemesterIdAndName(semesterId, node.name())
                .filter(adminClass -> adminClass.getDeletedAt() == null)
                .map(LocalClassMatch::new)
                .orElse(null);
    }

    private Teacher findHeadTeacher(String userId) {
        if (!StringUtils.hasText(userId)) {
            return null;
        }
        return teachers.findByDingtalkUserId(userId)
                .filter(teacher -> teacher.getDeletedAt() == null)
                .orElse(null);
    }

    private static String firstNonBlank(List<String> values) {
        for (String value : values) {
            if (StringUtils.hasText(value)) {
                return value;
            }
        }
        return null;
    }

    private record LocalClassMatch(AdminClass record) {}

    private static final class GradeBuilder {

        private final Long gradeDeptId;
        private final String gradeName;
        private final String gradeAction;
        private final int sortOrder;
        private final boolean importable;
        private final Long existingGradeId;
        private final List<ClassPreview> classes = new ArrayList<>();

        private GradeBuilder(
                Long gradeDeptId,
                String gradeName,
                String gradeAction,
                int sortOrder,
                boolean importable,
                Long existingGradeId) {
            this.gradeDeptId = gradeDeptId;
            this.gradeName = gradeName;
            this.gradeAction = gradeAction;
            this.sortOrder = sortOrder;
            this.importable = importable;
            this.existingGradeId = existingGradeId;
        }

        private GradePreview build() {
            return new GradePreview(
                    gradeDeptId, gradeName, gradeAction, sortOrder, importable, existingGradeId, classes);
        }
    }

    private static final class WalkContext {

        private final Long semesterId;
        private final Map<Long, DingHomeSchoolClassRoster> rosters;
        private final Map<Long, List<DingHomeSchoolDept>> children;
        private final Set<Long> visited = new LinkedHashSet<>();
        private final List<GradeBuilder> gradeBuilders = new ArrayList<>();
        private final List<ClassPreview> ungradedClasses = new ArrayList<>();
        private final Set<String> warnings = new LinkedHashSet<>();
        private int gradesScanned;
        private int classesScanned;
        private int gradeOrder;

        private WalkContext(
                Long semesterId,
                Map<Long, DingHomeSchoolClassRoster> rosters,
                Map<Long, List<DingHomeSchoolDept>> children) {
            this.semesterId = semesterId;
            this.rosters = rosters;
            this.children = children;
        }

        private List<DingHomeSchoolDept> childrenOf(long deptId) {
            return children.getOrDefault(deptId, List.of());
        }
    }
}
