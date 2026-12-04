package com.paiban.integration.web;

import com.paiban.common.settings.SettingsService;
import com.paiban.common.web.ApiException;
import com.paiban.foundation.service.FoundationService;
import com.paiban.foundation.web.FoundationDtos.AuditLogDto;
import com.paiban.identity.domain.Permissions;
import com.paiban.identity.service.AuthService;
import com.paiban.identity.web.IdentityDtos.LoginResponse;
import com.paiban.integration.auth.AuthCredentials;
import com.paiban.integration.auth.DingTalkAuthProvider;
import com.paiban.integration.domain.DingUser;
import com.paiban.integration.org.DingTalkOrgDataProvider;
import com.paiban.integration.org.DingTalkSyncDecisions;
import com.paiban.integration.org.HomeSchoolSyncService;
import com.paiban.integration.org.OrgSyncResult;
import com.paiban.integration.service.DingTalkConnectionProbeService;
import com.paiban.integration.service.DingTalkWorkNotificationProbeService;
import com.paiban.integration.web.DingTalkSyncDtos.ConfirmRequest;
import com.paiban.integration.web.DingTalkSyncDtos.SyncPreviewDto;
import com.paiban.integration.web.DingTalkSyncDtos.SuspectedDecisionDto;
import com.paiban.integration.web.HomeSchoolSyncDtos.ConfirmResultDto;
import com.paiban.integration.web.HomeSchoolSyncDtos.PreviewDto;
import com.paiban.integration.web.IntegrationDtos.DingTalkConfigDto;
import com.paiban.integration.web.IntegrationDtos.DingTalkEventRequest;
import com.paiban.integration.web.IntegrationDtos.DingTalkLoginRequest;
import com.paiban.integration.web.IntegrationDtos.DingTalkTestConnectionRequest;
import com.paiban.integration.web.IntegrationDtos.DingTalkTestConnectionResponse;
import com.paiban.integration.web.IntegrationDtos.DingTalkTestNotificationResponse;
import com.paiban.integration.service.DingtalkConfigLifecycleService;
import com.paiban.integration.web.IntegrationDtos.UpdateDingTalkConfigRequest;
import jakarta.validation.Valid;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api")
public class IntegrationController {

    private final SettingsService settings;
    private final DingTalkAuthProvider authProvider;
    private final DingTalkOrgDataProvider orgProvider;
    private final AuthService authService;
    private final FoundationService foundation;
    private final DingtalkConfigLifecycleService dingtalkLifecycle;
    private final DingTalkConnectionProbeService probeService;
    private final DingTalkWorkNotificationProbeService notificationProbeService;
    private final HomeSchoolSyncService homeSchoolSyncService;

    public IntegrationController(
            SettingsService settings,
            DingTalkAuthProvider authProvider,
            DingTalkOrgDataProvider orgProvider,
            AuthService authService,
            FoundationService foundation,
            DingtalkConfigLifecycleService dingtalkLifecycle,
            DingTalkConnectionProbeService probeService,
            DingTalkWorkNotificationProbeService notificationProbeService,
            HomeSchoolSyncService homeSchoolSyncService) {
        this.settings = settings;
        this.authProvider = authProvider;
        this.orgProvider = orgProvider;
        this.authService = authService;
        this.foundation = foundation;
        this.dingtalkLifecycle = dingtalkLifecycle;
        this.probeService = probeService;
        this.notificationProbeService = notificationProbeService;
        this.homeSchoolSyncService = homeSchoolSyncService;
    }

    /**
     * Ticket 04: clears the DingTalk keys into the 7-day recycle bin. The snapshot
     * (secret encrypted) lives in {@code recent_deletion}, never in the audit row.
     * The path mirrors the other {@code /integrations/dingtalk/*} endpoints; the old
     * {@code /integration/dingtalk} path stays as a compatibility alias.
     */
    @DeleteMapping({"/integrations/dingtalk/config", "/integration/dingtalk"})
    @PreAuthorize("hasAuthority('" + Permissions.INTEGRATION_MANAGE + "')")
    public Map<String, Object> clear() {
        return dingtalkLifecycle.delete();
    }

