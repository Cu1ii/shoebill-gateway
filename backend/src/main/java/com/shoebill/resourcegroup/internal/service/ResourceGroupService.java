package com.shoebill.resourcegroup.internal.service;

import com.shoebill.common.config.GatewayErrorCodes;
import com.shoebill.common.util.CodeGenerator;
import com.shoebill.common.util.TimeFormats;
import com.shoebill.common.web.BizException;
import com.shoebill.resourcegroup.dto.GroupModelPolicyView;
import com.shoebill.resourcegroup.api.ResourceGroupApi;
import com.shoebill.resourcegroup.dto.UserGroupView;
import com.shoebill.resourcegroup.internal.admin.ResourceGroupDtos.GroupModelAllocationDto;
import com.shoebill.resourcegroup.internal.admin.ResourceGroupDtos.GroupUpsertReq;
import com.shoebill.resourcegroup.internal.admin.ResourceGroupDtos.UpsertGroupModelItemReq;
import com.shoebill.resourcegroup.internal.admin.ResourceGroupDtos.UserGroupDto;
import com.shoebill.resourcegroup.internal.mapper.GroupModelMapper;
import com.shoebill.resourcegroup.internal.mapper.UserGroupMapper;
import com.shoebill.resourcegroup.internal.mapper.UserGroupMembershipMapper;
import com.shoebill.resourcegroup.internal.mapper.entity.GroupModelRow;
import com.shoebill.resourcegroup.internal.mapper.entity.UserGroupMembershipRow;
import com.shoebill.resourcegroup.internal.mapper.entity.UserGroupRow;
import com.shoebill.resourcegroup.internal.service.ResourceGroupSnapshotStore.Snapshot;
import com.shoebill.supplier.api.SupplierCatalogApi;
import com.shoebill.supplier.dto.SupplierModelView;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 用户组与组-模型策略核心服务：负责默认组删除保护及成员迁移、模型容量百分比总和不超过 100% 的校验，
 * 并通过 Redisson 锁串行化同一模型的整批替换以防并发超配，变更后发布快照热刷新。
 */
@Service
public class ResourceGroupService implements ResourceGroupApi {

    private static final Logger log = LoggerFactory.getLogger(ResourceGroupService.class);
    private static final BigDecimal HUNDRED = new BigDecimal("100");

    private final UserGroupMapper userGroupMapper;
    private final UserGroupMembershipMapper membershipMapper;
    private final GroupModelMapper groupModelMapper;
    private final SupplierCatalogApi supplierCatalogApi;
    private final ResourceGroupSnapshotStore snapshotStore;
    private final RedissonClient redissonClient;
    private final TransactionTemplate transactionTemplate;

    public ResourceGroupService(
            UserGroupMapper userGroupMapper,
            UserGroupMembershipMapper membershipMapper,
            GroupModelMapper groupModelMapper,
            SupplierCatalogApi supplierCatalogApi,
            ResourceGroupSnapshotStore snapshotStore,
            RedissonClient redissonClient,
            TransactionTemplate transactionTemplate
    ) {
        this.userGroupMapper = userGroupMapper;
        this.membershipMapper = membershipMapper;
        this.groupModelMapper = groupModelMapper;
        this.supplierCatalogApi = supplierCatalogApi;
        this.snapshotStore = snapshotStore;
        this.redissonClient = redissonClient;
        this.transactionTemplate = transactionTemplate;
    }

    @Override
    public UserGroupView getUserGroup(long userId) {
        Snapshot snap = snapshotStore.get();
        Long gid = snap.userToGroupId().get(userId);
        if (gid != null) {
            UserGroupView found = snap.groupsById().get(gid);
            if (found != null) {
                return found;
            }
        }
        return snap.defaultGroup();
    }

    @Override
    public Optional<UserGroupView> getGroupById(long groupId) {
        return Optional.ofNullable(snapshotStore.get().groupsById().get(groupId));
    }

