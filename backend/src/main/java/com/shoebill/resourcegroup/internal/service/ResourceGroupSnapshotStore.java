package com.shoebill.resourcegroup.internal.service;

import com.shoebill.common.config.ShoebillProperties;
import com.shoebill.common.pubsub.ConfigReloadBroadcaster;
import com.shoebill.common.util.CodeGenerator;
import com.shoebill.resourcegroup.dto.GroupModelPolicyView;
import com.shoebill.resourcegroup.dto.UserGroupView;
import com.shoebill.resourcegroup.internal.mapper.GroupModelMapper;
import com.shoebill.resourcegroup.internal.mapper.UserGroupMapper;
import com.shoebill.resourcegroup.internal.mapper.UserGroupMembershipMapper;
import com.shoebill.resourcegroup.internal.mapper.entity.GroupModelRow;
import com.shoebill.resourcegroup.internal.mapper.entity.UserGroupMembershipRow;
import com.shoebill.resourcegroup.internal.mapper.entity.UserGroupRow;
import com.shoebill.supplier.api.SupplierCatalogApi;
import com.shoebill.supplier.dto.SupplierModelView;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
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

/**
 * 用户组与组-模型策略快照存储：启动时确保默认组存在并构建不可变快照，
 * 支持本地变更后立即重载、Pub/Sub 通知重载及定时指纹比对兜底，保证热路径读取一致快照。
 */
@Component
public class ResourceGroupSnapshotStore implements SmartInitializingSingleton {

    private static final Logger log = LoggerFactory.getLogger(ResourceGroupSnapshotStore.class);
    private static final BigDecimal HUNDRED = new BigDecimal("100");

    private final UserGroupMapper userGroupMapper;
    private final UserGroupMembershipMapper membershipMapper;
    private final GroupModelMapper groupModelMapper;
    private final SupplierCatalogApi supplierCatalogApi;
    private final ConfigReloadBroadcaster reloadBroadcaster;
    private final ShoebillProperties properties;

    private final AtomicReference<Snapshot> current = new AtomicReference<>();
    private final AtomicLong versionGen = new AtomicLong(0L);
    private final Object rebuildLock = new Object();

    public ResourceGroupSnapshotStore(
            UserGroupMapper userGroupMapper,
            UserGroupMembershipMapper membershipMapper,
            GroupModelMapper groupModelMapper,
            SupplierCatalogApi supplierCatalogApi,
            ConfigReloadBroadcaster reloadBroadcaster,
            ShoebillProperties properties
    ) {
        this.userGroupMapper = userGroupMapper;
        this.membershipMapper = membershipMapper;
        this.groupModelMapper = groupModelMapper;
        this.supplierCatalogApi = supplierCatalogApi;
        this.reloadBroadcaster = reloadBroadcaster;
        this.properties = properties;
    }

    @Override
    public void afterSingletonsInstantiated() {
        ensureDefaultGroup();
        reloadNow();
        reloadBroadcaster.registerListener(msg -> reloadNow());
    }

    public Snapshot get() {
        Snapshot snap = current.get();
        if (snap == null) {
            throw new IllegalStateException("ResourceGroupSnapshot not initialized yet");
        }
        return snap;
    }

    /** 串行重建并原子替换当前快照。 */
    public void reloadNow() {
        synchronized (rebuildLock) {
            current.set(buildSnapshot(versionGen.incrementAndGet()));
        }
    }

