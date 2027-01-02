package com.shoebill.common.util;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.UUID;

/**
 * 编码、密钥与摘要生成工具（不可实例化）。
 * 业务编码采用“前缀_随机片段”形式；网关明文密钥使用 {@link SecureRandom} 生成高熵随机串，
 * 避免可预测性。密钥脱敏仅保留末 4 位字符，其余部分以星号遮蔽。
 */
public final class CodeGenerator {

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();
    private static final char[] ALPHANUM = "abcdefghijklmnopqrstuvwxyz0123456789".toCharArray();

    private CodeGenerator() {}

    /** 生成带业务前缀的编码：{@code prefix_} 后接 UUID 去连字符后的前 16 位字符。 */
    public static String newCode(String prefix) {
        String uuid = UUID.randomUUID().toString().replace("-", "");
        return prefix + "_" + uuid.substring(0, 16);
    }

    public static String newUuid() {
        return UUID.randomUUID().toString();
    }

    /** 生成网关明文密钥：{@code sb-gw-} 加 40 位随机小写字母或数字，总长 46 字符。 */
    public static String newGatewayPlainKey() {
        StringBuilder sb = new StringBuilder(48);
        sb.append("sb-gw-");
        for (int i = 0; i < 40; i++) {
            sb.append(ALPHANUM[SECURE_RANDOM.nextInt(ALPHANUM.length)]);
        }
        return sb.toString();
    }

    public static String sha256Hex(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest((input == null ? "" : input).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (Exception ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    /** 脱敏密钥：空值或长度不超过 4 时返回 {@code ****}，否则仅保留末 4 位字符。 */
    public static String maskSecret(String secret) {
        if (secret == null || secret.isEmpty()) {
            return "****";
        }
        if (secret.length() <= 4) {
            return "****";
        }
        return "****" + secret.substring(secret.length() - 4);
    }
}
