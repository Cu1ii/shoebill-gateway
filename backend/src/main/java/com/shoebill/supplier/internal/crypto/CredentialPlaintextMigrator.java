package com.shoebill.supplier.internal.crypto;

import com.shoebill.supplier.internal.mapper.UpstreamCredentialMapper;
import com.shoebill.supplier.internal.mapper.entity.UpstreamCredentialRow;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.stereotype.Component;

/**
 * 启动期凭证迁移任务：将 SQL 迁移暂存的 {@code plain:} 前缀明文加密为 AES-256-GCM 密文。
 */
@Component
public class CredentialPlaintextMigrator implements SmartInitializingSingleton {

    private static final Logger log = LoggerFactory.getLogger(CredentialPlaintextMigrator.class);

    private final UpstreamCredentialMapper credentialMapper;
    private final CredentialCipher cipher;

    public CredentialPlaintextMigrator(
            UpstreamCredentialMapper credentialMapper,
            CredentialCipher cipher
    ) {
        this.credentialMapper = credentialMapper;
        this.cipher = cipher;
    }

    @Override
    public void afterSingletonsInstantiated() {
        migratePlaintextCredentials();
    }

    public int migratePlaintextCredentials() {
        List<UpstreamCredentialRow> rows;
        try {
            rows = credentialMapper.selectActiveByPlaintextPrefix(CredentialCipher.PLAINTEXT_MIGRATION_PREFIX);
        } catch (Exception ex) {
            log.warn("Skipped plaintext credential migration check: {}", ex.getMessage());
            return 0;
        }
        int migrated = 0;
        for (UpstreamCredentialRow row : rows) {
            boolean changed = false;
            String secret = row.getSecretCiphertext();
            String refresh = row.getRefreshTokenCiphertext();
            String idToken = row.getIdTokenCiphertext();
            if (cipher.needsEncryption(secret)) {
                secret = cipher.encrypt(cipher.decrypt(secret));
                changed = true;
            }
            if (cipher.needsEncryption(refresh)) {
                refresh = cipher.encrypt(cipher.decrypt(refresh));
                changed = true;
            }
            if (cipher.needsEncryption(idToken)) {
                idToken = cipher.encrypt(cipher.decrypt(idToken));
                changed = true;
            }
            if (!changed) {
                continue;
            }
            int updated = credentialMapper.updateByVersion(
                    row.getCredentialCode(),
                    row.getVersion(),
                    secret,
                    refresh,
                    idToken,
                    row.getExpiresTime(),
                    row.getCredentialStatus(),
                    row.getLastRefreshTime(),
                    row.getLastRefreshError()
            );
            if (updated > 0) {
                migrated++;
            }
        }
        if (migrated > 0) {
            log.info("Encrypted {} legacy plaintext upstream credential record(s)", migrated);
        }
        return migrated;
    }
}
