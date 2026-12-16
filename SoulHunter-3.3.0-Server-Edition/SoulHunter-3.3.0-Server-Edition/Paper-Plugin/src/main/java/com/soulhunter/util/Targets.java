package com.soulhunter.util;

import com.soulhunter.SoulHunterPlugin;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.*;

import java.util.ArrayList;
import java.util.List;

/** Shared "who counts as an enemy" logic for abilities, weapons and the Trident Festival. */
public final class Targets {
    private Targets() { }

    public static List<LivingEntity> enemies(SoulHunterPlugin plugin, Player owner, Location center, double radius) {
        List<LivingEntity> out = new ArrayList<>();
        World w = center.getWorld();
        if (w == null) return out;
        double r2 = radius * radius;
        for (Entity e : w.getNearbyEntities(center, radius, radius, radius)) {
            if (!(e instanceof LivingEntity t) || e instanceof ArmorStand) continue;
            if (e.getLocation().distanceSquared(center) > r2) continue;
            if (isFriendly(plugin, owner, t)) continue;
            out.add(t);
        }
        return out;
    }

    public static boolean isFriendly(SoulHunterPlugin plugin, Player owner, LivingEntity t) {
        if (t.equals(owner)) return true;
        if (t instanceof Player other) {
            GameMode gm = other.getGameMode();
            if (gm == GameMode.SPECTATOR || gm == GameMode.CREATIVE) return true;
            if (plugin.trials().sameTrial(owner, other)) return true;
        }
        if (t instanceof Tameable tame && tame.isTamed()) return true;
        if (t instanceof Villager || t instanceof WanderingTrader || t instanceof Allay) return true;
        if (plugin.abilities().isSoulGolem(t)) {
            return true; // Soul Golems are never valid targets for Soul abilities.
        }
        return false;
    }

    /** Finds a place to stand at or near {@code loc}: climbs out of blocks, then drops down to the floor. */
    public static Location standable(Location loc) {
        Block b = loc.getBlock();
        for (int i = 0; i < 6 && !b.isPassable(); i++) b = b.getRelative(0, 1, 0);
        for (int i = 0; i < 12; i++) {
            Block below = b.getRelative(0, -1, 0);
            if (!below.isPassable() || below.isLiquid()) break;
            b = below;
        }
        return b.getLocation().add(0.5, 0, 0.5);
    }

    public static int count(org.bukkit.inventory.PlayerInventory inv, org.bukkit.Material m) {
        int n = 0;
        for (org.bukkit.inventory.ItemStack s : inv.getStorageContents()) if (s != null && s.getType() == m) n += s.getAmount();
        return n;
    }

    public static void take(org.bukkit.inventory.PlayerInventory inv, org.bukkit.Material m, int amount) {
        org.bukkit.inventory.ItemStack[] contents = inv.getStorageContents();
        for (int i = 0; i < contents.length && amount > 0; i++) {
            org.bukkit.inventory.ItemStack s = contents[i];
            if (s == null || s.getType() != m) continue;
            int take = Math.min(amount, s.getAmount());
            amount -= take;
            if (take == s.getAmount()) contents[i] = null;
            else s.setAmount(s.getAmount() - take);
        }
        inv.setStorageContents(contents);
    }
}
