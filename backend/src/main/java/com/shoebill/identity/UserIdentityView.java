package com.shoebill.identity;

public record UserIdentityView(
        long userId,
        String userCode,
        String username,
        String status
) {}
