package com.soulhunter.items;

import org.bukkit.ChatColor;
import org.bukkit.Material;

/** Stackable crafting materials earned from trials and structures. They are never "special items". */
public enum Component {
    SOUL_CRYSTAL(Material.AMETHYST_SHARD, "Soul Crystal", ChatColor.LIGHT_PURPLE),
    CORRUPTED_CORE(Material.ECHO_SHARD, "Corrupted Core", ChatColor.DARK_PURPLE),
    VOID_SHARD(Material.POPPED_CHORUS_FRUIT, "Void Shard", ChatColor.DARK_GRAY),
    FROST_SHARD(Material.PRISMARINE_CRYSTALS, "Frost Shard", ChatColor.AQUA),
    ANCIENT_FRAGMENT(Material.NETHERITE_SCRAP, "Ancient Fragment", ChatColor.GOLD),
    SOULKEEPER_TROPHY(Material.DISC_FRAGMENT_5, "Soulkeeper Trophy", ChatColor.YELLOW),
    WEAPON_HILT(Material.BLAZE_ROD, "Legendary Weapon Hilt", ChatColor.RED);

    public final Material material;
    public final String display;
    public final ChatColor color;

    Component(Material material, String display, ChatColor color) {
        this.material = material;
        this.display = display;
        this.color = color;
    }

    public static Component parse(String s) {
        if (s == null) return null;
        try {
            return valueOf(s.trim().toUpperCase().replace(' ', '_'));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
