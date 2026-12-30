package com.shoebill.reporter;

public record GroupLiveRow(
        String modelCode,
        String groupName,
        long configuredConc,
        long availableConc,
        long activeConc,
        long queuedCount
) {
}
