package com.shoebill.supplier.internal.crypto;

import com.shoebill.common.config.ShoebillProperties;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Component;

/**
 * 上游凭证 AES-256-GCM 加解密器。
 * 每条记录使用随机 12 字节 IV，存储格式为 {@code v1:<base64(iv|ciphertext+tag)>}。
 */
@Component
public class CredentialCipher {

    public static final String VERSION_PREFIX = "v1:";
    public static final String PLAINTEXT_MIGRATION_PREFIX = "plain:";
    private static final int IV_LENGTH = 12;
    private static final int TAG_BITS = 128;

    private final SecretKey secretKey;
    private final SecureRandom secureRandom = new SecureRandom();

    public CredentialCipher(ShoebillProperties properties) {
        this(properties.security().credentialEncryptionKey());
    }

    public CredentialCipher(String base64Key) {
        if (base64Key == null || base64Key.isBlank()) {
            throw new IllegalArgumentException("shoebill.security.credential-encryption-key must not be blank");
        }
        byte[] keyBytes;
        try {
            keyBytes = Base64.getDecoder().decode(base64Key.trim());
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("shoebill.security.credential-encryption-key must be valid Base64", ex);
        }
        if (keyBytes.length != 32) {
            throw new IllegalArgumentException("shoebill.security.credential-encryption-key must decode to exactly 32 bytes");
        }
        this.secretKey = new SecretKeySpec(keyBytes, "AES");
    }

    public String encrypt(String plaintext) {
        if (plaintext == null) {
            return null;
        }
        try {
            byte[] iv = new byte[IV_LENGTH];
            secureRandom.nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, secretKey, new GCMParameterSpec(TAG_BITS, iv));
            byte[] ct = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            ByteBuffer buffer = ByteBuffer.allocate(iv.length + ct.length);
            buffer.put(iv);
            buffer.put(ct);
            return VERSION_PREFIX + Base64.getEncoder().encodeToString(buffer.array());
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to encrypt upstream credential", ex);
        }
    }

    public String decrypt(String ciphertext) {
        if (ciphertext == null || ciphertext.isBlank()) {
            return null;
        }
        if (ciphertext.startsWith(PLAINTEXT_MIGRATION_PREFIX)) {
            return ciphertext.substring(PLAINTEXT_MIGRATION_PREFIX.length());
        }
        if (!ciphertext.startsWith(VERSION_PREFIX)) {
            throw new IllegalStateException("Unsupported credential ciphertext format");
        }
        String encoded = ciphertext.substring(VERSION_PREFIX.length());
        try {
            byte[] combined = Base64.getDecoder().decode(encoded);
            if (combined.length <= IV_LENGTH) {
                throw new IllegalStateException("Corrupted credential ciphertext payload");
            }
            byte[] iv = new byte[IV_LENGTH];
            byte[] ct = new byte[combined.length - IV_LENGTH];
            System.arraycopy(combined, 0, iv, 0, IV_LENGTH);
            System.arraycopy(combined, IV_LENGTH, ct, 0, ct.length);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, secretKey, new GCMParameterSpec(TAG_BITS, iv));
            byte[] plain = cipher.doFinal(ct);
            return new String(plain, StandardCharsets.UTF_8);
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to decrypt upstream credential", ex);
        }
    }

    public boolean needsEncryption(String stored) {
        return stored != null && stored.startsWith(PLAINTEXT_MIGRATION_PREFIX);
    }
}
