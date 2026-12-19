package com.stevequest.pvpfaction.modules.factions.model;

import java.util.Collections;
import java.util.EnumSet;
import java.util.Set;

public record FactionRole(
    String name,
    int priority,
    boolean systemRole,
    Set<FactionPermission> permissions
) {
    public FactionRole {
        permissions = permissions.isEmpty()
            ? EnumSet.noneOf(FactionPermission.class)
            : Collections.unmodifiableSet(EnumSet.copyOf(permissions));
    }

    public boolean has(FactionPermission permission) {
        return permissions.contains(permission);
    }

    public FactionRole withPermissions(Set<FactionPermission> newPerms) {
        return new FactionRole(name, priority, systemRole, newPerms);
    }

    public FactionRole withPriority(int newPriority) {
        return new FactionRole(name, newPriority, systemRole, permissions);
    }
}
