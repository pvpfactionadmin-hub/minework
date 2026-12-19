package com.stevequest.pvpfaction.modules.factions.command;

import com.stevequest.pvpfaction.core.text.MessageUtil;
import com.stevequest.pvpfaction.modules.factions.model.FactionPermission;
import com.stevequest.pvpfaction.modules.factions.model.FactionRole;
import com.stevequest.pvpfaction.modules.factions.role.RoleManager;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

import java.util.EnumSet;
import java.util.List;
import java.util.UUID;

public final class FactionRoleCommand implements CommandExecutor, TabCompleter {

    private final RoleManager roleManager;

    public FactionRoleCommand(RoleManager roleManager) {
        this.roleManager = roleManager;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage("Commande reservee aux joueurs.");
            return true;
        }
        if (args.length < 2) {
            player.sendMessage(MessageUtil.mm("<yellow>Usage: /frole <create|delete> <nom> [priorite]</yellow>"));
            return true;
        }

        UUID fakeFactionId = UUID.nameUUIDFromBytes(player.getUniqueId().toString().getBytes());
        FactionRole actorRole = new FactionRole("Officier", 50, false, EnumSet.of(FactionPermission.ROLE_MANAGE));

        String sub = args[0].toLowerCase();
        String roleName = args[1];

        switch (sub) {
            case "create" -> {
                int prio = 25;
                if (args.length >= 3) {
                    try {
                        prio = Integer.parseInt(args[2]);
                    } catch (NumberFormatException ignored) {
                        player.sendMessage(MessageUtil.mm("<red>Priorite invalide.</red>"));
                        return true;
                    }
                }
                player.sendMessage(MessageUtil.mm("<green>" + roleManager.createRole(fakeFactionId, actorRole, roleName, prio) + "</green>"));
            }
            case "delete" -> player.sendMessage(MessageUtil.mm("<yellow>" + roleManager.deleteRole(fakeFactionId, actorRole, roleName) + "</yellow>"));
            default -> player.sendMessage(MessageUtil.mm("<red>Sous-commande inconnue.</red>"));
        }
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 1) return List.of("create", "delete");
        return List.of();
    }
}
