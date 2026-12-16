package com.soulhunter.items;

import com.soulhunter.SoulHunterPlugin;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Rolls loot from config entries of the form {@code NAME:min:max:chance}.
 * NAME may be a SoulHunter Component, a special ItemType (relic/weapon) or any vanilla Material.
 * At most one special item is produced per roll, and only if stock is still available.
 */
public final class LootTable {
    private LootTable() { }

    public static List<ItemStack> roll(SoulHunterPlugin plugin, List<String> entries, boolean allowSpecial) {
        List<ItemStack> out = new ArrayList<>();
        ThreadLocalRandom rnd = ThreadLocalRandom.current();
        boolean specialGiven = false;
        for (String entry : entries) {
            String[] parts = entry.split(":");
            if (parts.length == 0) continue;
            String name = parts[0].trim();
            int min = parts.length > 1 ? parseInt(parts[1], 1) : 1;
            int max = parts.length > 2 ? parseInt(parts[2], min) : min;
            double chance = parts.length > 3 ? parseDouble(parts[3], 1.0) : 1.0;
            if (max < min) max = min;
            if (rnd.nextDouble() > chance) continue;
            int amount = min == max ? min : rnd.nextInt(min, max + 1);

            ItemType special = ItemType.parse(name);
            if (special != null) {
                if (!allowSpecial || specialGiven || !plugin.items().stockAvailable(special)) continue;
                out.add(plugin.items().build(special, null, null, 1));
                specialGiven = true;
                continue;
            }
            Component comp = Component.parse(name);
            if (comp != null) {
                out.add(plugin.items().component(comp, amount));
                continue;
            }
            Material m = Material.matchMaterial(name);
            if (m != null && m.isItem()) {
                out.add(new ItemStack(m, Math.min(amount, m.getMaxStackSize())));
            } else {
                plugin.getLogger().warning("Unknown loot entry '" + name + "' ignored.");
            }
        }
        return out;
    }

    private static int parseInt(String s, int fallback) {
        try { return Integer.parseInt(s.trim()); } catch (NumberFormatException e) { return fallback; }
    }

    private static double parseDouble(String s, double fallback) {
        try { return Double.parseDouble(s.trim()); } catch (NumberFormatException e) { return fallback; }
    }
}
