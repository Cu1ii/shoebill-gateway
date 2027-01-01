package com.shoebill.identity;

public record AuthenticatedPrincipal(
        long apiKeyId,
        String apiKeyCode,
        String keyPrefix,
        String keyStatus,
        long userId,
        String userCode,
        String username,
        String userStatus
) {}
