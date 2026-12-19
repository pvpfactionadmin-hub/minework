package com.stevequest.pvpfaction.modules.factions.role;

import com.stevequest.pvpfaction.modules.factions.model.FactionPermission;
import com.stevequest.pvpfaction.modules.factions.model.FactionRole;

import java.util.EnumSet;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

public final class RoleManager {

    private final Map<UUID, Map<String, FactionRole>> factionRoles = new HashMap<>();

    public Map<String, FactionRole> getOrCreateDefaults(UUID factionId) {
        return factionRoles.computeIfAbsent(factionId, id -> {
            Map<String, FactionRole> map = new HashMap<>();
            map.put("recruit", new FactionRole("Recrue", 10, false, EnumSet.noneOf(FactionPermission.class)));
            map.put("member", new FactionRole("Membre", 20, false, Set.of(
                FactionPermission.BUILD, FactionPermission.BREAK, FactionPermission.BANK_DEPOSIT
            )));
            map.put("officer", new FactionRole("Officier", 50, false, Set.of(
                FactionPermission.BUILD, FactionPermission.BREAK, FactionPermission.CONTAINERS,
                FactionPermission.REDSTONE, FactionPermission.CLAIM, FactionPermission.INVITE,
                FactionPermission.KICK, FactionPermission.BANK_DEPOSIT, FactionPermission.ROLE_MANAGE
            )));
            map.put("coleader", new FactionRole("Co-Leader", 80, false, Set.of(
                FactionPermission.BUILD, FactionPermission.BREAK, FactionPermission.CONTAINERS,
                FactionPermission.REDSTONE, FactionPermission.CLAIM, FactionPermission.UNCLAIM,
                FactionPermission.SETHOME, FactionPermission.WARP_MANAGE, FactionPermission.INVITE,
                FactionPermission.KICK, FactionPermission.BANK_DEPOSIT, FactionPermission.BANK_WITHDRAW,
                FactionPermission.ROLE_MANAGE, FactionPermission.RELATIONS
            )));
            map.put("leader", new FactionRole("Fondateur", 100, true, EnumSet.allOf(FactionPermission.class)));
            return map;
        });
    }

    public String createRole(UUID factionId, FactionRole actorRole, String name, int priority) {
        if (!actorRole.systemRole() && !actorRole.has(FactionPermission.ROLE_MANAGE)) {
            return "Permission ROLE_MANAGE manquante.";
        }
        if (!actorRole.systemRole() && priority >= actorRole.priority()) {
            return "Tu ne peux pas creer un role de priorite egale ou superieure au tien.";
        }
        String key = name.toLowerCase(Locale.ROOT);
        Map<String, FactionRole> roles = getOrCreateDefaults(factionId);
        if (roles.containsKey(key)) {
            return "Ce role existe deja.";
        }
        roles.put(key, new FactionRole(name, priority, false, EnumSet.noneOf(FactionPermission.class)));
        return "Role cree : " + name;
    }

    public String deleteRole(UUID factionId, FactionRole actorRole, String name) {
        String key = name.toLowerCase(Locale.ROOT);
        Map<String, FactionRole> roles = getOrCreateDefaults(factionId);
        FactionRole target = roles.get(key);
        if (target == null) return "Role introuvable.";
        if (target.systemRole()) return "Impossible de supprimer un role systeme.";
        if (!actorRole.systemRole() && (!actorRole.has(FactionPermission.ROLE_MANAGE) || target.priority() >= actorRole.priority())) {
            return "Priorite insuffisante pour supprimer ce role.";
        }
        roles.remove(key);
        return "Role supprime : " + target.name();
    }
}
