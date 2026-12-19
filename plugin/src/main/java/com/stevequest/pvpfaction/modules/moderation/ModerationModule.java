package com.stevequest.pvpfaction.modules.moderation;

import org.bukkit.plugin.java.JavaPlugin;

public final class ModerationModule {
    private final JavaPlugin plugin;

    public ModerationModule(JavaPlugin plugin) {
        this.plugin = plugin;
    }

    public void enable() {
        plugin.getLogger().info("[Moderation] Module charge.");
    }
}
