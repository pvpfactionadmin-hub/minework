package com.stevequest.pvpfaction;

import com.stevequest.pvpfaction.core.config.ConfigManager;
import com.stevequest.pvpfaction.core.storage.DatabaseManager;
import com.stevequest.pvpfaction.modules.factions.command.FactionRoleCommand;
import com.stevequest.pvpfaction.modules.factions.role.RoleManager;
import com.stevequest.pvpfaction.modules.moderation.ModerationModule;
import com.stevequest.pvpfaction.modules.panelsync.PanelSyncService;
import com.stevequest.pvpfaction.modules.pvp.PvpModule;
import org.bukkit.plugin.java.JavaPlugin;

public final class PvpFactionPlugin extends JavaPlugin {

    private ConfigManager configManager;
    private DatabaseManager databaseManager;
    private RoleManager roleManager;
    private PanelSyncService panelSyncService;

    @Override
    public void onEnable() {
        this.configManager = new ConfigManager(this);
        this.configManager.load();

        this.databaseManager = new DatabaseManager(this, configManager);
        this.databaseManager.init();

        this.panelSyncService = new PanelSyncService(this, configManager);

        if (getConfig().getBoolean("modules.factions", true)) {
            this.roleManager = new RoleManager();
            var cmd = getCommand("frole");
            if (cmd != null) {
                var executor = new FactionRoleCommand(roleManager);
                cmd.setExecutor(executor);
                cmd.setTabCompleter(executor);
            } else {
                getLogger().warning("Commande 'frole' introuvable dans paper-plugin.yml.");
            }
        }

        if (getConfig().getBoolean("modules.moderation", true)) {
            new ModerationModule(this).enable();
        }

        if (getConfig().getBoolean("modules.pvp", true)) {
            new PvpModule(this).enable();
        }

        if (getConfig().getBoolean("modules.panel-sync", true)) {
            String payload = """
                {"moderationEvents":[{"by":"Serveur","type":"INFO","target":"-","reason":"PvpFactionSuite active (SteveQuest)"}]}
                """;
            panelSyncService.sendEvent(payload.trim());
        }

        getLogger().info("PvpFactionSuite active !");
    }

    @Override
    public void onDisable() {
        if (panelSyncService != null && getConfig().getBoolean("modules.panel-sync", true)) {
            String payload = """
                {"moderationEvents":[{"by":"Serveur","type":"INFO","target":"-","reason":"PvpFactionSuite stoppe (SteveQuest)"}]}
                """;
            panelSyncService.sendEvent(payload.trim());
        }
        if (databaseManager != null) {
            databaseManager.close();
        }
    }

    public PanelSyncService getPanelSyncService() {
        return panelSyncService;
    }
}
