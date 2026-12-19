package com.stevequest.pvpfaction.core.config;

import org.bukkit.plugin.java.JavaPlugin;

public final class ConfigManager {
    private final JavaPlugin plugin;

    public ConfigManager(JavaPlugin plugin) {
        this.plugin = plugin;
    }

    public void load() {
        plugin.saveDefaultConfig();
        plugin.reloadConfig();
    }

    public String jdbcUrl() {
        return plugin.getConfig().getString("database.jdbc-url", "jdbc:sqlite:plugins/PvpFactionSuite/data.db");
    }

    public String dbUser() {
        return plugin.getConfig().getString("database.username", "");
    }

    public String dbPassword() {
        return plugin.getConfig().getString("database.password", "");
    }

    public int poolSize() {
        return plugin.getConfig().getInt("database.pool-size", 8);
    }

    public boolean panelEnabled() {
        return plugin.getConfig().getBoolean("panel.enabled", false);
    }

    public String panelBaseUrl() {
        return plugin.getConfig().getString("panel.base-url", "https://minework.onrender.com");
    }

    public String panelEndpoint() {
        return plugin.getConfig().getString("panel.endpoint-url", panelBaseUrl() + "/api/plugin/events");
    }

    public String panelApiKey() {
        return plugin.getConfig().getString("panel.api-key", "");
    }

    public int panelTimeoutSeconds() {
        return Math.max(3, plugin.getConfig().getInt("panel.timeout-seconds", 15));
    }
}
