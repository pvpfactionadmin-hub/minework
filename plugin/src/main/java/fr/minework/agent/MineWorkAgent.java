package fr.minework.agent;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.Registry;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.block.Block;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Item;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.server.ServerCommandEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

public class MineWorkAgent extends JavaPlugin implements Listener {

    private SuiteManager suiteManager;
    private BukkitTask heartbeatTask;
    private BukkitTask tpsTask;

    private final AtomicLong totalTicksMeasured = new AtomicLong(0);
    private final AtomicLong lastTickTimeNs = new AtomicLong(0);
    private volatile double recentTps = 20.0;
    private final Map<UUID, Long> lastCommandMs = new ConcurrentHashMap<>();
    private final Map<String, AtomicInteger> commandCounts = new ConcurrentHashMap<>();

    @Override
    public void onEnable() {
        saveDefaultConfig();
        ensureDefaultConfigValues();

        this.suiteManager = new SuiteManager(this);
        Bukkit.getPluginManager().registerEvents(this, this);
        Bukkit.getPluginManager().registerEvents(this.suiteManager, this);

        startTpsMonitor();
        startHeartbeatTask();

        getLogger().info("MineWorkAgent active avec succes (Paper 26.1.2 / Java 25).");
    }

    @Override
    public void onDisable() {
        if (heartbeatTask != null) {
            heartbeatTask.cancel();
            heartbeatTask = null;
        }
        if (tpsTask != null) {
            tpsTask.cancel();
            tpsTask = null;
        }
        if (suiteManager != null) {
            suiteManager.shutdown();
            suiteManager = null;
        }
        getLogger().info("MineWorkAgent desactive proprement.");
    }

    private void ensureDefaultConfigValues() {
        FileConfiguration cfg = getConfig();
        cfg.addDefault("server-name", "KronosPVP");
        cfg.addDefault("heartbeat-interval-seconds", 30);
        cfg.addDefault("anti-spam-cooldown-ms", 350);
        cfg.addDefault("max-entities-per-chunk-warn", 80);
        cfg.addDefault("modules.auth", true);
        cfg.addDefault("modules.essentials", true);
        cfg.addDefault("modules.economy", true);
        cfg.addDefault("modules.shop", true);
        cfg.addDefault("modules.ah", true);
        cfg.addDefault("modules.factions", true);
        cfg.addDefault("modules.regions", true);
        cfg.addDefault("modules.portals", true);
        cfg.addDefault("modules.holograms", true);
        cfg.addDefault("modules.pregen", true);
        cfg.addDefault("modules.worldedit", true);
        cfg.addDefault("modules.audit", true);
        cfg.addDefault("modules.tab", true);
        cfg.addDefault("modules.combatlog", true);
        cfg.addDefault("modules.anticheat", true);
        cfg.addDefault("modules.crates", true);
        cfg.options().copyDefaults(true);
        saveConfig();
    }

    private Particle resolveFireworkParticle() {
        for (String name : new String[]{"FIREWORK", "FIREWORKS_SPARK", "END_ROD", "FLAME"}) {
            try {
                return Particle.valueOf(name);
            } catch (IllegalArgumentException ignored) {}
        }
        return Particle.FLAME;
    }

    private Attribute resolveMaxHealthAttribute() {
        Attribute attr = Registry.ATTRIBUTE.get(NamespacedKey.minecraft("max_health"));
        if (attr != null) return attr;
        try {
            return Attribute.valueOf("MAX_HEALTH");
        } catch (IllegalArgumentException ignored) {
            return Attribute.valueOf("GENERIC_MAX_HEALTH");
        }
    }

