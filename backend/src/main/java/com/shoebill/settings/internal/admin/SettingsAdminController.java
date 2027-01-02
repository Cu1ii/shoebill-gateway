package com.shoebill.settings.internal.admin;

import com.shoebill.settings.internal.admin.SettingsDtos.GatewaySettingsDto;
import com.shoebill.settings.internal.admin.SettingsDtos.SettingsUpdateReq;
import com.shoebill.settings.internal.service.SettingsService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 全局设置管理端接口，提供配置查询与参数校验后的更新（触发本地热更新及集群 Pub/Sub 广播）。
 */
@RestController
@RequestMapping("/admin/api/settings")
public class SettingsAdminController {

    private final SettingsService settingsService;

    public SettingsAdminController(SettingsService settingsService) {
        this.settingsService = settingsService;
    }

    @GetMapping
    public GatewaySettingsDto getSettings() {
        return settingsService.getSettingsDto();
    }

    @PutMapping
    public GatewaySettingsDto updateSettings(@RequestBody SettingsUpdateReq req) {
        return settingsService.updateSettings(req);
    }
}
