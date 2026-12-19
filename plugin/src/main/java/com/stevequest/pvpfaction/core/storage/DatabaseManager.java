package com.stevequest.pvpfaction.core.storage;

import com.stevequest.pvpfaction.core.config.ConfigManager;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.bukkit.plugin.java.JavaPlugin;

import java.sql.Connection;
import java.sql.SQLException;

public final class DatabaseManager {
    private final JavaPlugin plugin;
    private final ConfigManager configManager;
    private HikariDataSource dataSource;

    public DatabaseManager(JavaPlugin plugin, ConfigManager configManager) {
        this.plugin = plugin;
        this.configManager = configManager;
    }

    public void init() {
        HikariConfig cfg = new HikariConfig();
        cfg.setJdbcUrl(configManager.jdbcUrl());
        if (!configManager.dbUser().isBlank()) {
            cfg.setUsername(configManager.dbUser());
            cfg.setPassword(configManager.dbPassword());
        }
        cfg.setMaximumPoolSize(configManager.poolSize());
        cfg.setPoolName("SteveQuestPvpFactionPool");
        this.dataSource = new HikariDataSource(cfg);
        plugin.getLogger().info("Pool SQL initialise.");
    }

    public Connection getConnection() throws SQLException {
        return dataSource.getConnection();
    }

    public void close() {
        if (dataSource != null && !dataSource.isClosed()) {
            dataSource.close();
        }
    }
}