    private void startTpsMonitor() {
        lastTickTimeNs.set(System.nanoTime());
        tpsTask = Bukkit.getScheduler().runTaskTimer(this, () -> {
            long now = System.nanoTime();
            long prev = lastTickTimeNs.getAndSet(now);
            long diff = now - prev;
            totalTicksMeasured.incrementAndGet();
            if (diff > 0) {
                double instantTps = Math.min(20.0, (20.0 * 1_000_000_000.0) / (diff / 20.0));
                recentTps = (recentTps * 0.8) + (instantTps * 0.2);
            }
        }, 20L, 20L);
    }

    private void startHeartbeatTask() {
        long intervalTicks = Math.max(10L, getConfig().getLong("heartbeat-interval-seconds", 30L) * 20L);
        Particle spark = resolveFireworkParticle();

        heartbeatTask = Bukkit.getScheduler().runTaskTimer(this, () -> {
            int online = Bukkit.getOnlinePlayers().size();
            double tps = getCurrentTps();

            if (online > 0 && tps >= 18.0) {
                for (Player p : Bukkit.getOnlinePlayers()) {
                    Location loc = p.getLocation();
                    if (loc.getWorld() != null) {
                        loc.getWorld().spawnParticle(spark, loc.clone().add(0, 1.0, 0), 2, 0.25, 0.35, 0.25, 0.01);
                    }
                }
            }

            if (tps < 15.0) {
                getLogger().warning(String.format(Locale.US, "TPS bas detecte : %.2f (joueurs en ligne : %d)", tps, online));
            }
        }, intervalTicks, intervalTicks);
    }

    public double getCurrentTps() {
        double[] serverTps = Bukkit.getTPS();
        if (serverTps.length > 0 && serverTps[0] > 0) {
            return Math.min(20.0, serverTps[0]);
        }
        return Math.min(20.0, Math.max(0.0, recentTps));
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        String cmdName = command.getName().toLowerCase(Locale.ROOT);
        commandCounts.computeIfAbsent(cmdName, k -> new AtomicInteger(0)).incrementAndGet();

        if (cmdName.equals("minework") || cmdName.equals("mw")) {
            return handleAgentCommand(sender, args);
        }

        if (suiteManager != null) {
            boolean handled = suiteManager.handleCommand(sender, cmdName, args);
            if (handled) {
                return true;
            }
        }

        sender.sendMessage(ChatColor.RED + "Commande inconnue ou module desactive.");
        return true;
    }

