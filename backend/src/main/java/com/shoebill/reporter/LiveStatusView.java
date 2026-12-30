package com.shoebill.reporter;

import java.util.List;

public record LiveStatusView(
        String updatedTime,
        List<GroupLiveRow> groups,
        List<UserLiveRow> users
) {
    public LiveStatusView {
        groups = groups == null ? List.of() : List.copyOf(groups);
        users = users == null ? List.of() : List.copyOf(users);
    }
}
