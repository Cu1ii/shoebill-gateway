package com.shoebill.supplier;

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
