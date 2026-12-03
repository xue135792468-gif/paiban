package com.paiban.integration.service;

import com.paiban.common.settings.SettingsService;
import com.paiban.common.web.ApiException;
import com.paiban.foundation.domain.Teacher;
import com.paiban.foundation.domain.TeacherRepository;
import com.paiban.identity.domain.AppUser;
import com.paiban.identity.service.UserService;
import com.paiban.integration.dingtalk.DingTalkClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

/**
 * Sends one end-to-end work notification to the signed-in administrator's own
 * DingTalk account. This verifies the AgentId and the app's work-notification
 * permission without writing settings, audit rows or business data.
 */
@Service
public class DingTalkWorkNotificationProbeService {

    private static final Logger log =
            LoggerFactory.getLogger(DingTalkWorkNotificationProbeService.class);
    private static final String TITLE = "排课系统通知通道测试";
    private static final String LINK = "/settings/general#dingtalk-integration";
    private static final String UNBOUND_MESSAGE =
            "当前管理员账号尚未绑定钉钉教师档案，请先在教师档案或钉钉免登绑定后再测试";

    private final SettingsService settings;
    private final UserService users;
    private final TeacherRepository teachers;
    private final DingTalkClient client;

    public DingTalkWorkNotificationProbeService(
            SettingsService settings,
            UserService users,
            TeacherRepository teachers,
            DingTalkClient client) {
        this.settings = settings;
        this.users = users;
        this.teachers = teachers;
        this.client = client;
    }

    public TestNotificationResult test() {
        if (!settings.dingtalkEnabled()) {
            throw ApiException.badRequest("请先启用钉钉集成");
        }
        if (!StringUtils.hasText(settings.dingtalkAgentId())) {
            throw ApiException.badRequest("请先填写 AgentId");
        }

        AppUser current = users.current();
        if (current.getTeacherId() == null) {
            throw ApiException.badRequest(UNBOUND_MESSAGE);
        }
        Teacher teacher = teachers.findById(current.getTeacherId()).orElse(null);
        if (teacher == null || teacher.getDeletedAt() != null) {
            throw ApiException.badRequest("当前管理员账号关联的教师档案不存在或已删除，请重新绑定后再测试");
        }
        if (!StringUtils.hasText(teacher.getDingtalkUserId())) {
            throw ApiException.badRequest(UNBOUND_MESSAGE);
        }

        boolean sent;
        try {
            // 网络调用必须在事务外；这里不存在外层事务，也不写任何业务表。
            sent = client.sendWorkNotification(
                    teacher.getDingtalkUserId(),
                    TITLE,
                    "### " + TITLE + "\n\n收到这条消息说明钉钉工作通知通道已配置成功。",
                    LINK);
        } catch (RuntimeException ex) {
            // The client is responsible for redacting vendor bodies; keep the log token-free.
            log.warn("钉钉工作通知探针发送异常");
            sent = false;
        }
        if (!sent) {
            return new TestNotificationResult(false, "发送失败，请检查 AgentId 与应用工作通知权限");
        }
        return new TestNotificationResult(
                true, "测试工作通知已发送至「" + teacher.getName() + "」的钉钉");
    }

    /** Kept separate from the HTTP DTO so the service has no web dependency. */
    public record TestNotificationResult(boolean success, String message) {}
}
