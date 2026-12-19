package com.stevequest.pvpfaction.modules.pvp;

import org.bukkit.plugin.java.JavaPlugin;

public final class PvpModule {
    private final JavaPlugin plugin;

    public PvpModule(JavaPlugin plugin) {
        this.plugin = plugin;
    }

    public void enable() {
        plugin.getLogger().info("[PvP] Module charge.");
    }
}