    @GetMapping("/integrations/dingtalk/config")
    @PreAuthorize("hasAuthority('" + Permissions.INTEGRATION_MANAGE + "')")
    public DingTalkConfigDto config() {
        return new DingTalkConfigDto(
                settings.dingtalkEnabled(),
                settings.dingtalkAppKey(),
                settings.dingtalkAppSecret() != null && !settings.dingtalkAppSecret().isBlank(),
                settings.dingtalkAgentId(),
                settings.dingtalkCorpId(),
                settings.dingtalkSyncStrategy());
    }

    /** Public: the login page needs to know whether to attempt H5免登 and with which corpId. */
    @GetMapping("/auth/dingtalk/config")
    public Map<String, Object> publicConfig() {
        return Map.of(
                "enabled", settings.dingtalkEnabled(),
                "corpId", settings.dingtalkCorpId());
    }

    @PutMapping("/integrations/dingtalk/config")
    @PreAuthorize("hasAuthority('" + Permissions.INTEGRATION_MANAGE + "')")
    public DingTalkConfigDto update(@RequestBody UpdateDingTalkConfigRequest request) {
        if (request.syncStrategy() != null
                && !List.of("dingtalk", "local").contains(request.syncStrategy())) {
            throw ApiException.badRequest("同步策略只能是 dingtalk 或 local");
        }

        Map<String, String> values = new LinkedHashMap<>();
        if (request.enabled() != null) {
            values.put(SettingsService.DINGTALK_ENABLED, String.valueOf(request.enabled()));
        }
        if (request.appKey() != null) {
            values.put(SettingsService.DINGTALK_APP_KEY, request.appKey());
        }
        if (request.appSecret() != null && !request.appSecret().isBlank()) {
            values.put(SettingsService.DINGTALK_APP_SECRET, request.appSecret());
        }
        if (request.agentId() != null) {
            values.put(SettingsService.DINGTALK_AGENT_ID, request.agentId());
        }
        if (request.corpId() != null) {
            values.put(SettingsService.DINGTALK_CORP_ID, request.corpId());
        }
        if (request.syncStrategy() != null) {
            values.put(SettingsService.DINGTALK_SYNC_STRATEGY, request.syncStrategy());
        }
        if (!values.isEmpty()) {
            settings.putAll(values);
        }
        return config();
    }

    @PostMapping("/integrations/dingtalk/test-connection")
    @PreAuthorize("hasAuthority('" + Permissions.INTEGRATION_MANAGE + "')")
    public DingTalkTestConnectionResponse testConnection(
            @RequestBody DingTalkTestConnectionRequest request) {
        var code = probeService.probe(request.appKey(), request.appSecret(), request.useSavedSecret());
        return new DingTalkTestConnectionResponse(code.success(), code.name(), code.message());
    }

    /** Sends one real work notification to the signed-in admin's own DingTalk account. */
    @PostMapping("/integrations/dingtalk/test-notification")
    @PreAuthorize("hasAuthority('" + Permissions.INTEGRATION_MANAGE + "')")
    public DingTalkTestNotificationResponse testNotification() {
        var result = notificationProbeService.test();
        return new DingTalkTestNotificationResponse(result.success(), result.message());
    }

    @PostMapping("/integrations/dingtalk/sync")
    @PreAuthorize("hasAuthority('" + Permissions.INTEGRATION_MANAGE + "')")
    public OrgSyncResult sync() {
        return orgProvider.sync();
    }

    /**
     * Strictly read-only classification of the readable directory. Nothing is
     * written here, not even an audit row.
     */
    @PostMapping("/integrations/dingtalk/sync/preview")
    @PreAuthorize("hasAuthority('" + Permissions.INTEGRATION_MANAGE + "')")
    public SyncPreviewDto preview(@RequestBody(required = false) ConfirmRequest request) {
        return DingTalkSyncDtos.from(orgProvider.preview(decisions(request)));
    }

    /** Writes the selected scope; re-plans the directory so preview and write agree. */
    @PostMapping("/integrations/dingtalk/sync/confirm")
    @PreAuthorize("hasAuthority('" + Permissions.INTEGRATION_MANAGE + "')")
    public OrgSyncResult confirm(@RequestBody(required = false) ConfirmRequest request) {
        return orgProvider.confirm(decisions(request));
    }

    /** 家校通讯录预演：严格只读，不写业务表也不写审计。 */
    @PostMapping("/integrations/dingtalk/home-school/sync/preview")
    @PreAuthorize("hasAuthority('" + Permissions.INTEGRATION_MANAGE + "')")
    public PreviewDto homeSchoolPreview(
            @RequestBody(required = false) HomeSchoolSyncDtos.PreviewRequest request) {
        return HomeSchoolSyncDtos.from(
                homeSchoolSyncService.preview(request == null ? null : request.semesterId()));
    }

