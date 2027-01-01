package com.shoebill.identity.internal.service;

import com.shoebill.common.pubsub.ConfigReloadBroadcaster;
import com.shoebill.common.util.CodeGenerator;
import com.shoebill.identity.AuthenticatedPrincipal;
import com.shoebill.identity.UserIdentityView;
import com.shoebill.identity.internal.entity.ApiKeyRow;
import com.shoebill.identity.internal.entity.UserRow;
import com.shoebill.identity.internal.mapper.ApiKeyMapper;
import com.shoebill.identity.internal.mapper.UserMapper;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class IdentitySnapshotStore implements SmartInitializingSingleton {

    private static final Logger log = LoggerFactory.getLogger(IdentitySnapshotStore.class);

    private final UserMapper userMapper;
    private final ApiKeyMapper apiKeyMapper;
    private final ConfigReloadBroadcaster reloadBroadcaster;

    private final AtomicReference<Snapshot> current = new AtomicReference<>();
    private final AtomicLong versionGen = new AtomicLong(0L);
    private final Object rebuildLock = new Object();

    public IdentitySnapshotStore(
            UserMapper userMapper,
            ApiKeyMapper apiKeyMapper,
            ConfigReloadBroadcaster reloadBroadcaster
    ) {
        this.userMapper = userMapper;
        this.apiKeyMapper = apiKeyMapper;
        this.reloadBroadcaster = reloadBroadcaster;
    }

    @Override
    public void afterSingletonsInstantiated() {
        reloadNow();
        reloadBroadcaster.registerListener(msg -> reloadNow());
    }

    public Snapshot get() {
        Snapshot snap = current.get();
        if (snap == null) {
            throw new IllegalStateException("IdentitySnapshot not initialized yet");
        }
        return snap;
    }

    public void reloadNow() {
        synchronized (rebuildLock) {
            current.set(buildSnapshot(versionGen.incrementAndGet()));
        }
    }

    public void publishReload(String changedKeys, long targetId) {
        reloadNow();
        Snapshot snap = current.get();
        reloadBroadcaster.publish(changedKeys, targetId, snap == null ? "" : snap.fingerprint());
    }

    @Scheduled(fixedDelayString = "${shoebill.pubsub.fingerprint-fallback-seconds:30}000")
    public void verifyFingerprintAndFallbackReload() {
        try {
            synchronized (rebuildLock) {
                Snapshot existing = current.get();
                Snapshot candidate = buildSnapshot(0L);
                if (existing == null || !existing.fingerprint().equals(candidate.fingerprint())) {
                    Snapshot next = buildSnapshot(versionGen.incrementAndGet());
                    current.set(next);
                    log.info("30s fingerprint fallback reloaded identity snapshot version={}", next.version());
                }
            }
        } catch (Exception ex) {
            log.error("30s identity snapshot fingerprint check failed", ex);
        }
    }

    private Snapshot buildSnapshot(long version) {
        List<UserRow> users = userMapper.selectAll().stream()
                .sorted(Comparator.comparing(UserRow::getId))
                .toList();
        List<ApiKeyRow> keys = apiKeyMapper.selectAllNonDeleted().stream()
                .sorted(Comparator.comparing(ApiKeyRow::getId))
                .toList();

        Map<Long, UserIdentityView> usersById = new HashMap<>();
        for (UserRow u : users) {
            String code = (u.getUserCode() == null || u.getUserCode().isBlank())
                    ? "usr_" + u.getId() : u.getUserCode();
            usersById.put(u.getId(), new UserIdentityView(u.getId(), code, u.getName(), u.getStatus()));
        }

        Map<String, AuthenticatedPrincipal> byKeyHash = new HashMap<>();
        for (ApiKeyRow k : keys) {
            if (!"active".equals(k.getStatus())) {
                continue;
            }
            UserIdentityView owner = usersById.get(k.getUserId());
            if (owner == null) {
                continue;
            }
            String akCode = (k.getApiKeyCode() == null || k.getApiKeyCode().isBlank())
                    ? "key_" + k.getId() : k.getApiKeyCode();
            byKeyHash.put(k.getKeyHash(), new AuthenticatedPrincipal(
                    k.getId(), akCode, k.getKeyPrefix(), k.getStatus(),
                    owner.userId(), owner.userCode(), owner.username(), owner.status()
            ));
        }

        StringBuilder fp = new StringBuilder();
        users.forEach(u -> fp.append("u:").append(u.getId()).append(':').append(u.getName()).append(':').append(u.getStatus()).append(';'));
        keys.forEach(k -> fp.append("k:").append(k.getId()).append(':').append(k.getKeyHash()).append(':').append(k.getStatus()).append(';'));

        return new Snapshot(usersById, byKeyHash, CodeGenerator.sha256Hex(fp.toString()), version);
    }

    public record Snapshot(
            Map<Long, UserIdentityView> usersById,
            Map<String, AuthenticatedPrincipal> byKeyHash,
            String fingerprint,
            long version
    ) {
        public Snapshot {
            usersById = Map.copyOf(usersById);
            byKeyHash = Map.copyOf(byKeyHash);
        }
    }
}
