package com.paiban.integration.dingtalk;

import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.util.StringUtils;

/**
 * A structured error returned by the DingTalk open platform. Carries the
 * {@code errcode}/{@code sub_code} pair so callers can tell an IP whitelist
 * rejection or an inaccessible department apart from a transient failure.
 */
public class DingTalkApiException extends RuntimeException {

    private static final int DEPARTMENT_UNAVAILABLE = 41;
    private static final int IP_WHITELIST_SUB_CODE = 60020;
    private static final Set<Integer> HOME_SCHOOL_PERMISSION_CODES = Set.of(60011, 50004, 88);

    /** 家校接口未授权时的中文操作指引，直接进入异常消息供前端展示。 */
    public static final String HOME_SCHOOL_PERMISSION_GUIDANCE =
            "钉钉家校通讯录权限未开通，请在钉钉开放平台为当前应用勾选『家校通讯录』读取权限后重试";

    /** OAPI carries the token as a query parameter, so transport errors can echo it. */
    private static final Pattern ACCESS_TOKEN = Pattern.compile("(?i)(access_token=)[^&\\s\"']+");

    private final int errorCode;
    private final int subCode;

    public DingTalkApiException(String action, int errorCode, int subCode, String errorMessage) {
        super(describe(action, errorCode, subCode, errorMessage));
        this.errorCode = errorCode;
        this.subCode = subCode;
    }

    public int errorCode() {
        return errorCode;
    }

    public int subCode() {
        return subCode;
    }

    /** The application's IP whitelist rejected the request (errcode 88 / sub_code 60020). */
    public boolean isIpWhitelist() {
        return subCode == IP_WHITELIST_SUB_CODE;
    }

    /** The department does not exist or is not readable; other departments are still usable. */
    public boolean isDepartmentUnavailable() {
        return errorCode == DEPARTMENT_UNAVAILABLE;
    }

    /**
     * 家校通讯录接口未开通权限：常见错误码（60011/50004/88）或错误文本里出现
     * 「权限」「未授权」等提示。调用方据此给出明确的开通指引，而不是泛化失败。
     */
    public boolean isHomeSchoolPermissionDenied() {
        if (isIpWhitelist()) {
            return false;
        }
        if (HOME_SCHOOL_PERMISSION_CODES.contains(errorCode)
                || HOME_SCHOOL_PERMISSION_CODES.contains(subCode)) {
            return true;
        }
        String message = getMessage();
        if (!StringUtils.hasText(message)) {
            return false;
        }
        String lower = message.toLowerCase(Locale.ROOT);
        return message.contains("权限")
                || message.contains("未授权")
                || lower.contains("not authorized")
                || lower.contains("unauthorized")
                || lower.contains("no permission");
    }

    /**
     * 票 04：HTTP 响应缺少必要结构（{@code result}/{@code list}）时的协议失败。
     * 它绝不能退化成「合法的空目录」，否则缺失账号会被误判成整批离职。
     */
    public static DingTalkApiException incomplete(String action) {
        return new DingTalkApiException(
                action + " 的响应缺少必要结构（result/list），不能当作空目录", -1, 0, null);
    }

    /** Throws when the response carries a non-zero DingTalk error code. */
    public static void check(Map<?, ?> response, String action) {
        if (response == null) {
            return;
        }
        int errorCode = intValue(response.containsKey("errcode") ? response.get("errcode") : response.get("code"));
        if (errorCode == 0) {
            return;
        }
        int subCode = intValue(response.get("sub_code"));
        Object message = response.get("errmsg") != null ? response.get("errmsg") : response.get("message");
        throw new DingTalkApiException(action, errorCode, subCode, message == null ? null : message.toString());
    }

    /**
     * Masks {@code access_token} values before a transport error becomes a log,
     * response or audit detail. DingTalk OAPI puts the token in the URL, and
     * RestClient error messages can quote the full URI.
     */
    public static String redact(String message) {
        return message == null ? null : ACCESS_TOKEN.matcher(message).replaceAll("$1***");
    }

    private static String describe(String action, int errorCode, int subCode, String errorMessage) {
        StringBuilder text = new StringBuilder(action)
                .append("失败：errcode=").append(errorCode);
        if (subCode != 0) {
            text.append("，sub_code=").append(subCode);
        }
        if (errorMessage != null && !errorMessage.isBlank()) {
            text.append("，").append(redact(errorMessage));
        }
        if (subCode == IP_WHITELIST_SUB_CODE) {
            text.append("。钉钉拒绝了服务器出口 IP，请把服务器 IPv4 加入该应用的 IP 白名单后重试");
        }
        return text.toString();
    }

    private static int intValue(Object value) {
        if (value instanceof Number number) {
            return number.intValue();
        }
        if (value instanceof String text && !text.isBlank()) {
            try {
                return Integer.parseInt(text.trim());
            } catch (NumberFormatException ignored) {
                return 0;
            }
        }
        return 0;
    }
}