    /** 先刷新本地快照，再向其他实例广播携带新指纹的重载通知。 */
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
                    log.info("30s fingerprint fallback reloaded resourcegroup snapshot version={}", next.version());
                }
            }
        } catch (Exception ex) {
            log.error("30s resourcegroup snapshot fingerprint check failed", ex);
        }
    }

    private void ensureDefaultGroup() {
        if (userGroupMapper.selectDefault() == null) {
            UserGroupRow row = new UserGroupRow();
            row.setGroupCode("default");
            row.setName("默认组");
            row.setIsDefault(1);
            row.setDefaultUserQueueLimit(properties.ratelimiter().defaultUserQueueLimit());
            userGroupMapper.insert(row);
        }
    }

    private Snapshot buildSnapshot(long version) {
        List<UserGroupRow> groups = userGroupMapper.selectAll().stream()
                .sorted(Comparator.comparing(UserGroupRow::getId))
                .toList();
        List<UserGroupMembershipRow> memberships = membershipMapper.selectAll().stream()
                .sorted(Comparator.comparing(UserGroupMembershipRow::getUserId))
                .toList();
        List<GroupModelRow> groupModels = groupModelMapper.selectAll().stream()
                .sorted(Comparator.comparing(GroupModelRow::getId))
                .toList();

        Map<Long, UserGroupView> groupsById = new HashMap<>();
        UserGroupView defaultGroup = null;
        for (UserGroupRow g : groups) {
            String code = (g.getGroupCode() == null || g.getGroupCode().isBlank())
                    ? (g.getIsDefault() != null && g.getIsDefault() == 1 ? "default" : "grp_" + g.getId())
                    : g.getGroupCode();
            boolean isDef = g.getIsDefault() != null && g.getIsDefault() == 1;
            long qLim = g.getDefaultUserQueueLimit() == null ? 100L : g.getDefaultUserQueueLimit();
            UserGroupView view = new UserGroupView(g.getId(), code, g.getName(), isDef, qLim);
            groupsById.put(g.getId(), view);
            if (isDef && defaultGroup == null) {
                defaultGroup = view;
            }
        }
        if (defaultGroup == null) {
            defaultGroup = new UserGroupView(1L, "default", "默认组", true, 100L);
        }

        Map<Long, Long> userToGroupId = new HashMap<>();
        for (UserGroupMembershipRow m : memberships) {
            if (groupsById.containsKey(m.getGroupId())) {
                userToGroupId.put(m.getUserId(), m.getGroupId());
            }
        }

        Map<Long, SupplierModelView> modelMap = new HashMap<>();
        for (SupplierModelView sm : supplierCatalogApi.listAllModels()) {
            modelMap.put(sm.id(), sm);
        }

        Map<String, GroupModelPolicyView> byGroupModel = new HashMap<>();
        Map<Long, List<GroupModelPolicyView>> byGroupId = new HashMap<>();
        List<GroupModelPolicyView> allGroupModels = new ArrayList<>();

        for (GroupModelRow gm : groupModels) {
            UserGroupView grp = groupsById.get(gm.getGroupId());
            SupplierModelView mod = modelMap.get(gm.getModelId());
            if (grp == null || mod == null) {
                continue;
            }
            BigDecimal pct = BigDecimal.valueOf(gm.getCapacityPercent() == null ? 0 : gm.getCapacityPercent());
            long groupConc = groupConfiguredConcurrency(mod.totalConcurrency(), pct);
            long groupRpm = groupRate(mod.totalRpm(), pct);
            long groupTpm = groupRate(mod.totalTpm(), pct);
            long userConc = gm.getUserConcurrencyLimit() != null && gm.getUserConcurrencyLimit() > 0L
                    ? gm.getUserConcurrencyLimit()
                    : mod.defaultUserConcurrency();
            long userQueue = gm.getUserQueueLimit() != null && gm.getUserQueueLimit() > 0L
                    ? gm.getUserQueueLimit()
                    : grp.defaultUserQueueLimit();
            GroupModelPolicyView view = new GroupModelPolicyView(
                    gm.getId(),
                    grp.id(),
                    grp.groupCode(),
                    grp.name(),
                    mod.id(),
                    mod.modelCode(),
                    pct,
                    userConc,
                    userQueue,
                    groupConc,
                    groupRpm,
                    groupTpm
            );
            byGroupModel.put(grp.id() + ":" + mod.id(), view);
            byGroupId.computeIfAbsent(grp.id(), id -> new ArrayList<>()).add(view);
            allGroupModels.add(view);
        }

        StringBuilder fp = new StringBuilder();
        groups.forEach(g -> fp.append("g:").append(g.getId()).append(':').append(g.getName())
                .append(':').append(g.getDefaultUserQueueLimit()).append(';'));
        memberships.forEach(m -> fp.append("u:").append(m.getUserId()).append(':').append(m.getGroupId()).append(';'));
        groupModels.forEach(gm -> fp.append("gm:").append(gm.getGroupId()).append(':').append(gm.getModelId())
                .append(':').append(gm.getCapacityPercent()).append(':').append(gm.getUserConcurrencyLimit())
                .append(':').append(gm.getUserQueueLimit()).append(';'));

        return new Snapshot(
                groupsById,
                defaultGroup,
                userToGroupId,
                byGroupModel,
                byGroupId,
                allGroupModels,
                CodeGenerator.sha256Hex(fp.toString()),
                version
        );
    }

    private static long groupConfiguredConcurrency(long totalConc, BigDecimal groupPercent) {
        long safeTotal = Math.max(1L, totalConc);
        long computed = BigDecimal.valueOf(safeTotal)
                .multiply(groupPercent)
                .divide(HUNDRED, 0, RoundingMode.CEILING)
                .longValueExact();
        return Math.max(1L, computed);
    }

    private static long groupRate(Long totalRate, BigDecimal groupPercent) {
        if (totalRate == null || totalRate <= 0L) {
            return 0L;
        }
        long computed = BigDecimal.valueOf(totalRate)
                .multiply(groupPercent)
                .divide(HUNDRED, 0, RoundingMode.FLOOR)
                .longValueExact();
        return Math.max(1L, computed);
    }

    /** 不可变快照：聚合组信息、用户归属映射及按容量百分比预计算的模型限额，并附带数据指纹与版本号。 */
    public record Snapshot(
            Map<Long, UserGroupView> groupsById,
            UserGroupView defaultGroup,
            Map<Long, Long> userToGroupId,
            Map<String, GroupModelPolicyView> byGroupModel,
            Map<Long, List<GroupModelPolicyView>> byGroupId,
            List<GroupModelPolicyView> allGroupModels,
            String fingerprint,
            long version
    ) {
        public Snapshot {
            groupsById = Map.copyOf(groupsById);
            userToGroupId = Map.copyOf(userToGroupId);
            byGroupModel = Map.copyOf(byGroupModel);
            byGroupId = byGroupId.entrySet().stream()
                    .collect(java.util.stream.Collectors.toUnmodifiableMap(Map.Entry::getKey, e -> List.copyOf(e.getValue())));
            allGroupModels = List.copyOf(allGroupModels);
        }
    }
}
