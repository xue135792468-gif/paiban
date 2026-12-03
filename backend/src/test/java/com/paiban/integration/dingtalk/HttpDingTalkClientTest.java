package com.paiban.integration.dingtalk;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.paiban.common.settings.SettingsService;
import com.paiban.integration.domain.DingHomeSchoolClassRoster;
import com.paiban.integration.domain.DingHomeSchoolDept;
import com.paiban.integration.domain.HomeSchoolDeptType;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

/**
 * 票 04-A：真实 HTTP adapter 的坏响应契约。
 *
 * <p>DingTalk 协议失败（缺少 {@code result} / {@code list} / 带 {@code has_more} 却没有游标）
 * 必须抛错关闭，绝不能伪装成合法的空目录；结构完整的空列表仍然合法。
 */
class HttpDingTalkClientTest {

    private static final String TOKEN_JSON = """
            {"accessToken":"token","expireIn":7200}""";
    private static final String NO_RESULT = """
            {"errcode":0}""";
    private static final String NO_LIST = """
            {"errcode":0,"result":{"has_more":false}}""";
    private static final String MORE_WITHOUT_CURSOR = """
            {"errcode":0,"result":{"list":[],"has_more":true}}""";
    private static final String EMPTY_DEPARTMENTS = """
            {"errcode":0,"result":[]}""";
    private static final String EMPTY_PAGE = """
            {"errcode":0,"result":{"list":[],"has_more":false}}""";

    private RestClient.Builder builder;
    private MockRestServiceServer server;
    private SettingsService settings;

    @BeforeEach
    void setUp() {
        builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        settings = mock(SettingsService.class);
        when(settings.dingtalkAppKey()).thenReturn("app-key");
        when(settings.dingtalkAppSecret()).thenReturn("app-secret");
    }

