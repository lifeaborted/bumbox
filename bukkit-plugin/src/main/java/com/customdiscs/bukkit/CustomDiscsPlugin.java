package com.customdiscs.bukkit;

import org.bukkit.plugin.java.JavaPlugin;

public final class CustomDiscsPlugin extends JavaPlugin {
    private Devices devices;

    @Override
    public void onEnable() {
        RadioRelay relay = new RadioRelay(this);
        devices = new Devices(this, relay);
        relay.setDeviceAccess(devices);
        relay.register();
        getLogger().info("Custom Discs radio relay enabled.");
    }

    @Override
    public void onDisable() {
        if (devices != null) devices.close();
    }
}
