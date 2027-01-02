package com.shoebill.supplier;

public enum CredentialStatus {
    VALID,
    REFRESHING_FAILED,
    REAUTH_REQUIRED;

    public static CredentialStatus fromRaw(String raw) {
        if (raw == null || raw.isBlank()) {
            return VALID;
        }
        try {
            return valueOf(raw.trim().toUpperCase());
        } catch (IllegalArgumentException ignored) {
            return VALID;
        }
    }
}
