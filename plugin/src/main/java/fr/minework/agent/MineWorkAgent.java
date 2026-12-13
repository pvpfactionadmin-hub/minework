package fr.minework.agent;

import org.bukkit.Bukkit;
import org.bukkit.Statistic;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public class MineWorkAgent extends JavaPlugin {

    private HttpClient httpClient;
    private String endpoint;
    private String serverName;
    private long startTime;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        this.endpoint = getConfig().getString("endpoint", "");
        this.serverName = getConfig().getString("server-name", "Serveur Minecraft");
        int interval = Math.max(2, getConfig().getInt("interval-seconds", 5));
        this.startTime = System.currentTimeMillis();

        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .build();

        long ticks = interval * 20L;
        Bukkit.getScheduler().runTaskTimerAsynchronously(this, this::pushTelemetry, 40L, ticks);
        getLogger().info("MineWorkAgent activé ! Envoi toutes les " + interval + "s vers " + endpoint);
    }

    private void pushTelemetry() {
        if (endpoint == null || endpoint.isEmpty() || endpoint.contains("TON-RELAIS")) {
            return;
        }

        try {
            double tps = Math.min(20.0, Bukkit.getTPS()[0]);
            double mspt = Bukkit.getAverageTickTime();

            Runtime rt = Runtime.getRuntime();
            long ramUsedMb = (rt.totalMemory() - rt.freeMemory()) / (1024 * 1024);
            long ramMaxMb = rt.maxMemory() / (1024 * 1024);

            int totalEntities = 0;
            int loadedChunks = 0;
            for (World w : Bukkit.getWorlds()) {
                totalEntities += w.getEntities().size();
                loadedChunks += w.getLoadedChunks().length;
            }

            List<String> playersJson = new ArrayList<>();
            for (Player p : Bukkit.getOnlinePlayers()) {
                int ping = p.getPing();
                int kills = p.getStatistic(Statistic.MOB_KILLS) + p.getStatistic(Statistic.PLAYER_KILLS);
                int deaths = p.getStatistic(Statistic.DEATHS);
                long playMinutes = p.getStatistic(Statistic.PLAY_ONE_MINUTE) / 1200L;
                String world = p.getWorld().getName();
                int x = p.getLocation().getBlockX();
                int y = p.getLocation().getBlockY();
                int z = p.getLocation().getBlockZ();

                playersJson.add(String.format(
                    Locale.US,
                    "{\"name\":\"%s\",\"uuid\":\"%s\",\"online\":true,\"ping\":%d,\"world\":\"%s\",\"coords\":\"%d, %d, %d\",\"kills\":%d,\"deaths\":%d,\"playtimeMinutes\":%d}",
                    escape(p.getName()), p.getUniqueId(), ping, escape(world), x, y, z, kills, deaths, playMinutes
                ));
            }

            long uptimeSeconds = (System.currentTimeMillis() - startTime) / 1000L;

            String json = String.format(
                Locale.US,
                "{\"serverName\":\"%s\",\"tps\":%.2f,\"mspt\":%.2f,\"ramUsedMb\":%d,\"ramMaxMb\":%d,\"onlinePlayers\":%d,\"maxPlayers\":%d,\"entities\":%d,\"chunks\":%d,\"uptimeSeconds\":%d,\"players\":[%s]}",
                escape(serverName), tps, mspt, ramUsedMb, ramMaxMb,
                Bukkit.getOnlinePlayers().size(), Bukkit.getMaxPlayers(),
                totalEntities, loadedChunks, uptimeSeconds,
                String.join(",", playersJson)
            );

            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(endpoint))
                    .timeout(Duration.ofSeconds(5))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(json))
                    .build();

            httpClient.sendAsync(request, HttpResponse.BodyHandlers.discarding());
        } catch (Exception e) {
            getLogger().warning("Erreur d'envoi MineWork : " + e.getMessage());
        }
    }

    private String escape(String s) {
        return s == null ? "" : s.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}
