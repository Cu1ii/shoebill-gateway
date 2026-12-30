package com.shoebill.gateway.admin;

import com.shoebill.gateway.admin.AdminDtos.GroupModelAllocationDto;
import com.shoebill.gateway.admin.AdminDtos.UpsertGroupModelItemReq;
import com.shoebill.gateway.admin.AdminRequestValidator.GroupModelAllocationInput;
import com.shoebill.gateway.config.GatewayErrorCodes;
import com.shoebill.gateway.mapper.GroupModelMapper;
import com.shoebill.gateway.mapper.ModelMapper;
import com.shoebill.gateway.mapper.UserGroupMapper;
import com.shoebill.gateway.mapper.entity.GroupModelRow;
import com.shoebill.gateway.mapper.entity.ModelRow;
import com.shoebill.gateway.mapper.entity.UserGroupRow;
import com.shoebill.gateway.snapshot.ConfigSnapshotStore;
import com.shoebill.gateway.web.BizException;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class GroupAdminService {

    private static final Logger log = LoggerFactory.getLogger(GroupAdminService.class);
    private static final BigDecimal HUNDRED = new BigDecimal("100");

    private final RedissonClient redissonClient;
    private final GroupModelMapper groupModelMapper;
    private final ModelMapper modelMapper;
    private final UserGroupMapper userGroupMapper;
    private final AdminRequestValidator validator;
    private final TransactionTemplate transactionTemplate;
    private final ConfigSnapshotStore snapshotStore;

    public GroupAdminService(
            RedissonClient redissonClient,
            GroupModelMapper groupModelMapper,
            ModelMapper modelMapper,
            UserGroupMapper userGroupMapper,
            AdminRequestValidator validator,
            TransactionTemplate transactionTemplate,
            ConfigSnapshotStore snapshotStore
    ) {
        this.redissonClient = redissonClient;
        this.groupModelMapper = groupModelMapper;
        this.modelMapper = modelMapper;
        this.userGroupMapper = userGroupMapper;
        this.validator = validator;
        this.transactionTemplate = transactionTemplate;
        this.snapshotStore = snapshotStore;
    }

    public List<GroupModelAllocationDto> replaceGroupModels(long modelId, List<UpsertGroupModelItemReq> items) {
        List<GroupModelAllocationInput> inputs = new ArrayList<>();
        if (items != null) {
            for (UpsertGroupModelItemReq item : items) {
                if (item == null || item.groupId() == null || item.capacityPercent() == null
                        || item.userConcurrencyLimit() == null || item.userQueueLimit() == null) {
                    throw new BizException(400, GatewayErrorCodes.ADMIN_INVALID_PARAM, "组容量分配字段不能为空");
                }
                inputs.add(new GroupModelAllocationInput(
                        item.groupId(),
                        BigDecimal.valueOf(item.capacityPercent()),
                        item.userConcurrencyLimit(),
                        item.userQueueLimit()
                ));
            }
        }
        validator.validateGroupModelAllocations(modelId, inputs);

        Set<Long> seenGroups = new HashSet<>();
        for (GroupModelAllocationInput in : inputs) {
            if (!seenGroups.add(in.groupId())) {
                throw new BizException(409, GatewayErrorCodes.DUPLICATE_RESOURCE,
                        "同一用户组在模型分配列表中重复出现: groupId=" + in.groupId());
            }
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
                ModelRow model = modelMapper.selectById(modelId);
                if (model == null) {
                    throw new BizException(404, GatewayErrorCodes.TARGET_NOT_FOUND, "模型不存在: id=" + modelId);
                }

                Map<Long, UserGroupRow> groupById = userGroupMapper.selectAll().stream()
                        .collect(Collectors.toMap(UserGroupRow::getId, g -> g, (a, b) -> a));

                BigDecimal sum = BigDecimal.ZERO;
                for (GroupModelAllocationInput in : inputs) {
                    if (!groupById.containsKey(in.groupId())) {
                        throw new BizException(404, GatewayErrorCodes.TARGET_NOT_FOUND,
                                "用户组不存在: id=" + in.groupId());
                    }
                    sum = sum.add(in.capacityPercent());
                }
                if (sum.compareTo(HUNDRED) > 0) {
                    throw new BizException(400, GatewayErrorCodes.CAPACITY_PERCENT_EXCEEDED,
                            "模型容量百分比总和为 " + sum.stripTrailingZeros().toPlainString() + "%，不能超过 100%");
                }

                groupModelMapper.deleteByModelId(modelId);
                List<GroupModelAllocationDto> inserted = new ArrayList<>(inputs.size());
                for (GroupModelAllocationInput in : inputs) {
                    GroupModelRow row = new GroupModelRow();
                    row.setGroupId(in.groupId());
                    row.setModelId(modelId);
                    row.setCapacityPercent(in.capacityPercent().intValueExact());
                    row.setUserConcurrencyLimit(in.userConcurrencyLimit());
                    row.setUserQueueLimit(in.userQueueLimit());
                    groupModelMapper.insert(row);

                    UserGroupRow group = groupById.get(in.groupId());
                    inserted.add(new GroupModelAllocationDto(
                            row.getId(),
                            row.getGroupId(),
                            group.getName(),
                            modelId,
                            model.getModelCode(),
                            row.getCapacityPercent(),
                            row.getUserConcurrencyLimit(),
                            row.getUserQueueLimit()
                    ));
                }
                return inserted;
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

        try {
            snapshotStore.reloadNow();
        } catch (Exception ex) {
            log.warn("Local snapshot reload after group-models update failed", ex);
        }
        snapshotStore.publishConfigReload("group_models", modelId);
        return result == null ? List.of() : result;
    }
}
