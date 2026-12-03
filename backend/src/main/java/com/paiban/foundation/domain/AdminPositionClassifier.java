package com.paiban.foundation.domain;

import java.util.List;
import org.springframework.util.StringUtils;

/**
 * 把钉钉职位翻译成人员类型。
 *
 * <p>钉钉的 {@code title} 是自由文本，学校里常见的填法混着两类：
 * 「教务主任 / 校长 / 总务处」是真正的行政职务，「语文教师 / 备课组长」只是任课
 * 身份。因此不能简单地「有职位就算行政」，而是先去掉「班主任」这种任课职责，
 * 再看是否命中行政关键词。未命中的一律按任课教师处理。
 *
 * <p>判定只是同步时的默认值；教师管理页可以手工改人员类型，避免个别学校的
 * 特殊叫法被误判后没有出口。
 */
public final class AdminPositionClassifier {

    /** 命中任一关键词即视为行政岗位；顺序不影响结果。 */
    private static final List<String> ADMIN_KEYWORDS = List.of(
            "校长", "书记", "主任", "教务", "德育", "政教", "总务", "后勤",
            "行政", "校办", "办公室", "人事", "财务", "会计", "出纳",
            "校医", "图书", "档案", "保卫", "保安", "食堂", "宿管",
            "教辅", "实验员", "司机", "团委", "采购", "资产", "维修", "文印");

    /** 任课职责：含「主任」但不是行政职务，匹配前先剔除。 */
    private static final String HOMEROOM_DUTY = "班主任";

    private AdminPositionClassifier() {}

    public static StaffType classify(String position) {
        if (!StringUtils.hasText(position)) {
            return StaffType.TEACHER;
        }
        String normalized = position.replaceAll("\\s+", "");
        String withoutHomeroom = normalized.replace(HOMEROOM_DUTY, "");
        boolean admin = ADMIN_KEYWORDS.stream().anyMatch(withoutHomeroom::contains);
        return admin ? StaffType.ADMIN : StaffType.TEACHER;
    }

    public static boolean isAdminPosition(String position) {
        return classify(position) == StaffType.ADMIN;
    }
}
