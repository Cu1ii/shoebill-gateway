package com.shoebill.settings.internal.admin;

import com.shoebill.settings.internal.admin.SettingsDtos.GatewaySettingsDto;
import com.shoebill.settings.internal.admin.SettingsDtos.SettingsUpdateReq;
import com.shoebill.settings.internal.service.SettingsService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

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
