package com.shoebill.reporter.dto;

import java.util.List;

/**
 * 实时状态视图快照，包含更新时间以及分组、用户维度的运行状态列表。
 * 列表字段在构造时规范为非空不可变副本。
 */
public record LiveStatusView(
        String updatedTime,
        List<GroupLiveRow> groups,
        List<UserLiveRow> users
) {
    /** 紧凑构造器：将空列表归一化为空集合，并复制为不可变列表。 */
    public LiveStatusView {
        groups = groups == null ? List.of() : List.copyOf(groups);
        users = users == null ? List.of() : List.copyOf(users);
    }
}
