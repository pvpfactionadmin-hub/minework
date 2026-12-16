package fr.minework.agent;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Chunk;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.scheduler.BukkitTask;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public class SuiteManager implements Listener {

    private static final String SHOP_GUI = ChatColor.DARK_GREEN + "Boutique MineWork";
    private static final String AH_GUI = ChatColor.DARK_BLUE + "Hotel des Ventes";

    private static final Set<String> COMBAT_BLOCKED_CMDS = Set.of(
            "spawn", "home", "warp", "tpa", "enderchest"
    );

    private final MineWorkAgent plugin;
    private final CrateManager crateManager;
    private final File dataFile;
    private FileConfiguration dataCfg;

    private Location spawnLoc;
    private final Map<UUID, Location> homes = new ConcurrentHashMap<>();
    private final Map<String, Location> warps = new ConcurrentHashMap<>();
    private final Map<UUID, UUID> tpaRequests = new ConcurrentHashMap<>();

    private final Map<String, String> authHashes = new ConcurrentHashMap<>();
    private final Set<UUID> authenticated = ConcurrentHashMap.newKeySet();

    private final Map<UUID, Long> combatUntil = new ConcurrentHashMap<>();
    private final Map<String, Location> portals = new ConcurrentHashMap<>();
    private final Map<UUID, Double> balances = new ConcurrentHashMap<>();
    private final List<AhListing> ahListings = new ArrayList<>();

    private record FactionData(String name, UUID leader, Set<UUID> members, Set<String> claims, Location home) {}
    private final Map<String, FactionData> factions = new ConcurrentHashMap<>();

    private record RegionData(String name, Location pos1, Location pos2, boolean pvp, boolean build) {}
    private final Map<String, RegionData> regions = new ConcurrentHashMap<>();

    private final Map<String, List<ArmorStand>> holograms = new ConcurrentHashMap<>();
    private final Deque<String> auditLogs = new ArrayDeque<>();
    private final Map<UUID, Deque<List<BlockState>>> undoStack = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastAttackMs = new ConcurrentHashMap<>();
    private final Map<UUID, Location> lastMoveLoc = new ConcurrentHashMap<>();

    private BukkitTask pregenTask;
    private BukkitTask tabTask;

    private record AhListing(int id, UUID seller, String sellerName, ItemStack item, double price) {}

    public SuiteManager(MineWorkAgent plugin) {
        this.plugin = plugin;
        this.dataFile = new File(plugin.getDataFolder(), "suite-data.yml");
        loadData();
        this.crateManager = new CrateManager(plugin);
        Bukkit.getPluginManager().registerEvents(this.crateManager, plugin);
        setupTabHeaderFooter();
    }

    private boolean isEnabled(String module) {
        return plugin.getConfig().getBoolean("modules." + module, true);
    }

    private void loadData() {
        if (!dataFile.exists()) {
            try {
                if (!plugin.getDataFolder().exists()) {
                    plugin.getDataFolder().mkdirs();
                }
                dataFile.createNewFile();
            } catch (IOException ignored) {}
        }
        dataCfg = YamlConfiguration.loadConfiguration(dataFile);

        ConfigurationSection spawnSec = dataCfg.getConfigurationSection("spawn");
        if (spawnSec != null) {
            spawnLoc = readLoc(spawnSec.getValues(false));
        }

        ConfigurationSection authSec = dataCfg.getConfigurationSection("auth");
        if (authSec != null) {
            for (String k : authSec.getKeys(false)) {
                authHashes.put(k.toLowerCase(Locale.ROOT), authSec.getString(k, ""));
            }
        }

        ConfigurationSection balSec = dataCfg.getConfigurationSection("balances");
        if (balSec != null) {
            for (String k : balSec.getKeys(false)) {
                try {
                    balances.put(UUID.fromString(k), balSec.getDouble(k, 1000.0));
                } catch (IllegalArgumentException ignored) {}
            }
        }

        ConfigurationSection warpSec = dataCfg.getConfigurationSection("warps");
        if (warpSec != null) {
            for (String k : warpSec.getKeys(false)) {
                ConfigurationSection wSub = warpSec.getConfigurationSection(k);
                if (wSub != null) {
                    Location loc = readLoc(wSub.getValues(false));
                    if (loc != null) {
                        warps.put(k.toLowerCase(Locale.ROOT), loc);
                    }
                }
            }
        }
    }

    public void saveData() {
        if (dataCfg == null) return;
        if (spawnLoc != null && spawnLoc.getWorld() != null) {
            dataCfg.set("spawn", writeLoc(spawnLoc));
        }
        authHashes.forEach((k, v) -> dataCfg.set("auth." + k, v));
        balances.forEach((k, v) -> dataCfg.set("balances." + k.toString(), v));
        warps.forEach((k, v) -> {
            if (v != null && v.getWorld() != null) {
                dataCfg.set("warps." + k, writeLoc(v));
            }
        });
        try {
            dataCfg.save(dataFile);
        } catch (IOException ignored) {}
    }

    public void shutdown() {
        if (pregenTask != null) {
            pregenTask.cancel();
            pregenTask = null;
        }
        if (tabTask != null) {
            tabTask.cancel();
            tabTask = null;
        }
        for (List<ArmorStand> list : holograms.values()) {
            for (ArmorStand as : list) {
                if (as != null && !as.isDead()) {
                    as.remove();
                }
            }
        }
        holograms.clear();
        if (crateManager != null) {
            crateManager.shutdown();
        }
        saveData();
    }

    private Map<String, Object> writeLoc(Location loc) {
        Map<String, Object> m = new HashMap<>();
        m.put("world", loc.getWorld().getName());
        m.put("x", loc.getX());
        m.put("y", loc.getY());
        m.put("z", loc.getZ());
        m.put("yaw", loc.getYaw());
        m.put("pitch", loc.getPitch());
        return m;
    }

    private Location readLoc(Map<?, ?> m) {
        if (m == null || m.get("world") == null) return null;
        World w = Bukkit.getWorld(String.valueOf(m.get("world")));
        if (w == null) return null;
        double x = m.get("x") instanceof Number n ? n.doubleValue() : 0.0;
        double y = m.get("y") instanceof Number n ? n.doubleValue() : 64.0;
        double z = m.get("z") instanceof Number n ? n.doubleValue() : 0.0;
        float yaw = m.get("yaw") instanceof Number n ? n.floatValue() : 0.0f;
        float pitch = m.get("pitch") instanceof Number n ? n.floatValue() : 0.0f;
        return new Location(w, x, y, z, yaw, pitch);
    }

    private String hashPassword(String raw) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] dig = md.digest(raw.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : dig) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            return raw;
        }
    }

    private void logAudit(String entry) {
        if (!isEnabled("audit")) return;
        auditLogs.addLast("[" + System.currentTimeMillis() + "] " + entry);
        while (auditLogs.size() > 500) {
            auditLogs.removeFirst();
        }
    }

    private void setupTabHeaderFooter() {
        if (!isEnabled("tab")) return;
        tabTask = Bukkit.getScheduler().runTaskTimer(plugin, () -> {
            String srvName = plugin.getConfig().getString("server-name", "KronosPVP");
            String header = ChatColor.GOLD + "" + ChatColor.BOLD + srvName + "\n" + ChatColor.GRAY + "Suite MineWork";
            String footer = ChatColor.GRAY + "Joueurs : " + ChatColor.WHITE + Bukkit.getOnlinePlayers().size() + "/" + Bukkit.getMaxPlayers();
            for (Player p : Bukkit.getOnlinePlayers()) {
                p.setPlayerListHeaderFooter(header, footer);
            }
        }, 40L, 100L);
    }

    private double getBalance(UUID uuid) {
        return balances.computeIfAbsent(uuid, k -> 1000.0);
    }

    private String getFactionOf(UUID uuid) {
        for (FactionData f : factions.values()) {
            if (f.leader.equals(uuid) || f.members.contains(uuid)) return f.name;
        }
        return "Aucune";
    }

    public boolean isInCombat(UUID uuid) {
        Long exp = combatUntil.get(uuid);
        return exp != null && exp > System.currentTimeMillis();
    }

    private ItemStack namedItem(Material mat, String name) {
        ItemStack it = new ItemStack(mat);
        ItemMeta meta = it.getItemMeta();
        if (meta != null) {
            meta.setDisplayName(name);
            it.setItemMeta(meta);
        }
        return it;
    }

    public boolean handleCommand(CommandSender sender, String label, String[] args) {
        String cmd = label.toLowerCase(Locale.ROOT);

        if (cmd.equals("crate")) {
            if (!isEnabled("crates")) return true;
            return crateManager.handleCommand(sender, args);
        }

        if (!(sender instanceof Player p)) {
            if (cmd.equals("lookup")) {
                sender.sendMessage(auditLogs.stream().limit(25).toList().toString());
                return true;
            }
            return false;
        }

        if (isEnabled("auth") && !authenticated.contains(p.getUniqueId()) && !cmd.equals("login") && !cmd.equals("register")) {
            p.sendMessage(ChatColor.RED + "Connecte-toi avec /login <mdp> ou /register <mdp> <mdp>.");
            return true;
        }

        if (isEnabled("combatlog") && isInCombat(p.getUniqueId()) && COMBAT_BLOCKED_CMDS.contains(cmd)) {
            p.sendMessage(ChatColor.RED + "Commande bloquee en combat !");
            return true;
        }

        switch (cmd) {
            case "register" -> {
                if (!isEnabled("auth")) return true;
                if (args.length < 2 || !args[0].equals(args[1])) {
                    p.sendMessage(ChatColor.YELLOW + "Usage : /register <mdp> <mdp>");
                    return true;
                }
                String key = p.getName().toLowerCase(Locale.ROOT);
                if (authHashes.containsKey(key)) {
                    p.sendMessage(ChatColor.RED + "Compte deja enregistre. Utilise /login <mdp>.");
                    return true;
                }
                authHashes.put(key, hashPassword(args[0]));
                authenticated.add(p.getUniqueId());
                saveData();
                p.sendMessage(ChatColor.GREEN + "Compte enregistre et connecte.");
                return true;
            }
            case "login" -> {
                if (!isEnabled("auth")) return true;
                if (args.length < 1) {
                    p.sendMessage(ChatColor.YELLOW + "Usage : /login <mdp>");
                    return true;
                }
                String expected = authHashes.get(p.getName().toLowerCase(Locale.ROOT));
                if (expected != null && expected.equals(hashPassword(args[0]))) {
                    authenticated.add(p.getUniqueId());
                    p.sendMessage(ChatColor.GREEN + "Connexion reussie.");
                } else {
                    p.sendMessage(ChatColor.RED + "Mot de passe incorrect.");
                }
                return true;
            }
            case "setspawn" -> {
                if (!isEnabled("essentials") || !p.isOp()) return true;
                spawnLoc = p.getLocation();
                saveData();
                p.sendMessage(ChatColor.GREEN + "Spawn defini.");
                return true;
            }
            case "spawn" -> {
                if (!isEnabled("essentials")) return true;
                if (spawnLoc != null) p.teleport(spawnLoc);
                else p.sendMessage(ChatColor.RED + "Aucun spawn defini.");
                return true;
            }
            case "sethome" -> {
                if (!isEnabled("essentials")) return true;
                homes.put(p.getUniqueId(), p.getLocation());
                p.sendMessage(ChatColor.GREEN + "Home defini.");
                return true;
            }
            case "home" -> {
                if (!isEnabled("essentials")) return true;
                Location h = homes.get(p.getUniqueId());
                if (h != null) p.teleport(h);
                else p.sendMessage(ChatColor.RED + "Aucun home defini.");
                return true;
            }
            case "setwarp" -> {
                if (!isEnabled("essentials") || !p.isOp() || args.length < 1) return true;
                warps.put(args[0].toLowerCase(Locale.ROOT), p.getLocation());
                saveData();
                p.sendMessage(ChatColor.GREEN + "Warp " + args[0] + " cree.");
                return true;
            }
            case "warp" -> {
                if (!isEnabled("essentials") || args.length < 1) return true;
                Location w = warps.get(args[0].toLowerCase(Locale.ROOT));
                if (w != null) p.teleport(w);
                else p.sendMessage(ChatColor.RED + "Warp introuvable.");
                return true;
            }
            case "tpa" -> {
                if (!isEnabled("essentials") || args.length < 1) return true;
                Player target = Bukkit.getPlayerExact(args[0]);
                if (target != null && target.isOnline()) {
                    tpaRequests.put(target.getUniqueId(), p.getUniqueId());
                    target.sendMessage(ChatColor.YELLOW + p.getName() + " demande a se teleporter a toi (/tpaccept).");
                    p.sendMessage(ChatColor.GREEN + "Demande envoyee.");
                } else {
                    p.sendMessage(ChatColor.RED + "Joueur introuvable.");
                }
                return true;
            }
            case "tpaccept" -> {
                if (!isEnabled("essentials")) return true;
                UUID reqId = tpaRequests.remove(p.getUniqueId());
                Player reqP = reqId != null ? Bukkit.getPlayer(reqId) : null;
                if (reqP != null && reqP.isOnline()) {
                    reqP.teleport(p.getLocation());
                    p.sendMessage(ChatColor.GREEN + "Teleportation acceptee.");
                }
                return true;
            }
            case "msg" -> {
                if (!isEnabled("essentials") || args.length < 2) return true;
                Player target = Bukkit.getPlayerExact(args[0]);
                if (target != null && target.isOnline()) {
                    String txt = String.join(" ", Arrays.copyOfRange(args, 1, args.length));
                    p.sendMessage(ChatColor.GRAY + "[Moi -> " + target.getName() + "] " + ChatColor.WHITE + txt);
                    target.sendMessage(ChatColor.GRAY + "[" + p.getName() + " -> Moi] " + ChatColor.WHITE + txt);
                }
                return true;
            }
            case "fly" -> {
                if (!isEnabled("essentials")) return true;
                boolean next = !p.getAllowFlight();
                p.setAllowFlight(next);
                p.setFlying(next);
                p.sendMessage(ChatColor.GREEN + "Fly : " + (next ? "ON" : "OFF"));
                return true;
            }
            case "gamemode" -> {
                if (!isEnabled("essentials") || !p.isOp() || args.length < 1) return true;
                try {
                    p.setGameMode(GameMode.valueOf(args[0].toUpperCase(Locale.ROOT)));
                    p.sendMessage(ChatColor.GREEN + "Gamemode mis a jour.");
                } catch (IllegalArgumentException e) {
                    p.sendMessage(ChatColor.RED + "Gamemode invalide.");
                }
                return true;
            }
            case "heal" -> {
                if (!isEnabled("essentials") || !p.isOp()) return true;
                p.setHealth(20.0);
                p.setFoodLevel(20);
                p.sendMessage(ChatColor.GREEN + "Soigne.");
                return true;
            }
            case "feed" -> {
                if (!isEnabled("essentials") || !p.isOp()) return true;
                p.setFoodLevel(20);
                p.setSaturation(20f);
                p.sendMessage(ChatColor.GREEN + "Rassasie.");
                return true;
            }
            case "enderchest" -> {
                if (!isEnabled("essentials")) return true;
                p.openInventory(p.getEnderChest());
                return true;
            }
            case "invsee" -> {
                if (!isEnabled("essentials") || !p.isOp() || args.length < 1) return true;
                Player target = Bukkit.getPlayerExact(args[0]);
                if (target != null && target.isOnline()) {
                    p.openInventory(target.getInventory());
                }
                return true;
            }
            case "money" -> {
                if (!isEnabled("economy")) return true;
                p.sendMessage(ChatColor.GOLD + "Solde : " + ChatColor.WHITE + String.format(Locale.FRANCE, "%.2f$", getBalance(p.getUniqueId())));
                return true;
            }
            case "pay" -> {
                if (!isEnabled("economy") || args.length < 2) return true;
                Player target = Bukkit.getPlayerExact(args[0]);
                if (target == null) return true;
                double amt;
                try {
                    amt = Double.parseDouble(args[1]);
                } catch (NumberFormatException ex) {
                    p.sendMessage(ChatColor.RED + "Montant invalide.");
                    return true;
                }
                double bal = getBalance(p.getUniqueId());
                if (amt > 0 && bal >= amt) {
                    balances.put(p.getUniqueId(), bal - amt);
                    balances.put(target.getUniqueId(), getBalance(target.getUniqueId()) + amt);
                    p.sendMessage(ChatColor.GREEN + "Envoye " + amt + "$ a " + target.getName());
                    target.sendMessage(ChatColor.GREEN + "Recu " + amt + "$ de " + p.getName());
                } else {
                    p.sendMessage(ChatColor.RED + "Fonds insuffisants.");
                }
                return true;
            }
            case "baltop" -> {
                if (!isEnabled("economy")) return true;
                balances.entrySet().stream()
                        .sorted(Map.Entry.<UUID, Double>comparingByValue().reversed())
                        .limit(10)
                        .forEach(en -> {
                            String name = Bukkit.getOfflinePlayer(en.getKey()).getName();
                            p.sendMessage(ChatColor.YELLOW + "• " + (name != null ? name : en.getKey()) + " : " + ChatColor.GOLD + en.getValue() + "$");
                        });
                return true;
            }
            case "shop" -> {
                if (!isEnabled("shop")) return true;
                Inventory inv = Bukkit.createInventory(null, 9, SHOP_GUI);
                inv.setItem(0, namedItem(Material.DIAMOND, ChatColor.AQUA + "Acheter 1 Diamant (100$)"));
                inv.setItem(1, namedItem(Material.GOLDEN_APPLE, ChatColor.GOLD + "Acheter 1 Pomme doree (50$)"));
                inv.setItem(2, namedItem(Material.COBBLESTONE, ChatColor.GRAY + "Vendre 64 Cobblestone (+20$)"));
                p.openInventory(inv);
                return true;
            }
            case "ah" -> {
                if (!isEnabled("ah")) return true;
                if (args.length >= 2 && args[0].equalsIgnoreCase("sell")) {
                    ItemStack hand = p.getInventory().getItemInMainHand();
                    double price;
                    try {
                        price = Double.parseDouble(args[1]);
                    } catch (NumberFormatException ex) {
                        p.sendMessage(ChatColor.RED + "Prix invalide.");
                        return true;
                    }
                    if (!hand.getType().isAir() && price > 0) {
                        int id = ahListings.size() + 1;
                        ahListings.add(new AhListing(id, p.getUniqueId(), p.getName(), hand.clone(), price));
                        p.getInventory().setItemInMainHand(null);
                        p.sendMessage(ChatColor.GREEN + "Objet mis en vente a " + price + "$.");
                    }
                    return true;
                }
                Inventory inv = Bukkit.createInventory(null, 27, AH_GUI);
                for (int i = 0; i < Math.min(27, ahListings.size()); i++) {
                    AhListing l = ahListings.get(i);
                    ItemStack copy = l.item.clone();
                    ItemMeta meta = copy.getItemMeta();
                    if (meta != null) {
                        meta.setLore(List.of(ChatColor.GOLD + "Prix : " + l.price + "$", ChatColor.GRAY + "Vendeur : " + l.sellerName));
                        copy.setItemMeta(meta);
                    }
                    inv.setItem(i, copy);
                }
                p.openInventory(inv);
                return true;
            }
            case "f" -> {
                if (!isEnabled("factions") || args.length < 1) return true;
                String sub = args[0].toLowerCase(Locale.ROOT);
                if (sub.equals("create") && args.length >= 2) {
                    String fn = args[1];
                    factions.put(fn.toLowerCase(Locale.ROOT), new FactionData(fn, p.getUniqueId(), new HashSet<>(List.of(p.getUniqueId())), new HashSet<>(), p.getLocation()));
                    p.sendMessage(ChatColor.GREEN + "Faction " + fn + " creee.");
                } else if (sub.equals("claim")) {
                    String fn = getFactionOf(p.getUniqueId()).toLowerCase(Locale.ROOT);
                    FactionData fd = factions.get(fn);
                    if (fd != null) {
                        Chunk c = p.getLocation().getChunk();
                        fd.claims.add(c.getWorld().getName() + ":" + c.getX() + ":" + c.getZ());
                        p.sendMessage(ChatColor.GREEN + "Chunk claim pour " + fd.name + ".");
                    }
                } else if (sub.equals("home")) {
                    FactionData fd = factions.get(getFactionOf(p.getUniqueId()).toLowerCase(Locale.ROOT));
                    if (fd != null && fd.home != null) p.teleport(fd.home);
                }
                return true;
            }
            case "rg" -> {
                if (!isEnabled("regions") || !p.isOp() || args.length < 2) return true;
                String rn = args[1].toLowerCase(Locale.ROOT);
                Location l = p.getLocation();
                regions.put(rn, new RegionData(rn, l.clone().add(-10, -10, -10), l.clone().add(10, 20, 10), false, false));
                p.sendMessage(ChatColor.GREEN + "Region " + rn + " creee autour de ta position.");
                return true;
            }
            case "portal" -> {
                if (!isEnabled("portals") || !p.isOp() || args.length < 2) return true;
                portals.put(args[1].toLowerCase(Locale.ROOT), p.getLocation());
                p.sendMessage(ChatColor.GREEN + "Portail " + args[1] + " defini ici.");
                return true;
            }
            case "holo" -> {
                if (!isEnabled("holograms") || !p.isOp() || args.length < 3 || !args[0].equalsIgnoreCase("create")) return true;
                String name = args[1].toLowerCase(Locale.ROOT);
                String text = ChatColor.translateAlternateColorCodes('&', String.join(" ", Arrays.copyOfRange(args, 2, args.length)));
                ArmorStand as = p.getWorld().spawn(p.getLocation().add(0, 1.5, 0), ArmorStand.class, stand -> {
                    stand.setVisible(false);
                    stand.setGravity(false);
                    stand.setCustomNameVisible(true);
                    stand.setCustomName(text);
                });
                holograms.computeIfAbsent(name, k -> new ArrayList<>()).add(as);
                p.sendMessage(ChatColor.GREEN + "Hologramme " + name + " cree.");
                return true;
            }
            case "pregen" -> {
                if (!isEnabled("pregen") || !p.isOp()) return true;
                int radius = 5;
                if (args.length >= 1) {
                    try {
                        radius = Math.max(1, Math.min(25, Integer.parseInt(args[0])));
                    } catch (NumberFormatException ignored) {}
                }
                final int rFinal = radius;
                Location center = p.getLocation();
                World w = center.getWorld();
                if (w == null) return true;
                int cx = center.getChunk().getX();
                int cz = center.getChunk().getZ();
                List<int[]> coords = new ArrayList<>();
                for (int dx = -rFinal; dx <= rFinal; dx++) {
                    for (int dz = -rFinal; dz <= rFinal; dz++) {
                        coords.add(new int[]{cx + dx, cz + dz});
                    }
                }
                if (pregenTask != null) pregenTask.cancel();
                pregenTask = Bukkit.getScheduler().runTaskTimer(plugin, new Runnable() {
                    int idx = 0;
                    @Override
                    public void run() {
                        int perTick = 4;
                        while (perTick-- > 0 && idx < coords.size()) {
                            int[] c = coords.get(idx++);
                            w.getChunkAt(c[0], c[1]).load(true);
                        }
                        if (idx >= coords.size() && pregenTask != null) {
                            p.sendMessage(ChatColor.GREEN + "Pre-generation terminee (" + coords.size() + " chunks).");
                            pregenTask.cancel();
                            pregenTask = null;
                        }
                    }
                }, 1L, 1L);
                return true;
            }
            case "mwset" -> {
                if (!isEnabled("worldedit") || !p.isOp() || args.length < 1) return true;
                Material mat = Material.matchMaterial(args[0].toUpperCase(Locale.ROOT));
                if (mat == null || !mat.isBlock()) {
                    p.sendMessage(ChatColor.RED + "Bloc invalide.");
                    return true;
                }
                Location base = p.getLocation();
                World w = base.getWorld();
                if (w == null) return true;
                List<BlockState> snapshot = new ArrayList<>();
                for (int dx = -2; dx <= 2; dx++) {
                    for (int dy = -1; dy <= 2; dy++) {
                        for (int dz = -2; dz <= 2; dz++) {
                            Block b = w.getBlockAt(base.getBlockX() + dx, base.getBlockY() + dy, base.getBlockZ() + dz);
                            snapshot.add(b.getState());
                            b.setType(mat, false);
                        }
                    }
                }
                undoStack.computeIfAbsent(p.getUniqueId(), k -> new ArrayDeque<>()).push(snapshot);
                p.sendMessage(ChatColor.GREEN + "Zone remplie en " + mat.name() + ".");
                return true;
            }
            case "mwundo" -> {
                if (!isEnabled("worldedit") || !p.isOp()) return true;
                Deque<List<BlockState>> stack = undoStack.get(p.getUniqueId());
                if (stack == null || stack.isEmpty()) {
                    p.sendMessage(ChatColor.RED + "Rien a annuler.");
                    return true;
                }
                for (BlockState st : stack.pop()) {
                    st.update(true, false);
                }
                p.sendMessage(ChatColor.GREEN + "Dernier remplissage annule.");
                return true;
            }
            case "lookup" -> {
                if (!isEnabled("audit") || !p.isOp()) return true;
                auditLogs.stream().limit(15).forEach(line -> p.sendMessage(ChatColor.GRAY + line));
                return true;
            }
            default -> {
                return false;
            }
        }
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        Player p = e.getPlayer();
        if (isEnabled("auth")) {
            authenticated.remove(p.getUniqueId());
            p.sendMessage(ChatColor.YELLOW + "Utilise /login <mdp> ou /register <mdp> <mdp>.");
        }
        balances.putIfAbsent(p.getUniqueId(), 1000.0);
        lastMoveLoc.put(p.getUniqueId(), p.getLocation());
        logAudit("JOIN " + p.getName());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        Player p = e.getPlayer();
        authenticated.remove(p.getUniqueId());
        lastMoveLoc.remove(p.getUniqueId());
        if (isEnabled("combatlog") && isInCombat(p.getUniqueId())) {
            p.setHealth(0.0);
            logAudit("COMBAT_LOG " + p.getName());
        }
        logAudit("QUIT " + p.getName());
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onPreprocess(PlayerCommandPreprocessEvent e) {
        if (!isEnabled("auth")) return;
        Player p = e.getPlayer();
        String msg = e.getMessage().toLowerCase(Locale.ROOT);
        if (!authenticated.contains(p.getUniqueId()) && !msg.startsWith("/login") && !msg.startsWith("/register")) {
            e.setCancelled(true);
            p.sendMessage(ChatColor.RED + "Connecte-toi d'abord avec /login ou /register.");
        }
    }

    @EventHandler
    public void onChat(AsyncPlayerChatEvent e) {
        if (!isEnabled("chat")) return;
        Player p = e.getPlayer();
        if (isEnabled("auth") && !authenticated.contains(p.getUniqueId())) {
            e.setCancelled(true);
            return;
        }
        String fac = getFactionOf(p.getUniqueId());
        String prefix = "Aucune".equals(fac) ? "" : ChatColor.AQUA + "[" + fac + "] ";
        e.setFormat(prefix + ChatColor.WHITE + "%1$s" + ChatColor.DARK_GRAY + " » " + ChatColor.GRAY + "%2$s");
    }

    @EventHandler
    public void onDamage(EntityDamageByEntityEvent e) {
        if (!isEnabled("combatlog")) return;
        if (e.getDamager() instanceof Player atk && e.getEntity() instanceof Player vic) {
            long until = System.currentTimeMillis() + 15_000L;
            combatUntil.put(atk.getUniqueId(), until);
            combatUntil.put(vic.getUniqueId(), until);

            if (isEnabled("anticheat")) {
                long now = System.currentTimeMillis();
                Long prev = lastAttackMs.put(atk.getUniqueId(), now);
                if (prev != null && (now - prev) < 65L) {
                    logAudit("AC_FAST_HIT " + atk.getName() + " (" + (now - prev) + "ms)");
                }
            }
        }
    }

    @EventHandler
    public void onMove(PlayerMoveEvent e) {
        Player p = e.getPlayer();
        if (isEnabled("auth") && !authenticated.contains(p.getUniqueId())) {
            if (e.getFrom().getX() != e.getTo().getX() || e.getFrom().getZ() != e.getTo().getZ()) {
                e.setTo(e.getFrom());
            }
            return;
        }
        if (isEnabled("portals")) {
            for (Map.Entry<String, Location> en : portals.entrySet()) {
                Location pl = en.getValue();
                if (pl.getWorld() != null && pl.getWorld().equals(p.getWorld()) && pl.distanceSquared(p.getLocation()) < 2.25) {
                    p.teleport(pl.clone().add(0, 1, 0));
                    p.sendMessage(ChatColor.LIGHT_PURPLE + "Teleporte via le portail " + en.getKey() + ".");
                    break;
                }
            }
        }
        if (isEnabled("anticheat") && !p.isFlying() && p.getGameMode() == GameMode.SURVIVAL) {
            Location prev = lastMoveLoc.put(p.getUniqueId(), p.getLocation());
            if (prev != null && prev.getWorld() != null && prev.getWorld().equals(p.getWorld())) {
                double dx = p.getLocation().getX() - prev.getX();
                double dz = p.getLocation().getZ() - prev.getZ();
                double horiz = Math.hypot(dx, dz);
                if (horiz > 1.35) {
                    logAudit("AC_SPEED " + p.getName() + " dist=" + String.format(Locale.US, "%.2f", horiz));
                }
            }
        }
    }

    @EventHandler
    public void onRespawn(PlayerRespawnEvent e) {
        if (spawnLoc != null && spawnLoc.getWorld() != null) {
            e.setRespawnLocation(spawnLoc);
        }
    }

    @EventHandler
    public void onBlockBreak(BlockBreakEvent e) {
        logAudit("BREAK " + e.getPlayer().getName() + " " + e.getBlock().getType());
    }

    @EventHandler
    public void onBlockPlace(BlockPlaceEvent e) {
        logAudit("PLACE " + e.getPlayer().getName() + " " + e.getBlock().getType());
    }

    @EventHandler
    public void onInteract(PlayerInteractEvent e) {
        if (isEnabled("auth") && !authenticated.contains(e.getPlayer().getUniqueId())) {
            e.setCancelled(true);
        }
    }

    @EventHandler
    public void onInvClick(InventoryClickEvent e) {
        if (!(e.getWhoClicked() instanceof Player p)) return;
        String title = e.getView().getTitle();
        if (SHOP_GUI.equals(title)) {
            e.setCancelled(true);
            ItemStack clicked = e.getCurrentItem();
            if (clicked == null || clicked.getType().isAir()) return;
            double bal = getBalance(p.getUniqueId());
            if (clicked.getType() == Material.DIAMOND && bal >= 100.0) {
                balances.put(p.getUniqueId(), bal - 100.0);
                p.getInventory().addItem(new ItemStack(Material.DIAMOND, 1));
                p.sendMessage(ChatColor.GREEN + "Achete 1 Diamant.");
            } else if (clicked.getType() == Material.GOLDEN_APPLE && bal >= 50.0) {
                balances.put(p.getUniqueId(), bal - 50.0);
                p.getInventory().addItem(new ItemStack(Material.GOLDEN_APPLE, 1));
                p.sendMessage(ChatColor.GREEN + "Achete 1 Pomme doree.");
            } else if (clicked.getType() == Material.COBBLESTONE && p.getInventory().containsAtLeast(new ItemStack(Material.COBBLESTONE), 64)) {
                p.getInventory().removeItem(new ItemStack(Material.COBBLESTONE, 64));
                balances.put(p.getUniqueId(), bal + 20.0);
                p.sendMessage(ChatColor.GREEN + "Vendu 64 Cobblestone (+20$).");
            }
        } else if (AH_GUI.equals(title)) {
            e.setCancelled(true);
            int slot = e.getRawSlot();
            if (slot >= 0 && slot < ahListings.size()) {
                AhListing l = ahListings.get(slot);
                double bal = getBalance(p.getUniqueId());
                if (!l.seller.equals(p.getUniqueId()) && bal >= l.price) {
                    balances.put(p.getUniqueId(), bal - l.price);
                    balances.put(l.seller, getBalance(l.seller) + l.price);
                    p.getInventory().addItem(l.item.clone());
                    ahListings.remove(slot);
                    p.closeInventory();
                    p.sendMessage(ChatColor.GREEN + "Objet achete pour " + l.price + "$.");
                }
            }
        }
    }
}
