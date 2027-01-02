package com.shoebill.supplier.dto;

/**
 * 上游接口协议类型。
 * <p>定义网关对接上游供应商的协议形态（OpenAI Chat、OpenAI Responses、Codex Responses、System One），
 * 并约束其与客户端协议 {@link ClientProtocol} 的兼容关系及与鉴权方式 {@link AuthType} 的匹配规则。</p>
 */
public enum UpstreamProtocol {
    OPENAI_CHAT,
    OPENAI_RESPONSES,
    CODEX_RESPONSES,
    SYSTEM_ONE;

    public boolean supports(ClientProtocol clientProtocol) {
        if (clientProtocol == null) {
            return false;
        }
        if (this == SYSTEM_ONE) {
            return clientProtocol == ClientProtocol.SYSTEM_ONE;
        }
        return clientProtocol == ClientProtocol.CHAT;
    }

    public boolean isSupportedWith(AuthType authType) {
        if (authType == null) {
            return false;
        }
        return switch (this) {
            case CODEX_RESPONSES -> authType == AuthType.OAUTH;
            case OPENAI_CHAT, OPENAI_RESPONSES, SYSTEM_ONE -> authType == AuthType.API_KEY;
        };
    }

    public static UpstreamProtocol fromRaw(String raw) {
        if (raw == null || raw.isBlank()) {
            return OPENAI_CHAT;
        }
        String upper = raw.trim().toUpperCase();
        return switch (upper) {
            case "OPENAI_RESPONSES", "RESPONSES" -> OPENAI_RESPONSES;
            case "CODEX_RESPONSES", "CODEX" -> CODEX_RESPONSES;
            case "SYSTEM_ONE", "SYSTEMONE" -> SYSTEM_ONE;
            default -> OPENAI_CHAT;
        };
    }
}
