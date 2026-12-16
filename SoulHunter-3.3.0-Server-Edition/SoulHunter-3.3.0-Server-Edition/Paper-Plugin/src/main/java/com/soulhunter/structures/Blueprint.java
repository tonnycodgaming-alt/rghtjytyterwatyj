package com.soulhunter.structures;

import java.util.*;

/**
 * Deterministic procedural design for a structure, built from (type, seed). Coordinates are relative to the
 * structure origin (centre of the keep's floor level) before rotation. +z is the front/entrance side.
 *
 * Layout: a walled platform; a courtyard in front containing the trial altar; a keep with a sealed gate, a hall,
 * a sealed treasure vault at the back and a hidden side chamber.
 */
final class Blueprint {
    record Mark(String kind, int x, int y, int z) { }

    static final int W = 20, Z_BACK = -14, Z_FRONT = 30, MAX_Y = 34, MIN_Y = -7;
    static final int[] KEEP_BOX = {-12, 0, -14, 12, 10, 2};
    static final int[] VAULT_BOX = {-4, 0, -12, 4, 4, -7};
    static final int ARENA_X = 0, ARENA_Z = 16;

    final Map<Long, String> blocks = new LinkedHashMap<>();
    final List<Mark> marks = new ArrayList<>();
    private final StructureType t;
    private final String wall, alt, floorA, floorB, pillar, roof, light, seal, foundation;

    private Blueprint(StructureType t) {
        this.t = t;
        wall = StructureType.block(t.wall);
        alt = StructureType.block(t.alt);
        floorA = StructureType.block(t.floorA);
        floorB = StructureType.block(t.floorB);
        pillar = StructureType.block(t.pillar);
        roof = StructureType.block(t.roof);
        light = StructureType.block(t.light);
        seal = StructureType.block(t.seal);
        foundation = StructureType.block(t.foundation);
    }

    static long pack(int x, int y, int z) { return ((x + 256L) << 32) | ((y + 256L) << 16) | (z + 256L); }
    static int ux(long k) { return (int) ((k >> 32) & 0xFFFF) - 256; }
    static int uy(long k) { return (int) ((k >> 16) & 0xFFFF) - 256; }
    static int uz(long k) { return (int) (k & 0xFFFF) - 256; }

    private static final String AIR = "minecraft:air";

    private void set(int x, int y, int z, String b) { blocks.put(pack(x, y, z), b); }

    private void fill(int x1, int y1, int z1, int x2, int y2, int z2, String b) {
        for (int x = Math.min(x1, x2); x <= Math.max(x1, x2); x++)
            for (int y = Math.min(y1, y2); y <= Math.max(y1, y2); y++)
                for (int z = Math.min(z1, z2); z <= Math.max(z1, z2); z++)
                    set(x, y, z, b);
    }

    private void mark(String kind, int x, int y, int z) { marks.add(new Mark(kind, x, y, z)); }

    static Blueprint generate(StructureType type, long seed) {
        Blueprint b = new Blueprint(type);
        b.build(new Random(seed), (int) Math.floorMod(seed, 3L));
        return b;
    }

