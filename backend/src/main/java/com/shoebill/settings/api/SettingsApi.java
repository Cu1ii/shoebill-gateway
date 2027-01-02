package com.shoebill.settings.api;

import com.shoebill.settings.dto.GatewaySettingsSnapshot;

/**
 * 网关全局 KV 配置查询与热加载对外接口，向其他模块提供当前生效的配置快照。
 */
public interface SettingsApi {
    /**
     * 获取当前内存中的全局配置快照。
     */
    GatewaySettingsSnapshot current();

    /**
     * 立即从存储重新加载配置并刷新快照。
     */
    void reloadNow();
}
