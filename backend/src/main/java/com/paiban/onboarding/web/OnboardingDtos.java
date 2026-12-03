package com.paiban.onboarding.web;

import java.time.Instant;
import java.util.List;
import java.util.Map;

public final class OnboardingDtos {

    private OnboardingDtos() {}

    public record ProgressDto(int currentStep, List<Integer> completedSteps, Map<String, Object> data,
                              boolean skipped, Instant updatedAt) {}

    public record SaveProgressRequest(Integer currentStep, List<Integer> completedSteps,
                                      Map<String, Object> data, Boolean skipped) {}

    public record HintDto(String key, String label, String message, String route, boolean done) {}

    public record StatusDto(boolean showWizard, boolean skipped, boolean hasProgress,
                            List<HintDto> hints) {}

    public record SemesterOptionDto(Long id, String name, boolean current) {}

    public record PipelineActionDto(String label, String route, boolean disabled, String disabledReason) {}

    public record PipelineDiagnosticDto(
            String code,
            String severity,
            String title,
            String message,
            String actionLabel,
            String actionRoute,
            Map<String, Object> metadata) {}

    public record PipelineSubNodeDto(
            String key,
            String title,
            String status,
            String summary,
            String actionLabel,
            String actionRoute,
            String dingtalkSyncRoute) {}

    public record PipelineStageDto(
            String key,
            String title,
            String description,
            String status,
            String summary,
            Map<String, Object> metrics,
            List<PipelineSubNodeDto> subNodes,
            List<PipelineDiagnosticDto> diagnostics,
            PipelineActionDto primaryAction) {}

    public record PipelineDto(
            Long semesterId,
            String semesterName,
            List<SemesterOptionDto> semesters,
            String overallStatus,
            List<PipelineStageDto> stages,
            PipelineActionDto nextAction) {}
}
