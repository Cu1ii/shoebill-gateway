package com.shoebill.supplier.dto;

/**
 * 上游账号认证方式，决定凭证注入与协议兼容规则。
 * <p>
 * 通过 {@link #fromRaw(String)} 解析配置值：空值或无法识别的值默认回退为 {@link #API_KEY}。
 */
public enum AuthType {
    API_KEY,
    OAUTH;

    public static AuthType fromRaw(String raw) {
        if (raw == null || raw.isBlank()) {
            return API_KEY;
        }
        String upper = raw.trim().toUpperCase();
        if ("OAUTH".equals(upper) || "OAUTH_TOKEN".equals(upper)) {
            return OAUTH;
        }
        return API_KEY;
    }
}
