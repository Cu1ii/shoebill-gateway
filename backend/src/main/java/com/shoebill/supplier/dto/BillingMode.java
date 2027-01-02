package com.shoebill.supplier.dto;

/**
 * 供应商计费模式，决定资源池余额预留策略与结算路径。
 * <p>
 * 通过 {@link #fromRaw(String)} 解析配置值：空值、存量值 {@code API_KEY} 或其他未知值均回退为 {@link #PAY_AS_YOU_GO}。
 */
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
