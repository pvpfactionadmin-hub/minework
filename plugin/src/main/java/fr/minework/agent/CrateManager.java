package fr.minework.agent;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Color;
import org.bukkit.FireworkEffect;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.Registry;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Firework;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.FireworkMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Transformation;
import org.joml.AxisAngle4f;
import org.joml.Vector3f;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public class CrateManager implements Listener {

    private static final String PREVIEW_PREFIX = ChatColor.DARK_GRAY + "Apercu : ";
    private static final String ROLL_PREFIX = ChatColor.DARK_GRAY + "Ouverture : ";

    private final MineWorkAgent plugin;
    private final File cratesFile;
    private FileConfiguration cratesCfg;
    private final Random random = new Random();

    public record CrateReward(
            String id,
            Material material,
            int amount,
            String displayName,
            double chance,
            String rarity,
            boolean broadcast,
            int customModelData,
            List<String> commands,
            ItemStack customItem
    ) {
        public ItemStack toDisplayItem(double totalChance) {
            ItemStack base = customItem != null ? customItem.clone() : new ItemStack(material, Math.max(1, amount));
            ItemMeta meta = base.getItemMeta();
            if (meta != null) {
                if (displayName != null && !displayName.isBlank()) {
                    meta.setDisplayName(color(displayName));
                }
                if (customModelData > 0) {
                    meta.setCustomModelData(customModelData);
                }
                double pct = totalChance > 0 ? (chance / totalChance) * 100.0 : chance;
                List<String> lore = new ArrayList<>();
                lore.add(ChatColor.GRAY + "Rarete : " + rarityColor(rarity) + rarity);
                lore.add(ChatColor.GRAY + "Chance : " + ChatColor.GOLD + String.format(Locale.US, "%.2f%%", pct) + ChatColor.DARK_GRAY + " (poids " + chance + ")");
                lore.add(ChatColor.GRAY + "Quantite : " + ChatColor.WHITE + base.getAmount());
                if (!commands.isEmpty()) {
                    lore.add(ChatColor.AQUA + "+ " + commands.size() + " commande(s) bonus");
                }
                meta.setLore(lore);
                base.setItemMeta(meta);
            }
            return base;
        }

        public ItemStack toAwardItem() {
            ItemStack base = customItem != null ? customItem.clone() : new ItemStack(material, Math.max(1, amount));
            if (customItem == null) {
                ItemMeta meta = base.getItemMeta();
                if (meta != null) {
                    if (displayName != null && !displayName.isBlank()) {
                        meta.setDisplayName(color(displayName));
                    }
                    if (customModelData > 0) {
                        meta.setCustomModelData(customModelData);
                    }
                    base.setItemMeta(meta);
                }
            }
            return base;
        }
    }

    public static class CrateDefinition {
        public final String id;
        public final String displayName;
        public final Material blockMaterial;
        public final Material keyMaterial;
        public final String keyName;
        public final int keyCustomModelData;
        public final List<CrateReward> rewards = new ArrayList<>();
        public final List<Location> blocks = new ArrayList<>();

        public CrateDefinition(
                String id,
                String displayName,
                Material blockMaterial,
                Material keyMaterial,
                String keyName,
                int keyCustomModelData
        ) {
            this.id = id;
            this.displayName = displayName;
            this.blockMaterial = blockMaterial;
            this.keyMaterial = keyMaterial;
            this.keyName = keyName;
            this.keyCustomModelData = keyCustomModelData;
        }

        public double totalChance() {
            double sum = 0.0;
            for (CrateReward r : rewards) {
                if (r.chance() > 0) sum += r.chance();
            }
            return sum;
        }
    }

    private record CrateVisualEntities(String crateId, Location blockLoc, List<Entity> entities) {}

    private final Map<String, CrateDefinition> crates = new LinkedHashMap<>();
    private final Map<String, String> blockIndex = new ConcurrentHashMap<>();
    private final Map<String, CrateVisualEntities> visualsByBlock = new ConcurrentHashMap<>();
    private final Set<UUID> activeSpinners = ConcurrentHashMap.newKeySet();
    private final Map<UUID, BukkitTask> spinnerTasks = new ConcurrentHashMap<>();
    private BukkitTask ambientTask;
    private float spinAngle = 0f;

    public CrateManager(MineWorkAgent plugin) {
        this.plugin = plugin;
        this.cratesFile = new File(plugin.getDataFolder(), "crates.yml");
        reloadCrates();
        startAmbientLoop();
    }

    public void reloadCrates() {
        clearVisuals();
        crates.clear();
        blockIndex.clear();

        if (!cratesFile.exists()) {
            try {
                if (!plugin.getDataFolder().exists()) {
                    plugin.getDataFolder().mkdirs();
                }
                cratesFile.createNewFile();
                writeDefaultConfig();
            } catch (IOException e) {
                plugin.getLogger().warning("Impossible de creer crates.yml : " + e.getMessage());
            }
        }

        cratesCfg = YamlConfiguration.loadConfiguration(cratesFile);
        ConfigurationSection cratesSec = cratesCfg.getConfigurationSection("crates");
        if (cratesSec == null) {
            writeDefaultConfig();
            cratesCfg = YamlConfiguration.loadConfiguration(cratesFile);
            cratesSec = cratesCfg.getConfigurationSection("crates");
        }

        if (cratesSec != null) {
            for (String key : cratesSec.getKeys(false)) {
                ConfigurationSection cSec = cratesSec.getConfigurationSection(key);
                if (cSec == null) continue;

                String id = key.toLowerCase(Locale.ROOT);
                String name = cSec.getString("name", "&6" + id);
                Material bMat = matchMaterial(cSec.getString("block"), Material.CHEST);
                Material kMat = matchMaterial(cSec.getString("key-material"), Material.TRIPWIRE_HOOK);
                String kName = cSec.getString("key-name", "&eCle " + id);
                int kCmd = cSec.getInt("key-custom-model-data", 0);

                CrateDefinition def = new CrateDefinition(id, name, bMat, kMat, kName, kCmd);

                var rewardList = cSec.getMapList("rewards");
                int idx = 1;
                for (var rMap : rewardList) {
                    String rId = rMap.get("id") != null ? String.valueOf(rMap.get("id")) : "item_" + idx;
                    Material mat = matchMaterial(rMap.get("material") != null ? String.valueOf(rMap.get("material")) : null, Material.DIAMOND);
                    int amt = rMap.get("amount") instanceof Number n ? Math.max(1, n.intValue()) : 1;
                    String rName = rMap.get("name") != null ? String.valueOf(rMap.get("name")) : "";
                    double chance = rMap.get("chance") instanceof Number n ? Math.max(0.001, n.doubleValue()) : 10.0;
                    String rarity = rMap.get("rarity") != null ? String.valueOf(rMap.get("rarity")) : "Commun";
                    boolean bcast = rMap.get("broadcast") instanceof Boolean b && b;
                    int cmdModel = rMap.get("custom-model-data") instanceof Number n ? Math.max(0, n.intValue()) : 0;

                    List<String> cmds = new ArrayList<>();
                    if (rMap.get("commands") instanceof List<?> rawCmds) {
                        for (Object o : rawCmds) {
                            if (o != null) cmds.add(String.valueOf(o));
                        }
                    }

                    ItemStack customItem = null;
                    if (rMap.get("item-stack") instanceof ItemStack is) {
                        customItem = is.clone();
                    }
                    def.rewards.add(new CrateReward(rId, mat, amt, rName, chance, rarity, bcast, cmdModel, cmds, customItem));
                    idx++;
                }

                var blockList = cSec.getMapList("blocks");
                for (var bMap : blockList) {
                    Location loc = readLoc(bMap);
                    if (loc != null) {
                        def.blocks.add(loc);
                        String bKey = locKey(loc);
                        blockIndex.put(bKey, id);
                        spawnCrateVisuals(bKey, loc, def);
                    }
                }

                crates.put(id, def);
            }
        }
    }

    @SuppressWarnings("unchecked")
    private void saveCrates() {
        if (cratesCfg == null) return;
        cratesCfg.set("crates", null);
        for (CrateDefinition def : crates.values()) {
            String base = "crates." + def.id;
            cratesCfg.set(base + ".name", def.displayName);
            cratesCfg.set(base + ".block", def.blockMaterial.name());
            cratesCfg.set(base + ".key-material", def.keyMaterial.name());
            cratesCfg.set(base + ".key-name", def.keyName);
            if (def.keyCustomModelData > 0) {
                cratesCfg.set(base + ".key-custom-model-data", def.keyCustomModelData);
            }

            ArrayList> serializedRewards = new ArrayList();
            for (CrateReward r : def.rewards) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("id", r.id());
                m.put("material", r.material().name());
                m.put("amount", r.amount());
                m.put("name", r.displayName());
                m.put("chance", r.chance());
                m.put("rarity", r.rarity());
                m.put("broadcast", r.broadcast());
                if (r.customModelData() > 0) {
                    m.put("custom-model-data", r.customModelData());
                }
                if (!r.commands().isEmpty()) {
                    m.put("commands", r.commands());
                }
                if (r.customItem() != null) {
                    m.put("item-stack", r.customItem());
                }
                serializedRewards.add(m);
            }
            cratesCfg.set(base + ".rewards", serializedRewards);

            ArrayList> serializedBlocks = new ArrayList();
            for (Location loc : def.blocks) {
                if (loc != null && loc.getWorld() != null) {
                    serializedBlocks.add(writeLoc(loc));
                }
            }
            cratesCfg.set(base + ".blocks", serializedBlocks);
        }
        try {
            cratesCfg.save(cratesFile);
        } catch (IOException e) {
            plugin.getLogger().warning("Erreur sauvegarde crates.yml : " + e.getMessage());
        }
    }

    private void writeDefaultConfig() {
        YamlConfiguration cfg = new YamlConfiguration();
        cfg.set("crates.vote.name", "&6&lVote Crate");
        cfg.set("crates.vote.block", "CHEST");
        cfg.set("crates.vote.key-material", "TRIPWIRE_HOOK");
        cfg.set("crates.vote.key-name", "&6Cle Vote");
        cfg.set("crates.vote.rewards", List.of(
                rewardMap("r1", "DIAMOND", 8, "&b8 Diamants", 35.0, "Commun", false),
                rewardMap("r2", "GOLDEN_APPLE", 6, "&66 Pommes Dorees", 25.0, "Rare", false),
                rewardMap("r3", "EXPERIENCE_BOTTLE", 32, "&a32 Fioles XP", 25.0, "Commun", false),
                rewardMap("r4", "ENCHANTED_GOLDEN_APPLE", 1, "&dPomme Doree Enchantee", 10.0, "Epique", true),
                rewardMap("r5", "NETHERITE_INGOT", 2, "&42 Lingots de Netherite", 5.0, "Legendaire", true)
        ));

        cfg.set("crates.rare.name", "&9&lRare Crate");
        cfg.set("crates.rare.block", "ENDER_CHEST");
        cfg.set("crates.rare.key-material", "PRISMARINE_CRYSTALS");
        cfg.set("crates.rare.key-name", "&9Cle Rare");
        cfg.set("crates.rare.rewards", List.of(
                rewardMap("r1", "DIAMOND_BLOCK", 4, "&b4 Blocs de Diamant", 35.0, "Rare", false),
                rewardMap("r2", "ENCHANTED_GOLDEN_APPLE", 2, "&d2 Pommes Enchantees", 25.0, "Epique", false),
                rewardMap("r3", "TNT", 32, "&c32 TNT", 25.0, "Rare", false),
                rewardMap("r4", "NETHERITE_INGOT", 4, "&44 Lingots de Netherite", 15.0, "Legendaire", true)
        ));

        cfg.set("crates.epic.name", "&5&lEpic Crate");
        cfg.set("crates.epic.block", "RESPAWN_ANCHOR");
        cfg.set("crates.epic.key-material", "AMETHYST_SHARD");
        cfg.set("crates.epic.key-name", "&5Cle Epique");
        cfg.set("crates.epic.rewards", List.of(
                rewardMap("r1", "DIAMOND_BLOCK", 12, "&b12 Blocs de Diamant", 35.0, "Epique", false),
                rewardMap("r2", "ENCHANTED_GOLDEN_APPLE", 5, "&d5 Pommes Enchantees", 30.0, "Epique", true),
                rewardMap("r3", "NETHERITE_BLOCK", 1, "&4Bloc de Netherite", 20.0, "Legendaire", true),
                rewardMap("r4", "DRAGON_HEAD", 1, "&cTete de Dragon", 15.0, "Mythique", true)
        ));

        cfg.set("crates.legendary.name", "&e&lLegendary Crate");
        cfg.set("crates.legendary.block", "CHEST");
        cfg.set("crates.legendary.key-material", "NETHER_STAR");
        cfg.set("crates.legendary.key-name", "&eCle Legendaire");
        cfg.set("crates.legendary.rewards", List.of(
                rewardMap("r1", "NETHERITE_BLOCK", 3, "&43 Blocs de Netherite", 40.0, "Legendaire", true),
                rewardMap("r2", "ENCHANTED_GOLDEN_APPLE", 10, "&d10 Pommes Enchantees", 30.0, "Epique", true),
                rewardMap("r3", "BEACON", 1, "&bBeacon", 20.0, "Mythique", true),
                rewardMap("r4", "ELYTRA", 1, "&6Elytres", 10.0, "Mythique", true)
        ));

        cfg.set("crates.dragon.name", "&c&lDragon Hoard");
        cfg.set("crates.dragon.block", "DRAGON_EGG");
        cfg.set("crates.dragon.key-material", "BLAZE_POWDER");
        cfg.set("crates.dragon.key-name", "&cCle Dragon Hoard");
        cfg.set("crates.dragon.rewards", List.of(
                rewardMap("r1", "NETHERITE_BLOCK", 6, "&46 Blocs de Netherite", 40.0, "Legendaire", true),
                rewardMap("r2", "DRAGON_EGG", 1, "&5Oeuf de Dragon", 25.0, "Mythique", true),
                rewardMap("r3", "ENCHANTED_GOLDEN_APPLE", 16, "&d16 Pommes Enchantees", 25.0, "Mythique", true),
                rewardMap("r4", "TRIDENT", 1, "&bTrident", 10.0, "Mythique", true)
        ));

        try {
            cfg.save(cratesFile);
        } catch (IOException ignored) {}
    }

    private Map<String, Object> rewardMap(String id, String mat, int amt, String name, double chance, String rarity, boolean bcast) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", id);
        m.put("material", mat);
        m.put("amount", amt);
        m.put("name", name);
        m.put("chance", chance);
        m.put("rarity", rarity);
        m.put("broadcast", bcast);
        return m;
    }

    public void shutdown() {
        if (ambientTask != null) {
            ambientTask.cancel();
            ambientTask = null;
        }
        for (BukkitTask t : spinnerTasks.values()) {
            if (t != null) t.cancel();
        }
        spinnerTasks.clear();
        activeSpinners.clear();
        clearVisuals();
        saveCrates();
    }

    private void startAmbientLoop() {
        ambientTask = Bukkit.getScheduler().runTaskTimer(plugin, () -> {
            spinAngle = (spinAngle + 0.14f) % (float) (Math.PI * 2);
            double bobOffset = Math.sin(spinAngle * 2.0) * 0.08;

            for (CrateVisualEntities vis : visualsByBlock.values()) {
                if (vis.blockLoc.getWorld() == null) continue;
                spawnAmbientParticles(vis.blockLoc, vis.crateId);

                for (Entity ent : vis.entities) {
                    if (ent == null || ent.isDead()) continue;
                    if (ent instanceof ItemDisplay display) {
                        Transformation current = display.getTransformation();
                        display.setTransformation(new Transformation(
                                new Vector3f(0f, (float) bobOffset, 0f),
                                new AxisAngle4f(spinAngle, 0f, 1f, 0f),
                                current.getScale(),
                                new AxisAngle4f()
                        ));
                    }
                }
            }
        }, 5L, 2L);
    }

    private Particle resolveParticle(String primary, String fallback) {
        try {
            return Particle.valueOf(primary);
        } catch (IllegalArgumentException ignored) {
            try {
                return Particle.valueOf(fallback);
            } catch (IllegalArgumentException ignored2) {
                return Particle.FLAME;
            }
        }
    }

    private Enchantment resolveGlowEnchantment() {
        Enchantment luckSea = Registry.ENCHANTMENT.get(NamespacedKey.minecraft("luck_of_the_sea"));
        if (luckSea != null) return luckSea;
        Enchantment unbreaking = Registry.ENCHANTMENT.get(NamespacedKey.minecraft("unbreaking"));
        return unbreaking != null ? unbreaking : Enchantment.values()[0];
    }

    private void spawnAmbientParticles(Location blockLoc, String crateId) {
        World w = blockLoc.getWorld();
        if (w == null) return;
        Location center = blockLoc.clone().add(0.5, 0.6, 0.5);
        double px = center.getX() + Math.cos(spinAngle * 2.0) * 0.55;
        double pz = center.getZ() + Math.sin(spinAngle * 2.0) * 0.55;
        Location orbit = new Location(w, px, center.getY(), pz);

        switch (crateId) {
            case "dragon" -> w.spawnParticle(Particle.FLAME, orbit, 2, 0.02, 0.04, 0.02, 0.01);
            case "legendary" -> w.spawnParticle(resolveParticle("TOTEM_OF_UNDYING", "TOTEM"), orbit, 1, 0.05, 0.08, 0.05, 0.02);
            case "epic" -> w.spawnParticle(Particle.SOUL_FIRE_FLAME, orbit, 2, 0.02, 0.04, 0.02, 0.01);
            case "rare" -> w.spawnParticle(Particle.GLOW, orbit, 2, 0.04, 0.04, 0.04, 0.01);
            default -> w.spawnParticle(resolveParticle("HAPPY_VILLAGER", "VILLAGER_HAPPY"), orbit, 1, 0.05, 0.05, 0.05, 0.01);
        }
    }

    private void clearVisuals() {
        for (CrateVisualEntities vis : visualsByBlock.values()) {
            removeEntities(vis.entities);
        }
        visualsByBlock.clear();
    }

    private void removeEntities(List<Entity> entities) {
        for (Entity ent : entities) {
            if (ent != null && !ent.isDead()) {
                ent.remove();
            }
        }
    }

    private void spawnCrateVisuals(String blockKey, Location blockLoc, CrateDefinition def) {
        if (blockLoc.getWorld() == null) return;
        World w = blockLoc.getWorld();
        List<Entity> spawned = new ArrayList<>();

        Location titleLoc = blockLoc.clone().add(0.5, 1.55, 0.5);
        Location actionLoc = blockLoc.clone().add(0.5, 1.25, 0.5);
        Location iconLoc = blockLoc.clone().add(0.5, 1.05, 0.5);

        ArmorStand titleStand = w.spawn(titleLoc, ArmorStand.class, stand -> {
            stand.setVisible(false);
            stand.setGravity(false);
            stand.setMarker(true);
            stand.setSmall(true);
            stand.setCustomNameVisible(true);
            stand.setCustomName(color(def.displayName));
        });

        ArmorStand actionStand = w.spawn(actionLoc, ArmorStand.class, stand -> {
            stand.setVisible(false);
            stand.setGravity(false);
            stand.setMarker(true);
            stand.setSmall(true);
            stand.setCustomNameVisible(true);
            stand.setCustomName(ChatColor.GRAY + "Clic droit : " + ChatColor.GREEN + "Ouvrir "
                    + ChatColor.DARK_GRAY + "| " + ChatColor.GRAY + "Clic gauche : " + ChatColor.YELLOW + "Apercu");
        });

        spawned.add(titleStand);
        spawned.add(actionStand);

        ItemStack floatingStack = new ItemStack(def.keyMaterial);
        ItemMeta fMeta = floatingStack.getItemMeta();
        if (fMeta != null && def.keyCustomModelData > 0) {
            fMeta.setCustomModelData(def.keyCustomModelData);
            floatingStack.setItemMeta(fMeta);
        }

        ItemDisplay iconDisplay = w.spawn(iconLoc, ItemDisplay.class, display -> {
            display.setItemStack(floatingStack);
            display.setBillboard(ItemDisplay.Billboard.FIXED);
            display.setTransformation(new Transformation(
                    new Vector3f(0f, 0f, 0f),
                    new AxisAngle4f(0f, 0f, 1f, 0f),
                    new Vector3f(0.45f, 0.45f, 0.45f),
                    new AxisAngle4f()
            ));
        });
        spawned.add(iconDisplay);

        visualsByBlock.put(blockKey, new CrateVisualEntities(def.id, blockLoc, spawned));
    }

    private void spawnWinFirework(Location loc, String rarity) {
        if (loc.getWorld() == null) return;
        Color primary = switch (rarity.toLowerCase(Locale.ROOT)) {
            case "mythique" -> Color.FUCHSIA;
            case "legendaire" -> Color.YELLOW;
            case "epique" -> Color.PURPLE;
            case "rare" -> Color.AQUA;
            default -> Color.LIME;
        };
        Firework fw = loc.getWorld().spawn(loc.clone().add(0.5, 1.2, 0.5), Firework.class, f -> {
            FireworkMeta meta = f.getFireworkMeta();
            meta.addEffect(FireworkEffect.builder()
                    .with(FireworkEffect.Type.BALL_LARGE)
                    .withColor(primary, Color.WHITE)
                    .trail(true)
                    .flicker(true)
                    .build());
            meta.setPower(0);
            f.setFireworkMeta(meta);
        });
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (!fw.isDead()) fw.detonate();
        }, 2L);
    }

    public ItemStack createKeyItem(CrateDefinition def, int amount) {
        ItemStack key = new ItemStack(def.keyMaterial, Math.max(1, amount));
        ItemMeta meta = key.getItemMeta();
        if (meta != null) {
            meta.setDisplayName(color(def.keyName));
            meta.setLore(List.of(
                    ChatColor.GRAY + "Caisse : " + color(def.displayName),
                    ChatColor.YELLOW + "Clic droit sur la caisse pour l'ouvrir"
            ));
            if (def.keyCustomModelData > 0) {
                meta.setCustomModelData(def.keyCustomModelData);
            }
            meta.addEnchant(resolveGlowEnchantment(), 1, true);
            meta.addItemFlags(ItemFlag.HIDE_ENCHANTS);
            key.setItemMeta(meta);
        }
        return key;
    }

    private boolean isKeyFor(ItemStack stack, CrateDefinition def) {
        if (stack == null || stack.getType() != def.keyMaterial) return false;
        ItemMeta meta = stack.getItemMeta();
        if (meta == null || !meta.hasDisplayName()) return false;
        return ChatColor.stripColor(meta.getDisplayName()).equalsIgnoreCase(ChatColor.stripColor(color(def.keyName)));
    }

    private boolean consumeKey(Player p, CrateDefinition def) {
        ItemStack mainHand = p.getInventory().getItemInMainHand();
        if (isKeyFor(mainHand, def)) {
            if (mainHand.getAmount() <= 1) {
                p.getInventory().setItemInMainHand(null);
            } else {
                mainHand.setAmount(mainHand.getAmount() - 1);
            }
            return true;
        }
        for (int i = 0; i < p.getInventory().getSize(); i++) {
            ItemStack item = p.getInventory().getItem(i);
            if (isKeyFor(item, def)) {
                if (item.getAmount() <= 1) {
                    p.getInventory().setItem(i, null);
                } else {
                    item.setAmount(item.getAmount() - 1);
                }
                return true;
            }
        }
        return false;
    }

    public boolean handleCommand(CommandSender sender, String[] args) {
        if (args.length == 0) {
            sender.sendMessage(ChatColor.GOLD + "Caisses disponibles : " + ChatColor.WHITE + String.join(", ", crates.keySet()));
            sender.sendMessage(ChatColor.GRAY + "/crate preview <caisse> | /crate key <joueur> <caisse> [qt]");
            if (sender.isOp()) {
                sender.sendMessage(ChatColor.GRAY + "/crate setblock <caisse> | /crate additem <caisse> <chance> [rarete]");
                sender.sendMessage(ChatColor.GRAY + "/crate setchance <caisse> <index> <chance> | /crate removeitem <caisse> <index> | /crate reload");
            }
            return true;
        }

        String sub = args[0].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "reload" -> {
                if (!sender.isOp()) {
                    sender.sendMessage(ChatColor.RED + "Permission refusee.");
                    return true;
                }
                reloadCrates();
                sender.sendMessage(ChatColor.GREEN + "Caisses rechargees (" + crates.size() + " caisses).");
                return true;
            }
            case "preview" -> {
                if (!(sender instanceof Player p)) return true;
                if (args.length < 2) {
                    p.sendMessage(ChatColor.YELLOW + "Usage : /crate preview <caisse>");
                    return true;
                }
                CrateDefinition def = crates.get(args[1].toLowerCase(Locale.ROOT));
                if (def == null) {
                    p.sendMessage(ChatColor.RED + "Caisse introuvable.");
                    return true;
                }
                openPreview(p, def);
                return true;
            }
            case "key" -> {
                if (!sender.isOp()) {
                    sender.sendMessage(ChatColor.RED + "Permission refusee.");
                    return true;
                }
                if (args.length < 3) {
                    sender.sendMessage(ChatColor.YELLOW + "Usage : /crate key <joueur> <caisse> [quantite]");
                    return true;
                }
                Player target = Bukkit.getPlayerExact(args[1]);
                CrateDefinition def = crates.get(args[2].toLowerCase(Locale.ROOT));
                if (target == null || !target.isOnline() || def == null) {
                    sender.sendMessage(ChatColor.RED + "Joueur ou caisse introuvable.");
                    return true;
                }
                int qty = 1;
                if (args.length >= 4) {
                    try {
                        qty = Math.max(1, Math.min(64, Integer.parseInt(args[3])));
                    } catch (NumberFormatException ignored) {}
                }
                target.getInventory().addItem(createKeyItem(def, qty));
                sender.sendMessage(ChatColor.GREEN + "Donne " + qty + "x cle " + def.id + " a " + target.getName() + ".");
                target.sendMessage(ChatColor.GREEN + "Tu as recu " + qty + "x " + color(def.keyName) + ChatColor.GREEN + " !");
                return true;
            }
            case "setblock" -> {
                if (!(sender instanceof Player p) || !p.isOp()) return true;
                if (args.length < 2) {
                    p.sendMessage(ChatColor.YELLOW + "Usage : /crate setblock <caisse>");
                    return true;
                }
                CrateDefinition def = crates.get(args[1].toLowerCase(Locale.ROOT));
                if (def == null) {
                    p.sendMessage(ChatColor.RED + "Caisse introuvable.");
                    return true;
                }
                Block targetBlock = p.getTargetBlockExact(6);
                if (targetBlock == null || targetBlock.getType().isAir()) {
                    p.sendMessage(ChatColor.RED + "Regarde un bloc a moins de 6 blocs.");
                    return true;
                }
                Location loc = targetBlock.getLocation();
                String bKey = locKey(loc);
                def.blocks.removeIf(existing -> locKey(existing).equals(bKey));
                def.blocks.add(loc);
                blockIndex.put(bKey, def.id);
                removeVisualAt(bKey);
                spawnCrateVisuals(bKey, loc, def);
                saveCrates();
                p.sendMessage(ChatColor.GREEN + "Bloc assigne a la caisse " + color(def.displayName) + ChatColor.GREEN + ".");
                return true;
            }
            case "additem" -> {
                if (!(sender instanceof Player p) || !p.isOp()) return true;
                if (args.length < 3) {
                    p.sendMessage(ChatColor.YELLOW + "Usage : /crate additem <caisse> <chance%> [rarete]");
                    return true;
                }
                CrateDefinition def = crates.get(args[1].toLowerCase(Locale.ROOT));
                ItemStack hand = p.getInventory().getItemInMainHand();
                if (def == null || hand.getType().isAir()) {
                    p.sendMessage(ChatColor.RED + "Caisse invalide ou aucun objet en main.");
                    return true;
                }
                double chance;
                try {
                    chance = Double.parseDouble(args[2]);
                } catch (NumberFormatException ex) {
                    p.sendMessage(ChatColor.RED + "Chance invalide.");
                    return true;
                }
                String rarity = args.length >= 4 ? args[3] : "Rare";
                ItemMeta meta = hand.getItemMeta();
                String name = meta != null && meta.hasDisplayName() ? meta.getDisplayName() : "";
                int cmdModel = meta != null && meta.hasCustomModelData() ? meta.getCustomModelData() : 0;
                String rId = "item_" + (def.rewards.size() + 1);
                def.rewards.add(new CrateReward(rId, hand.getType(), hand.getAmount(), name, Math.max(0.01, chance), rarity, chance <= 10.0, cmdModel, List.of(), hand.clone()));
                saveCrates();
                p.sendMessage(ChatColor.GREEN + "Objet ajoute a " + def.id + " (chance : " + chance + "%, rarete : " + rarity + ").");
                return true;
            }
            case "setchance" -> {
                if (!sender.isOp() || args.length < 4) {
                    sender.sendMessage(ChatColor.YELLOW + "Usage : /crate setchance <caisse> <index_1..n> <chance%>");
                    return true;
                }
                CrateDefinition def = crates.get(args[1].toLowerCase(Locale.ROOT));
                if (def == null) {
                    sender.sendMessage(ChatColor.RED + "Caisse introuvable.");
                    return true;
                }
                int idx;
                double chance;
                try {
                    idx = Integer.parseInt(args[2]) - 1;
                    chance = Double.parseDouble(args[3]);
                } catch (NumberFormatException ex) {
                    sender.sendMessage(ChatColor.RED + "Index ou chance invalide.");
                    return true;
                }
                if (idx < 0 || idx >= def.rewards.size() || chance <= 0) {
                    sender.sendMessage(ChatColor.RED + "Index hors limites ou chance <= 0.");
                    return true;
                }
                CrateReward old = def.rewards.get(idx);
                def.rewards.set(idx, new CrateReward(old.id(), old.material(), old.amount(), old.displayName(), chance, old.rarity(), old.broadcast(), old.customModelData(), old.commands(), old.customItem()));
                saveCrates();
                sender.sendMessage(ChatColor.GREEN + "Chance du lot #" + (idx + 1) + " mise a " + chance + "%.");
                return true;
            }
            case "removeitem" -> {
                if (!sender.isOp() || args.length < 3) {
                    sender.sendMessage(ChatColor.YELLOW + "Usage : /crate removeitem <caisse> <index_1..n>");
                    return true;
                }
                CrateDefinition def = crates.get(args[1].toLowerCase(Locale.ROOT));
                if (def == null) {
                    sender.sendMessage(ChatColor.RED + "Caisse introuvable.");
                    return true;
                }
                int idx;
                try {
                    idx = Integer.parseInt(args[2]) - 1;
                } catch (NumberFormatException ex) {
                    sender.sendMessage(ChatColor.RED + "Index invalide.");
                    return true;
                }
                if (idx < 0 || idx >= def.rewards.size()) {
                    sender.sendMessage(ChatColor.RED + "Index hors limites.");
                    return true;
                }
                CrateReward removed = def.rewards.remove(idx);
                saveCrates();
                sender.sendMessage(ChatColor.GREEN + "Lot supprime : " + removed.material().name() + ".");
                return true;
            }
            default -> {
                if (sender instanceof Player p) {
                    CrateDefinition def = crates.get(sub);
                    if (def != null) {
                        openPreview(p, def);
                        return true;
                    }
                }
                sender.sendMessage(ChatColor.RED + "Sous-commande inconnue.");
                return true;
            }
        }
    }

    public void openPreview(Player p, CrateDefinition def) {
        int size = Math.max(9, Math.min(54, ((def.rewards.size() + 8) / 9) * 9));
        Inventory inv = Bukkit.createInventory(null, size, PREVIEW_PREFIX + ChatColor.stripColor(color(def.displayName)));
        double total = def.totalChance();
        for (int i = 0; i < Math.min(size, def.rewards.size()); i++) {
            inv.setItem(i, def.rewards.get(i).toDisplayItem(total));
        }
        p.openInventory(inv);
    }

    public void startCrateRoll(Player p, CrateDefinition def) {
        if (def.rewards.isEmpty()) {
            p.sendMessage(ChatColor.RED + "Cette caisse ne contient aucune recompense.");
            return;
        }
        if (activeSpinners.contains(p.getUniqueId())) {
            p.sendMessage(ChatColor.RED + "Tu as deja une caisse en cours d'ouverture !");
            return;
        }
        if (!consumeKey(p, def)) {
            p.sendMessage(ChatColor.RED + "Il te faut une " + color(def.keyName) + ChatColor.RED + " pour ouvrir cette caisse !");
            return;
        }

        activeSpinners.add(p.getUniqueId());
        Inventory inv = Bukkit.createInventory(null, 27, ROLL_PREFIX + ChatColor.stripColor(color(def.displayName)));
        ItemStack glass = new ItemStack(Material.GRAY_STAINED_GLASS_PANE);
        ItemMeta gMeta = glass.getItemMeta();
        if (gMeta != null) {
            gMeta.setDisplayName(" ");
            glass.setItemMeta(gMeta);
        }
        ItemStack marker = new ItemStack(Material.EMERALD_BLOCK);
        ItemMeta mMeta = marker.getItemMeta();
        if (mMeta != null) {
            mMeta.setDisplayName(ChatColor.GREEN.toString() + ChatColor.BOLD + "RECOMPENSE");
            marker.setItemMeta(mMeta);
        }
        for (int s = 0; s < 27; s++) {
            inv.setItem(s, glass);
        }
        inv.setItem(4, marker);
        inv.setItem(22, marker);
        p.openInventory(inv);

        CrateReward finalReward = pickWeightedReward(def);
        double totalChance = def.totalChance();

        BukkitTask task = Bukkit.getScheduler().runTaskTimer(plugin, new Runnable() {
            int tick = 0;
            final int totalTicks = 28;

            @Override
            public void run() {
                if (!p.isOnline()) {
                    stopSpin(p.getUniqueId(), finalReward, def, false);
                    return;
                }
                for (int slot = 9; slot <= 17; slot++) {
                    CrateReward shown = (tick >= totalTicks - 2 && slot == 13)
                            ? finalReward
                            : def.rewards.get(random.nextInt(def.rewards.size()));
                    inv.setItem(slot, shown.toDisplayItem(totalChance));
                }
                p.playSound(p.getLocation(), Sound.UI_BUTTON_CLICK, 0.7f, 1.2f);
                tick++;

                if (tick >= totalTicks) {
                    stopSpin(p.getUniqueId(), finalReward, def, true);
                }
            }
        }, 0L, 2L);

        spinnerTasks.put(p.getUniqueId(), task);
    }

    private void stopSpin(UUID uuid, CrateReward reward, CrateDefinition def, boolean giveToPlayer) {
        BukkitTask task = spinnerTasks.remove(uuid);
        if (task != null) task.cancel();
        activeSpinners.remove(uuid);

        Player p = Bukkit.getPlayer(uuid);
        if (p == null || !p.isOnline()) return;

        if (giveToPlayer) {
            p.getInventory().addItem(reward.toAwardItem());
            p.playSound(p.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 1.0f, 1.3f);
            spawnWinFirework(p.getLocation(), reward.rarity());

            String label = reward.displayName() != null && !reward.displayName().isBlank()
                    ? color(reward.displayName())
                    : ChatColor.WHITE + String.valueOf(reward.amount()) + "x " + reward.material().name();
            p.sendMessage(color(def.displayName) + ChatColor.GRAY + " » Tu as gagne " + label + ChatColor.GRAY + " !");

            for (String rawCmd : reward.commands()) {
                String cmd = rawCmd.replace("%player%", p.getName());
                Bukkit.dispatchCommand(Bukkit.getConsoleSender(), cmd);
            }

            if (reward.broadcast()) {
                Bukkit.broadcastMessage(color(def.displayName) + ChatColor.WHITE + " » "
                        + ChatColor.GOLD + p.getName() + ChatColor.GRAY + " vient de gagner " + label + ChatColor.GRAY + " !");
            }
        }
    }

    private CrateReward pickWeightedReward(CrateDefinition def) {
        double total = def.totalChance();
        if (total <= 0) return def.rewards.get(0);
        double roll = random.nextDouble() * total;
        double cumulative = 0.0;
        for (CrateReward r : def.rewards) {
            cumulative += Math.max(0.0, r.chance());
            if (roll <= cumulative) {
                return r;
            }
        }
        return def.rewards.get(def.rewards.size() - 1);
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onCrateInteract(PlayerInteractEvent e) {
        if (e.getHand() != EquipmentSlot.HAND) return;
        Block clicked = e.getClickedBlock();
        if (clicked == null) return;

        String crateId = blockIndex.get(locKey(clicked.getLocation()));
        if (crateId == null) return;

        CrateDefinition def = crates.get(crateId);
        if (def == null) return;

        e.setCancelled(true);
        Player p = e.getPlayer();

        if (e.getAction() == Action.LEFT_CLICK_BLOCK) {
            openPreview(p, def);
        } else if (e.getAction() == Action.RIGHT_CLICK_BLOCK) {
            startCrateRoll(p, def);
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onCrateBlockBreak(BlockBreakEvent e) {
        String bKey = locKey(e.getBlock().getLocation());
        String crateId = blockIndex.get(bKey);
        if (crateId == null) return;

        if (!e.getPlayer().isOp()) {
            e.setCancelled(true);
            e.getPlayer().sendMessage(ChatColor.RED + "Tu ne peux pas casser un bloc de caisse.");
            return;
        }

        CrateDefinition def = crates.get(crateId);
        if (def != null) {
            def.blocks.removeIf(loc -> locKey(loc).equals(bKey));
        }
        blockIndex.remove(bKey);
        removeVisualAt(bKey);
        saveCrates();
        e.getPlayer().sendMessage(ChatColor.YELLOW + "Bloc de caisse retire.");
    }

    @EventHandler
    public void onCrateInvClick(InventoryClickEvent e) {
        String title = e.getView().getTitle();
        if (title.startsWith(PREVIEW_PREFIX) || title.startsWith(ROLL_PREFIX)) {
            e.setCancelled(true);
        }
    }

    @EventHandler
    public void onCrateInvClose(InventoryCloseEvent e) {
        if (!(e.getPlayer() instanceof Player p)) return;
        String title = e.getView().getTitle();
        if (title.startsWith(ROLL_PREFIX) && activeSpinners.contains(p.getUniqueId())) {
            Bukkit.getScheduler().runTaskLater(plugin, () -> {
                if (p.isOnline() && activeSpinners.contains(p.getUniqueId())) {
                    p.openInventory(e.getInventory());
                }
            }, 1L);
        }
    }

    private void removeVisualAt(String bKey) {
        CrateVisualEntities vis = visualsByBlock.remove(bKey);
        if (vis != null) {
            removeEntities(vis.entities);
        }
    }

    private String locKey(Location loc) {
        String w = loc.getWorld() != null ? loc.getWorld().getName() : "world";
        return w + ":" + loc.getBlockX() + ":" + loc.getBlockY() + ":" + loc.getBlockZ();
    }

    private Map<String, Object> writeLoc(Location loc) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("world", loc.getWorld().getName());
        m.put("x", loc.getBlockX());
        m.put("y", loc.getBlockY());
        m.put("z", loc.getBlockZ());
        return m;
    }

    private Location readLoc(Map<?, ?> m) {
        if (m == null || m.get("world") == null) return null;
        World w = Bukkit.getWorld(String.valueOf(m.get("world")));
        if (w == null) return null;
        int x = m.get("x") instanceof Number n ? n.intValue() : 0;
        int y = m.get("y") instanceof Number n ? n.intValue() : 64;
        int z = m.get("z") instanceof Number n ? n.intValue() : 0;
        return new Location(w, x, y, z);
    }

    private Material matchMaterial(String raw, Material fallback) {
        if (raw == null || raw.isBlank()) return fallback;
        Material m = Material.matchMaterial(raw.trim().toUpperCase(Locale.ROOT));
        return m != null ? m : fallback;
    }

    private static String color(String s) {
        return ChatColor.translateAlternateColorCodes('&', s);
    }

    private static String rarityColor(String rarity) {
        return switch (rarity.toLowerCase(Locale.ROOT)) {
            case "mythique" -> ChatColor.LIGHT_PURPLE.toString();
            case "legendaire" -> ChatColor.GOLD.toString();
            case "epique" -> ChatColor.DARK_PURPLE.toString();
            case "rare" -> ChatColor.BLUE.toString();
            default -> ChatColor.GREEN.toString();
        };
    }
}
