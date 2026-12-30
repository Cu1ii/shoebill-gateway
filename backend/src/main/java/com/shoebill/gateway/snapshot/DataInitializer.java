package com.shoebill.gateway.snapshot;

import com.shoebill.gateway.config.ShoebillProperties;
import com.shoebill.gateway.mapper.GatewaySettingMapper;
import com.shoebill.gateway.mapper.UserGroupMapper;
import com.shoebill.gateway.mapper.entity.GatewaySettingRow;
import com.shoebill.gateway.mapper.entity.UserGroupRow;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

@Component
public class DataInitializer {

    private static final Logger log = LoggerFactory.getLogger(DataInitializer.class);

    private final UserGroupMapper userGroupMapper;
    private final GatewaySettingMapper gatewaySettingMapper;
    private final ShoebillProperties properties;

    public DataInitializer(
            UserGroupMapper userGroupMapper,
            GatewaySettingMapper gatewaySettingMapper,
            ShoebillProperties properties
    ) {
        this.userGroupMapper = userGroupMapper;
        this.gatewaySettingMapper = gatewaySettingMapper;
        this.properties = properties;
    }

    public void ensureSeedData() {
        UserGroupRow defGroup = userGroupMapper.selectDefault();
        if (defGroup == null) {
            UserGroupRow row = new UserGroupRow();
            row.setName("默认组");
            row.setIsDefault(1);
            row.setDefaultUserQueueLimit(properties.ratelimiter().defaultUserQueueLimit());
            userGroupMapper.insert(row);
            log.info("Inserted missing default user group id={}", row.getId());
        }

        List<SeedSetting> seeds = List.of(
                new SeedSetting("service_qps_limit",
                        properties.ratelimiter().defaultServiceQps().stripTrailingZeros().toPlainString(),
                        "number",
                        "第一层单机 QPS 上限（每实例独立统计，超限直接 429 不排队）"),
                new SeedSetting("grafana_embed_url",
                        properties.grafana().embedUrl(),
                        "string",
                        "Grafana 匿名只读嵌入 URL，为空时大盘页展示配置提示"),
                new SeedSetting("default_max_exec_seconds",
                        String.valueOf(properties.ratelimiter().defaultMaxExecSeconds()),
                        "number",
                        "默认单请求最长执行时间（秒），默认 600 秒"),
                new SeedSetting("default_max_wait_seconds",
                        String.valueOf(properties.ratelimiter().defaultMaxWaitSeconds()),
                        "number",
                        "默认最长排队等待时间（秒），超时返回 429"),
                new SeedSetting("default_user_queue_limit",
                        String.valueOf(properties.ratelimiter().defaultUserQueueLimit()),
                        "number",
                        "默认单用户排队上限，超出返回 429 排队已满"),
                new SeedSetting("non_cancellable_hard_cap_seconds",
                        String.valueOf(properties.ratelimiter().nonCancellableHardCapSeconds()),
                        "number",
                        "不支持取消上游的后台续读硬上限（秒），到期强制断开释放并发"),
                new SeedSetting("starvation_protect_seconds",
                        String.valueOf(properties.ratelimiter().starvationProtectSeconds()),
                        "number",
                        "策略 A 饥饿保护触发等待阈值（秒），默认 10 秒")
        );

        for (SeedSetting seed : seeds) {
            if (gatewaySettingMapper.selectByKey(seed.key()) == null) {
                GatewaySettingRow row = new GatewaySettingRow();
                row.setSettingKey(seed.key());
                row.setSettingValue(seed.value());
                row.setValueType(seed.valueType());
                gatewaySettingMapper.insert(row);
                log.info("Inserted missing gateway_setting key={}", seed.key());
            }
        }
    }

    private record SeedSetting(String key, String value, String valueType, String description) {}
}
