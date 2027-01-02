package com.shoebill.settings.dto;

/**
 * 全局配置热更新事件，在配置快照内容指纹发生变化时于本地发布，通知订阅方应用最新配置。
 */
public record SettingsUpdatedEvent(GatewaySettingsSnapshot snapshot) {
}
