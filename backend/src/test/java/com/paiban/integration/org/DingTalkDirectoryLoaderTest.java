package com.paiban.integration.org;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.paiban.integration.dingtalk.DingTalkApiException;
import com.paiban.integration.dingtalk.DingTalkClient;
import com.paiban.integration.dingtalk.DingUserPage;
import com.paiban.integration.dingtalk.FakeDingTalkClient;
import com.paiban.integration.domain.DingDepartment;
import com.paiban.integration.domain.DingUser;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

/** The traversal is pure logic: a fake client, no Spring, no network. */
class DingTalkDirectoryLoaderTest {

    private final FakeDingTalkClient client = new FakeDingTalkClient();
    private final DingTalkDirectoryLoader loader = new DingTalkDirectoryLoader(client);

    @Test
    void walksTheWholeDepartmentTreeDepthFirst() {
        client.clearDirectory();
        client.addDepartment(2, "全校教职工", 1)
                .addDepartment(3, "高一年级", 2)
                .addDepartment(4, "高二年级", 2)
                .addDepartment(5, "食堂", 1);
        client.addUser(3, new DingUser("u-1", "王老师", "13800000001", null, "EMP101"));
        client.addUser(4, new DingUser("u-2", "赵老师", "13800000002", null, "EMP102"));
        client.addUser(5, new DingUser("u-3", "厨师甲", null, null, null));
        client.addUser(1, new DingUser("u-root", "校长", "13800000000", null, "EMP100"));

        DingTalkDirectory directory = loader.load();

        assertThat(directory.users()).extracting(DingUser::userId)
                .containsExactly("u-root", "u-1", "u-2", "u-3");
        assertThat(directory.departmentsScanned()).isEqualTo(5);
        assertThat(directory.usersScanned()).isEqualTo(4);
        assertThat(directory.skippedDepartments()).isZero();
        assertThat(directory.failedDepartments()).isZero();
    }

    @Test
    void importsAUserWhoAppearsInSeveralDepartmentsOnlyOnce() {
        client.clearDirectory();
        client.addDepartment(2, "全校教职工", 1).addDepartment(3, "高一年级", 2);
        client.addUser(2, new DingUser("u-1", "王老师", "13800000001", null, "EMP101"));
        client.addUser(3, new DingUser("u-1", "王老师", "13800000001", null, "EMP101"));

        DingTalkDirectory directory = loader.load();

        assertThat(directory.users()).hasSize(1);
        DingUser user = directory.users().get(0);
        assertThat(user.departmentNames()).containsExactly("全校教职工", "高一年级");
        assertThat(user.jobNumber()).isEqualTo("EMP101");
    }

    @Test
    void keepsTheFirstNonBlankTitleWhileMergingDuplicates() {
        client.clearDirectory();
        client.addDepartment(2, "全校教职工", 1).addDepartment(3, "高一年级", 2);
        client.addUser(2, new DingUser(
                "u-1", "王老师", "13800000001", null, "EMP101", "教务主任", true, List.of(), List.of()));
        client.addUser(3, new DingUser(
                "u-1", "王老师", "13800000001", null, "EMP101", null, true, List.of(), List.of()));

        DingUser user = loader.load().users().get(0);

        assertThat(user.title()).isEqualTo("教务主任");
    }

    @Test
    void recordsDepartmentIdsAlongsideNamesAndDeduplicatesRefsById() {
        client.clearDirectory();
        client.addDepartment(2, "全校教职工", 1).addDepartment(3, "高一年级", 2);
        client.addUser(2, new DingUser("u-1", "王老师", "13800000001", null, "EMP101"));
        client.addUser(3, new DingUser("u-1", "王老师", "13800000001", null, "EMP101"));
        // Same department id reached twice must not duplicate its ref.
        client.addUser(2, new DingUser("u-1", "王老师", "13800000001", null, "EMP101"));

        DingUser user = loader.load().users().get(0);

        assertThat(user.departmentNames()).containsExactly("全校教职工", "高一年级");
        assertThat(user.departmentRefs()).containsExactly(
                new DingUser.DepartmentRef(2L, "全校教职工"),
                new DingUser.DepartmentRef(3L, "高一年级"));
    }

    @Test
    void usesTheRealRootDepartmentNameWhenTheClientCanReadIt() {
        client.clearDirectory();
        client.addDepartment(1, "实验中学", 0L).addDepartment(2, "全校教职工", 1);
        client.addUser(1, new DingUser("u-root", "校长", null, null, "EMP100"));
        client.addUser(2, new DingUser("u-1", "王老师", null, null, "EMP101"));

        DingTalkDirectory directory = loader.load();

        assertThat(directory.users()).extracting(DingUser::userId).containsExactly("u-root", "u-1");
        assertThat(directory.users().get(0).departmentRefs())
                .containsExactly(new DingUser.DepartmentRef(1L, "实验中学"));
    }

