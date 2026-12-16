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
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public class SuiteManager implements Listener {

    private static final String SHOP_GUI = ChatColor.DARK_GREEN + "Boutique MineWork";
    private static final String AH_GUI = ChatColor.DARK_BLUE + "Hôtel des Ventes";
    private static final String CRATE_GUI = ChatColor.DARK_PURPLE + "Caisse Mystère";

    private static final Set<String> COMBAT_BLOCKED_CMDS = Set.of(
            "spawn", "home", "warp", "tpa", "enderchest"
    );

    private final MineWorkAgent plugin;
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
    private final Random random = new Random();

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
        double x = ((Number) m.getOrDefault("x", 0.0)).doubleValue();
        double y = ((Number) m.getOrDefault("y", 64.0)).doubleValue();
        double z = ((Number) m.getOrDefault("z", 0.0)).doubleValue();
        float yaw = ((Number) m.getOrDefault("yaw", 0.0f)).floatValue();
        float pitch = ((Number) m.getOrDefault("pitch", 0.0f)).floatValue();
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

    public boolean handleCommand(CommandSender sender, String label, String[] args) {
        String cmd = label.toLowerCase(Locale.ROOT);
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
            p.sendMessage(ChatColor.RED + "Commande bloquée en combat !");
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
                    p.sendMessage(ChatColor.RED + "Compte déjà enregistré. Utilise /login <mdp>.");
                    return true;
                }
                authHashes.put(key, hashPassword(args[0]));
                authenticated.add(p.getUniqueId());
                saveData();
                p.sendMessage(ChatColor.GREEN + "Compte enregistré et connecté.");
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
                    p.sendMessage(ChatColor.GREEN + "Connexion réussie.");
                } else {
                    p.sendMessage(ChatColor.RED + "Mot de passe incorrect.");
                }
                return true;
            }
            case "setspawn" -> {
                if (!isEnabled("essentials") || !p.isOp()) return true;
                spawnLoc = p.getLocation();
                saveData();
                p.sendMessage(ChatColor.GREEN + "Spawn défini.");
                return true;
            }
            case "spawn" -> {
                if (!isEnabled("essentials")) return true;
                if (spawnLoc != null) p.teleport(spawnLoc);
                else p.sendMessage(ChatColor.RED + "Aucun spawn défini.");
                return true;
            }
            case "sethome" -> {
                if (!isEnabled("essentials")) return true;
                homes.put(p.getUniqueId(), p.getLocation());
                p.sendMessage(ChatColor.GREEN + "Home défini.");
                return true;
            }
            case "home" -> {
                if (!isEnabled("essentials")) return true;
                Location h = homes.get(p.getUniqueId());
                if (h != null) p.teleport(h);
                else p.sendMessage(ChatColor.RED + "Aucun home défini.");
                return true;
            }
            case "setwarp" -> {
                if (!isEnabled("essentials") || !p.isOp() || args.length < 1) return true;
                warps.put(args[0].toLowerCase(Locale.ROOT), p.getLocation());
                saveData();
                p.sendMessage(ChatColor.GREEN + "Warp " + args[0] + " créé.");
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
                    target.sendMessage(ChatColor.YELLOW + p.getName() + " demande à se téléporter à toi (/tpaccept).");
                    p.sendMessage(ChatColor.GREEN + "Demande envoyée.");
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
                    p.sendMessage(ChatColor.GREEN + "Téléportation acceptée.");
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
                    p.sendMessage(ChatColor.GREEN + "Gamemode mis à jour.");
                } catch (IllegalArgumentException e) {
                    p.sendMessage(ChatColor.RED + "Gamemode invalide.");
                }
                return true;
            }
            case "heal" -> {
                if (!isEnabled("essentials") || !p.isOp()) return true;
                p.setHealth(20.0);
                p.setFoodLevel(20);
                p.sendMessage(ChatColor.GREEN + "Soigné.");
                return true;
            }
            case "feed" -> {
                if (!isEnabled("essentials") || !p.isOp()) return true;
                p.setFoodLevel(20);
                p.setSaturation(20f);
                p.sendMessage(ChatColor.GREEN + "Rassasié.");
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
                    p.sendMessage(ChatColor.GREEN + "Envoyé " + amt + "$ à " + target.getName());
                    target.sendMessage(ChatColor.GREEN + "Reçu " + amt + "$ de " + p.getName());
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
                inv.setItem(1, namedItem(Material.GOLDEN_APPLE, ChatColor.GOLD + "Acheter 1 Pomme dorée (50$)"));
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
                        p.sendMessage(ChatColor.GREEN + "Objet mis en vente à " + price + "$.");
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
            case "crate" -> {
                if (!isEnabled("crates")) return true;
                Inventory inv = Bukkit.createInventory(null, 9, CRATE_GUI);
                inv.setItem(4, namedItem(Material.ENDER_CHEST, ChatColor.LIGHT_PURPLE + "Ouvrir Caisse Mystère"));
                p.openInventory(inv);
                return true;
            }
            case "f" -> {
                if (!isEnabled("factions") || args.length < 1) return true;
                String sub = args[0].toLowerCase(Locale.ROOT);
                if (sub.equals("create") && args.length >= 2) {
                    String fn = args[1];
                    factions.put(fn.toLowerCase(Locale.ROOT), new FactionData(fn, p.getUniqueId(), new HashSet<>(List.of(p.getUniqueId())), new HashSet<>(), p.getLocation()));
                    p.sendMessage(ChatColor.GREEN + "Faction " + fn + " créée.");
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
                p.sendMessage(ChatColor.GREEN + "Région " + rn + " créée autour de ta position.");
                return true;
            }
            case "portal" -> {
                if (!isEnabled("portals") || !p.isOp() || args.length < 2) return true;
                portals.put(args[1].toLowerCase(Locale.ROOT), p.getLocation());
                p.sendMessage(ChatColor.GREEN + "Portail " + args[1] + " défini ici.");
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
                p.sendMessage(ChatColor.GREEN + "Hologramme " + name + " créé.");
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
                            p.sendMessage(ChatColor.GREEN + "Pré-génération terminée (" + coords.size() + " chunks).");
                            pregenTask.cancel();
                            pregenTask = null;
                        }
                    }
                }, 1L, 2L);
                p.sendMessage(ChatColor.YELLOW + "Pré-génération lancée (" + coords.size() + " chunks).");
                return true;
            }
            case "mwset" -> {
                if (!isEnabled("worldedit") || !p.isOp() || args.length < 1) return true;
                Material mat = Material.matchMaterial(args[0].toUpperCase(Locale.ROOT));
                if (mat == null || !mat.isBlock()) return true;
                Location b = p.getLocation().getBlock().getLocation();
                List<BlockState> states = new ArrayList<>();
                for (int dx = -2; dx <= 2; dx++) {
                    for (int dy = -1; dy <= 1; dy++) {
                        for (int dz = -2; dz <= 2; dz++) {
                            Block target = b.clone().add(dx, dy, dz).getBlock();
                            states.add(target.getState());
                            target.setType(mat, false);
                        }
                    }
                }
                undoStack.computeIfAbsent(p.getUniqueId(), k -> new ArrayDeque<>()).push(states);
                p.sendMessage(ChatColor.GREEN + "Zone remplie avec " + mat.name() + ".");
                return true;
            }
            case "mwundo" -> {
                if (!isEnabled("worldedit") || !p.isOp()) return true;
                Deque<List<BlockState>> dq = undoStack.get(p.getUniqueId());
                if (dq != null && !dq.isEmpty()) {
                    List<BlockState> batch = dq.pop();
                    for (BlockState st : batch) {
                        st.update(true, false);
                    }
                    p.sendMessage(ChatColor.GREEN + "Undo appliqué (" + batch.size() + " blocs).");
                }
                return true;
            }
            case "lookup" -> {
                if (!isEnabled("audit") || !p.isOp()) return true;
                auditLogs.stream().skip(Math.max(0, auditLogs.size() - 10))
                        .forEach(l -> p.sendMessage(ChatColor.GRAY + l));
                return true;
            }
            default -> {
                return false;
            }
        }
    }

    private ItemStack namedItem(Material mat, String name) {
        ItemStack it = new ItemStack(mat, 1);
        ItemMeta meta = it.getItemMeta();
        if (meta != null) {
            meta.setDisplayName(name);
            it.setItemMeta(meta);
        }
        return it;
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        Player p = e.getPlayer();
        if (isEnabled("auth")) {
            authenticated.remove(p.getUniqueId());
            p.sendMessage(ChatColor.YELLOW + "Utilise /login <mdp> ou /register <mdp> <mdp>.");
        }
        if (isEnabled("essentials") && spawnLoc != null) {
            p.teleport(spawnLoc);
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        Player p = e.getPlayer();
        if (isEnabled("combatlog") && isInCombat(p.getUniqueId())) {
            p.setHealth(0.0);
            Bukkit.broadcastMessage(ChatColor.RED + p.getName() + " s'est déconnecté en combat !");
        }
        authenticated.remove(p.getUniqueId());
        lastAttackMs.remove(p.getUniqueId());
        lastMoveLoc.remove(p.getUniqueId());
        combatUntil.remove(p.getUniqueId());
    }

    @EventHandler
    public void onRespawn(PlayerRespawnEvent e) {
        if (isEnabled("essentials") && spawnLoc != null) {
            e.setRespawnLocation(spawnLoc);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onChat(AsyncPlayerChatEvent e) {
        Player p = e.getPlayer();
        if (isEnabled("auth") && !authenticated.contains(p.getUniqueId())) {
            e.setCancelled(true);
            return;
        }
        if (isEnabled("chat")) {
            String fac = getFactionOf(p.getUniqueId());
            String prefix = "Aucune".equals(fac) ? "" : ChatColor.GOLD + "[" + fac + "] ";
            e.setFormat(prefix + ChatColor.WHITE + "%1$s" + ChatColor.DARK_GRAY + " » " + ChatColor.GRAY + "%2$s");
        }
    }

    @EventHandler
    public void onPreprocess(PlayerCommandPreprocessEvent e) {
        Player p = e.getPlayer();
        if (isEnabled("auth") && !authenticated.contains(p.getUniqueId())) {
            String raw = e.getMessage().toLowerCase(Locale.ROOT);
            if (!raw.startsWith("/login") && !raw.startsWith("/register")) {
                e.setCancelled(true);
            }
        }
        logAudit("CMD " + p.getName() + ": " + e.getMessage());
    }

    @EventHandler
    public void onMove(PlayerMoveEvent e) {
        Player p = e.getPlayer();
        if (isEnabled("auth") && !authenticated.contains(p.getUniqueId()) && e.getFrom().distanceSquared(e.getTo()) > 0.001) {
            e.setTo(e.getFrom());
            return;
        }
        if (isEnabled("portals")) {
            for (Location dest : portals.values()) {
                if (dest.getWorld() != null && p.getWorld().equals(dest.getWorld()) && p.getLocation().distanceSquared(dest) < 4.0) {
                    if (spawnLoc != null) p.teleport(spawnLoc);
                    break;
                }
            }
        }
        if (isEnabled("anticheat")) {
            Location prev = lastMoveLoc.put(p.getUniqueId(), p.getLocation().clone());
            if (prev != null && prev.getWorld() != null && prev.getWorld().equals(p.getWorld()) && !p.isFlying() && !p.isGliding()) {
                double dist = Math.hypot(p.getLocation().getX() - prev.getX(), p.getLocation().getZ() - prev.getZ());
                if (dist > 1.35) {
                    plugin.getLogger().warning("[ANTICHEAT] Déplacement rapide suspect : " + p.getName());
                }
            }
        }
    }

    @EventHandler
    public void onDamage(EntityDamageByEntityEvent e) {
        if (e.getDamager() instanceof Player atk && e.getEntity() instanceof Player vic) {
            if (isEnabled("combatlog")) {
                long exp = System.currentTimeMillis() + 15_000L;
                combatUntil.put(atk.getUniqueId(), exp);
                combatUntil.put(vic.getUniqueId(), exp);
            }
            if (isEnabled("anticheat")) {
                long now = System.currentTimeMillis();
                Long prev = lastAttackMs.put(atk.getUniqueId(), now);
                if (prev != null && (now - prev) < 80L) {
                    plugin.getLogger().warning("[ANTICHEAT] CPS/Attaque rapide suspecte : " + atk.getName());
                }
            }
        }
    }

    @EventHandler
    public void onBreak(BlockBreakEvent e) {
        Player p = e.getPlayer();
        if (isEnabled("regions")) {
            for (RegionData r : regions.values()) {
                if (!r.build && inside(e.getBlock().getLocation(), r.pos1, r.pos2) && !p.isOp()) {
                    e.setCancelled(true);
                    return;
                }
            }
        }
        logAudit("BREAK " + p.getName() + " " + e.getBlock().getType());
    }

    @EventHandler
    public void onPlace(BlockPlaceEvent e) {
        Player p = e.getPlayer();
        if (isEnabled("regions")) {
            for (RegionData r : regions.values()) {
                if (!r.build && inside(e.getBlock().getLocation(), r.pos1, r.pos2) && !p.isOp()) {
                    e.setCancelled(true);
                    return;
                }
            }
        }
        logAudit("PLACE " + p.getName() + " " + e.getBlock().getType());
    }

    private boolean inside(Location loc, Location a, Location b) {
        if (loc.getWorld() == null || a.getWorld() == null || b.getWorld() == null) return false;
        if (!loc.getWorld().equals(a.getWorld()) || !loc.getWorld().equals(b.getWorld())) return false;
        double x = loc.getX(), y = loc.getY(), z = loc.getZ();
        return x >= Math.min(a.getX(), b.getX()) && x <= Math.max(a.getX(), b.getX())
                && y >= Math.min(a.getY(), b.getY()) && y <= Math.max(a.getY(), b.getY())
                && z >= Math.min(a.getZ(), b.getZ()) && z <= Math.max(a.getZ(), b.getZ());
    }

    @EventHandler
    public void onGuiClick(InventoryClickEvent e) {
        if (!(e.getWhoClicked() instanceof Player p)) return;
        String title = e.getView().getTitle();
        if (title.equals(SHOP_GUI)) {
            e.setCancelled(true);
            double bal = getBalance(p.getUniqueId());
            if (e.getRawSlot() == 0 && bal >= 100) {
                balances.put(p.getUniqueId(), bal - 100);
                p.getInventory().addItem(new ItemStack(Material.DIAMOND, 1));
                p.sendMessage(ChatColor.GREEN + "Acheté 1 Diamant.");
            } else if (e.getRawSlot() == 1 && bal >= 50) {
                balances.put(p.getUniqueId(), bal - 50);
                p.getInventory().addItem(new ItemStack(Material.GOLDEN_APPLE, 1));
                p.sendMessage(ChatColor.GREEN + "Acheté 1 Pomme dorée.");
            } else if (e.getRawSlot() == 2 && p.getInventory().contains(Material.COBBLESTONE, 64)) {
                p.getInventory().removeItem(new ItemStack(Material.COBBLESTONE, 64));
                balances.put(p.getUniqueId(), bal + 20);
                p.sendMessage(ChatColor.GREEN + "Vendu 64 Cobblestone (+20$).");
            }
        } else if (title.equals(AH_GUI)) {
            e.setCancelled(true);
            int slot = e.getRawSlot();
            if (slot >= 0 && slot < ahListings.size()) {
                AhListing l = ahListings.get(slot);
                double bal = getBalance(p.getUniqueId());
                if (bal >= l.price) {
                    balances.put(p.getUniqueId(), bal - l.price);
                    balances.put(l.seller, getBalance(l.seller) + l.price);
                    p.getInventory().addItem(l.item.clone());
                    ahListings.remove(slot);
                    p.sendMessage(ChatColor.GREEN + "Achat effectué.");
                    p.closeInventory();
                }
            }
        } else if (title.equals(CRATE_GUI) && e.getRawSlot() == 4) {
            e.setCancelled(true);
            Material[] pool = {Material.DIAMOND, Material.EMERALD, Material.GOLDEN_APPLE, Material.ANCIENT_DEBRIS};
            Material pick = pool[random.nextInt(pool.length)];
            p.getInventory().addItem(new ItemStack(pick, 1));
            p.sendMessage(ChatColor.LIGHT_PURPLE + "Tu as gagné : " + pick.name() + " !");
            p.closeInventory();
        }
    }

    @EventHandler
    public void onInteract(PlayerInteractEvent e) {
        if (isEnabled("auth") && !authenticated.contains(e.getPlayer().getUniqueId())) {
            e.setCancelled(true);
        }
    }
}
