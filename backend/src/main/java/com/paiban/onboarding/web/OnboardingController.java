package com.paiban.onboarding.web;

import com.paiban.identity.domain.Permissions;
import com.paiban.onboarding.service.OnboardingService;
import com.paiban.onboarding.service.SchedulingPipelineService;
import com.paiban.onboarding.web.OnboardingDtos.PipelineDto;
import com.paiban.onboarding.web.OnboardingDtos.ProgressDto;
import com.paiban.onboarding.web.OnboardingDtos.SaveProgressRequest;
import com.paiban.onboarding.web.OnboardingDtos.StatusDto;
import java.security.Principal;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/onboarding")
public class OnboardingController {

    private final OnboardingService service;
    private final SchedulingPipelineService pipelineService;

    public OnboardingController(
            OnboardingService service,
            SchedulingPipelineService pipelineService) {
        this.service = service;
        this.pipelineService = pipelineService;
    }

    @GetMapping
    public ProgressDto get(Principal principal) {
        return service.get(principal.getName());
    }

    @GetMapping("/status")
    public StatusDto status(Principal principal) {
        return service.status(principal.getName());
    }

    @GetMapping("/pipeline")
    @PreAuthorize("hasAnyAuthority('"
            + Permissions.SEMESTER_MANAGE + "','"
            + Permissions.FOUNDATION_MANAGE + "','"
            + Permissions.ASSIGNMENT_MANAGE + "','"
            + Permissions.CONSTRAINT_MANAGE + "','"
            + Permissions.SCHEDULING_RUN + "','"
            + Permissions.SCHEDULING_VIEW + "','"
            + Permissions.TIMETABLE_EDIT + "','"
            + Permissions.TIMETABLE_PUBLISH + "')")
    public PipelineDto pipeline(@RequestParam(required = false) Long semesterId) {
        return pipelineService.inspect(semesterId);
    }

    @PutMapping
    @PreAuthorize("hasAuthority('" + Permissions.ONBOARDING_MANAGE + "')")
    public ProgressDto save(Principal principal, @RequestBody SaveProgressRequest request) {
        return service.save(principal.getName(), request);
    }

    @PostMapping("/reset")
    @PreAuthorize("hasAuthority('" + Permissions.ONBOARDING_MANAGE + "')")
    public void reset(Principal principal) {
        service.reset(principal.getName());
    }
}
