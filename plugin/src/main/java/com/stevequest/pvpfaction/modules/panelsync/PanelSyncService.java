package com.stevequest.pvpfaction.modules.panelsync;

import com.stevequest.pvpfaction.core.config.ConfigManager;
import org.bukkit.plugin.java.JavaPlugin;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

public final class PanelSyncService {
    private final JavaPlugin plugin;
    private final ConfigManager configManager;
    private final HttpClient httpClient;

    public PanelSyncService(JavaPlugin plugin, ConfigManager configManager) {
        this.plugin = plugin;
        this.configManager = configManager;
        this.httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(configManager.panelTimeoutSeconds()))
            .build();
    }

    public void sendEvent(String jsonPayload) {
        if (!configManager.panelEnabled()) return;

        URI target;
        try {
            target = URI.create(configManager.panelEndpoint());
        } catch (IllegalArgumentException ex) {
            plugin.getLogger().warning("[PanelSync] URL invalide: " + ex.getMessage());
            return;
        }

        HttpRequest request = HttpRequest.newBuilder()
            .uri(target)
            .timeout(Duration.ofSeconds(configManager.panelTimeoutSeconds()))
            .header("Content-Type", "application/json")
            .header("X-Api-Key", configManager.panelApiKey())
            .POST(HttpRequest.BodyPublishers.ofString(jsonPayload))
            .build();

        httpClient.sendAsync(request, HttpResponse.BodyHandlers.discarding())
            .exceptionally(ex -> {
                plugin.getLogger().warning("[PanelSync] Echec envoi vers " + target + ": " + ex.getMessage());
                return null;
            });
    }
}