    @Test
    void fallsBackToTheGenericRootNameWhenTheClientHasNoDepartmentDetails() {
        client.clearDirectory();
        client.addUser(1, new DingUser("u-root", "校长", null, null, "EMP100"));

        DingUser user = loader.load().users().get(0);

        assertThat(user.departmentRefs()).containsExactly(new DingUser.DepartmentRef(1L, "根部门"));
    }

    @Test
    void skipsNegativeDepartmentIdsWithoutCallingTheApi() {
        client.clearDirectory();
        client.addDepartment(2, "全校教职工", 1).addDepartment(-7, "家校通讯录", 1);
        client.addUser(2, new DingUser("u-1", "王老师", null, null, "EMP101"));

        DingTalkDirectory directory = loader.load();

        assertThat(directory.departmentsScanned()).isEqualTo(2);
        assertThat(directory.skippedDepartments()).isEqualTo(1);
        assertThat(directory.users()).extracting(DingUser::userId).containsExactly("u-1");
        assertThat(client.userListCalls(-7)).isZero();
    }

    @Test
    void marksUsersInALeaverDepartmentInactive() {
        client.clearDirectory();
        client.addDepartment(2, "离职人员", 1);
        client.addUser(2, new DingUser("u-9", "离职老师", null, null, "EMP900"));

        DingTalkDirectory directory = loader.load();

        assertThat(directory.users()).hasSize(1);
        assertThat(directory.users().get(0).active()).isFalse();
    }

    @Test
    void keepsTheInactiveFlagDingTalkReturns() {
        client.clearDirectory();
        client.addUser(1, new DingUser("u-8", "停用老师", null, null, "EMP800", false, List.of()));

        assertThat(loader.load().users().get(0).active()).isFalse();
    }

    @Test
    void followsCursorPaginationToTheEnd() {
        client.clearDirectory().pageSizeLimit(2);
        for (int i = 1; i <= 5; i++) {
            client.addUser(1, new DingUser("u-" + i, "老师" + i, null, null, "E" + i));
        }

        DingTalkDirectory directory = loader.load();

        assertThat(directory.users()).hasSize(5);
        assertThat(client.userListCalls(1)).isEqualTo(3);
    }

    @Test
    void marksTheScanIncompleteWhenTheCursorDoesNotAdvance() {
        client.clearDirectory();
        client.addUser(1, new DingUser("u-1", "老师一", null, null, "E1"));
        DingTalkDirectory directory = new DingTalkDirectoryLoader(
                        new StuckCursorClient(client, false), 1)
                .load();

        assertThat(directory.complete()).isFalse();
        assertThat(directory.incompleteReason()).contains("分页");
        // The users that were read are still returned; only the completeness flag changes.
        assertThat(directory.users()).extracting(DingUser::userId).contains("u-1");
    }

    @Test
    void marksTheScanIncompleteWhenTheCursorLoopsBack() {
        client.clearDirectory();
        client.addUser(1, new DingUser("u-1", "老师一", null, null, "E1"));
        DingTalkDirectory directory = new DingTalkDirectoryLoader(
                        new StuckCursorClient(client, true), 1)
                .load();

        assertThat(directory.complete()).isFalse();
        assertThat(directory.incompleteReason()).contains("分页");
    }

    @Test
    void skipsAnUnreadableDepartmentButKeepsTheRest() {
        client.clearDirectory();
        client.addDepartment(2, "全校教职工", 1).addDepartment(3, "食堂", 1);
        client.addUser(2, new DingUser("u-1", "王老师", null, null, "EMP101"));
        client.addUser(3, new DingUser("u-2", "厨师甲", null, null, null));
        client.failUserList(3, new DingTalkApiException("拉取部门用户", 41, 0, "department not found"));

        DingTalkDirectory directory = loader.load();

        assertThat(directory.users()).extracting(DingUser::userId).containsExactly("u-1");
        assertThat(directory.failedDepartments()).isEqualTo(1);
        assertThat(directory.departmentsScanned()).isEqualTo(3);
    }

    @Test
    void propagatesAnIpWhitelistRejection() {
        client.clearDirectory();
        DingTalkApiException error = new DingTalkApiException("拉取部门用户", 88, 60020, "ip not in whitelist");
        client.failUserList(1, error);

        assertThatThrownBy(loader::load).isSameAs(error);
    }