    private void build(Random rnd, int variant) {
        final int keepH = 9;

        // 1. Clear the whole volume, lay foundation and a checkered floor.
        fill(-W, 0, Z_BACK, W, MAX_Y, Z_FRONT, AIR);
        fill(-W, MIN_Y, Z_BACK, W, -2, Z_FRONT, foundation);
        for (int x = -W; x <= W; x++)
            for (int z = Z_BACK; z <= Z_FRONT; z++)
                set(x, -1, z, ((x + z) & 1) == 0 ? floorA : floorB);

        // 2. Low perimeter wall (height 2) with a wide opening at the front.
        for (int x = -W; x <= W; x++) {
            fill(x, 0, Z_BACK, x, 1, Z_BACK, wall);
            if (Math.abs(x) > 3) fill(x, 0, Z_FRONT, x, 1, Z_FRONT, wall);
        }
        for (int z = Z_BACK; z <= Z_FRONT; z++) {
            fill(-W, 0, z, -W, 1, z, wall);
            fill(W, 0, z, W, 1, z, wall);
        }

        // 3. The keep: solid block, hollowed hall, roof, parapet.
        fill(-12, 0, -14, 12, keepH - 1, 2, wall);
        fill(-8, 0, -12, 8, keepH - 1, 0, AIR);
        fill(-12, keepH, -14, 12, keepH, 2, roof);
        for (int x = -12; x <= 12; x++)
            for (int z = -14; z <= 2; z++)
                if ((x == -12 || x == 12 || z == -14 || z == 2) && ((x + z) & 1) == 0 || t == StructureType.SOUL_SANCTUM && (x == -12 || x == 12 || z == -14 || z == 2))
                    set(x, keepH + 1, z, wall);

        // Hall pillars with lights on top.
        for (int z : new int[]{-9, -5, -1}) {
            for (int x : new int[]{-5, 5}) {
                fill(x, 0, z, x, 7, z, pillar);
                set(x, 8, z, light);
            }
        }

        // 4. Entrance gate (sealed until the altar trial is complete).
        fill(-1, 0, 1, 1, 3, 2, seal);
        for (int x = -1; x <= 1; x++)
            for (int y = 0; y <= 3; y++)
                for (int z = 1; z <= 2; z++)
                    mark("SEAL1", x, y, z);

        // 5. Treasure vault at the back, sealed until the keeper(s) fall.
        fill(-4, 0, -12, 4, 4, -7, wall);
        fill(-3, 0, -12, 3, 3, -8, AIR);
        fill(-1, 0, -7, 1, 2, -7, seal);
        for (int x = -1; x <= 1; x++)
            for (int y = 0; y <= 2; y++)
                mark("SEAL2", x, y, -7);
        for (int x : new int[]{-2, 0, 2}) {
            set(x, 0, -11, "minecraft:chest");
            mark("CHEST", x, 0, -11);
        }
        set(-3, 0, -11, light);
        set(3, 0, -11, light);

        // 6. Hidden side chamber behind the west wall of the hall.
        fill(-11, 0, -8, -10, 2, -6, AIR);
        set(-11, 0, -7, "minecraft:chest");
        mark("SECRET_CHEST", -11, 0, -7);
        set(-9, 0, -7, wall);
        set(-9, 1, -7, wall);
        mark("SECRET_SEAL", -9, 0, -7);
        mark("SECRET_SEAL", -9, 1, -7);
        set(-9, 2, -7, alt);
        mark("SECRET_BUTTON", -9, 2, -7);

        // 7. Keepers wait inside the hall.
        mark("KEEPER_SPAWN", 0, 0, -3);
        if (t.keepers >= 2) mark("KEEPER_SPAWN", 3, 0, -3);

        // 8. Courtyard: altar, ring of pillars, gate pillars.
        set(ARENA_X, 0, ARENA_Z, "minecraft:lodestone");
        mark("ALTAR", ARENA_X, 0, ARENA_Z);
        mark("ARENA", ARENA_X, 0, ARENA_Z);
        for (int dx = -1; dx <= 1; dx++)
            for (int dz = -1; dz <= 1; dz++)
                if (dx != 0 || dz != 0) set(ARENA_X + dx, -1, ARENA_Z + dz, seal);
        int spacing = 5 + variant;
        for (int z = 6; z <= 28; z += spacing) {
            for (int x : new int[]{-14, 14}) {
                fill(x, 0, z, x, 5, z, pillar);
                set(x, 6, z, light);
            }
        }
        for (int x : new int[]{-3, 3}) {
            fill(x, 0, 4, x, 7, 4, pillar);
            set(x, 8, 4, light);
        }

        // 9. Type-specific silhouette so each family is recognisable from afar.
        switch (t) {
            case SOUL_SANCTUM -> {
                int tiers = 3 + variant;
                for (int i = 0; i < tiers; i++) {
                    int hx = 10 - 2 * i, hz = 8 - 2 * i;
                    if (hx < 1 || hz < 1) break;
                    fill(-hx, keepH + 1 + 2 * i, -6 - hz, hx, keepH + 2 + 2 * i, -6 + hz, i % 2 == 0 ? roof : wall);
                }
                set(0, keepH + 2 + 2 * tiers, -6, light);
            }
            case CORRUPTED_FORTRESS -> {
                for (int cx : new int[]{-14, 14}) {
                    for (int cz : new int[]{-12, 0}) {
                        fill(cx - 2, 0, cz - 2, cx + 2, 15 + variant, cz + 2, wall);
                        for (int x = cx - 2; x <= cx + 2; x++)
                            for (int z = cz - 2; z <= cz + 2; z++)
                                if (((x + z) & 1) == 0) set(x, 16 + variant, z, wall);
                        set(cx, 16 + variant, cz, light);
                    }
                }
            }
            case VOID_CITADEL -> {
                for (int cx : new int[]{-11, 11}) {
                    for (int cz : new int[]{-13, 1}) {
                        for (int h = 0; h < 24 + 3 * variant; h++) {
                            int r = h < 8 ? 2 : h < 16 ? 1 : 0;
                            fill(cx - r, h, cz - r, cx + r, h, cz + r, pillar);
                        }
                        set(cx, 24 + 3 * variant, cz, light);
                    }
                }
            }
            case FROZEN_RELIQUARY -> {
                for (int i = 0; i < 14 + variant * 3; i++) {
                    int x = rnd.nextInt(2 * W - 4) - W + 2;
                    int z = Z_BACK + 2 + rnd.nextInt(Z_FRONT - Z_BACK - 4);
                    if (x > -13 && x < 13 && z > -15 && z < 3) continue; // not through the keep
                    if (Math.abs(x - ARENA_X) < 4 && Math.abs(z - ARENA_Z) < 4) continue; // keep the altar clear
                    int h = 5 + rnd.nextInt(9);
                    for (int y = 0; y < h; y++) {
                        int r = y < h / 2 ? 1 : 0;
                        fill(x - r, y, z - r, x + r, y, z + r, y % 3 == 0 ? alt : roof);
                    }
                }
            }
            case ANCIENT_VAULT -> {
                for (int x = -12; x <= 12; x += 4) {
                    fill(x, keepH + 1, 2, x, keepH + 3 + variant, 2, pillar);
                    set(x, keepH + 4 + variant, 2, light);
                }
                fill(-13, 0, -14, -13, 6, 2, pillar);
                fill(13, 0, -14, 13, 6, 2, pillar);
            }
        }

        // 10. Weathering: scatter alternative blocks across the walls.
        for (Map.Entry<Long, String> e : new ArrayList<>(blocks.entrySet())) {
            if (e.getValue().equals(wall) && rnd.nextInt(9) == 0) {
                long k = e.getKey();
                // Never alter the hidden-room camouflage cells; they must match the surrounding wall.
                if (ux(k) == -9 && uz(k) == -7 && uy(k) <= 2) continue;
                blocks.put(k, alt);
            }
        }
    }
}
