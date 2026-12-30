package com.shoebill.reporter;

public record UserLiveRow(
        long userId,
        String modelCode,
        String groupName,
        long activeConcurrency,
        long queuedCount
) {
}