    /** 新增或更新用户组成员归属，并立即发布快照重载。 */
    @Override
    public void assignUserToGroup(long userId, String userCode, long groupId) {
        UserGroupRow group = userGroupMapper.selectById(groupId);
        if (group == null) {
            throw new BizException(404, GatewayErrorCodes.TARGET_NOT_FOUND, "用户组不存在: id=" + groupId);
        }
        UserGroupMembershipRow row = new UserGroupMembershipRow();
        row.setUserId(userId);
        row.setUserCode(userCode == null || userCode.isBlank() ? "usr_" + userId : userCode);
        row.setGroupId(groupId);
        membershipMapper.upsert(row);
        snapshotStore.publishReload("user_group_memberships", userId);
    }

    @Override
    public Optional<GroupModelPolicyView> getGroupModelPolicy(long groupId, long modelId) {
        return Optional.ofNullable(snapshotStore.get().byGroupModel().get(groupId + ":" + modelId));
    }

    @Override
    public List<GroupModelPolicyView> getAuthorizedModels(long groupId) {
        return snapshotStore.get().byGroupId().getOrDefault(groupId, List.of());
    }

    @Override
    public List<GroupModelPolicyView> listAllGroupModels() {
        return snapshotStore.get().allGroupModels();
    }

    @Override
    public List<UserGroupView> listAllGroups() {
        return snapshotStore.get().groupsById().values().stream()
                .sorted(java.util.Comparator.comparingLong(UserGroupView::id))
                .toList();
    }

    @Override
    public void reloadNow() {
        snapshotStore.reloadNow();
    }

    public List<UserGroupDto> listGroupDtos() {
        Map<Long, Long> memberCounts = new HashMap<>();
        for (UserGroupMembershipRow m : membershipMapper.selectAll()) {
            memberCounts.merge(m.getGroupId(), 1L, Long::sum);
        }
        return userGroupMapper.selectAll().stream()
                .map(g -> toGroupDto(g, memberCounts.getOrDefault(g.getId(), 0L)))
                .toList();
    }

    public UserGroupDto createGroup(GroupUpsertReq req) {
        validateGroupUpsert(req);
        String trimmed = req.name().trim();
        if (userGroupMapper.selectByName(trimmed) != null) {
            throw new BizException(409, GatewayErrorCodes.DUPLICATE_RESOURCE, "用户组名称已存在: " + trimmed);
        }
        UserGroupRow row = new UserGroupRow();
        row.setGroupCode(CodeGenerator.newCode("grp"));
        row.setName(trimmed);
        row.setIsDefault(0);
        row.setDefaultUserQueueLimit(req.defaultUserQueueLimit());
        userGroupMapper.insert(row);
        snapshotStore.publishReload("user_groups", row.getId());
        return toGroupDto(userGroupMapper.selectById(row.getId()), 0L);
    }

    public UserGroupDto updateGroup(long id, GroupUpsertReq req) {
        validateGroupUpsert(req);
        UserGroupRow existing = userGroupMapper.selectById(id);
        if (existing == null) {
            throw new BizException(404, GatewayErrorCodes.TARGET_NOT_FOUND, "用户组不存在");
        }
        String trimmed = req.name().trim();
        UserGroupRow dup = userGroupMapper.selectByName(trimmed);
        if (dup != null && !dup.getId().equals(id)) {
            throw new BizException(409, GatewayErrorCodes.DUPLICATE_RESOURCE, "用户组名称已存在: " + trimmed);
        }
        existing.setName(trimmed);
        existing.setDefaultUserQueueLimit(req.defaultUserQueueLimit());
        userGroupMapper.updateById(existing);
        snapshotStore.publishReload("user_groups", id);
        return toGroupDto(userGroupMapper.selectById(id), membershipMapper.countByGroupId(id));
    }

