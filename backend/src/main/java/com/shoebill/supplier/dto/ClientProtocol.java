package com.shoebill.supplier.dto;

/**
 * 客户端请求协议类型，用于准入校验、成本预估及与上游协议的匹配。
 * <p>
 * 通过 {@link #fromRaw(String)} 解析请求来源标识：空值或未知值默认回退为 {@link #CHAT}。
 */
public enum ClientProtocol {
    CHAT,
    SYSTEM_ONE;

    public static ClientProtocol fromRaw(String raw) {
        if (raw == null || raw.isBlank()) {
            return CHAT;
        }
        String upper = raw.trim().toUpperCase();
        if ("SYSTEM_ONE".equals(upper) || "SYSTEMONE".equals(upper)) {
            return SYSTEM_ONE;
        }
        return CHAT;
    }
}
