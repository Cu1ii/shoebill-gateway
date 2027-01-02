package com.shoebill.consumption.api;

import java.math.BigDecimal;
import java.util.Map;
import com.shoebill.consumption.dto.UserQuotaSummary;

/**
 * 用户额度管理接口，面向管理端提供用户额度配置的查询、全量列表与新增/更新能力，
 * 支持按周期重置额度窗口及超额暂停状态。
 */
public interface UserQuotaAdminApi {

    /** 查询用户额度摘要；未配置额度时返回默认摘要（quotaLimit 为 null 表示不限额）。 */
    UserQuotaSummary getOrDefaultQuota(long userId);

    /** 返回全部已配置用户的额度摘要，以 userId 为键。 */
    Map<Long, UserQuotaSummary> listAllQuotas();

    /**
     * 新增或更新用户额度配置。quotaPeriod 仅支持 5h、1w、1m；quotaLimit 为 null 表示不限额，
     * 有限额度单位为美元且最多 6 位小数。resetWindow 为 true（或首次配置）时重置窗口起点、
     * 已用/预留额度、超额费用与超额暂停标记；否则保留当前窗口用量。
     */
    UserQuotaSummary upsertUserQuota(
            long userId,
            String userCode,
            String quotaPeriod,
            BigDecimal quotaLimit,
            boolean resetWindow
    );
}