    /** 保护内置默认组不被删除；删除普通组前将其成员迁入默认组，并清理该组的模型分配。 */
    public void deleteGroup(long id) {
        UserGroupRow existing = userGroupMapper.selectById(id);
        if (existing == null) {
            throw new BizException(404, GatewayErrorCodes.TARGET_NOT_FOUND, "用户组不存在");
        }
        if (existing.getIsDefault() != null && existing.getIsDefault() == 1) {
            throw new BizException(400, GatewayErrorCodes.DELETE_PROTECTED, "内置默认组禁止删除");
        }
        UserGroupRow def = userGroupMapper.selectDefault();
        if (def == null) {
            throw new IllegalStateException("Default user group missing");
        }
        membershipMapper.reassignGroup(id, def.getId());
        groupModelMapper.deleteByGroupId(id);
        userGroupMapper.deleteById(id);
        snapshotStore.publishReload("user_groups", id);
    }

    public List<GroupModelAllocationDto> listGroupModelAllocations(Long modelId) {
        Map<Long, String> groupNames = userGroupMapper.selectAll().stream()
                .collect(Collectors.toMap(UserGroupRow::getId, UserGroupRow::getName, (a, b) -> a));
        Map<Long, String> modelCodes = supplierCatalogApi.listAllModels().stream()
                .collect(Collectors.toMap(SupplierModelView::id, SupplierModelView::modelCode, (a, b) -> a));
        List<GroupModelRow> rows = modelId == null
                ? groupModelMapper.selectAll()
                : groupModelMapper.selectByModelId(modelId);
        return rows.stream()
                .map(r -> new GroupModelAllocationDto(
                        r.getId(),
                        r.getGroupId(),
                        groupNames.getOrDefault(r.getGroupId(), "未知组"),
                        r.getModelId(),
                        modelCodes.getOrDefault(r.getModelId(), "unknown"),
                        r.getCapacityPercent(),
                        r.getUserConcurrencyLimit(),
                        r.getUserQueueLimit()
                ))
                .toList();
    }

