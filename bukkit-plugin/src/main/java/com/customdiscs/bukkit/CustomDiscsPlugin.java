package com.customdiscs.bukkit;

import org.bukkit.plugin.java.JavaPlugin;

public final class CustomDiscsPlugin extends JavaPlugin {
    private Devices devices;

    @Override
    public void onEnable() {
        new RadioRelay(this).register();
        devices = new Devices(this);
        getLogger().info("Custom Discs radio relay enabled.");
    }

    @Override
    public void onDisable() {
        if (devices != null) devices.close();
    }
}
