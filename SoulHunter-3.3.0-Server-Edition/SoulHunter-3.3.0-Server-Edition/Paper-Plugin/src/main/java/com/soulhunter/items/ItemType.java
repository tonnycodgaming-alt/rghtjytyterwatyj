package com.soulhunter.items;

import org.bukkit.ChatColor;
import org.bukkit.Material;

/** Every "special item" a player can own (max one at a time). */
public enum ItemType {
    SOULREAPER(Kind.WEAPON, Material.NETHERITE_SWORD, "Soulreaper", ChatColor.DARK_PURPLE, 35,
            "Right-click: Strength I for 4s."),
    FROSTBITE(Kind.WEAPON, Material.DIAMOND_SWORD, "Frostbite", ChatColor.AQUA, 30,
            "Right-click: Slowness II for 2.5s on enemies within 4 blocks."),
    VOIDBREAKER(Kind.WEAPON, Material.NETHERITE_AXE, "Voidbreaker", ChatColor.DARK_GRAY, 55,
            "Right-click: 4 damage and knockback within 4 blocks."),
    BLOODTHORN(Kind.WEAPON, Material.NETHERITE_SWORD, "Bloodthorn", ChatColor.DARK_RED, 45,
            "Right-click: Strength I for 5s and Speed I for 4s."),
    SOUL_SOVEREIGN(Kind.WEAPON, Material.NETHERITE_SWORD, "Soul Sovereign", ChatColor.GOLD, 65,
            "Right-click: 3 damage and Weakness I (3s) to enemies; Resistance I (2.5s) for you."),
    ENDBRINGER(Kind.WEAPON, Material.MACE, "The Endbringer", ChatColor.LIGHT_PURPLE, 120,
            "Dragonfall: 6 damage and knockback within 5 blocks; Resistance I (4s); Dragon Breath shockwave."),
    HEART_OF_THE_FALLEN(Kind.RELIC, Material.HEART_OF_THE_SEA, "Heart of the Fallen", ChatColor.RED, 45,
            "Right-click: Resistance II (5s) and Regeneration II (4s)."),
    VOID_COMPASS(Kind.RELIC, Material.COMPASS, "Void Compass", ChatColor.DARK_AQUA, 60,
            "Right-click: points your compass at the nearest Ravager."),
    SOUL_LANTERN(Kind.RELIC, Material.SOUL_LANTERN, "Soul Lantern", ChatColor.GREEN, 60,
            "Right-click: highlights nearby dropped items; Night Vision for 8s."),
    ANCIENT_CORE(Kind.RELIC, Material.NETHER_STAR, "Ancient Core", ChatColor.YELLOW, 60,
            "Right-click: Resistance II (5s) and Strength I (4s)."),
    // Not a vanilla trident on purpose: a real trident would be thrown on right-click and would count
    // towards its own activation cost.
    TRIDENT_FESTIVAL(Kind.FESTIVAL, Material.NAUTILUS_SHELL, "Trident Festival", ChatColor.BLUE, 60,
            "Right-click: consumes tridents and calls down a storm."),
    DROWNED_GOD_TRIDENT(Kind.WEAPON, Material.TRIDENT, "Drowned God", ChatColor.DARK_AQUA, 45,
            "A craftable tide-forged trident. Throw normally; sneak + right-click to unleash a tidal surge.");

    public enum Kind { WEAPON, RELIC, FESTIVAL }

    public final Kind kind;
    public final Material material;
    public final String display;
    public final ChatColor color;
    public final int defaultCooldown;
    public final String description;

    ItemType(Kind kind, Material material, String display, ChatColor color, int cd, String description) {
        this.kind = kind;
        this.material = material;
        this.display = display;
        this.color = color;
        this.defaultCooldown = cd;
        this.description = description;
    }

    public static ItemType parse(String s) {
        if (s == null) return null;
        try {
            return valueOf(s.trim().toUpperCase().replace(' ', '_'));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