    @Test
    void abortsTheScanWhenAPageCarriesNoResult() {
        client.clearDirectory();
        DingTalkApiException incomplete =
                DingTalkApiException.incomplete("拉取钉钉部门用户 (dept_id=1)");

        assertThatThrownBy(() -> new DingTalkDirectoryLoader(
                        new FailingClient(client, 1, incomplete), 1)
                .load())
                .isSameAs(incomplete);
    }

    @Test
    void keepsDepthFirstOrderEvenWhenResponsesArriveOutOfOrder() {
        client.clearDirectory();
        client.addDepartment(2, "全校教职工", 1)
                .addDepartment(3, "高一年级", 2)
                .addDepartment(4, "高二年级", 2)
                .addDepartment(5, "食堂", 1);
        client.addUser(1, new DingUser("u-root", "校长", null, null, "EMP100"));
        client.addUser(3, new DingUser("u-1", "王老师", null, null, "EMP101"));
        client.addUser(4, new DingUser("u-2", "赵老师", null, null, "EMP102"));
        client.addUser(5, new DingUser("u-3", "厨师甲", null, null, null));

        // The departments the serial walk reaches first are the slowest here, so a loader
        // that merged in completion order would produce u-2 before u-1.
        DingTalkClient delayed = new DelayingClient(client, Map.of(2L, 250L, 3L, 150L));
        DingTalkDirectory directory = new DingTalkDirectoryLoader(delayed, 4).load();

        assertThat(directory.users()).extracting(DingUser::userId)
                .containsExactly("u-root", "u-1", "u-2", "u-3");
    }

    @Test
    void runsTheDepartmentFetchesInParallel() {
        client.clearDirectory();
        for (long id = 2; id <= 9; id++) {
            client.addDepartment(id, "部门" + id, 1);
        }
        // Four threads must be inside the call at the same time or the barrier times out:
        // a serial loader fails this test instead of silently passing. Both phases are
        // gated, because user/list is the slow half in production.
        CyclicBarrier childrenBarrier = new CyclicBarrier(4);
        CyclicBarrier usersBarrier = new CyclicBarrier(4);
        DingTalkDirectory directory = new DingTalkDirectoryLoader(
                        new BarrierClient(client, childrenBarrier, usersBarrier), 4)
                .load();

        assertThat(directory.departmentsScanned()).isEqualTo(9);
        assertThat(directory.failedDepartments()).isZero();
    }

    @Test
    void mergesOverlappingUsersAcrossManyDepartments() {
        client.clearDirectory();
        int departments = 20;
        for (long id = 2; id <= departments + 1; id++) {
            client.addDepartment(id, "部门" + id, 1);
            client.addUser(id, new DingUser("u-" + id, "老师" + id, null, null, "E" + id));
            client.addUser(id, new DingUser("u-shared", "共同老师", null, null, "E0"));
        }
        // The earliest department in traversal order is the slowest, so merging in
        // completion order would reverse the department names on the shared user.
        Map<Long, Long> delays = new HashMap<>();
        for (long id = 2; id <= departments + 1; id++) {
            delays.put(id, (departments + 2 - id) * 15L);
        }

        DingTalkDirectory directory =
                new DingTalkDirectoryLoader(new DelayingClient(client, delays), 4).load();

        assertThat(directory.users()).hasSize(departments + 1);
        DingUser shared = directory.users().stream()
                .filter(user -> "u-shared".equals(user.userId()))
                .findFirst()
                .orElseThrow();
        List<String> expected = IntStream.rangeClosed(2, departments + 1)
                .mapToObj(id -> "部门" + id)
                .toList();
        assertThat(shared.departmentNames()).containsExactlyElementsOf(expected);
    }

    /** Delays the listed departments so completion order is the reverse of traversal order. */
    private static final class DelayingClient implements DingTalkClient {

        private final DingTalkClient delegate;
        private final Map<Long, Long> delaysMs;

        private DelayingClient(DingTalkClient delegate, Map<Long, Long> delaysMs) {
            this.delegate = delegate;
            this.delaysMs = delaysMs;
        }

        @Override
        public DingUser getUser(String userId) {
            return delegate.getUser(userId);
        }

        @Override
        public String exchangeAuthCode(String authCode) {
            return delegate.exchangeAuthCode(authCode);
        }

        @Override
        public List<DingDepartment> listSubDepartments(long departmentId) {
            sleep(delaysMs.getOrDefault(departmentId, 0L));
            return delegate.listSubDepartments(departmentId);
        }

        @Override
        public DingUserPage listUsers(long departmentId, long cursor, int size) {
            sleep(delaysMs.getOrDefault(departmentId, 0L));
            return delegate.listUsers(departmentId, cursor, size);
        }

