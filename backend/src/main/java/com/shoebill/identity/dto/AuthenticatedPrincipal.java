package com.shoebill.identity.dto;

/**
 * 网关鉴权通过后返回的主体信息视图。
 * <p>聚合了 API Key 与用户双方的标识及状态；其中 {@code keyPrefix} 仅为密钥前 12 位脱敏前缀，
 * 不包含明文密钥或完整哈希，鉴权有效的前提是 {@code keyStatus} 与 {@code userStatus} 均为 {@code active}。</p>
 *
 * @param apiKeyId   API Key 主键 ID
 * @param apiKeyCode API Key 业务编码
 * @param keyPrefix  密钥脱敏前缀（前 12 位）
 * @param keyStatus  Key 状态（active/disabled 等）
 * @param userId     所属用户 ID
 * @param userCode   用户业务编码
 * @param username   用户名
 * @param userStatus 用户状态（active/disabled 等）
 */
public record AuthenticatedPrincipal(
        long apiKeyId,
        String apiKeyCode,
        String keyPrefix,
        String keyStatus,
        long userId,
        String userCode,
        String username,
        String userStatus
) {}
