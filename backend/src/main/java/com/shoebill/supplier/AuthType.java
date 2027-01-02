package com.shoebill.supplier;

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
