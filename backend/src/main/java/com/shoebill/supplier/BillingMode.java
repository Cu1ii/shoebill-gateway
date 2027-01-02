package com.shoebill.supplier;

public enum BillingMode {
    PAY_AS_YOU_GO,
    SUBSCRIPTION;

    public static BillingMode fromRaw(String raw) {
        if (raw == null || raw.isBlank()) {
            return PAY_AS_YOU_GO;
        }
        String upper = raw.trim().toUpperCase();
        if ("SUBSCRIPTION".equals(upper)) {
            return SUBSCRIPTION;
        }
        // 兼容 SUB-001 存量值 API_KEY
        return PAY_AS_YOU_GO;
    }
}
