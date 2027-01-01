package com.shoebill.settings;

public interface SettingsApi {
    GatewaySettingsSnapshot current();

    void reloadNow();
}
