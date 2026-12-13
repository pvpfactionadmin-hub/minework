package fr.minework.agent;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.Statistic;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

public class MineWorkAgent extends JavaPlugin {

    private HttpClient httpClient;
    private String endpoint;
    private String serverName;
    private long startTime;

    private final Map<UUID, Long> blocksBrokenCache = new HashMap<>();
    private final Map<UUID, Long> lastBlocksScanMs = new HashMap<>();

    @Override
    public void onEnable() {
        saveDefaultConfig();
        this.endpoint = getConfig().getString("endpoint", "");
        this.serverName = getConfig().getString("server-name", "KronosPVP");
        int interval = Math.max(2, getConfig().getInt("interval-seconds", 5));
        this.startTime = System.currentTimeMillis();

        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .build();

        long ticks = interval * 20L;
        Bukkit.getScheduler().runTaskTimer(this, this::pushTelemetry, 40L, ticks);
        getLogger().info("MineWorkAgent activé ! Envoi toutes les " + interval + "s vers " + endpoint);
    }

    private long getCachedBlocksBroken(Player p) {
        UUID uuid = p.getUniqueId();
        long now = System.currentTimeMillis();
        long last = lastBlocksScanMs.getOrDefault(uuid, 0L);

        if (now - last < 30_000L && blocksBrokenCache.containsKey(uuid)) {
            return blocksBrokenCache.get(uuid);
        }

        long broken = 0;
        for (Material m : Material.values()) {
            if (m.isBlock() && !m.isAir()) {
                try {
                    broken += p.getStatistic(Statistic.MINE_BLOCK, m);
                } catch (IllegalArgumentException ignored) {}
            }
        }
        blocksBrokenCache.put(uuid, broken);
        lastBlocksScanMs.put(uuid, now);
        return broken;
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
            long ramTotalMb = rt.totalMemory() / (1024 * 1024);
            long ramMaxMb = rt.maxMemory() / (1024 * 1024);
            int processors = rt.availableProcessors();

            int totalEntities = 0;
            int totalLiving = 0;
            int loadedChunks = 0;
            List<String> worldsJson = new ArrayList<>();

            for (World w : Bukkit.getWorlds()) {
                List<Entity> wEntities = w.getEntities();
                int wLiving = 0;
                for (Entity e : wEntities) {
                    if (e instanceof LivingEntity && !(e instanceof Player)) {
                        wLiving++;
                    }
                }
                int wChunks = w.getLoadedChunks().length;
                int wPlayers = w.getPlayers().size();

                totalEntities += wEntities.size();
                totalLiving += wLiving;
                loadedChunks += wChunks;

                worldsJson.add(String.format(
                    Locale.US,
                    "{\"name\":\"%s\",\"environment\":\"%s\",\"chunks\":%d,\"entities\":%d,\"livingEntities\":%d,\"players\":%d,\"time\":%d,\"difficulty\":\"%s\"}",
                    escape(w.getName()), escape(w.getEnvironment().name()),
                    wChunks, wEntities.size(), wLiving, wPlayers,
                    w.getTime(), escape(w.getDifficulty().name())
                ));
            }

            List<String> playersJson = new ArrayList<>();
            long serverTotalBlocksBroken = 0;

            for (Player p : Bukkit.getOnlinePlayers()) {
                int ping = p.getPing();
                int playerKills = p.getStatistic(Statistic.PLAYER_KILLS);
                int mobKills = p.getStatistic(Statistic.MOB_KILLS);
                int deaths = p.getStatistic(Statistic.DEATHS);
                long playMinutes = p.getStatistic(Statistic.PLAY_ONE_MINUTE) / 1200L;
                long blocksBroken = getCachedBlocksBroken(p);
                serverTotalBlocksBroken += blocksBroken;

                double walkKm = p.getStatistic(Statistic.WALK_ONE_CM) / 100000.0;
                int jumps = p.getStatistic(Statistic.JUMP);
                int damageDealt = Math.round(p.getStatistic(Statistic.DAMAGE_DEALT) / 10.0f);
                int damageTaken = Math.round(p.getStatistic(Statistic.DAMAGE_TAKEN) / 10.0f);

                String world = p.getWorld().getName();
                int x = p.getLocation().getBlockX();
                int y = p.getLocation().getBlockY();
                int z = p.getLocation().getBlockZ();

                double health = p.getHealth();
                AttributeInstance maxHealthAttr = p.getAttribute(Attribute.GENERIC_MAX_HEALTH);
                double maxHealth = maxHealthAttr != null ? maxHealthAttr.getValue() : 20.0;

                int food = p.getFoodLevel();
                float saturation = p.getSaturation();
                int xpLevel = p.getLevel();
                int xpPct = Math.round(p.getExp() * 100f);
                String gamemode = p.getGameMode().name();
                boolean isOp = p.isOp();
                boolean isFlying = p.isFlying();
                boolean isSneaking = p.isSneaking();
                boolean isSprinting = p.isSprinting();

                String ip = (p.getAddress() != null && p.getAddress().getAddress() != null)
                        ? p.getAddress().getAddress().getHostAddress()
                        : "Inconnue";
                String itemInHand = p.getInventory().getItemInMainHand().getType().name();

                playersJson.add(String.format(
                    Locale.US,
                    "{\"name\":\"%s\",\"uuid\":\"%s\",\"online\":true,\"ping\":%d,\"world\":\"%s\",\"coords\":\"%d, %d, %d\",\"health\":%.1f,\"maxHealth\":%.1f,\"food\":%d,\"saturation\":%.1f,\"xpLevel\":%d,\"xpPct\":%d,\"gamemode\":\"%s\",\"op\":%b,\"flying\":%b,\"sneaking\":%b,\"sprinting\":%b,\"ip\":\"%s\",\"hand\":\"%s\",\"playerKills\":%d,\"mobKills\":%d,\"deaths\":%d,\"playtimeMinutes\":%d,\"blocksBroken\":%d,\"walkKm\":%.2f,\"jumps\":%d,\"damageDealt\":%d,\"damageTaken\":%d}",
                    escape(p.getName()), p.getUniqueId(), ping, escape(world), x, y, z,
                    health, maxHealth, food, saturation, xpLevel, xpPct, escape(gamemode),
                    isOp, isFlying, isSneaking, isSprinting,
                    escape(ip), escape(itemInHand),
                    playerKills, mobKills, deaths, playMinutes,
                    blocksBroken, walkKm, jumps, damageDealt, damageTaken
                ));
            }

            long uptimeSeconds = (System.currentTimeMillis() - startTime) / 1000L;

            String json = String.format(
                Locale.US,
                "{\"serverName\":\"%s\",\"version\":\"%s\",\"tps\":%.2f,\"mspt\":%.2f,\"ramUsedMb\":%d,\"ramTotalMb\":%d,\"ramMaxMb\":%d,\"processors\":%d,\"onlinePlayers\":%d,\"maxPlayers\":%d,\"entities\":%d,\"livingEntities\":%d,\"chunks\":%d,\"totalBlocksBroken\":%d,\"uptimeSeconds\":%d,\"worlds\":[%s],\"players\":[%s]}",
                escape(serverName), escape(Bukkit.getBukkitVersion()), tps, mspt,
                ramUsedMb, ramTotalMb, ramMaxMb, processors,
                Bukkit.getOnlinePlayers().size(), Bukkit.getMaxPlayers(),
                totalEntities, totalLiving, loadedChunks, serverTotalBlocksBroken, uptimeSeconds,
                String.join(",", worldsJson),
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
