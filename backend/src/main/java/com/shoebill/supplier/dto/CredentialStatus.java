package com.shoebill.supplier.dto;

/**
 * 上游凭证（尤其是 OAuth 凭证）的有效性与刷新状态。
 * <p>
 * 通过 {@link #fromRaw(String)} 解析存储值：空值或非法值宽容回退为 {@link #VALID}。
 */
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