    private boolean handleAgentCommand(CommandSender sender, String[] args) {
        if (args.length == 0) {
            sender.sendMessage(ChatColor.GOLD + "=== MineWorkAgent ===");
            sender.sendMessage(ChatColor.GRAY + "TPS : " + ChatColor.GREEN + String.format(Locale.US, "%.2f", getCurrentTps())
                    + ChatColor.GRAY + " | Joueurs : " + ChatColor.WHITE + Bukkit.getOnlinePlayers().size() + "/" + Bukkit.getMaxPlayers());
            if (sender.isOp()) {
                sender.sendMessage(ChatColor.YELLOW + "/mw status | /mw reload | /mw cleanitems | /mw healall");
            }
            return true;
        }

        String sub = args[0].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "status" -> {
                Runtime rt = Runtime.getRuntime();
                long usedMb = (rt.totalMemory() - rt.freeMemory()) / (1024L * 1024L);
                long maxMb = rt.maxMemory() / (1024L * 1024L);
                sender.sendMessage(ChatColor.GOLD + "Statut serveur : " + ChatColor.GREEN + "EN LIGNE");
                sender.sendMessage(ChatColor.GRAY + "TPS : " + ChatColor.WHITE + String.format(Locale.US, "%.2f", getCurrentTps()));
                sender.sendMessage(ChatColor.GRAY + "Memoire : " + ChatColor.WHITE + usedMb + " Mo / " + maxMb + " Mo");
                sender.sendMessage(ChatColor.GRAY + "Ticks mesures : " + ChatColor.WHITE + totalTicksMeasured.get());
                return true;
            }
            case "reload" -> {
                if (!sender.isOp()) {
                    sender.sendMessage(ChatColor.RED + "Permission refusee.");
                    return true;
                }
                reloadConfig();
                ensureDefaultConfigValues();
                if (suiteManager != null) {
                    suiteManager.saveData();
                }
                sender.sendMessage(ChatColor.GREEN + "Configuration MineWorkAgent rechargee.");
                return true;
            }
            case "cleanitems" -> {
                if (!sender.isOp()) {
                    sender.sendMessage(ChatColor.RED + "Permission refusee.");
                    return true;
                }
                int removed = 0;
                for (World w : Bukkit.getWorlds()) {
                    for (Item item : w.getEntitiesByClass(Item.class)) {
                        if (!item.isDead()) {
                            item.remove();
                            removed++;
                        }
                    }
                }
                sender.sendMessage(ChatColor.GREEN + "Nettoyage termine : " + removed + " objets au sol supprimes.");
                return true;
            }
            case "healall" -> {
                if (!sender.isOp()) {
                    sender.sendMessage(ChatColor.RED + "Permission refusee.");
                    return true;
                }
                Attribute maxHealthAttr = resolveMaxHealthAttribute();
                int count = 0;
                for (Player p : Bukkit.getOnlinePlayers()) {
                    AttributeInstance inst = p.getAttribute(maxHealthAttr);
                    double maxHp = inst != null ? inst.getValue() : 20.0;
                    p.setHealth(Math.min(maxHp, 20.0));
                    p.setFoodLevel(20);
                    p.setSaturation(20.0f);
                    count++;
                }
                sender.sendMessage(ChatColor.GREEN + "Soigne " + count + " joueur(s).");
                return true;
            }
            default -> {
                sender.sendMessage(ChatColor.RED + "Sous-commande inconnue. Utilise /mw pour l'aide.");
                return true;
            }
        }
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        String cmdName = command.getName().toLowerCase(Locale.ROOT);
        if (cmdName.equals("minework") || cmdName.equals("mw")) {
            if (args.length == 1) {
                List<String> subs = new ArrayList<>(List.of("status"));
                if (sender.isOp()) {
                    subs.addAll(List.of("reload", "cleanitems", "healall"));
                }
                return filterStartsWith(subs, args[0]);
            }
            return Collections.emptyList();
        }

        if (cmdName.equals("crate")) {
            if (args.length == 1) {
                List<String> subs = new ArrayList<>(List.of("preview", "vote", "rare", "epic", "legendary", "dragon"));
                if (sender.isOp()) {
                    subs.addAll(List.of("key", "setblock", "additem", "setchance", "removeitem", "reload"));
                }
                return filterStartsWith(subs, args[0]);
            }
            if (args.length == 2 && (args[0].equalsIgnoreCase("preview") || args[0].equalsIgnoreCase("setblock")
                    || args[0].equalsIgnoreCase("additem") || args[0].equalsIgnoreCase("setchance")
                    || args[0].equalsIgnoreCase("removeitem"))) {
                return filterStartsWith(List.of("vote", "rare", "epic", "legendary", "dragon"), args[1]);
            }
            if (args.length == 2 && args[0].equalsIgnoreCase("key")) {
                List<String> names = new ArrayList<>();
                for (Player pl : Bukkit.getOnlinePlayers()) names.add(pl.getName());
                return filterStartsWith(names, args[1]);
            }
            if (args.length == 3 && args[0].equalsIgnoreCase("key")) {
                return filterStartsWith(List.of("vote", "rare", "epic", "legendary", "dragon"), args[2]);
            }
        }