    /** 家校通讯录确认：按勾选班级幂等写入年级、行政班与教学班。 */
    @PostMapping("/integrations/dingtalk/home-school/sync/confirm")
    @PreAuthorize("hasAuthority('" + Permissions.INTEGRATION_MANAGE + "')")
    public ConfirmResultDto homeSchoolConfirm(
            @RequestBody(required = false) HomeSchoolSyncDtos.ConfirmRequest request) {
        return HomeSchoolSyncDtos.from(homeSchoolSyncService.confirm(
                request == null ? null : request.semesterId(),
                request == null ? null : request.selectedClassDeptIds()));
    }

    private DingTalkSyncDecisions decisions(ConfirmRequest request) {
        if (request == null) {
            return DingTalkSyncDecisions.none();
        }
        List<DingTalkSyncDecisions.Decision> suspected = new ArrayList<>();
        if (request.suspectedDecisions() != null) {
            for (SuspectedDecisionDto dto : request.suspectedDecisions()) {
                if (dto == null || dto.userId() == null) {
                    continue;
                }
                DingTalkSyncDecisions.Action action;
                try {
                    action = DingTalkSyncDecisions.Action.valueOf(
                            dto.action() == null ? "" : dto.action().trim().toUpperCase(Locale.ROOT));
                } catch (IllegalArgumentException ex) {
                    throw ApiException.badRequest("疑似同名处理只能是 MERGE / CREATE / SKIP");
                }
                if (action == DingTalkSyncDecisions.Action.MERGE && dto.teacherId() == null) {
                    throw ApiException.badRequest("合并疑似同名用户时必须指定 teacherId");
                }
                suspected.add(new DingTalkSyncDecisions.Decision(dto.userId(), action, dto.teacherId()));
            }
        }
        List<DingTalkSyncDecisions.DeactivationSelection> deactivations = new ArrayList<>();
        if (request.deactivationSelections() != null) {
            for (DingTalkSyncDtos.DeactivationSelectionDto selection : request.deactivationSelections()) {
                deactivations.add(selection == null ? null : new DingTalkSyncDecisions.DeactivationSelection(
                        selection.accountId(), selection.teacherId(), selection.dingtalkUserId()));
            }
        }
        return DingTalkSyncDecisions.of(
                request.excludedDepartments(),
                request.excludedDepartmentIds(),
                request.excludedUserIds(),
                suspected,
                deactivations);
    }

    @GetMapping("/integrations/dingtalk/logs")
    @PreAuthorize("hasAuthority('" + Permissions.INTEGRATION_MANAGE + "')")
    public List<AuditLogDto> logs() {
        return foundation.auditLogs().stream()
                .filter(log -> Set.of("DINGTALK_SYNC", "DINGTALK_HOME_SCHOOL_SYNC").contains(log.action()))
                .toList();
    }

    /** Stream-mode callback entry point, authenticated with the configured app secret. */
    @PostMapping("/integrations/dingtalk/event")
    public Map<String, String> event(
            @org.springframework.web.bind.annotation.RequestHeader(
                            value = "X-DingTalk-Token", required = false)
                    String token,
            @RequestBody DingTalkEventRequest request) {
        if (!settings.dingtalkEnabled()) {
            throw ApiException.badRequest("钉钉集成未启用");
        }
        String expected = settings.dingtalkEventToken();
        if (expected == null || expected.isBlank() || token == null
                || !java.security.MessageDigest.isEqual(
                        expected.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                        token.getBytes(java.nio.charset.StandardCharsets.UTF_8))) {
            throw ApiException.forbidden("钉钉事件校验失败");
        }
        orgProvider.applyEvent(
                request.type(),
                new DingUser(request.userId(), request.name(), request.mobile(), request.email(),
                        request.jobNumber(), request.title(), true, List.of(), List.of()));
        return Map.of("status", "ok");
    }

    @PostMapping("/auth/dingtalk")
    public LoginResponse login(@Valid @RequestBody DingTalkLoginRequest request) {
        String username = authProvider.authenticate(new AuthCredentials(null, null, request.authCode()))
                .orElseThrow(() -> ApiException.unauthorized("钉钉登录暂时不可用，请联系超级管理员"));
        return authService.issueFor(username);
    }
}