    /**
     * 整批替换某模型的组分配：预检比例总和不超过 100%，再在 Redisson 模型锁与事务内校验模型及组存在后删旧插新。
     */
    public List<GroupModelAllocationDto> replaceGroupModels(long modelId, List<UpsertGroupModelItemReq> items) {
        if (modelId <= 0L) {
            throw invalid("modelId 必须为正整数");
        }
        if (items == null) {
            throw invalid("分配列表不能为空");
        }
        Set<Long> seenGroups = new HashSet<>();
        BigDecimal sum = BigDecimal.ZERO;
        for (UpsertGroupModelItemReq item : items) {
            if (item == null || item.groupId() == null || item.capacityPercent() == null
                    || item.userConcurrencyLimit() == null || item.userQueueLimit() == null) {
                throw invalid("组容量分配字段不能为空");
            }
            if (item.groupId() <= 0L) {
                throw invalid("groupId 必须为正整数");
            }
            if (item.capacityPercent() < 1 || item.capacityPercent() > 100) {
                throw invalid("容量百分比必须在 1~100 之间");
            }
            if (item.userConcurrencyLimit() < 1L || item.userQueueLimit() < 1L) {
                throw invalid("单用户并发与排队上限必须 >= 1");
            }
            if (!seenGroups.add(item.groupId())) {
                throw new BizException(409, GatewayErrorCodes.DUPLICATE_RESOURCE,
                        "同一用户组在模型分配列表中重复出现: groupId=" + item.groupId());
            }
            sum = sum.add(BigDecimal.valueOf(item.capacityPercent()));
        }
        if (sum.compareTo(HUNDRED) > 0) {
            throw new BizException(
                    400,
                    GatewayErrorCodes.CAPACITY_PERCENT_EXCEEDED,
                    "模型容量百分比总和为 " + sum.stripTrailingZeros().toPlainString() + "%，不能超过 100%"
            );
        }

        String lockKey = "shoebill:lock:admin:model:" + modelId;
        RLock lock = redissonClient.getLock(lockKey);
        boolean locked = false;
        List<GroupModelAllocationDto> result;
        try {
            locked = lock.tryLock(500L, 3000L, TimeUnit.MILLISECONDS);
            if (!locked) {
                throw new BizException(409, GatewayErrorCodes.CONFIG_LOCK_BUSY,
                        "该模型容量正在被其他管理员修改，请稍后重试");
            }

            result = transactionTemplate.execute(status -> {
                supplierCatalogApi.reloadNow();
                SupplierModelView model = supplierCatalogApi.findByModelId(modelId)
                        .orElseThrow(() -> new BizException(404, GatewayErrorCodes.TARGET_NOT_FOUND,
                                "模型不存在: id=" + modelId));

                Map<Long, UserGroupRow> groupById = userGroupMapper.selectAll().stream()
                        .collect(Collectors.toMap(UserGroupRow::getId, g -> g, (a, b) -> a));
                for (UpsertGroupModelItemReq in : items) {
                    if (!groupById.containsKey(in.groupId())) {
                        throw new BizException(404, GatewayErrorCodes.TARGET_NOT_FOUND,
                                "用户组不存在: id=" + in.groupId());
                    }
                }

                groupModelMapper.deleteByModelId(modelId);
                List<GroupModelRow> toInsert = new ArrayList<>(items.size());
                for (UpsertGroupModelItemReq in : items) {
                    GroupModelRow row = new GroupModelRow();
                    row.setGroupId(in.groupId());
                    row.setModelId(modelId);
                    row.setCapacityPercent(in.capacityPercent());
                    row.setUserConcurrencyLimit(in.userConcurrencyLimit());
                    row.setUserQueueLimit(in.userQueueLimit());
                    toInsert.add(row);
                }
                if (!toInsert.isEmpty()) {
                    groupModelMapper.insertBatch(toInsert);
                }
                List<GroupModelAllocationDto> dtos = new ArrayList<>(toInsert.size());
                for (GroupModelRow r : toInsert) {
                    UserGroupRow group = groupById.get(r.getGroupId());
                    dtos.add(new GroupModelAllocationDto(
                            r.getId() == null ? 0L : r.getId(),
                            r.getGroupId(),
                            group.getName(),
                            modelId,
                            model.modelCode(),
                            r.getCapacityPercent(),
                            r.getUserConcurrencyLimit(),
                            r.getUserQueueLimit()
                    ));
                }
                return dtos;
            });
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new BizException(409, GatewayErrorCodes.CONFIG_LOCK_BUSY, "容量配置操作被中断，请稍后重试");
        } finally {
            if (locked && lock.isHeldByCurrentThread()) {
                try {
                    lock.unlock();
                } catch (Exception unlockEx) {
                    log.warn("Failed unlocking admin model lock {}", lockKey, unlockEx);
                }
            }
        }
        snapshotStore.publishReload("group_models", modelId);
        return result == null ? List.of() : result;
    }

    private void validateGroupUpsert(GroupUpsertReq req) {
        if (req == null || req.name() == null || req.name().isBlank() || req.name().trim().length() > 64) {
            throw invalid("用户组名称长度须在 1~64 之间");
        }
        if (req.defaultUserQueueLimit() == null || req.defaultUserQueueLimit() < 1L) {
            throw invalid("默认单用户排队上限必须 >= 1");
        }
    }

    private static UserGroupDto toGroupDto(UserGroupRow g, long memberCount) {
        return new UserGroupDto(
                g.getId(),
                g.getGroupCode(),
                g.getName(),
                g.getIsDefault() != null && g.getIsDefault() == 1,
                g.getDefaultUserQueueLimit() == null ? 100L : g.getDefaultUserQueueLimit(),
                memberCount,
                TimeFormats.format(g.getCreateTime()),
                TimeFormats.format(g.getUpdateTime())
        );
    }

    private static BizException invalid(String msg) {
        return new BizException(400, GatewayErrorCodes.ADMIN_INVALID_PARAM, msg);
    }
}
