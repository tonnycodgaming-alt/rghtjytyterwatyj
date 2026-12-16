package com.soulhunter.structures;

import com.soulhunter.trials.TrialManager;
import org.bukkit.Material;

/** The five rare structure families and their visual palettes. Block names are resolved at runtime with fallbacks. */
public enum StructureType {
    SOUL_SANCTUM("Soul Sanctum", "DEEPSLATE_BRICKS", "CRACKED_DEEPSLATE_BRICKS", "POLISHED_BLACKSTONE", "POLISHED_DEEPSLATE",
            "POLISHED_DEEPSLATE", "DEEPSLATE_TILES", "SOUL_LANTERN", "CRYING_OBSIDIAN", "BLACKSTONE",
            TrialManager.Theme.DEFAULT, TrialManager.Tier.CATACLYSM, 1),
    ANCIENT_VAULT("Ancient Vault", "TUFF_BRICKS", "CHISELED_TUFF", "POLISHED_TUFF", "TUFF_BRICKS",
            "CHISELED_TUFF_BRICKS", "OXIDIZED_CUT_COPPER", "LANTERN", "IRON_BLOCK", "TUFF",
            TrialManager.Theme.VAULT, TrialManager.Tier.CATACLYSM, 2),
    CORRUPTED_FORTRESS("Corrupted Fortress", "NETHER_BRICKS", "CRACKED_NETHER_BRICKS", "BLACKSTONE", "POLISHED_BLACKSTONE_BRICKS",
            "CHISELED_NETHER_BRICKS", "RED_NETHER_BRICKS", "SHROOMLIGHT", "OBSIDIAN", "BLACKSTONE",
            TrialManager.Theme.FORTRESS, TrialManager.Tier.CATACLYSM, 1),
    VOID_CITADEL("Void Citadel", "END_STONE_BRICKS", "PURPUR_BLOCK", "OBSIDIAN", "PURPUR_BLOCK",
            "PURPUR_PILLAR", "PURPUR_BLOCK", "SEA_LANTERN", "CRYING_OBSIDIAN", "END_STONE_BRICKS",
            TrialManager.Theme.VOID, TrialManager.Tier.APOCALYPSE, 2),
    FROZEN_RELIQUARY("Frozen Reliquary", "PACKED_ICE", "BLUE_ICE", "SNOW_BLOCK", "PACKED_ICE",
            "BLUE_ICE", "PACKED_ICE", "SEA_LANTERN", "CRYING_OBSIDIAN", "STONE",
            TrialManager.Theme.FROZEN, TrialManager.Tier.CATACLYSM, 1);

    public final String display;
    public final String wall, alt, floorA, floorB, pillar, roof, light, seal, foundation;
    public final TrialManager.Theme theme;
    public final TrialManager.Tier defaultTier;
    public final int keepers;

    StructureType(String display, String wall, String alt, String floorA, String floorB, String pillar, String roof,
                  String light, String seal, String foundation, TrialManager.Theme theme, TrialManager.Tier tier, int keepers) {
        this.display = display;
        this.wall = wall;
        this.alt = alt;
        this.floorA = floorA;
        this.floorB = floorB;
        this.pillar = pillar;
        this.roof = roof;
        this.light = light;
        this.seal = seal;
        this.foundation = foundation;
        this.theme = theme;
        this.defaultTier = tier;
        this.keepers = keepers;
    }

    /** Resolves a block name to a namespaced key, falling back to stone if this server version lacks it. */
    public static String block(String name) {
        Material m = Material.matchMaterial(name);
        if (m == null || !m.isBlock()) m = Material.STONE;
        return m.getKey().toString();
    }

    public static StructureType parse(String s) {
        if (s == null) return null;
        try {
            return valueOf(s.trim().toUpperCase().replace(' ', '_'));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
