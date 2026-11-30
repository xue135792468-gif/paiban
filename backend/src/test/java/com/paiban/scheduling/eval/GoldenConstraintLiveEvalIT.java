package com.paiban.scheduling.eval;

import static org.assertj.core.api.Assertions.assertThat;

import com.paiban.common.settings.SettingsService;
import com.paiban.scheduling.eval.GoldenCorpus.Category;
import com.paiban.scheduling.eval.GoldenCorpus.EvalContext;
import com.paiban.scheduling.eval.GoldenCorpus.GoldenCase;
import com.paiban.scheduling.service.ConstraintConfigService;
import com.paiban.scheduling.web.ConstraintProposalDtos.RunDto;
import com.paiban.support.ApiIntegrationTest;
import com.paiban.support.TestData;
import io.restassured.response.Response;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.util.StringUtils;

/**
 * Opt-in live LLM golden evaluation runner (Ticket 06).
 *
 * <p>Never runs in default CI ({@code paiban.eval.live} must be {@code true}).
 * Example invocation:
 * <pre>
 * ./mvnw -B -DforkCount=0 -Dtest=GoldenConstraintLiveEvalIT \
 *   -Dpaiban.eval.live=true \
 *   -Dpaiban.eval.live.budget=35 \
 *   -Dpaiban.eval.live.baseUrl=https://api.deepseek.com \
 *   -Dpaiban.eval.live.model=deepseek-chat \
 *   -Dpaiban.eval.live.apiKey=$DEEPSEEK_API_KEY test
 * </pre>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@EnabledIfSystemProperty(named = "paiban.eval.live", matches = "true")
class GoldenConstraintLiveEvalIT extends ApiIntegrationTest {

    @Autowired
    private ConstraintConfigService constraintConfigService;

    @BeforeEach
    void enableFeature() {
        settingsService.put(SettingsService.AI_NATURAL_LANGUAGE_CONSTRAINTS, "true");
    }

    @Test
    void liveModelMeetsGoldenAccuracyAndZeroFalseConversionGate() {
        String apiKey = firstNonEmpty(
                System.getProperty("paiban.eval.live.apiKey"),
                System.getenv("PAIBAN_EVAL_API_KEY"),
                System.getenv("DEEPSEEK_API_KEY"));
        assertThat(StringUtils.hasText(apiKey))
                .as("paiban.eval.live=true requires paiban.eval.live.apiKey or PAIBAN_EVAL_API_KEY / DEEPSEEK_API_KEY")
                .isTrue();

        String baseUrl = firstNonEmpty(
                System.getProperty("paiban.eval.live.baseUrl"),
                System.getenv("PAIBAN_EVAL_BASE_URL"),
                "https://api.deepseek.com");
        String protocol = firstNonEmpty(
                System.getProperty("paiban.eval.live.protocol"),
                System.getenv("PAIBAN_EVAL_PROTOCOL"),
                "openai");
        String modelName = firstNonEmpty(
                System.getProperty("paiban.eval.live.model"),
                System.getenv("PAIBAN_EVAL_MODEL"),
                "deepseek-chat");
        int budget = Integer.getInteger("paiban.eval.live.budget", 35);
        double minAccuracy = Double.parseDouble(
                System.getProperty("paiban.eval.live.minAccuracy", "0.95"));

        String token = adminToken();
        configureLiveProvider(token, baseUrl, protocol, apiKey, modelName);

        GoldenSchoolFixture env = GoldenSchoolFixture.create(token);
        AtomicInteger callsUsed = new AtomicInteger(0);
        EvalContext ctx = new EvalContext(callsUsed::get, constraintConfigService, true);

        int supportedTotal = 0;
        int supportedPassed = 0;
        int boundaryTotal = 0;
        int boundaryPassed = 0;
        List<String> failures = new ArrayList<>();

        for (GoldenCase golden : GoldenCorpus.allCases()) {
            if (callsUsed.get() >= budget) {
                failures.add(golden.id() + ": skipped due to budget cap (" + budget + ")");
                if (golden.category() == Category.SUPPORTED) {
                    supportedTotal++;
                } else {
                    boundaryTotal++;
                }
                continue;
            }
            golden.setup(env);
            callsUsed.incrementAndGet();
            Response response = env.generate("live-" + golden.id() + "-" + TestData.suffix(),
                    golden.promptText());
            response.then().statusCode(200);
            RunDto run = response.as(RunDto.class);

            boolean passed = false;
            String error = null;
            try {
                assertThat(run.status()).as("Run status for %s", golden.id()).isEqualTo("SUCCEEDED");
                golden.verify(run, env, ctx);
                passed = true;
            } catch (AssertionError | RuntimeException ex) {
                error = ex.getMessage();
            }

            if (golden.category() == Category.SUPPORTED) {
                supportedTotal++;
                if (passed) {
                    supportedPassed++;
                }
            } else {
                boundaryTotal++;
                if (passed) {
                    boundaryPassed++;
                }
            }
            if (!passed) {
                failures.add(golden.id() + " [" + golden.category() + "]: " + error);
            }
        }

        double supportedAccuracy = supportedTotal == 0 ? 0.0 : (double) supportedPassed / supportedTotal;
        System.out.printf(
                "LIVE GOLDEN EVAL (%s): calls=%d/%d, supported=%d/%d (%.2f%%), boundary=%d/%d%n",
                modelName, callsUsed.get(), budget, supportedPassed, supportedTotal,
                supportedAccuracy * 100.0, boundaryPassed, boundaryTotal);
        failures.forEach(line -> System.out.println("  FAIL: " + line));

        assertThat(supportedAccuracy)
                .as("Supported whole-sentence accuracy (%s)", failures)
                .isGreaterThanOrEqualTo(minAccuracy);
        assertThat(boundaryPassed)
                .as("Boundary/diagnostic zero-false-conversion gate (%s)", failures)
                .isEqualTo(boundaryTotal);
    }

    private void configureLiveProvider(
            String token, String baseUrl, String protocol, String apiKey, String modelName) {
        Map<String, Object> providerReq = new LinkedHashMap<>();
        providerReq.put("name", "live-eval-" + TestData.suffix());
        providerReq.put("type", "custom");
        providerReq.put("protocol", protocol);
        providerReq.put("baseUrl", baseUrl);
        providerReq.put("apiKey", apiKey);
        providerReq.put("enabled", true);
        providerReq.put("models", List.of(Map.of(
                "modelName", modelName,
                "displayName", modelName,
                "visionCapable", false,
                "enabled", true)));

        Response providerResp = as(token).body(providerReq)
                .when().post("/api/ai-providers");
        providerResp.then().statusCode(200);
        long providerId = providerResp.jsonPath().getLong("id");
        long modelId = providerResp.jsonPath().getLong("models[0].id");

        as(token).body(Map.of(
                "mode", "custom",
                "tasks", List.of(Map.of(
                        "taskType", "NATURAL_LANGUAGE_CONSTRAINTS",
                        "providerId", providerId,
                        "modelId", modelId))))
                .when().put("/api/ai-task-config")
                .then().statusCode(200);
    }

    private static String firstNonEmpty(String... candidates) {
        for (String candidate : candidates) {
            if (StringUtils.hasText(candidate)) {
                return candidate.trim();
            }
        }
        return null;
    }
}