        return Collections.emptyList();
    }

    private List<String> filterStartsWith(List<String> candidates, String prefix) {
        String low = prefix.toLowerCase(Locale.ROOT);
        List<String> out = new ArrayList<>();
        for (String s : candidates) {
            if (s.toLowerCase(Locale.ROOT).startsWith(low)) {
                out.add(s);
            }
        }
        return out;
    }

    @EventHandler(priority = EventPriority.LOW)
    public void onPlayerCommandPreprocess(PlayerCommandPreprocessEvent e) {
        long cooldownMs = Math.max(0L, getConfig().getLong("anti-spam-cooldown-ms", 350L));
        if (cooldownMs <= 0L) return;

        Player p = e.getPlayer();
        if (p.isOp()) return;

        long now = System.currentTimeMillis();
        Long prev = lastCommandMs.put(p.getUniqueId(), now);
        if (prev != null && (now - prev) < cooldownMs) {
            e.setCancelled(true);
            p.sendMessage(ChatColor.RED + "Merci de patienter un instant entre deux commandes.");
        }
    }

    @EventHandler
    public void onServerCommand(ServerCommandEvent e) {
        String raw = e.getCommand().trim();
        if (raw.isEmpty()) return;
        String first = raw.split("\\s+")[0].toLowerCase(Locale.ROOT);
        commandCounts.computeIfAbsent(first, k -> new AtomicInteger(0)).incrementAndGet();
    }

    @EventHandler
    public void onPlayerJoin(PlayerJoinEvent e) {
        Player p = e.getPlayer();
        if (p.getGameMode() == GameMode.SPECTATOR && !p.isOp()) {
            p.setGameMode(GameMode.SURVIVAL);
        }
    }

    @EventHandler
    public void onPlayerQuit(PlayerQuitEvent e) {
        lastCommandMs.remove(e.getPlayer().getUniqueId());
    }

    @EventHandler
    public void onPlayerDeath(PlayerDeathEvent e) {
        Player victim = e.getEntity();
        if (victim.getKiller() != null) {
            e.setDeathMessage(ChatColor.RED + victim.getName() + ChatColor.GRAY + " a ete elimine par " + ChatColor.GOLD + victim.getKiller().getName());
        }
    }

    @EventHandler
    public void onEntityDeath(EntityDeathEvent e) {
        LivingEntity entity = e.getEntity();
        if (entity instanceof ArmorStand) {
            e.getDrops().clear();
            e.setDroppedExp(0);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockBreakMonitor(BlockBreakEvent e) {
        Block b = e.getBlock();
        int warnLimit = getConfig().getInt("max-entities-per-chunk-warn", 80);
        if (warnLimit > 0 && b.getChunk().getEntities().length > warnLimit) {
            getLogger().warning("Chunk surcharge (" + b.getChunk().getEntities().length + " entites) en "
                    + b.getWorld().getName() + " [" + b.getChunk().getX() + "," + b.getChunk().getZ() + "]");
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockPlaceMonitor(BlockPlaceEvent e) {
        if (e.getBlockPlaced().getType() == Material.TNT && !e.getPlayer().isOp()) {
            getLogger().info("TNT placee par " + e.getPlayer().getName() + " en " + e.getBlockPlaced().getLocation());
        }
    }

    @EventHandler
    public void onPlayerInteractCheck(PlayerInteractEvent e) {
        ItemStack item = e.getItem();
        if (item != null && item.getType().isAir()) {
            e.setCancelled(true);
        }
    }

    public SuiteManager getSuiteManager() {
        return suiteManager;
    }

    public Map<String, Integer> getCommandStatsSnapshot() {
        Map<String, Integer> copy = new ConcurrentHashMap<>();
        commandCounts.forEach((k, v) -> copy.put(k, v.get()));
        return Collections.unmodifiableMap(copy);
    }

    public static List<String> getArgSlice(String[] args, int start) {
        if (args == null || start >= args.length) return Collections.emptyList();
        return Arrays.asList(Arrays.copyOfRange(args, start, args.length));
    }

    public static void cleanupDeadEntities(World world) {
        if (world == null) return;
        for (Entity ent : world.getEntities()) {
            if (ent.isDead()) {
                ent.remove();
            }
        }
    }
}
