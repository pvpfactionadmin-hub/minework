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
        postJson(configManager.panelEndpoint(), jsonPayload, "PanelSync");
    }

    public void sendConsoleLines(String jsonLinesArray) {
        String url = configManager.panelBaseUrl().replaceAll("/+$", "") + "/api/console/log";
        postJson("{\"lines\":" + jsonLinesArray + "}", url, "ConsoleSync");
    }

    private void postJson(String endpointUrl, String jsonPayload, String tag) {
        if (!configManager.panelEnabled()) return;

        URI target;
        try {
            target = URI.create(endpointUrl);
        } catch (IllegalArgumentException ex) {
            plugin.getLogger().warning("[" + tag + "] URL invalide: " + ex.getMessage());
            return;
        }

        HttpRequest.Builder builder = HttpRequest.newBuilder()
            .uri(target)
            .timeout(Duration.ofSeconds(configManager.panelTimeoutSeconds()))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(jsonPayload));

        String apiKey = configManager.panelApiKey();
        if (apiKey != null && !apiKey.isBlank() && !"CHANGE_ME".equals(apiKey)) {
            builder.header("X-Api-Key", apiKey);
        }

        httpClient.sendAsync(builder.build(), HttpResponse.BodyHandlers.discarding())
            .exceptionally(ex -> {
                plugin.getLogger().warning("[" + tag + "] Echec envoi vers " + target + ": " + ex.getMessage());
                return null;
            });
    }
}