        @Override
        public boolean sendWorkNotification(String dingtalkUserId, String title, String markdown, String link) {
            return delegate.sendWorkNotification(dingtalkUserId, title, markdown, link);
        }

        private static void sleep(long millis) {
            if (millis <= 0) {
                return;
            }
            try {
                Thread.sleep(millis);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(ex);
            }
        }
    }

    /** Returns fixed, non-advancing cursors for the root department. */
    private static final class StuckCursorClient implements DingTalkClient {

        private final DingTalkClient delegate;
        private final boolean loopBack;

        private StuckCursorClient(DingTalkClient delegate, boolean loopBack) {
            this.delegate = delegate;
            this.loopBack = loopBack;
        }

        @Override
        public DingUser getUser(String userId) {
            return delegate.getUser(userId);
        }

        @Override
        public String exchangeAuthCode(String authCode) {
            return delegate.exchangeAuthCode(authCode);
        }

        @Override
        public List<DingDepartment> listSubDepartments(long departmentId) {
            return delegate.listSubDepartments(departmentId);
        }

        @Override
        public DingUserPage listUsers(long departmentId, long cursor, int size) {
            DingUserPage page = delegate.listUsers(departmentId, cursor, size);
            if (departmentId != DingTalkDirectoryLoader.ROOT_DEPARTMENT_ID) {
                return page;
            }
            long next = loopBack ? (cursor == 0 ? 1 : 0) : cursor;
            return new DingUserPage(page.users(), true, next);
        }

        @Override
        public boolean sendWorkNotification(String dingtalkUserId, String title, String markdown, String link) {
            return delegate.sendWorkNotification(dingtalkUserId, title, markdown, link);
        }
    }

    /** Fails one department's page with the supplied protocol error. */
    private static final class FailingClient implements DingTalkClient {

        private final DingTalkClient delegate;
        private final long failingDepartment;
        private final DingTalkApiException failure;

        private FailingClient(DingTalkClient delegate, long failingDepartment, DingTalkApiException failure) {
            this.delegate = delegate;
            this.failingDepartment = failingDepartment;
            this.failure = failure;
        }

        @Override
        public DingUser getUser(String userId) {
            return delegate.getUser(userId);
        }

        @Override
        public String exchangeAuthCode(String authCode) {
            return delegate.exchangeAuthCode(authCode);
        }

        @Override
        public List<DingDepartment> listSubDepartments(long departmentId) {
            return delegate.listSubDepartments(departmentId);
        }

        @Override
        public DingUserPage listUsers(long departmentId, long cursor, int size) {
            if (departmentId == failingDepartment) {
                throw failure;
            }
            return delegate.listUsers(departmentId, cursor, size);
        }

        @Override
        public boolean sendWorkNotification(String dingtalkUserId, String title, String markdown, String link) {
            return delegate.sendWorkNotification(dingtalkUserId, title, markdown, link);
        }
    }

    /** Holds every non-root call until {@code parties} of them are inside at once. */
    private static final class BarrierClient implements DingTalkClient {

        private final DingTalkClient delegate;
        private final CyclicBarrier childrenBarrier;
        private final CyclicBarrier usersBarrier;

        private BarrierClient(
                DingTalkClient delegate, CyclicBarrier childrenBarrier, CyclicBarrier usersBarrier) {
            this.delegate = delegate;
            this.childrenBarrier = childrenBarrier;
            this.usersBarrier = usersBarrier;
        }

        @Override
        public DingUser getUser(String userId) {
            return delegate.getUser(userId);
        }

        @Override
        public String exchangeAuthCode(String authCode) {
            return delegate.exchangeAuthCode(authCode);
        }

        @Override
        public List<DingDepartment> listSubDepartments(long departmentId) {
            awaitForOthers(childrenBarrier, departmentId);
            return delegate.listSubDepartments(departmentId);
        }

        @Override
        public DingUserPage listUsers(long departmentId, long cursor, int size) {
            awaitForOthers(usersBarrier, departmentId);
            return delegate.listUsers(departmentId, cursor, size);
        }

        @Override
        public boolean sendWorkNotification(String dingtalkUserId, String title, String markdown, String link) {
            return delegate.sendWorkNotification(dingtalkUserId, title, markdown, link);
        }

        private static void awaitForOthers(CyclicBarrier barrier, long departmentId) {
            if (departmentId == DingTalkDirectoryLoader.ROOT_DEPARTMENT_ID) {
                return;
            }
            try {
                barrier.await(5, TimeUnit.SECONDS);
            } catch (Exception ex) {
                throw new IllegalStateException("并发度不足：等待其他部门超时", ex);
            }
        }
    }
}
