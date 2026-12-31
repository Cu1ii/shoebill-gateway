package com.shoebill.gateway.snapshot;

import com.shoebill.gateway.config.ShoebillProperties;
import com.shoebill.gateway.mapper.GatewaySettingMapper;
import com.shoebill.gateway.mapper.UserGroupMapper;
import com.shoebill.gateway.mapper.entity.GatewaySettingRow;
import com.shoebill.gateway.mapper.entity.UserGroupRow;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.List;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

@Component
public class DataInitializer {

    private static final Logger log = LoggerFactory.getLogger(DataInitializer.class);

    private final UserGroupMapper userGroupMapper;
    private final GatewaySettingMapper gatewaySettingMapper;
    private final ShoebillProperties properties;
    private final DataSource dataSource;

    public DataInitializer(
            UserGroupMapper userGroupMapper,
            GatewaySettingMapper gatewaySettingMapper,
            ShoebillProperties properties
    ) {
        this(userGroupMapper, gatewaySettingMapper, properties, (DataSource) null);
    }

    @Autowired
    public DataInitializer(
            UserGroupMapper userGroupMapper,
            GatewaySettingMapper gatewaySettingMapper,
            ShoebillProperties properties,
            ObjectProvider<DataSource> dataSourceProvider
    ) {
        this(userGroupMapper, gatewaySettingMapper, properties,
                dataSourceProvider == null ? null : dataSourceProvider.getIfAvailable());
    }

    DataInitializer(
            UserGroupMapper userGroupMapper,
            GatewaySettingMapper gatewaySettingMapper,
            ShoebillProperties properties,
            DataSource dataSource
    ) {
        this.userGroupMapper = userGroupMapper;
        this.gatewaySettingMapper = gatewaySettingMapper;
        this.properties = properties;
        this.dataSource = dataSource;
    }

    public void ensureSeedData() {
        ensureUsageRecordsQuotaSchema();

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
                new SeedSetting("grafana_quota_embed_url",
                        properties.grafana().quotaEmbedUrl(),
                        "string",
                        "账号额度监控大盘 Grafana 匿名只读嵌入 URL，为空时展示内置聚合大盘"),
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

    private void ensureUsageRecordsQuotaSchema() {
        if (dataSource == null) {
            return;
        }
        try (Connection conn = dataSource.getConnection()) {
            if (!columnExists(conn, "usage_records", "provider_key_id")) {
                executeAlter(conn, "ALTER TABLE usage_records ADD COLUMN provider_key_id BIGINT NULL COMMENT '上游账号 Key ID，未发起上游调用或历史记录为 NULL' AFTER provider_id");
            }
            if (!columnExists(conn, "usage_records", "provider_key_name")) {
                executeAlter(conn, "ALTER TABLE usage_records ADD COLUMN provider_key_name VARCHAR(64) NULL COMMENT '上游账号 Key 名称快照' AFTER provider_key_id");
            }
            if (!indexExists(conn, "usage_records", "idx_provider_model_time")) {
                executeAlter(conn, "ALTER TABLE usage_records ADD INDEX idx_provider_model_time (provider_id, model_id, create_time)");
            }
        } catch (Exception ex) {
            log.warn("Idempotent schema check for usage_records skipped or failed: {}", ex.getMessage());
        }
    }

    private static boolean columnExists(Connection conn, String tableName, String columnName) throws Exception {
        String sql = "SELECT COUNT(1) FROM INFORMATION_SCHEMA.COLUMNS "
                + "WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = ? AND COLUMN_NAME = ?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, tableName);
            ps.setString(2, columnName);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getLong(1) > 0L;
            }
        }
    }

    private static boolean indexExists(Connection conn, String tableName, String indexName) throws Exception {
        String sql = "SELECT COUNT(1) FROM INFORMATION_SCHEMA.STATISTICS "
                + "WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = ? AND INDEX_NAME = ?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, tableName);
            ps.setString(2, indexName);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getLong(1) > 0L;
            }
        }
    }

    private static void executeAlter(Connection conn, String ddl) throws Exception {
        try (Statement st = conn.createStatement()) {
            st.execute(ddl);
            log.info("Applied schema upgrade DDL: {}", ddl);
        }
    }

    private record SeedSetting(String key, String value, String valueType, String description) {}
}
