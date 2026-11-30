package com.paiban.scheduling.eval;

import static org.assertj.core.api.Assertions.assertThat;

import com.paiban.ai.AiGateway;
import com.paiban.ai.AiRequest;
import com.paiban.ai.AiResult;
import com.paiban.ai.AiTaskType;
import com.paiban.common.settings.SettingsService;
import com.paiban.scheduling.eval.GoldenCorpus.Category;
import com.paiban.scheduling.eval.GoldenCorpus.EvalContext;
import com.paiban.scheduling.eval.GoldenCorpus.GoldenCase;
import com.paiban.scheduling.service.ConstraintConfigService;
import com.paiban.scheduling.web.ConstraintProposalDtos.RunDto;
import com.paiban.support.ApiIntegrationTest;
import io.restassured.response.Response;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.ActiveProfiles;

/**
 * Zero-network deterministic golden evaluation suite (Ticket 06).
 *
 * <p>Runs automatically under standard Surefire ({@code ./mvnw test} / {@code ./mvnw verify})
 * against a real Spring Boot + H2 + JPA + REST context with an injected deterministic
 * {@link AiGateway} fixture. Covers full pipeline: {@code ConstraintProposalService.generate}
 * &rarr; parser &rarr; normalizer &rarr; contradiction checker &rarr; {@code /resolve} &rarr;
 * {@code ConstraintConfigService} expansion.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class GoldenConstraintEvalTest extends ApiIntegrationTest {

    @Autowired
    private DeterministicEvalGateway gateway;

    @Autowired
    private ConstraintConfigService constraintConfigService;

    @BeforeEach
    void enableFeatureAndResetGateway() {
        settingsService.put(SettingsService.AI_NATURAL_LANGUAGE_CONSTRAINTS, "true");
        gateway.reset();
    }

    @Test
    void fullGoldenCorpusC01ToC30PassesWithZeroNetworkAndZeroFalseConversions() {
        GoldenSchoolFixture env = GoldenSchoolFixture.create(adminToken());
        EvalContext ctx = new EvalContext(gateway.calls::size, constraintConfigService, false);

        List<GoldenCase> all = GoldenCorpus.allCases();
        assertThat(all).hasSize(31);

        int supportedCount = 0;
        int boundaryCount = 0;
        for (GoldenCase golden : all) {
            runCase(golden, env, ctx);
            if (golden.category() == Category.SUPPORTED) {
                supportedCount++;
            } else {
                boundaryCount++;
            }
        }

        assertThat(supportedCount).isEqualTo(22);
        assertThat(boundaryCount).isEqualTo(9);
        // 31 generate calls total; C16/C23b/C25 /resolve runs must never trigger extra LLM calls.
        assertThat(gateway.calls).hasSize(31);
    }

    @Test
    void contextJsonInjectedIntoModelIncludesGroupsTimetableGradesAndActiveCourses() {
        GoldenSchoolFixture env = GoldenSchoolFixture.create(adminToken());
        gateway.nextResponse = "{\"proposals\":[]}";
        long runId = env.generate("golden-ctx-check", "查看上下文")
                .then().statusCode(200).extract().jsonPath().getLong("id");

        String contextJson = env.detail(runId).jsonPath().getString("contextJson");
        assertThat(contextJson)
                .contains("语文教研组")
                .contains("音体美")
                .contains("班主任")
                .contains("七年级班主任")
                .contains("九年级班主任")
                .contains("上午")
                .contains("下午")
                .contains("08:00")
                .contains("19:00")
                .contains("activeCourseNames")
                .doesNotContain("employeeNo")
                .doesNotContain("phone");
        List<String> activeCourses = io.restassured.path.json.JsonPath.from(contextJson)
                .getList("activeCourseNames");
        assertThat(activeCourses).contains("语文", "数学", "英语", "化学")
                .doesNotContain("班会", "体育");
    }

    private void runCase(GoldenCase golden, GoldenSchoolFixture env, EvalContext ctx) {
        golden.setup(env);
        gateway.nextResponse = golden.mockModelJson(env);
        Response response = env.generate("golden-" + golden.id(), golden.promptText());
        response.then().statusCode(200);
        RunDto run = response.as(RunDto.class);
        assertThat(run.status()).as("Run status for %s", golden.id()).isEqualTo("SUCCEEDED");
        golden.verify(run, env, ctx);
    }

    @TestConfiguration
    static class EvalAiConfig {

        @Bean
        @Primary
        DeterministicEvalGateway deterministicEvalGateway() {
            return new DeterministicEvalGateway();
        }
    }

    static class DeterministicEvalGateway implements AiGateway {

        volatile String nextResponse = "{\"proposals\":[]}";
        final List<AiRequest> calls = Collections.synchronizedList(new ArrayList<>());

        void reset() {
            calls.clear();
            nextResponse = "{\"proposals\":[]}";
        }

        @Override
        public AiResult chat(AiRequest request) {
            calls.add(request);
            return new AiResult(true, nextResponse, null, null,
                    1L, "deterministic-eval", 1L, "golden-fixture",
                    120, 220, 45L, nextResponse);
        }

        @Override
        public AiResult chatWithVision(AiRequest request) {
            return chat(request);
        }

        @Override
        public boolean configured() {
            return true;
        }

        @Override
        public boolean configured(AiTaskType taskType) {
            return taskType == AiTaskType.NATURAL_LANGUAGE_CONSTRAINTS;
        }
    }
}
