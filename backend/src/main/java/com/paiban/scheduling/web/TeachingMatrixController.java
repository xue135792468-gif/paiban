package com.paiban.scheduling.web;

import com.paiban.identity.domain.Permissions;
import com.paiban.scheduling.service.TeachingMatrixService;
import com.paiban.scheduling.web.TeachingMatrixDtos.ReplacePlaceholderRequest;
import com.paiban.scheduling.web.TeachingMatrixDtos.ReplacePlaceholderResult;
import jakarta.validation.Valid;
import java.security.Principal;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/teaching-matrix")
public class TeachingMatrixController {

    private final TeachingMatrixService matrix;

    public TeachingMatrixController(TeachingMatrixService matrix) {
        this.matrix = matrix;
    }

    @PostMapping("/replace-placeholder")
    @PreAuthorize("hasAuthority('" + Permissions.ASSIGNMENT_MANAGE + "')")
    public ReplacePlaceholderResult replacePlaceholder(
            @Valid @RequestBody ReplacePlaceholderRequest request,
            Principal principal) {
        return matrix.replacePlaceholder(request, principal == null ? "system" : principal.getName());
    }
}
