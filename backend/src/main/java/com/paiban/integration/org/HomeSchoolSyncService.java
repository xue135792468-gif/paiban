package com.paiban.integration.org;

import com.paiban.common.event.HomeroomChangedEvent;
import com.paiban.common.event.SchoolDataWriteLock;
import com.paiban.common.settings.SettingsService;
import com.paiban.common.web.ApiException;
import com.paiban.foundation.domain.AdminClass;
import com.paiban.foundation.domain.AdminClassRepository;
import com.paiban.foundation.domain.Grade;
import com.paiban.foundation.domain.GradeRepository;
import com.paiban.foundation.domain.SemesterRepository;
import com.paiban.foundation.domain.TeachingClass;
import com.paiban.foundation.domain.TeachingClassRepository;
import com.paiban.foundation.service.FoundationService;
import com.paiban.identity.service.UserService;
import com.paiban.integration.dingtalk.DingTalkApiException;
import com.paiban.integration.dingtalk.DingTalkClient;
import com.paiban.integration.domain.DingHomeSchoolClassRoster;
import com.paiban.integration.domain.DingHomeSchoolDept;
import com.paiban.integration.domain.HomeSchoolDeptType;
import com.paiban.integration.org.HomeSchoolSyncPreview.ClassPreview;
import com.paiban.integration.org.HomeSchoolSyncPreview.GradePreview;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.StringUtils;

/**
 * 家校通讯录同步：只读预演 + 显式确认落库。
 *
 * <p>钉钉网络读取一律在事务外；确认时重新拉取目录并在单事务里持有
 * {@link SchoolDataWriteLock} 写入。只有被勾选的班级及其所属年级会被处理，
 * 未出现在本次目录里的本地年级/行政班/教学班永远不删除。
 *
 * <p>本次确认有任何年级/班级新增或更新时发布一次 {@link HomeroomChangedEvent}，
 * 由 {@code HomeroomGroupSync} 复用 ADR-0038 的自动分组机制；年级改名也会刷新
 * 「{年级名}班主任」分组。
 */
@Service
public class HomeSchoolSyncService {

    private static final Logger log = LoggerFactory.getLogger(HomeSchoolSyncService.class);

    /** 防御异常租户数据：家校部门树正常不会超过这些上限。 */
    private static final int MAX_DEPARTMENTS = 5_000;
    private static final int MAX_DEPTH = 10;

    private final SettingsService settings;
    private final DingTalkClient client;
    private final SemesterRepository semesters;
    private final GradeRepository grades;
    private final AdminClassRepository classes;
    private final TeachingClassRepository teachingClasses;
    private final SchoolDataWriteLock schoolDataLock;
    private final FoundationService foundation;
    private final UserService users;
    private final HomeSchoolSyncPlanner planner;
    private final ApplicationEventPublisher events;
    private final TransactionTemplate transactionTemplate;