    @Test
    void userPageWithoutResultIsAProtocolFailure() {
        expectToken();
        server.expect(requestTo(containsString("/topapi/v2/user/list")))
                .andRespond(withSuccess(NO_RESULT, MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> client().listUsers(1, 0, 100))
                .isInstanceOf(DingTalkApiException.class)
                .hasMessageContaining("结构");
        server.verify();
    }

    @Test
    void userPageWithoutListIsAProtocolFailure() {
        expectToken();
        server.expect(requestTo(containsString("/topapi/v2/user/list")))
                .andRespond(withSuccess(NO_LIST, MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> client().listUsers(1, 0, 100))
                .isInstanceOf(DingTalkApiException.class)
                .hasMessageContaining("结构");
        server.verify();
    }

    @Test
    void userPageWithMoreButNoCursorIsAProtocolFailure() {
        expectToken();
        server.expect(requestTo(containsString("/topapi/v2/user/list")))
                .andRespond(withSuccess(MORE_WITHOUT_CURSOR, MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> client().listUsers(1, 0, 100))
                .isInstanceOf(DingTalkApiException.class)
                .hasMessageContaining("结构");
        server.verify();
    }

    @Test
    void departmentListWithoutResultIsAProtocolFailure() {
        expectToken();
        server.expect(requestTo(containsString("/topapi/v2/department/listsub")))
                .andRespond(withSuccess(NO_RESULT, MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> client().listSubDepartments(1))
                .isInstanceOf(DingTalkApiException.class)
                .hasMessageContaining("结构");
        server.verify();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("incompleteDirectoryResponses")
    void unidentifiedRowsOrPaginationCannotBecomeACompleteDirectory(
            String description, boolean departments, String response) {
        expectToken();
        String endpoint = departments ? "/topapi/v2/department/listsub" : "/topapi/v2/user/list";
        server.expect(requestTo(containsString(endpoint)))
                .andRespond(withSuccess(response, MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> {
            if (departments) {
                client().listSubDepartments(1);
            } else {
                client().listUsers(1, 0, 100);
            }
        }).isInstanceOf(DingTalkApiException.class).hasMessageContaining("结构");
        server.verify();
    }

    static Stream<Arguments> incompleteDirectoryResponses() {
        return Stream.of(
                Arguments.of("成员记录缺少UID", false,
                        """
                        {"errcode":0,"result":{"list":[{"name":"unknown"}],"has_more":false}}"""),
                Arguments.of("成员记录没有对象结构", false,
                        """
                        {"errcode":0,"result":{"list":[null],"has_more":false}}"""),
                Arguments.of("成员UID类型错误", false,
                        """
                        {"errcode":0,"result":{"list":[{"userid":123}],"has_more":false}}"""),
                Arguments.of("成员UID空白", false,
                        """
                        {"errcode":0,"result":{"list":[{"userid":"  "}],"has_more":false}}"""),
                Arguments.of("分页结束标志缺失", false,
                        """
                        {"errcode":0,"result":{"list":[]}}"""),
                Arguments.of("分页结束标志类型错误", false,
                        """
                        {"errcode":0,"result":{"list":[],"has_more":"false"}}"""),
                Arguments.of("子部门记录缺少ID", true,
                        """
                        {"errcode":0,"result":[{"name":"unknown"}]}"""),
                Arguments.of("子部门记录没有对象结构", true,
                        """
                        {"errcode":0,"result":[null]}"""));
    }

    @Test
    void keepsThePositionTitleVerbatim() {
        expectToken();
        server.expect(requestTo(containsString("/topapi/v2/user/list")))
                .andRespond(withSuccess(
                        """
                        {"errcode":0,"result":{"list":[{"userid":"u-1","name":"王主任","title":"教务主任","job_number":"EMP1","active":true}],"has_more":false}}""",
                        MediaType.APPLICATION_JSON));

        DingUserPage page = client().listUsers(1, 0, 100);

        assertThat(page.users()).singleElement()
                .satisfies(user -> assertThat(user.title()).isEqualTo("教务主任"));
        server.verify();
    }

    @Test
    void wellFormedEmptyPagesStayValid() {
        expectToken();
        server.expect(requestTo(containsString("/topapi/v2/department/listsub")))
                .andRespond(withSuccess(EMPTY_DEPARTMENTS, MediaType.APPLICATION_JSON));
        server.expect(requestTo(containsString("/topapi/v2/user/list")))
                .andRespond(withSuccess(EMPTY_PAGE, MediaType.APPLICATION_JSON));

        HttpDingTalkClient client = client();
        assertThat(client.listSubDepartments(1)).isEmpty();
        DingUserPage page = client.listUsers(1, 0, 100);
        assertThat(page.users()).isEqualTo(List.of());
        assertThat(page.hasMore()).isFalse();
        server.verify();
    }

    @Test
    void readsTheRealDepartmentNameAndParent() {
        expectToken();
        server.expect(requestTo(containsString("/topapi/v2/department/get")))
                .andRespond(withSuccess(
                        """
                        {"errcode":0,"result":{"dept_id":1,"name":"实验中学","parent_id":0}}""",
                        MediaType.APPLICATION_JSON));

        assertThat(client().getDepartment(1))
                .isEqualTo(new com.paiban.integration.domain.DingDepartment(1L, "实验中学", 0L));
        server.verify();
    }

    @Test
    void fallsBackToTheGenericRootNameWhenDepartmentDetailsFail() {
        expectToken();
        server.expect(requestTo(containsString("/topapi/v2/department/get")))
                .andRespond(withSuccess(
                        """
                        {"errcode":60003,"errmsg":"department not found","access_token":"secret-token"}""",
                        MediaType.APPLICATION_JSON));

        assertThat(client().getDepartment(1))
                .isEqualTo(new com.paiban.integration.domain.DingDepartment(1L, "根部门", null));
        server.verify();
    }

    @Test
    void fallsBackToTheGenericRootNameWhenTheDepartmentPayloadIsIncomplete() {
        expectToken();
        server.expect(requestTo(containsString("/topapi/v2/department/get")))
                .andRespond(withSuccess(
                        """
                        {"errcode":0,"result":{"dept_id":1}}""",
                        MediaType.APPLICATION_JSON));

        assertThat(client().getDepartment(1).name()).isEqualTo("根部门");
        server.verify();
    }

    @Test
    void readsHomeSchoolDepartmentsAcrossPagesAndMapsDeptTypes() {
        expectToken();
        server.expect(requestTo(containsString("/topapi/edu/dept/list")))
                .andExpect(content().string(containsString("\"super_id\":10")))
                .andExpect(content().string(containsString("\"page_no\":1")))
                .andExpect(content().string(containsString("\"page_size\":30")))
                .andRespond(withSuccess("""
                        {"errcode":0,"result":{"details":[
                            {"dept_id":101,"name":"小学部","super_id":10,"dept_type":1},
                            {"dept_id":102,"name":"初中部","super_id":10,"dept_type":"PERIOD"}],
                            "has_more":true}}""", MediaType.APPLICATION_JSON));
        server.expect(requestTo(containsString("/topapi/edu/dept/list")))
                .andExpect(content().string(containsString("\"page_no\":2")))
                .andRespond(withSuccess("""
                        {"errcode":0,"result":{"list":[
                            {"dept_id":103,"name":"一年级","super_id":10,"dept_type":3},
                            {"dept_id":104,"name":"一班","super_id":10,"dept_type":"class"}],
                            "has_more":false}}""", MediaType.APPLICATION_JSON));

        assertThat(client().listHomeSchoolDepartments(10L)).containsExactly(
                new DingHomeSchoolDept(101L, "小学部", HomeSchoolDeptType.CAMPUS, 10L),
                new DingHomeSchoolDept(102L, "初中部", HomeSchoolDeptType.PERIOD, 10L),
                new DingHomeSchoolDept(103L, "一年级", HomeSchoolDeptType.GRADE, 10L),
                new DingHomeSchoolDept(104L, "一班", HomeSchoolDeptType.CLASS, 10L));
        server.verify();
    }

    @Test
    void nullSuperIdQueriesTheRootAndUnknownTypesStayOther() {
        expectToken();
        server.expect(requestTo(containsString("/topapi/edu/dept/list")))
                .andExpect(content().string(not(containsString("\"super_id\""))))
                .andExpect(content().string(containsString("\"page_size\":30")))
                .andRespond(withSuccess("""
                        {"errcode":0,"result":{"dept_list":[
                            {"dept_id":201,"name":"未知学段","super_id":0,"dept_type":99},
                            {"dept_id":202,"name":"其他节点","super_id":0,"dept_type":"unknown"}],
                            "has_more":false}}""", MediaType.APPLICATION_JSON));

        assertThat(client().listHomeSchoolDepartments(null)).containsExactly(
                new DingHomeSchoolDept(201L, "未知学段", HomeSchoolDeptType.OTHER, 0L),
                new DingHomeSchoolDept(202L, "其他节点", HomeSchoolDeptType.OTHER, 0L));
        server.verify();
    }

    @Test
    void homeSchoolRosterCountsDistinctStudentsAndExtractsHeadTeachers() {
        expectToken();
        server.expect(requestTo(containsString("/topapi/edu/user/list")))
                .andExpect(content().string(containsString("\"class_id\":555")))
                .andExpect(content().string(containsString("\"role\":\"student\"")))
                .andExpect(content().string(containsString("\"page_no\":1")))
                .andExpect(content().string(containsString("\"page_size\":30")))
                .andRespond(withSuccess("""
                        {"errcode":0,"result":{"details":[
                            {"userid":"s1","role":"student"},
                            {"userid":"s1","role":"student"},
                            {"userid":"s2","role":"student"}],
                            "has_more":true}}""", MediaType.APPLICATION_JSON));
        server.expect(requestTo(containsString("/topapi/edu/user/list")))
                .andExpect(content().string(containsString("\"role\":\"student\"")))
                .andExpect(content().string(containsString("\"page_no\":2")))
                .andRespond(withSuccess("""
                        {"errcode":0,"result":{"details":[
                            {"userid":"s3","role":"student"}],
                            "has_more":false}}""", MediaType.APPLICATION_JSON));
        server.expect(requestTo(containsString("/topapi/edu/user/list")))
                .andExpect(content().string(containsString("\"role\":\"teacher\"")))
                .andExpect(content().string(containsString("\"page_no\":1")))
                .andRespond(withSuccess("""
                        {"errcode":0,"result":{"details":[
                            {"userid":"t1","role":"teacher","is_adviser":"1"},
                            {"userid":"t2","role":"teacher","is_adviser":"0"}],
                            "has_more":false}}""", MediaType.APPLICATION_JSON));

        assertThat(client().getHomeSchoolClassRoster(555L))
                .isEqualTo(new DingHomeSchoolClassRoster(555L, 3, List.of("t1")));
        server.verify();
    }

    @Test
    void roleTypeMarksTheHeadTeacherWithoutTheIsHeadTeacherFlag() {
        expectToken();
        server.expect(requestTo(containsString("/topapi/edu/user/list")))
                .andExpect(content().string(containsString("\"role\":\"student\"")))
                .andRespond(withSuccess("""
                        {"errcode":0,"result":{"details":[
                            {"userid":"s1","role":"student"}],
                            "has_more":false}}""", MediaType.APPLICATION_JSON));
        server.expect(requestTo(containsString("/topapi/edu/user/list")))
                .andExpect(content().string(containsString("\"role\":\"teacher\"")))
                .andRespond(withSuccess("""
                        {"errcode":0,"result":{"details":[
                            {"userid":"t-head-1","role":"teacher","role_type":"HEAD_TEACHER"},
                            {"userid":"t-head-2","role":"teacher","role_type":1},
                            {"userid":"t-plain","role":"teacher","role_type":"subject_teacher"}],
                            "has_more":false}}""", MediaType.APPLICATION_JSON));

        assertThat(client().getHomeSchoolClassRoster(558L))
                .isEqualTo(new DingHomeSchoolClassRoster(
                        558L, 1, List.of("t-head-1", "t-head-2")));
        server.verify();
    }

    @Test
    void singleTeacherWithoutHeadTeacherFlagBecomesTheCandidate() {
        expectToken();
        server.expect(requestTo(containsString("/topapi/edu/user/list")))
                .andExpect(content().string(containsString("\"role\":\"student\"")))
                .andRespond(withSuccess("""
                        {"errcode":0,"result":{"details":[
                            {"userid":"s1","role":"student"}],
                            "has_more":false}}""", MediaType.APPLICATION_JSON));
        server.expect(requestTo(containsString("/topapi/edu/user/list")))
                .andExpect(content().string(containsString("\"role\":\"teacher\"")))
                .andRespond(withSuccess("""
                        {"errcode":0,"result":{"details":[
                            {"userid":"t-only","role":"teacher"}],
                            "has_more":false}}""", MediaType.APPLICATION_JSON));

        assertThat(client().getHomeSchoolClassRoster(556L))
                .isEqualTo(new DingHomeSchoolClassRoster(556L, 1, List.of("t-only")));
        server.verify();
    }

    @Test
    void multipleTeachersWithoutHeadTeacherFlagDoNotGuess() {
        expectToken();
        server.expect(requestTo(containsString("/topapi/edu/user/list")))
                .andExpect(content().string(containsString("\"role\":\"student\"")))
                .andRespond(withSuccess("""
                        {"errcode":0,"result":{"details":[],"has_more":false}}""",
                        MediaType.APPLICATION_JSON));
        server.expect(requestTo(containsString("/topapi/edu/user/list")))
                .andExpect(content().string(containsString("\"role\":\"teacher\"")))
                .andRespond(withSuccess("""
                        {"errcode":0,"result":{"details":[
                            {"userid":"t1","role":"teacher"},
                            {"userid":"t2","role":"teacher"}],
                            "has_more":false}}""", MediaType.APPLICATION_JSON));

        assertThat(client().getHomeSchoolClassRoster(557L))
                .isEqualTo(new DingHomeSchoolClassRoster(557L, 0, List.of()));
        server.verify();
    }

    @Test
    void homeSchoolPermissionErrorsCarryTheChineseGuidance() {
        expectToken();
        server.expect(requestTo(containsString("/topapi/edu/dept/list")))
                .andRespond(withSuccess("""
                        {"errcode":60011,"errmsg":"no permission to access edu dept"}""",
                        MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> client().listHomeSchoolDepartments(1L))
                .isInstanceOf(DingTalkApiException.class)
                .hasMessageContaining(DingTalkApiException.HOME_SCHOOL_PERMISSION_GUIDANCE);
        server.verify();
    }

    @ParameterizedTest(name = "errcode={0}")
    @ValueSource(ints = {60011, 50004, 88})
    void homeSchoolPermissionErrorCodesAreRecognized(int errorCode) {
        assertThat(new DingTalkApiException("读取家校通讯录", errorCode, 0, null)
                .isHomeSchoolPermissionDenied()).isTrue();
        assertThat(new DingTalkApiException("读取家校通讯录", 0, errorCode, null)
                .isHomeSchoolPermissionDenied()).isTrue();
    }

    @Test
    void ordinaryErrorsAndPermissionMessagesAreDistinguished() {
        assertThat(new DingTalkApiException("读取家校通讯录", 400, 0, "bad request")
                .isHomeSchoolPermissionDenied()).isFalse();
        assertThat(new DingTalkApiException("读取家校通讯录", 0, 0, "当前应用未授权访问家校通讯录")
                .isHomeSchoolPermissionDenied()).isTrue();
        assertThat(new DingTalkApiException("读取家校通讯录", 0, 0, "not authorized")
                .isHomeSchoolPermissionDenied()).isTrue();
    }

    @Test
    void homeSchoolDepartmentListWithoutResultIsAProtocolFailure() {
        expectToken();
        server.expect(requestTo(containsString("/topapi/edu/dept/list")))
                .andRespond(withSuccess(NO_RESULT, MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> client().listHomeSchoolDepartments(1L))
                .isInstanceOf(DingTalkApiException.class)
                .hasMessageContaining("结构");
        server.verify();
    }

    @Test
    void homeSchoolRosterWithoutUserListIsAProtocolFailure() {
        expectToken();
        server.expect(requestTo(containsString("/topapi/edu/user/list")))
                .andRespond(withSuccess(NO_LIST, MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> client().getHomeSchoolClassRoster(1L))
                .isInstanceOf(DingTalkApiException.class)
                .hasMessageContaining("结构");
        server.verify();
    }

    private void expectToken() {
        server.expect(requestTo(containsString("/v1.0/oauth2/accessToken")))
                .andRespond(withSuccess(TOKEN_JSON, MediaType.APPLICATION_JSON));
    }

    private HttpDingTalkClient client() {
        return new HttpDingTalkClient(settings, builder.build());
    }
}
