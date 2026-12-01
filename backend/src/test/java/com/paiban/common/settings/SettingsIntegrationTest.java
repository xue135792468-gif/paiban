package com.paiban.common.settings;

import static org.assertj.core.api.Assertions.assertThat;

import com.paiban.support.ApiIntegrationTest;
import com.paiban.support.TestData;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class SettingsIntegrationTest extends ApiIntegrationTest {

    @Test
    void invalidSettingsKeyIsRejected() {
        as(adminToken()).body(Map.of("school.type", "university"))
                .when().put("/api/settings")
                .then().statusCode(400);
    }

    /** The public surface exists only so the UI can render the school name and pipeline layout. */
    @Test
    void publicSettingsExposeOnlySchoolNameAndPipelineLayoutToTeachers() {
        String token = adminToken();
        as(token).body(Map.of(
                        "school.name", "公开测试中学",
                        "ui.pipeline.layout", "stepper"))
                .when().put("/api/settings").then().statusCode(200);

        String username = "setpub_" + TestData.suffix();
        createUser(token, username, "teacher123", "teacher");
        String teacherToken = login(username, "teacher123");

        Map<String, String> publicSettings = as(teacherToken)
                .when().get("/api/settings/public")
                .then().statusCode(200)
                .extract().jsonPath().getMap("$");

        assertThat(publicSettings)
                .containsOnlyKeys("schoolName", "pipelineLayout")
                .containsEntry("schoolName", "公开测试中学")
                .containsEntry("pipelineLayout", "stepper");
    }

    @Test
    void pipelineLayoutDefaultsToFlowchartAndRejectsInvalidValues() {
        String token = adminToken();
        Map<String, String> initial = as(token).when().get("/api/settings")
                .then().statusCode(200).extract().jsonPath().getMap("$");
        assertThat(initial).containsEntry("ui.pipeline.layout", "flowchart");

        Map<String, String> publicInitial = as(token).when().get("/api/settings/public")
                .then().statusCode(200).extract().jsonPath().getMap("$");
        assertThat(publicInitial)
                .containsOnlyKeys("schoolName", "pipelineLayout")
                .containsEntry("pipelineLayout", "flowchart");

        as(token).body(Map.of("ui.pipeline.layout", "invalid-layout"))
                .when().put("/api/settings")
                .then().statusCode(400);

        as(token).body(Map.of("ui.pipeline.layout", "stepper"))
                .when().put("/api/settings")
                .then().statusCode(200);
        assertThat(as(token).when().get("/api/settings")
                .then().statusCode(200).extract().jsonPath().getString("'ui.pipeline.layout'"))
                .isEqualTo("stepper");
    }

    @Test
    void teacherCannotReadFullSettings() {
        String username = "setfull_" + TestData.suffix();
        createUser(adminToken(), username, "teacher123", "teacher");
        String teacherToken = login(username, "teacher123");

        as(teacherToken).when().get("/api/settings")
                .then().statusCode(403);
    }
}
