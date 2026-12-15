package fr.minework.agent;

import org.bukkit.BanList;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.Particle;
import org.bukkit.Statistic;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.block.Block;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.SkullMeta;
import org.bukkit.plugin.java.JavaPlugin;

import java.lang.management.ManagementFactory;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.text.SimpleDateFormat;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class MineWorkAgent extends JavaPlugin implements Listener {

    private static final String GUI_PREFIX = ChatColor.DARK_GRAY + "Topluck » " + ChatColor.GOLD;

    private HttpClient httpClient;
    private String endpoint;
    private String actionsEndpoint;
    private String serverName;
    private long startTime;

    private final Map<UUID, Long> blocksBrokenCache = new HashMap<>();
    private final Map<UUID, Long> lastBlocksScanMs = new HashMap<>();

    private final Set<UUID> vanishedPlayers = ConcurrentHashMap.newKeySet();
    private final Map<UUID, Long> mutedUntilMs = new ConcurrentHashMap<>();
    private final Map<UUID, String> muteReasons = new ConcurrentHashMap<>();
    private final Map<UUID, Map<Material, Integer>> oreCounts = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastOreAlertMs = new HashMap<>();
    private final ConcurrentLinkedQueue<ModEvent> pendingModEvents = new ConcurrentLinkedQueue<>();

    private record ModEvent(String type, String by, String target, String duration, String reason, String chatMessage, long ts) {}

    @Override
    public void onEnable() {
        saveDefaultConfig();
        this.endpoint = getConfig().getString("endpoint", "");
        this.serverName = getConfig().getString("server-name", "KronosPVP");
        int interval = Math.max(2, getConfig().getInt("interval-seconds", 5));
        this.startTime = System.currentTimeMillis();

        if (this.endpoint.endsWith("/api/ingest")) {
            this.actionsEndpoint = this.endpoint.substring(0, this.endpoint.length() - "/api/ingest".length()) + "/api/actions";
        } else {
            this.actionsEndpoint = "";
        }

        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .build();

        Bukkit.getPluginManager().registerEvents(this, this);
        Bukkit.getScheduler().runTaskTimer(this, this::pushTelemetry, 40L, interval * 20L);
        Bukkit.getScheduler().runTaskTimer(this, this::pollActions, 50L, 40L);
        getLogger().info("[MODERATION] MineWorkAgent prêt (GUI Topluck + Paillettes + Convocation Discord + Historique).");
    }

    private String formatDate(long millis) {
        if (millis <= 0L) return "Inconnue";
        SimpleDateFormat sdf = new SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.FRANCE);
        return sdf.format(new Date(millis));
    }

    private double getDiamondPercentage(OfflinePlayer target) {
        long totalMined = 0L;
        long diamondMined = 0L;

        Player online = target.getPlayer();
        if (online != null && online.isOnline()) {
            totalMined = getCachedBlocksBroken(online);
            diamondMined = (long) safeStat(online, Statistic.MINE_BLOCK, Material.DIAMOND_ORE)
                    + (long) safeStat(online, Statistic.MINE_BLOCK, Material.DEEPSLATE_DIAMOND_ORE);
        } else {
            for (Material m : Material.values()) {
                if (m.isBlock() && !m.isAir()) {
                    try {
                        totalMined += target.getStatistic(Statistic.MINE_BLOCK, m);
                    } catch (IllegalArgumentException ignored) {}
                }
            }
            try {
                diamondMined += target.getStatistic(Statistic.MINE_BLOCK, Material.DIAMOND_ORE);
            } catch (IllegalArgumentException ignored) {}
            try {
                diamondMined += target.getStatistic(Statistic.MINE_BLOCK, Material.DEEPSLATE_DIAMOND_ORE);
            } catch (IllegalArgumentException ignored) {}
        }

        if (totalMined <= 0L) return 0.0;
        return (diamondMined * 100.0) / totalMined;
    }

    private void openTopluckGui(Player moderator, String targetName) {
        Player onlineTarget = Bukkit.getPlayerExact(targetName);
        OfflinePlayer offlineTarget = onlineTarget != null ? onlineTarget : Bukkit.getOfflinePlayer(targetName);
        String resolvedName = offlineTarget.getName() != null ? offlineTarget.getName() : targetName;

        Inventory gui = Bukkit.createInventory(null, 27, GUI_PREFIX + resolvedName);

        ItemStack filler = new ItemStack(Material.GRAY_STAINED_GLASS_PANE);
        ItemMeta fillerMeta = filler.getItemMeta();
        if (fillerMeta != null) {
            fillerMeta.setDisplayName(" ");
            filler.setItemMeta(fillerMeta);
        }
        for (int i = 0; i < gui.getSize(); i++) {
            gui.setItem(i, filler);
        }

        ItemStack head = new ItemStack(Material.PLAYER_HEAD, 1);
        SkullMeta skullMeta = (SkullMeta) head.getItemMeta();
        if (skullMeta != null) {
            skullMeta.setOwningPlayer(offlineTarget);
            skullMeta.setDisplayName(ChatColor.GOLD + "" + ChatColor.BOLD + resolvedName);
            List<String> lore = new ArrayList<>();
            lore.add(ChatColor.GRAY + "Statut : " + (onlineTarget != null && onlineTarget.isOnline() ? ChatColor.GREEN + "En ligne" : ChatColor.RED + "Hors ligne"));
            lore.add(ChatColor.GRAY + "Première co : " + ChatColor.WHITE + formatDate(offlineTarget.getFirstPlayed()));
            lore.add(ChatColor.GRAY + "Dernière co : " + ChatColor.WHITE + formatDate(offlineTarget.getLastPlayed()));
            skullMeta.setLore(lore);
            head.setItemMeta(skullMeta);
        }
        gui.setItem(11, head);

        double pct = getDiamondPercentage(offlineTarget);
        ItemStack diamondStat = new ItemStack(Material.DIAMOND, 1);
        ItemMeta diaMeta = diamondStat.getItemMeta();
        if (diaMeta != null) {
            diaMeta.setDisplayName(ChatColor.AQUA + "" + ChatColor.BOLD + "Statistiques Diamant");
            List<String> lore = new ArrayList<>();
            lore.add(ChatColor.GRAY + "% minerais de diamant : " + ChatColor.AQUA + String.format(Locale.FRANCE, "%.2f%%", pct));
            if (onlineTarget != null) {
                lore.add(ChatColor.GRAY + "Détail minage : " + ChatColor.YELLOW + buildOreSummary(onlineTarget.getUniqueId()));
            }
            diaMeta.setLore(lore);
            diamondStat.setItemMeta(diaMeta);
        }
        gui.setItem(13, diamondStat);

        ItemStack warnBtn = new ItemStack(Material.BELL, 1);
        ItemMeta warnMeta = warnBtn.getItemMeta();
        if (warnMeta != null) {
            warnMeta.setDisplayName(ChatColor.RED + "" + ChatColor.BOLD + "Avertir / Convoquer Discord");
            List<String> lore = new ArrayList<>();
            lore.add(ChatColor.GRAY + "Clique pour envoyer un avertissement");
            lore.add(ChatColor.GRAY + "avec paillettes et convocation Discord.");
            warnMeta.setLore(lore);
            warnBtn.setItemMeta(warnMeta);
        }
        gui.setItem(15, warnBtn);

        moderator.openInventory(gui);
    }

    private void warnAndSummonPlayer(String targetName, String actor) {
        Player target = Bukkit.getPlayerExact(targetName);
        String msg = "Vous avez été convoqué par un modérateur veuillez vous rendre sur le discord.";

        if (target != null && target.isOnline()) {
            target.sendMessage(ChatColor.RED + "" + ChatColor.BOLD + msg);
            target.sendTitle(ChatColor.RED + "CONVOCATION", ChatColor.YELLOW + "Rendez-vous sur le Discord", 10, 60, 15);
            target.getWorld().spawnParticle(
                    Particle.FIREWORKS_SPARK,
                    target.getLocation().add(0, 1.2, 0),
                    45,
                    0.7,
                    0.9,
                    0.7,
                    0.08
            );
            target.getWorld().spawnParticle(
                    Particle.END_ROD,
                    target.getLocation().add(0, 1.0, 0),
                    25,
                    0.5,
                    0.7,
                    0.5,
                    0.04
            );
        }

        getLogger().info("[MODERATION] [AVERTISSEMENT] Par " + actor + " sur " + targetName + " : " + msg);
        recordModEvent("WARN_DISCORD", actor, targetName, "Convocation", msg, msg);
        pushTelemetry();
    }

    @EventHandler
    public void onInventoryClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) return;
        String title = event.getView().getTitle();
        if (!title.startsWith(GUI_PREFIX)) return;

        event.setCancelled(true);
        if (event.getClickedInventory() == null || !event.getClickedInventory().equals(event.getView().getTopInventory())) {
            return;
        }

        String targetName = ChatColor.stripColor(title.substring(GUI_PREFIX.length())).trim();
        if (event.getRawSlot() == 15) {
            warnAndSummonPlayer(targetName, player.getName());
            player.sendMessage(ChatColor.GREEN + "Avertissement envoyé à " + ChatColor.WHITE + targetName + ChatColor.GREEN + " avec paillettes.");
            player.closeInventory();
        }
    }

    private String formatDurationLabel(int durationMinutes) {
        if (durationMinutes <= 0) {
            return "sanction définitive (ban def)";
        }
        if (durationMinutes >= 1440 && durationMinutes % 1440 == 0) {
            int days = durationMinutes / 1440;
            return days + (days > 1 ? " jours" : " jour");
        }
        if (durationMinutes >= 60 && durationMinutes % 60 == 0) {
            int hours = durationMinutes / 60;
            return hours + (hours > 1 ? " heures" : " heure");
        }
        return durationMinutes + " minutes";
    }

    private void broadcastModChat(String plainText) {
        String colored = ChatColor.translateAlternateColorCodes('&', "&8[&cSanction&8] &f" + plainText);
        Bukkit.broadcastMessage(colored);
        getLogger().info("[MODERATION] " + plainText);
    }

    private void recordModEvent(String type, String by, String target, String duration, String reason, String chatMessage) {
        long now = System.currentTimeMillis();
        String actor = (by == null || by.isBlank()) ? "Console" : by;
        String tgt = (target == null || target.isBlank()) ? "-" : target;
        String dur = duration == null ? "" : duration;
        String rsn = (reason == null || reason.isBlank()) ? "Aucune raison" : reason;
        String msg = (chatMessage == null || chatMessage.isBlank()) ? plainTextFrom(type, actor, tgt, dur, rsn) : chatMessage;

        pendingModEvents.add(new ModEvent(type, actor, tgt, dur, rsn, msg, now));
        while (pendingModEvents.size() > 150) {
            pendingModEvents.poll();
        }
    }

    private String plainTextFrom(String type, String by, String target, String duration, String reason) {
        return switch (type) {
            case "BAN" -> "Joueur " + target + " a été banni pour une durée de " + duration + " par " + by + " pour la raison " + reason;
            case "UNBAN" -> "Joueur " + target + " a été débanni par " + by + " pour la raison " + reason;
            case "KICK" -> "Joueur " + target + " a été expulsé par " + by + " pour la raison " + reason;
            case "MUTE" -> "Joueur " + target + " a été mute pour une durée de " + duration + " par " + by + " pour la raison " + reason;
            case "UNMUTE" -> "Joueur " + target + " a été unmute par " + by + " pour la raison " + reason;
            case "VANISH" -> "Joueur " + target + " est passé en vanish par " + by;
            case "UNVANISH" -> "Joueur " + target + " a quitté le vanish par " + by;
            case "WARN_DISCORD" -> "Vous avez été convoqué par un modérateur veuillez vous rendre sur le discord.";
            case "TOPLUCK" -> "Topluck de " + target + " : " + reason;
            default -> type + " sur " + target + " par " + by + " (" + reason + ")";
        };
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        String cmd = command.getName().toLowerCase(Locale.ROOT);
        String actor = sender.getName();

        if (!sender.isOp() && !sender.hasPermission("minework.mod")) {
            sender.sendMessage(ChatColor.RED + "Vous n'avez pas la permission d'utiliser cette commande.");
            return true;
        }

        switch (cmd) {
            case "ban" -> {
                if (args.length < 1) {
                    sender.sendMessage(ChatColor.YELLOW + "Usage : /ban <joueur> [duréeEnMin|def] [raison...]");
                    return true;
                }
                String target = args[0];
                int durMin = 0;
                int reasonIdx = 1;
                if (args.length >= 2) {
                    if (args[1].equalsIgnoreCase("def") || args[1].equalsIgnoreCase("perm")) {
                        durMin = 0;
                        reasonIdx = 2;
                    } else {
                        try {
                            durMin = Math.max(0, Integer.parseInt(args[1]));
                            reasonIdx = 2;
                        } catch (NumberFormatException ignored) {
                            durMin = 0;
                            reasonIdx = 1;
                        }
                    }
                }
                String reason = args.length > reasonIdx
                        ? String.join(" ", Arrays.copyOfRange(args, reasonIdx, args.length))
                        : "Non respect du règlement";
                executeBan(target, durMin, reason, actor);
                return true;
            }
            case "unban" -> {
                if (args.length < 1) {
                    sender.sendMessage(ChatColor.YELLOW + "Usage : /unban <joueur> [raison...]");
                    return true;
                }
                String reason = args.length > 1 ? String.join(" ", Arrays.copyOfRange(args, 1, args.length)) : "Débannissement";
                executeUnban(args[0], reason, actor);
                return true;
            }
            case "kick" -> {
                if (args.length < 1) {
                    sender.sendMessage(ChatColor.YELLOW + "Usage : /kick <joueur> [raison...]");
                    return true;
                }
                String reason = args.length > 1 ? String.join(" ", Arrays.copyOfRange(args, 1, args.length)) : "Expulsé par la modération";
                executeKick(args[0], reason, actor);
                return true;
            }
            case "mute" -> {
                if (args.length < 1) {
                    sender.sendMessage(ChatColor.YELLOW + "Usage : /mute <joueur> [duréeEnMin|def] [raison...]");
                    return true;
                }
                String target = args[0];
                int durMin = 30;
                int reasonIdx = 1;
                if (args.length >= 2) {
                    if (args[1].equalsIgnoreCase("def") || args[1].equalsIgnoreCase("perm")) {
                        durMin = 0;
                        reasonIdx = 2;
                    } else {
                        try {
                            durMin = Math.max(0, Integer.parseInt(args[1]));
                            reasonIdx = 2;
                        } catch (NumberFormatException ignored) {
                            durMin = 30;
                            reasonIdx = 1;
                        }
                    }
                }
                String reason = args.length > reasonIdx
                        ? String.join(" ", Arrays.copyOfRange(args, reasonIdx, args.length))
                        : "Spam / Provocation";
                executeMute(target, durMin, reason, actor);
                return true;
            }
            case "unmute" -> {
                if (args.length < 1) {
                    sender.sendMessage(ChatColor.YELLOW + "Usage : /unmute <joueur> [raison...]");
                    return true;
                }
                String reason = args.length > 1 ? String.join(" ", Arrays.copyOfRange(args, 1, args.length)) : "Fin du mute";
                executeUnmute(args[0], reason, actor);
                return true;
            }
            case "vanish" -> {
                String targetName = args.length >= 1 ? args[0] : sender.getName();
                Player target = Bukkit.getPlayerExact(targetName);
                if (target == null || !target.isOnline()) {
                    sender.sendMessage(ChatColor.RED + "Joueur introuvable ou hors ligne.");
                    return true;
                }
                boolean enable = !vanishedPlayers.contains(target.getUniqueId());
                executeVanish(target, enable, actor);
                return true;
            }
            case "topluck" -> {
                if (!(sender instanceof Player modPlayer)) {
                    sender.sendMessage(ChatColor.RED + "Commande réservée aux joueurs pour ouvrir l'interface.");
                    return true;
                }
                if (args.length < 1) {
                    modPlayer.sendMessage(ChatColor.YELLOW + "Usage : /topluck <joueur>");
                    return true;
                }
                openTopluckGui(modPlayer, args[0]);
                return true;
            }
            default -> {
                return false;
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlayerCommandPreprocess(PlayerCommandPreprocessEvent event) {
        String raw = event.getMessage().trim();
        if (raw.length() < 2) return;
        String[] parts = raw.substring(1).split("\\s+");
        String baseCmd = parts[0].toLowerCase(Locale.ROOT);
        if (baseCmd.contains(":")) {
            baseCmd = baseCmd.substring(baseCmd.indexOf(':') + 1);
        }

        if (List.of("ban", "unban", "kick", "mute", "unmute", "vanish", "v").contains(baseCmd)) {
            String target = parts.length >= 2 ? parts[1] : event.getPlayer().getName();
            String reason = parts.length >= 3 ? String.join(" ", Arrays.copyOfRange(parts, 2, parts.length)) : raw;
            recordModEvent(baseCmd.toUpperCase(Locale.ROOT), event.getPlayer().getName(), target, "", reason, raw);
        }
    }

    private void executeBan(String targetName, int durationMin, String reason, String actor) {
        Date expires = durationMin > 0 ? new Date(System.currentTimeMillis() + durationMin * 60_000L) : null;
        Bukkit.getBanList(BanList.Type.NAME).addBan(targetName, reason, expires, actor);
        String durLabel = formatDurationLabel(durationMin);

        Player onlineTarget = Bukkit.getPlayerExact(targetName);
        if (onlineTarget != null && onlineTarget.isOnline()) {
            onlineTarget.kickPlayer(ChatColor.RED + "Vous avez été banni\n"
                    + ChatColor.GRAY + "Durée : " + ChatColor.WHITE + durLabel + "\n"
                    + ChatColor.GRAY + "Par : " + ChatColor.WHITE + actor + "\n"
                    + ChatColor.GRAY + "Raison : " + ChatColor.WHITE + reason);
        }

        String chatLine = "Joueur " + targetName + " a été banni pour une durée de " + durLabel + " par " + actor + " pour la raison " + reason;
        broadcastModChat(chatLine);
        recordModEvent("BAN", actor, targetName, durLabel, reason, chatLine);
        pushTelemetry();
    }

    private void executeUnban(String targetName, String reason, String actor) {
        Bukkit.getBanList(BanList.Type.NAME).pardon(targetName);
        String chatLine = "Joueur " + targetName + " a été débanni par " + actor + " pour la raison " + reason;
        broadcastModChat(chatLine);
        recordModEvent("UNBAN", actor, targetName, "-", reason, chatLine);
        pushTelemetry();
    }

    private void executeKick(String targetName, String reason, String actor) {
        Player onlineTarget = Bukkit.getPlayerExact(targetName);
        if (onlineTarget != null && onlineTarget.isOnline()) {
            onlineTarget.kickPlayer(ChatColor.RED + "Vous avez été expulsé\n"
                    + ChatColor.GRAY + "Par : " + ChatColor.WHITE + actor + "\n"
                    + ChatColor.GRAY + "Raison : " + ChatColor.WHITE + reason);
        }
        String chatLine = "Joueur " + targetName + " a été expulsé par " + actor + " pour la raison " + reason;
        broadcastModChat(chatLine);
        recordModEvent("KICK", actor, targetName, "Instantané", reason, chatLine);
        pushTelemetry();
    }

    private void executeMute(String targetName, int durationMin, String reason, String actor) {
        String durLabel = formatDurationLabel(durationMin);
        Player target = Bukkit.getPlayerExact(targetName);
        if (target != null) {
            long until = durationMin > 0 ? System.currentTimeMillis() + durationMin * 60_000L : 0L;
            mutedUntilMs.put(target.getUniqueId(), until);
            muteReasons.put(target.getUniqueId(), reason);
            target.sendMessage(ChatColor.RED + "Vous avez été mute (" + durLabel + ") par " + actor + " pour la raison : " + reason);
        }
        String chatLine = "Joueur " + targetName + " a été mute pour une durée de " + durLabel + " par " + actor + " pour la raison " + reason;
        broadcastModChat(chatLine);
        recordModEvent("MUTE", actor, targetName, durLabel, reason, chatLine);
        pushTelemetry();
    }

    private void executeUnmute(String targetName, String reason, String actor) {
        Player target = Bukkit.getPlayerExact(targetName);
        if (target != null) {
            mutedUntilMs.remove(target.getUniqueId());
            muteReasons.remove(target.getUniqueId());
            target.sendMessage(ChatColor.GREEN + "Vous n'êtes plus mute.");
        }
        String chatLine = "Joueur " + targetName + " a été unmute par " + actor + " pour la raison " + reason;
        broadcastModChat(chatLine);
        recordModEvent("UNMUTE", actor, targetName, "-", reason, chatLine);
        pushTelemetry();
    }

    private void executeVanish(Player target, boolean enable, String actor) {
        if (enable) {
            vanishedPlayers.add(target.getUniqueId());
            for (Player other : Bukkit.getOnlinePlayers()) {
                if (!other.getUniqueId().equals(target.getUniqueId()) && !other.isOp()) {
                    other.hidePlayer(this, target);
                }
            }
            target.sendMessage(ChatColor.AQUA + "Vanish activé.");
            String chatLine = "Joueur " + target.getName() + " est passé en vanish par " + actor;
            broadcastModChat(chatLine);
            recordModEvent("VANISH", actor, target.getName(), "Actif", "Vanish", chatLine);
        } else {
            vanishedPlayers.remove(target.getUniqueId());
            for (Player other : Bukkit.getOnlinePlayers()) {
                other.showPlayer(this, target);
            }
            target.sendMessage(ChatColor.AQUA + "Vanish désactivé.");
            String chatLine = "Joueur " + target.getName() + " a quitté le vanish par " + actor;
            broadcastModChat(chatLine);
            recordModEvent("UNVANISH", actor, target.getName(), "Inactif", "Unvanish", chatLine);
        }
        pushTelemetry();
    }

    private boolean isValuableOre(Material m) {
        return m == Material.DIAMOND_ORE || m == Material.DEEPSLATE_DIAMOND_ORE
                || m == Material.ANCIENT_DEBRIS
                || m == Material.EMERALD_ORE || m == Material.DEEPSLATE_EMERALD_ORE
                || m == Material.GOLD_ORE || m == Material.DEEPSLATE_GOLD_ORE;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockBreak(BlockBreakEvent event) {
        Block b = event.getBlock();
        Material type = b.getType();
        if (!isValuableOre(type)) return;

        Player p = event.getPlayer();
        Map<Material, Integer> map = oreCounts.computeIfAbsent(p.getUniqueId(), k -> new ConcurrentHashMap<>());
        int count = map.merge(type, 1, Integer::sum);

        long now = System.currentTimeMillis();
        long last = lastOreAlertMs.getOrDefault(p.getUniqueId(), 0L);
        if (now - last >= 15_000L) {
            lastOreAlertMs.put(p.getUniqueId(), now);
            String coords = b.getX() + ", " + b.getY() + ", " + b.getZ();
            String detail = type.name() + " x" + count + " (" + coords + ")";
            getLogger().info("[MODERATION] [TOPLUCK] " + p.getName() + " -> " + detail);
            recordModEvent("TOPLUCK", "AntiCheat", p.getName(), "Minerai", detail, "Topluck de " + p.getName() + " : " + detail);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPlayerChat(AsyncPlayerChatEvent event) {
        Player p = event.getPlayer();
        Long exp = mutedUntilMs.get(p.getUniqueId());
        if (exp == null) return;

        long now = System.currentTimeMillis();
        if (exp > 0 && now >= exp) {
            mutedUntilMs.remove(p.getUniqueId());
            muteReasons.remove(p.getUniqueId());
            return;
        }

        event.setCancelled(true);
        String reason = muteReasons.getOrDefault(p.getUniqueId(), "Sanction active");
        String remText = exp == 0L ? "sanction définitive (ban def)" : Math.max(1L, (exp - now) / 60_000L) + " minutes";
        p.sendMessage(ChatColor.RED + "Vous êtes mute (" + remText + ") pour la raison " + reason);
    }

    @EventHandler
    public void onPlayerJoin(PlayerJoinEvent event) {
        Player joining = event.getPlayer();
        for (UUID vanishedId : vanishedPlayers) {
            Player vPlayer = Bukkit.getPlayer(vanishedId);
            if (vPlayer != null && vPlayer.isOnline() && !joining.isOp()) {
                joining.hidePlayer(this, vPlayer);
            }
        }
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

    private int safeStat(Player p, Statistic stat) {
        try {
            return p.getStatistic(stat);
        } catch (Exception ignored) {
            return 0;
        }
    }

    private int safeStat(Player p, Statistic stat, Material mat) {
        try {
            return p.getStatistic(stat, mat);
        } catch (Exception ignored) {
            return 0;
        }
    }

    private String serializeItem(int slot, ItemStack item) {
        if (item == null || item.getType().isAir() || item.getAmount() <= 0) {
            return String.format(Locale.US, "{\"slot\":%d,\"empty\":true}", slot);
        }
        String mat = item.getType().name();
        int amt = item.getAmount();
        String name = "";
        List<String> enchList = new ArrayList<>();
        if (item.hasItemMeta() && item.getItemMeta() != null) {
            var meta = item.getItemMeta();
            if (meta.hasDisplayName()) {
                name = meta.getDisplayName().replaceAll("§.", "");
            }
            meta.getEnchants().forEach((ench, lvl) ->
                enchList.add("\"" + escape(ench.getKey().getKey()) + ":" + lvl + "\"")
            );
        }
        return String.format(
            Locale.US,
            "{\"slot\":%d,\"empty\":false,\"material\":\"%s\",\"amount\":%d,\"name\":\"%s\",\"enchants\":[%s]}",
            slot, escape(mat), amt, escape(name), String.join(",", enchList)
        );
    }

    private String serializeInventory(Inventory inv, int size) {
        List<String> slots = new ArrayList<>();
        for (int i = 0; i < size; i++) {
            slots.add(serializeItem(i, inv.getItem(i)));
        }
        return "[" + String.join(",", slots) + "]";
    }

    private void pollActions() {
        if (actionsEndpoint == null || actionsEndpoint.isEmpty() || actionsEndpoint.contains("TON-RELAIS")) {
            return;
        }
        try {
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(actionsEndpoint))
                    .timeout(Duration.ofSeconds(4))
                    .GET()
                    .build();

            httpClient.sendAsync(req, HttpResponse.BodyHandlers.ofString())
                    .thenAccept(res -> {
                        if (res.statusCode() == 200 && res.body() != null && res.body().contains("\"player\"")) {
                            parseAndApplyActions(res.body());
                        }
                    });
        } catch (Exception ignored) {}
    }

    private void parseAndApplyActions(String json) {
        Pattern objPat = Pattern.compile("\\{[^{}]*\"player\"[^{}]*\\}");
        Matcher m = objPat.matcher(json);
        while (m.find()) {
            String obj = m.group();
            String player = extractJsonStr(obj, "player");
            String container = extractJsonStr(obj, "container");
            String action = extractJsonStr(obj, "action");
            String material = extractJsonStr(obj, "material");
            String reason = extractJsonStr(obj, "reason");
            String by = extractJsonStr(obj, "by");
            int slot = extractJsonInt(obj, "slot", -1);
            int amount = extractJsonInt(obj, "amount", 1);
            int durationMin = extractJsonInt(obj, "durationMinutes", 60);

            if (!player.isEmpty() && !action.isEmpty()) {
                applyAction(player, container, action, slot, material, amount, reason, durationMin, by);
            }
        }
    }

    private String extractJsonStr(String obj, String key) {
        Matcher m = Pattern.compile("\"" + key + "\"\\s*:\\s*\"([^\"]*)\"").matcher(obj);
        return m.find() ? m.group(1) : "";
    }

    private int extractJsonInt(String obj, String key, int def) {
        Matcher m = Pattern.compile("\"" + key + "\"\\s*:\\s*(-?\\d+)").matcher(obj);
        if (m.find()) {
            try { return Integer.parseInt(m.group(1)); } catch (NumberFormatException ignored) {}
        }
        return def;
    }

    public void applyAction(String playerName, String container, String action, int slot, String materialName, int amount, String reason, int durationMin, String by) {
        Bukkit.getScheduler().runTask(this, () -> {
            String act = action.toUpperCase(Locale.ROOT);
            String actor = (by == null || by.isBlank()) ? "Panel" : by;
            String rsn = (reason == null || reason.isBlank()) ? "Sanction modération" : reason;

            switch (act) {
                case "KICK" -> { executeKick(playerName, rsn, actor); return; }
                case "BAN" -> { executeBan(playerName, durationMin, rsn, actor); return; }
                case "UNBAN" -> { executeUnban(playerName, rsn, actor); return; }
                case "MUTE" -> { executeMute(playerName, durationMin, rsn, actor); return; }
                case "UNMUTE" -> { executeUnmute(playerName, rsn, actor); return; }
                case "WARN_DISCORD" -> { warnAndSummonPlayer(playerName, actor); return; }
                case "VANISH", "UNVANISH" -> {
                    Player target = Bukkit.getPlayerExact(playerName);
                    if (target != null && target.isOnline()) {
                        executeVanish(target, "VANISH".equals(act), actor);
                    }
                    return;
                }
                case "TOPLUCK" -> {
                    Player target = Bukkit.getPlayerExact(playerName);
                    String summary = target != null ? buildOreSummary(target.getUniqueId()) : "Hors ligne";
                    recordModEvent("TOPLUCK", actor, playerName, "Minerais", summary, "Topluck de " + playerName + " : " + summary);
                    pushTelemetry();
                    return;
                }
                default -> {}
            }

            Player target = Bukkit.getPlayerExact(playerName);
            if (target == null || !target.isOnline()) return;

            Inventory inv = "ENDER_CHEST".equalsIgnoreCase(container)
                    ? target.getEnderChest()
                    : target.getInventory();

            int maxSize = inv.getSize();
            Material mat = materialName != null ? Material.matchMaterial(materialName.toUpperCase(Locale.ROOT)) : null;

            switch (act) {
                case "REMOVE" -> {
                    if (slot >= 0 && slot < maxSize) {
                        inv.setItem(slot, null);
                        recordModEvent("INV_REMOVE", actor, target.getName(), container + " #" + slot, rsn, "");
                    }
                }
                case "SET_AMOUNT" -> {
                    if (slot >= 0 && slot < maxSize) {
                        ItemStack cur = inv.getItem(slot);
                        if (cur != null && !cur.getType().isAir()) {
                            int clamped = Math.max(1, Math.min(cur.getMaxStackSize(), amount));
                            cur.setAmount(clamped);
                            recordModEvent("INV_QTY", actor, target.getName(), container + " #" + slot + " x" + clamped, rsn, "");
                        }
                    }
                }
                case "ADD" -> {
                    if (mat != null && mat.isItem() && !mat.isAir()) {
                        int qty = Math.max(1, Math.min(mat.getMaxStackSize(), amount));
                        ItemStack stack = new ItemStack(mat, qty);
                        if (slot >= 0 && slot < maxSize) {
                            inv.setItem(slot, stack);
                        } else {
                            inv.addItem(stack);
                        }
                        recordModEvent("INV_ADD", actor, target.getName(), container + " + " + mat.name() + " x" + qty, rsn, "");
                    }
                }
                case "CLEAR_ALL" -> {
                    inv.clear();
                    recordModEvent("INV_CLEAR", actor, target.getName(), container, rsn, "");
                }
                default -> {}
            }
            target.updateInventory();
            pushTelemetry();
        });
    }

    private String buildOreSummary(UUID uuid) {
        Map<Material, Integer> m = oreCounts.get(uuid);
        if (m == null || m.isEmpty()) return "Aucun minerai précieux miné";
        List<String> parts = new ArrayList<>();
        m.forEach((mat, cnt) -> parts.add(mat.name() + ": " + cnt));
        return String.join(" | ", parts);
    }

    private void pushTelemetry() {
        if (endpoint == null || endpoint.isEmpty() || endpoint.contains("TON-RELAIS")) {
            return;
        }

        try {
            double[] tpsArr = Bukkit.getTPS();
            double tps1m = Math.min(20.0, tpsArr[0]);
            double tps5m = tpsArr.length > 1 ? Math.min(20.0, tpsArr[1]) : tps1m;
            double tps15m = tpsArr.length > 2 ? Math.min(20.0, tpsArr[2]) : tps1m;
            double mspt = Bukkit.getAverageTickTime();

            Runtime rt = Runtime.getRuntime();
            long ramUsedMb = (rt.totalMemory() - rt.freeMemory()) / (1024 * 1024);
            long ramTotalMb = rt.totalMemory() / (1024 * 1024);
            long ramMaxMb = rt.maxMemory() / (1024 * 1024);
            long ramFreeMb = Math.max(0L, ramMaxMb - ramUsedMb);
            int processors = rt.availableProcessors();
            int activeThreads = Thread.activeCount();
            double loadAvg = ManagementFactory.getOperatingSystemMXBean().getSystemLoadAverage();
            if (loadAvg < 0) loadAvg = 0.0;

            int pluginCount = Bukkit.getPluginManager().getPlugins().length;
            int viewDist = Bukkit.getViewDistance();
            int simDist = Bukkit.getSimulationDistance();
            boolean onlineMode = Bukkit.getOnlineMode();
            boolean whitelist = Bukkit.hasWhitelist();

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
                String weather = w.isThundering() ? "ORAGE" : (w.hasStorm() ? "PLUIE" : "CLAIR");

                totalEntities += wEntities.size();
                totalLiving += wLiving;
                loadedChunks += wChunks;

                worldsJson.add(String.format(
                    Locale.US,
                    "{\"name\":\"%s\",\"environment\":\"%s\",\"chunks\":%d,\"entities\":%d,\"livingEntities\":%d,\"players\":%d,\"time\":%d,\"weather\":\"%s\",\"pvp\":%b,\"difficulty\":\"%s\"}",
                    escape(w.getName()), escape(w.getEnvironment().name()),
                    wChunks, wEntities.size(), wLiving, wPlayers,
                    w.getTime(), escape(weather), w.getPVP(), escape(w.getDifficulty().name())
                ));
            }

            List<String> playersJson = new ArrayList<>();
            long serverTotalBlocksBroken = 0;

            for (Player p : Bukkit.getOnlinePlayers()) {
                int ping = p.getPing();
                int playerKills = safeStat(p, Statistic.PLAYER_KILLS);
                int mobKills = safeStat(p, Statistic.MOB_KILLS);
                int deaths = safeStat(p, Statistic.DEATHS);
                long playMinutes = safeStat(p, Statistic.PLAY_ONE_MINUTE) / 1200L;
                long timeSinceDeathMin = safeStat(p, Statistic.TIME_SINCE_DEATH) / 1200L;
                long timeSinceRestMin = safeStat(p, Statistic.TIME_SINCE_REST) / 1200L;
                long blocksBroken = getCachedBlocksBroken(p);
                serverTotalBlocksBroken += blocksBroken;

                double walkKm = safeStat(p, Statistic.WALK_ONE_CM) / 100000.0;
                double swimKm = safeStat(p, Statistic.SWIM_ONE_CM) / 100000.0;
                double flyKm = safeStat(p, Statistic.FLY_ONE_CM) / 100000.0;
                double elytraKm = safeStat(p, Statistic.AVIATE_ONE_CM) / 100000.0;
                double boatKm = safeStat(p, Statistic.BOAT_ONE_CM) / 100000.0;
                double horseKm = safeStat(p, Statistic.HORSE_ONE_CM) / 100000.0;
                double totalDistKm = walkKm + swimKm + flyKm + elytraKm + boatKm + horseKm;

                int jumps = safeStat(p, Statistic.JUMP);
                int fishCaught = safeStat(p, Statistic.FISH_CAUGHT);
                int animalsBred = safeStat(p, Statistic.ANIMALS_BRED);
                int chestsOpened = safeStat(p, Statistic.CHEST_OPENED);
                int barrelsOpened = safeStat(p, Statistic.BARREL_OPENED);
                int enderChestsOpened = safeStat(p, Statistic.ENDERCHEST_OPENED);
                int damageDealt = Math.round(safeStat(p, Statistic.DAMAGE_DEALT) / 10.0f);
                int damageTaken = Math.round(safeStat(p, Statistic.DAMAGE_TAKEN) / 10.0f);

                String world = p.getWorld().getName();
                int x = p.getLocation().getBlockX();
                int y = p.getLocation().getBlockY();
                int z = p.getLocation().getBlockZ();

                double health = p.getHealth();
                AttributeInstance maxHealthAttr = p.getAttribute(Attribute.GENERIC_MAX_HEALTH);
                double maxHealth = maxHealthAttr != null ? maxHealthAttr.getValue() : 20.0;
                double absorption = p.getAbsorptionAmount();

                int food = p.getFoodLevel();
                float saturation = p.getSaturation();
                float exhaustion = p.getExhaustion();
                int xpLevel = p.getLevel();
                int xpPct = Math.round(p.getExp() * 100f);
                int totalXp = p.getTotalExperience();
                int airSec = Math.max(0, p.getRemainingAir() / 20);
                boolean onFire = p.getFireTicks() > 0;

                String gamemode = p.getGameMode().name();
                boolean isOp = p.isOp();
                boolean isFlying = p.isFlying();
                boolean isSneaking = p.isSneaking();
                boolean isSprinting = p.isSprinting();
                boolean isSwimming = p.isSwimming();
                boolean isGliding = p.isGliding();
                boolean isSleeping = p.isSleeping();
                boolean isInvisible = p.isInvisible();
                boolean isVanished = vanishedPlayers.contains(p.getUniqueId());
                Long muteExp = mutedUntilMs.get(p.getUniqueId());
                boolean isMuted = muteExp != null && (muteExp == 0L || muteExp > System.currentTimeMillis());
                String vehicle = p.isInsideVehicle() && p.getVehicle() != null ? p.getVehicle().getType().name() : "AUCUN";

                String ip = (p.getAddress() != null && p.getAddress().getAddress() != null)
                        ? p.getAddress().getAddress().getHostAddress()
                        : "Inconnue";
                String itemInHand = p.getInventory().getItemInMainHand().getType().name();
                String itemOffHand = p.getInventory().getItemInOffHand().getType().name();

                String invJson = serializeInventory(p.getInventory(), 41);
                String ecJson = serializeInventory(p.getEnderChest(), 27);
                String oreSummary = escape(buildOreSummary(p.getUniqueId()));

                playersJson.add(String.format(
                    Locale.US,
                    "{\"name\":\"%s\",\"uuid\":\"%s\",\"online\":true,\"ping\":%d,\"world\":\"%s\",\"coords\":\"%d, %d, %d\",\"health\":%.1f,\"maxHealth\":%.1f,\"absorption\":%.1f,\"food\":%d,\"saturation\":%.1f,\"exhaustion\":%.2f,\"xpLevel\":%d,\"xpPct\":%d,\"totalXp\":%d,\"airSec\":%d,\"onFire\":%b,\"gamemode\":\"%s\",\"op\":%b,\"flying\":%b,\"sneaking\":%b,\"sprinting\":%b,\"swimming\":%b,\"gliding\":%b,\"sleeping\":%b,\"invisible\":%b,\"vanished\":%b,\"muted\":%b,\"topluckSummary\":\"%s\",\"vehicle\":\"%s\",\"ip\":\"%s\",\"hand\":\"%s\",\"offhand\":\"%s\",\"playerKills\":%d,\"mobKills\":%d,\"deaths\":%d,\"playtimeMinutes\":%d,\"timeSinceDeathMin\":%d,\"timeSinceRestMin\":%d,\"blocksBroken\":%d,\"walkKm\":%.2f,\"swimKm\":%.2f,\"flyKm\":%.2f,\"elytraKm\":%.2f,\"boatKm\":%.2f,\"horseKm\":%.2f,\"totalDistKm\":%.2f,\"jumps\":%d,\"fishCaught\":%d,\"animalsBred\":%d,\"chestsOpened\":%d,\"barrelsOpened\":%d,\"enderChestsOpened\":%d,\"damageDealt\":%d,\"damageTaken\":%d,\"inventory\":%s,\"enderChest\":%s}",
                    escape(p.getName()), p.getUniqueId(), ping, escape(world), x, y, z,
                    health, maxHealth, absorption, food, saturation, exhaustion,
                    xpLevel, xpPct, totalXp, airSec, onFire,
                    escape(gamemode), isOp, isFlying, isSneaking, isSprinting, isSwimming, isGliding, isSleeping, isInvisible, isVanished, isMuted, oreSummary, escape(vehicle),
                    escape(ip), escape(itemInHand), escape(itemOffHand),
                    playerKills, mobKills, deaths, playMinutes, timeSinceDeathMin, timeSinceRestMin,
                    blocksBroken, walkKm, swimKm, flyKm, elytraKm, boatKm, horseKm, totalDistKm,
                    jumps, fishCaught, animalsBred, chestsOpened, barrelsOpened, enderChestsOpened,
                    damageDealt, damageTaken, invJson, ecJson
                ));
            }

            List<String> modEvJson = new ArrayList<>();
            ModEvent ev;
            while ((ev = pendingModEvents.poll()) != null) {
                modEvJson.add(String.format(
                    Locale.US,
                    "{\"type\":\"%s\",\"by\":\"%s\",\"target\":\"%s\",\"duration\":\"%s\",\"reason\":\"%s\",\"chatMessage\":\"%s\",\"ts\":%d}",
                    escape(ev.type()), escape(ev.by()), escape(ev.target()), escape(ev.duration()), escape(ev.reason()), escape(ev.chatMessage()), ev.ts()
                ));
            }

            long uptimeSeconds = (System.currentTimeMillis() - startTime) / 1000L;

            String json = String.format(
                Locale.US,
                "{\"serverName\":\"%s\",\"version\":\"%s\",\"tps\":%.2f,\"tps5m\":%.2f,\"tps15m\":%.2f,\"mspt\":%.2f,\"ramUsedMb\":%d,\"ramTotalMb\":%d,\"ramMaxMb\":%d,\"ramFreeMb\":%d,\"processors\":%d,\"activeThreads\":%d,\"loadAvg\":%.2f,\"pluginCount\":%d,\"viewDist\":%d,\"simDist\":%d,\"onlineMode\":%b,\"whitelist\":%b,\"onlinePlayers\":%d,\"maxPlayers\":%d,\"entities\":%d,\"livingEntities\":%d,\"chunks\":%d,\"totalBlocksBroken\":%d,\"uptimeSeconds\":%d,\"worlds\":[%s],\"players\":[%s],\"moderationEvents\":[%s]}",
                escape(serverName), escape(Bukkit.getBukkitVersion()),
                tps1m, tps5m, tps15m, mspt,
                ramUsedMb, ramTotalMb, ramMaxMb, ramFreeMb,
                processors, activeThreads, loadAvg, pluginCount, viewDist, simDist, onlineMode, whitelist,
                Bukkit.getOnlinePlayers().size(), Bukkit.getMaxPlayers(),
                totalEntities, totalLiving, loadedChunks, serverTotalBlocksBroken, uptimeSeconds,
                String.join(",", worldsJson),
                String.join(",", playersJson),
                String.join(",", modEvJson)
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