    public HomeSchoolSyncService(
            SettingsService settings,
            DingTalkClient client,
            SemesterRepository semesters,
            GradeRepository grades,
            AdminClassRepository classes,
            TeachingClassRepository teachingClasses,
            SchoolDataWriteLock schoolDataLock,
            FoundationService foundation,
            UserService users,
            HomeSchoolSyncPlanner planner,
            ApplicationEventPublisher events,
            PlatformTransactionManager transactionManager) {
        this.settings = settings;
        this.client = client;
        this.semesters = semesters;
        this.grades = grades;
        this.classes = classes;
        this.teachingClasses = teachingClasses;
        this.schoolDataLock = schoolDataLock;
        this.foundation = foundation;
        this.users = users;
        this.planner = planner;
        this.events = events;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    /** 严格只读：拉取、分类、返回预览；不写业务表，也不写审计。 */
    public HomeSchoolSyncPreview preview(Long semesterId) {
        long startedAt = System.nanoTime();
        requireSemester(semesterId);
        if (!settings.dingtalkEnabled()) {
            return HomeSchoolSyncPreview.failed("钉钉集成未启用");
        }
        try {
            DirectorySnapshot directory = loadDirectory();
            HomeSchoolSyncPreview plan = planner.plan(
                    semesterId, directory.departments(), directory.rosters());
            long elapsed = elapsedMs(startedAt);
            return new HomeSchoolSyncPreview(
                    true,
                    previewMessage(plan, elapsed),
                    plan.gradesScanned(),
                    plan.classesScanned(),
                    elapsed,
                    plan.grades(),
                    plan.warnings());
        } catch (DingTalkApiException ex) {
            String message = fetchFailureMessage(ex);
            log.warn("家校通讯录预演失败：耗时 {} ms，{}", elapsedMs(startedAt), message);
            return HomeSchoolSyncPreview.failed(message);
        } catch (RuntimeException ex) {
            log.warn("家校通讯录预演异常：耗时 {} ms", elapsedMs(startedAt), ex);
            return HomeSchoolSyncPreview.failed("拉取钉钉家校通讯录失败，请稍后重试");
        }
    }

    /** 按勾选集合幂等写入；只处理勾选班级及其所属年级，绝不删除本地已有数据。 */
    public HomeSchoolSyncResult confirm(Long semesterId, List<Long> selectedClassDeptIds) {
        long startedAt = System.nanoTime();
        requireSemester(semesterId);
        if (!settings.dingtalkEnabled()) {
            return HomeSchoolSyncResult.failed("钉钉集成未启用", elapsedMs(startedAt));
        }
        if (selectedClassDeptIds == null || selectedClassDeptIds.isEmpty()) {
            throw ApiException.badRequest("请至少选择一个班级");
        }
        Set<Long> selected = new LinkedHashSet<>(selectedClassDeptIds);
        if (selected.contains(null)) {
            throw ApiException.badRequest("请至少选择一个班级");
        }

        HomeSchoolSyncPreview plan;
        try {
            DirectorySnapshot directory = loadDirectory();
            plan = planner.plan(semesterId, directory.departments(), directory.rosters());
        } catch (DingTalkApiException ex) {
            String message = fetchFailureMessage(ex);
            log.warn("家校通讯录同步失败：耗时 {} ms，{}", elapsedMs(startedAt), message);
            return HomeSchoolSyncResult.failed(message, elapsedMs(startedAt));
        } catch (RuntimeException ex) {
            log.warn("家校通讯录同步异常：耗时 {} ms", elapsedMs(startedAt), ex);
            return HomeSchoolSyncResult.failed("拉取钉钉家校通讯录失败，请稍后重试", elapsedMs(startedAt));
        }

        validateSelection(plan, selected);
        HomeSchoolSyncResult result = transactionTemplate.execute(
                status -> apply(semesterId, plan, selected, startedAt));
        return result == null ? HomeSchoolSyncResult.failed("同步未执行", elapsedMs(startedAt)) : result;
    }

    private void validateSelection(HomeSchoolSyncPreview plan, Set<Long> selected) {
        Set<Long> importable = new LinkedHashSet<>();
        for (GradePreview grade : plan.grades()) {
            if (!grade.importable()) {
                continue;
            }
            for (ClassPreview previewClass : grade.classes()) {
                importable.add(previewClass.classDeptId());
            }
        }
        for (Long classDeptId : selected) {
            if (!importable.contains(classDeptId)) {
                throw ApiException.badRequest("所选班级不在本次家校目录中");
            }
        }
    }

    /** 调用方持有事务与学校写锁；所有网络读取已经在事务外完成。 */
    private HomeSchoolSyncResult apply(
            Long semesterId, HomeSchoolSyncPreview plan, Set<Long> selected, long startedAt) {
        schoolDataLock.acquire();
        int gradesCreated = 0;
        int gradesUpdated = 0;
        int classesCreated = 0;
        int classesUpdated = 0;
        int skipped = 0;

        for (GradePreview gradePreview : plan.grades()) {
            if (!gradePreview.importable()) {
                continue;
            }
            List<ClassPreview> selectedClasses = gradePreview.classes().stream()
                    .filter(previewClass -> selected.contains(previewClass.classDeptId()))
                    .toList();
            if (selectedClasses.isEmpty()) {
                continue;
            }
            if (!StringUtils.hasText(gradePreview.gradeName())) {
                skipped += selectedClasses.size();
                continue;
            }
            Grade grade = upsertGrade(semesterId, gradePreview);
            if ("CREATE".equals(gradePreview.gradeAction())) {
                gradesCreated++;
            } else if ("UPDATE".equals(gradePreview.gradeAction())) {
                gradesUpdated++;
            }
            for (ClassPreview previewClass : selectedClasses) {
                if (!StringUtils.hasText(previewClass.className())) {
                    skipped++;
                    continue;
                }
                ClassWrite write = upsertClass(semesterId, grade, previewClass);
                if (write.created()) {
                    classesCreated++;
                } else if (write.updated()) {
                    classesUpdated++;
                }
            }
        }

        int totalSelected = selected.size();
        skipped += Math.max(0, plan.classesScanned() - totalSelected);
        // 年级改名虽不改变班级外键，也会改变「{年级名}班主任」分组名，必须一并刷新。
        if (gradesCreated + gradesUpdated + classesCreated + classesUpdated > 0) {
            events.publishEvent(new HomeroomChangedEvent());
        }
        String detail = "家校通讯录同步（学期 " + semesterId + "）：年级新增 " + gradesCreated
                + "，年级更新 " + gradesUpdated + "，班级新增 " + classesCreated
                + "，班级更新 " + classesUpdated + "，跳过 " + skipped;
        foundation.audit(
                users.current().getUsername(),
                "DINGTALK_HOME_SCHOOL_SYNC",
                "admin_class",
                detail,
                gradesCreated + gradesUpdated + classesCreated + classesUpdated,
                0);
        long elapsed = elapsedMs(startedAt);
        String message = "同步完成：年级新增 " + gradesCreated + " / 更新 " + gradesUpdated
                + "，班级新增 " + classesCreated + " / 更新 " + classesUpdated
                + "，跳过 " + skipped + "，耗时 " + elapsed + " ms";
        log.info("家校通讯录同步完成：{}", message);
        return new HomeSchoolSyncResult(
                true, message, gradesCreated, gradesUpdated, classesCreated, classesUpdated, skipped, elapsed);
    }

    private Grade upsertGrade(Long semesterId, GradePreview preview) {
        if (preview.existingGradeId() == null) {
            ensureNoRecycledGradeName(semesterId, preview.gradeName());
        }
        Grade grade;
        if (preview.existingGradeId() == null) {
            grade = new Grade();
            grade.setSemesterId(semesterId);
        } else {
            grade = grades.findById(preview.existingGradeId())
                    .filter(row -> row.getDeletedAt() == null)
                    .orElseThrow(() -> ApiException.conflict("年级已在预演后变化，请重新预演"));
            if (rowDeptConflict(grade.getDingtalkDeptId(), preview.gradeDeptId())) {
                throw ApiException.conflict("年级已绑定其他钉钉部门，请先确认");
            }
        }
        grade.setName(preview.gradeName());
        if (preview.existingGradeId() == null) {
            // 远端遍历序只是新建年级的初始值；已有年级保留管理员本地排序。
            grade.setSortOrder(preview.sortOrder());
        }
        grade.setDingtalkDeptId(preview.gradeDeptId());
        return grades.save(grade);
    }

    private ClassWrite upsertClass(Long semesterId, Grade grade, ClassPreview preview) {
        if (preview.existingClassId() == null) {
            ensureNoRecycledClassName(semesterId, preview.className());
        }
        AdminClass adminClass;
        boolean created = false;
        boolean updated = "UPDATE".equals(preview.classAction());
        if (preview.existingClassId() == null) {
            adminClass = new AdminClass();
            adminClass.setSemesterId(semesterId);
            created = true;
        } else {
            adminClass = classes.findById(preview.existingClassId())
                    .filter(row -> row.getDeletedAt() == null)
                    .orElseThrow(() -> ApiException.conflict("班级已在预演后变化，请重新预演"));
            if (rowDeptConflict(adminClass.getDingtalkDeptId(), preview.classDeptId())) {
                throw ApiException.conflict("班级已绑定其他钉钉部门，请先确认");
            }
        }

        adminClass.setGradeId(grade.getId());
        adminClass.setName(preview.className());
        adminClass.setHeadTeacherId(preview.headTeacherId());
        adminClass.setStudentCount(preview.studentCount());
        adminClass.setDingtalkDeptId(preview.classDeptId());
        if (created) {
            // 已有班级的启用/停用是本地管理动作，同步不得把它重新打开。
            adminClass.setActive(true);
        }
        AdminClass saved = classes.save(adminClass);

        TeachingClass teachingClass = teachingClasses.findByAdminClassId(saved.getId()).orElse(null);
        if (teachingClass == null) {
            teachingClass = new TeachingClass();
            teachingClass.setSemesterId(semesterId);
            teachingClass.setAdminClassId(saved.getId());
            teachingClass.setName(saved.getName());
            teachingClasses.save(teachingClass);
        } else if (!Objects.equals(teachingClass.getName(), saved.getName())) {
            teachingClass.setName(saved.getName());
        }
        return new ClassWrite(created, updated);
    }

    /**
     * 唯一键 {@code (semester_id, name)} 不区分软删除；若回收站里已有同名行，
     * 直接新建会撞唯一键变成 500，这里提前给出可操作的冲突提示。
     */
    private void ensureNoRecycledGradeName(Long semesterId, String name) {
        grades.findBySemesterIdAndName(semesterId, name)
                .filter(row -> row.getDeletedAt() != null)
                .ifPresent(row -> {
                    throw ApiException.conflict("同名年级在回收站中，请先恢复或彻底删除后再同步");
                });
    }

    private void ensureNoRecycledClassName(Long semesterId, String name) {
        classes.findBySemesterIdAndName(semesterId, name)
                .filter(row -> row.getDeletedAt() != null)
                .ifPresent(row -> {
                    throw ApiException.conflict("同名班级在回收站中，请先恢复或彻底删除后再同步");
                });
    }

    private boolean rowDeptConflict(Long existingDeptId, Long remoteDeptId) {
        return existingDeptId != null && !Objects.equals(existingDeptId, remoteDeptId);
    }

    private void requireSemester(Long semesterId) {
        if (semesterId == null) {
            throw ApiException.badRequest("semesterId 不能为空");
        }
        semesters.findById(semesterId)
                .filter(row -> row.getDeletedAt() == null)
                .orElseThrow(() -> ApiException.badRequest("学期不存在: " + semesterId));
    }

    private DirectorySnapshot loadDirectory() {
        Map<Long, DingHomeSchoolDept> byId = new LinkedHashMap<>();
        Deque<NodeDepth> queue = new ArrayDeque<>();
        for (DingHomeSchoolDept root : safeList(client.listHomeSchoolDepartments(null))) {
            queue.add(new NodeDepth(root, 0));
        }
        while (!queue.isEmpty()) {
            NodeDepth current = queue.poll();
            DingHomeSchoolDept node = current.node();
            if (node == null || byId.containsKey(node.deptId())) {
                continue;
            }
            if (current.depth() > MAX_DEPTH) {
                throw new DingTalkApiException("读取家校通讯录部门", -1, 0, "部门层级超过上限，疑似数据异常");
            }
            if (byId.size() >= MAX_DEPARTMENTS) {
                throw new DingTalkApiException("读取家校通讯录部门", -1, 0, "部门数量超过上限，疑似数据异常");
            }
            byId.put(node.deptId(), node);
            if (node.deptType() == HomeSchoolDeptType.CLASS) {
                // 班级是叶子节点；不再向钉钉请求「班级下的子部门」。
                continue;
            }
            for (DingHomeSchoolDept child : safeList(client.listHomeSchoolDepartments(node.deptId()))) {
                if (child != null && !byId.containsKey(child.deptId())) {
                    queue.add(new NodeDepth(child, current.depth() + 1));
                }
            }
        }
        Map<Long, DingHomeSchoolClassRoster> rosters = new LinkedHashMap<>();
        List<DingHomeSchoolDept> departments = new ArrayList<>(byId.values());
        for (DingHomeSchoolDept department : departments) {
            if (department.deptType() == HomeSchoolDeptType.CLASS) {
                rosters.put(department.deptId(), client.getHomeSchoolClassRoster(department.deptId()));
            }
        }
        return new DirectorySnapshot(departments, rosters);
    }

    private static List<DingHomeSchoolDept> safeList(List<DingHomeSchoolDept> value) {
        return value == null ? List.of() : value;
    }

    private String previewMessage(HomeSchoolSyncPreview plan, long elapsed) {
        long gradeCreate = plan.grades().stream()
                .filter(grade -> "CREATE".equals(grade.gradeAction())).count();
        long gradeUpdate = plan.grades().stream()
                .filter(grade -> "UPDATE".equals(grade.gradeAction())).count();
        long classCreate = plan.grades().stream()
                .flatMap(grade -> grade.classes().stream())
                .filter(previewClass -> "CREATE".equals(previewClass.classAction())).count();
        long classUpdate = plan.grades().stream()
                .flatMap(grade -> grade.classes().stream())
                .filter(previewClass -> "UPDATE".equals(previewClass.classAction())).count();
        return "预演完成：扫描 " + plan.gradesScanned() + " 个年级 / " + plan.classesScanned()
                + " 个班级，耗时 " + elapsed + " ms；新增年级 " + gradeCreate + "，更新年级 " + gradeUpdate
                + "，新增班级 " + classCreate + "，更新班级 " + classUpdate;
    }

    private String fetchFailureMessage(DingTalkApiException ex) {
        if (ex.isHomeSchoolPermissionDenied()) {
            return DingTalkApiException.HOME_SCHOOL_PERMISSION_GUIDANCE;
        }
        return "拉取钉钉家校通讯录失败: " + DingTalkApiException.redact(ex.getMessage());
    }

    private long elapsedMs(long startedAt) {
        return (System.nanoTime() - startedAt) / 1_000_000;
    }

    private record NodeDepth(DingHomeSchoolDept node, int depth) {}

    private record DirectorySnapshot(
            List<DingHomeSchoolDept> departments,
            Map<Long, DingHomeSchoolClassRoster> rosters) {}

    private record ClassWrite(boolean created, boolean updated) {}
}
