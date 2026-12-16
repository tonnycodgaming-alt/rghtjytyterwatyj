package com.soulhunter.structures;

import com.soulhunter.SoulHunterPlugin;
import com.soulhunter.items.LootTable;
import com.soulhunter.trials.TrialManager;
import com.soulhunter.util.Fx;
import org.bukkit.*;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.block.Block;
import org.bukkit.block.Container;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.*;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockBurnEvent;
import org.bukkit.event.block.BlockFromToEvent;
import org.bukkit.event.block.BlockIgniteEvent;
import org.bukkit.event.block.BlockSpreadEvent;
import org.bukkit.event.inventory.InventoryMoveItemEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.player.PlayerBucketEmptyEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scheduler.BukkitRunnable;

import java.sql.*;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Rare, trial-locked structures.
 *
 * Flow: find structure -> activate the altar -> complete its trial -> entrance seal opens -> defeat the Vault
 * Keeper(s) -> vault seal opens and chests fill (exactly once) -> optional hidden room.
 *
 * Everything inside a structure's bounds is protected from players (break/place/buckets/explosions), and
 * teleporting into locked interiors is refused, so the challenge cannot be skipped by tunnelling or pearls.
 */
public final class StructureManager implements Listener {
    public enum State { BUILDING, LOCKED, TRIAL, KEEPER, OPEN }

    public static final class Structure {
        public int id;
        public StructureType type;
        public String world;
        public int ox, oy, oz, rot;
        public long seed;
        public State state = State.BUILDING;
        public boolean secretOpen;
        public boolean lootFilled;
        public int[] bounds, keepBox, vaultBox;
        public final Map<String, List<int[]>> marks = new HashMap<>();

        List<int[]> marks(String kind) { return marks.getOrDefault(kind, List.of()); }
    }

    private final SoulHunterPlugin plugin;
    private final NamespacedKey keeperKey;
    private final Map<Integer, Structure> structures = new LinkedHashMap<>();
    private final List<Location> pending = new ArrayList<>();
    // Permanent world-level reservation; removing/resetting a Citadel never permits another spawn.
    private final Set<UUID> pendingCitadelWorlds = new HashSet<>();
    private final Map<Integer, ActiveSchematicBuild> activeSchematicBuilds = new HashMap<>();

    private static final class ActiveSchematicBuild {
        final Structure structure;
        final World world;
        final int minCx, maxCx, minCz, maxCz;
        final int minX, minY, minZ, maxX, maxY, maxZ;
        final int chunksX, chunksZ;
        final com.sk89q.worldedit.session.ClipboardHolder holder;
        final boolean ignoreAir;
        long nextSlice;
        long lastProgressSlice;
        final long totalSlices;
        BukkitRunnable task;

        ActiveSchematicBuild(Structure structure, World world, int minCx, int maxCx, int minCz, int maxCz,
                             int minX, int minY, int minZ, int maxX, int maxY, int maxZ,
                             int chunksX, int chunksZ, com.sk89q.worldedit.session.ClipboardHolder holder,
                             boolean ignoreAir) {
            this.structure = structure; this.world = world;
            this.minCx = minCx; this.maxCx = maxCx; this.minCz = minCz; this.maxCz = maxCz;
            this.minX = minX; this.minY = minY; this.minZ = minZ;
            this.maxX = maxX; this.maxY = maxY; this.maxZ = maxZ;
            this.chunksX = chunksX; this.chunksZ = chunksZ;
            this.holder = holder; this.ignoreAir = ignoreAir;
            this.totalSlices = (long) (maxY - minY + 1) * chunksX * chunksZ;
        }
    }

    public StructureManager(SoulHunterPlugin plugin) {
        this.plugin = plugin;
        this.keeperKey = new NamespacedKey(plugin, "structure_keeper");
        createTables();
        load();
    }

    /** Cancels active schematic jobs and releases plugin chunk tickets during shutdown. */
    public void shutdown() {
        for (ActiveSchematicBuild build : new ArrayList<>(activeSchematicBuilds.values())) {
            if (build.task != null) build.task.cancel();
            releaseTickets(build.world, build.minCx, build.maxCx, build.minCz, build.maxCz);
        }
        activeSchematicBuilds.clear();
        // Also releases tickets held by procedural builds or asynchronous clipboard reads.
        for (World world : Bukkit.getWorlds()) world.removePluginChunkTickets(plugin);
    }

    // ------------------------------------------------------------ persistence

    private Connection c() { return plugin.db().conn(); }

    private void createTables() {
        try (Statement s = c().createStatement()) {
            s.executeUpdate("CREATE TABLE IF NOT EXISTS structures(id INTEGER PRIMARY KEY AUTOINCREMENT, type TEXT NOT NULL, world TEXT NOT NULL, ox INTEGER, oy INTEGER, oz INTEGER, rot INTEGER, seed INTEGER, state TEXT NOT NULL, secret_open INTEGER NOT NULL DEFAULT 0, loot_filled INTEGER NOT NULL DEFAULT 0, bounds TEXT, keep_box TEXT, vault_box TEXT, created_ms INTEGER)");
            s.executeUpdate("CREATE TABLE IF NOT EXISTS structure_blocks(structure_id INTEGER NOT NULL, kind TEXT NOT NULL, x INTEGER, y INTEGER, z INTEGER)");
            s.executeUpdate("CREATE TABLE IF NOT EXISTS structure_unique_worlds(world TEXT PRIMARY KEY, structure_id INTEGER NOT NULL, claimed_ms INTEGER NOT NULL)");
            // Existing Citadels consume the world's one permitted generation permanently.
            s.executeUpdate("INSERT OR IGNORE INTO structure_unique_worlds(world,structure_id,claimed_ms) SELECT world,MIN(id),MIN(COALESCE(created_ms,0)) FROM structures WHERE type='VOID_CITADEL' GROUP BY world");
        } catch (SQLException e) {
            plugin.getLogger().severe("Structure tables failed: " + e.getMessage());
        }
        boolean addedLootFlag = false;
        try (Statement s = c().createStatement()) {
            s.executeUpdate("ALTER TABLE structures ADD COLUMN loot_filled INTEGER NOT NULL DEFAULT 0");
            addedLootFlag = true;
        } catch (SQLException ignored) { /* Column already exists on a migrated database. */ }
        if (addedLootFlag) {
            // Legacy OPEN records were already treated as looted by the previous release; do not erase their chests.
            plugin.db().update("UPDATE structures SET loot_filled=1 WHERE state='OPEN'");
        }
    }

    private static String box(int[] b) { return b[0] + "," + b[1] + "," + b[2] + "," + b[3] + "," + b[4] + "," + b[5]; }

    private static int[] unbox(String s) {
        String[] p = s.split(",");
        int[] out = new int[6];
        for (int i = 0; i < 6; i++) out[i] = Integer.parseInt(p[i].trim());
        return out;
    }

    private void load() {
        try (Statement s = c().createStatement(); ResultSet r = s.executeQuery("SELECT * FROM structures")) {
            while (r.next()) {
                Structure st = new Structure();
                st.id = r.getInt("id");
                st.type = StructureType.parse(r.getString("type"));
                st.world = r.getString("world");
                st.ox = r.getInt("ox"); st.oy = r.getInt("oy"); st.oz = r.getInt("oz");
                st.rot = r.getInt("rot");
                st.seed = r.getLong("seed");
                st.state = State.valueOf(r.getString("state"));
                st.secretOpen = r.getInt("secret_open") != 0;
                st.lootFilled = r.getInt("loot_filled") != 0;
                st.bounds = unbox(r.getString("bounds"));
                st.keepBox = unbox(r.getString("keep_box"));
                st.vaultBox = unbox(r.getString("vault_box"));
                if (st.type == null) continue;
                if (st.state == State.TRIAL) st.state = State.LOCKED; // trials do not survive restarts
                structures.put(st.id, st);
            }
        } catch (Exception e) {
            plugin.getLogger().severe("Structure load failed: " + e.getMessage());
        }
        try (Statement s = c().createStatement(); ResultSet r = s.executeQuery("SELECT structure_id,kind,x,y,z FROM structure_blocks")) {
            while (r.next()) {
                Structure st = structures.get(r.getInt(1));
                if (st != null) st.marks.computeIfAbsent(r.getString(2), k -> new ArrayList<>()).add(new int[]{r.getInt(3), r.getInt(4), r.getInt(5)});
            }
        } catch (SQLException e) {
            plugin.getLogger().severe("Structure block load failed: " + e.getMessage());
        }
        // Finish any build that was interrupted by a restart.
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            for (Structure st : structures.values()) {
                if (st.state == State.BUILDING) startBuild(st);
                else if (st.state == State.OPEN && !st.lootFilled) openVault(st);
            }
        }, 100L);
        plugin.getLogger().info("Loaded " + structures.size() + " rare structure(s).");
    }

    private boolean hasCitadelClaim(World world) {
        try (PreparedStatement p = c().prepareStatement("SELECT 1 FROM structure_unique_worlds WHERE world=? OR world=? UNION SELECT 1 FROM structures WHERE type='VOID_CITADEL' AND world=? LIMIT 1")) {
            // New claims use the immutable world UUID. Name and structure-row checks recognise legacy records too.
            p.setString(1, world.getUID().toString());
            p.setString(2, world.getName());
            p.setString(3, world.getName());
            try (ResultSet r = p.executeQuery()) { return r.next(); }
        } catch (SQLException e) {
            plugin.getLogger().severe("Could not check Void Citadel uniqueness: " + e.getMessage());
            return true; // Fail closed if persistence cannot be checked.
        }
    }

    private void persistState(Structure s) {
        plugin.db().update("UPDATE structures SET state=?, secret_open=?, loot_filled=? WHERE id=?",
                s.state.name(), s.secretOpen ? 1 : 0, s.lootFilled ? 1 : 0, s.id);
    }

    private void setState(Structure s, State st) {
        s.state = st;
        persistState(s);
    }

    // ------------------------------------------------------------ public API

    public Collection<Structure> all() { return structures.values(); }
    public Structure get(int id) { return structures.get(id); }

    public Location location(Structure s) {
        World w = Bukkit.getWorld(s.world);
        return w == null ? null : new Location(w, s.ox + 0.5, s.oy, s.oz + 0.5);
    }

    public boolean remove(int id) {
        Structure s = structures.remove(id);
        if (s == null) return false;
        plugin.db().update("DELETE FROM structures WHERE id=?", id);
        plugin.db().update("DELETE FROM structure_blocks WHERE structure_id=?", id);
        return true;
    }

    /** Rebuilds the structure from scratch, refreshing its configured bounds and gameplay markers. */
    public boolean reset(int id) {
        Structure s = structures.get(id);
        if (s == null) return false;
        ActiveSchematicBuild active = activeSchematicBuilds.remove(id);
        if (active != null) {
            if (active.task != null) active.task.cancel();
            releaseTickets(active.world, active.minCx, active.maxCx, active.minCz, active.maxCz);
        }
        if (!refreshLayoutForReset(s)) return false;
        World w = Bukkit.getWorld(s.world);
        if (w != null) {
            for (Entity e : w.getNearbyEntities(centerOf(s), 45, 40, 45)) {
                Integer kid = e.getPersistentDataContainer().get(keeperKey, PersistentDataType.INTEGER);
                if (kid != null && kid == id) e.remove();
            }
        }
        s.secretOpen = false;
        s.lootFilled = false;
        setState(s, State.BUILDING);
        startBuild(s);
        return true;
    }

    /** Rebuilds marker/bounds metadata from the current config while preserving the structure's saved rotation. */
    private boolean refreshLayoutForReset(Structure current) {
        Structure layout = new Structure();
        layout.id = current.id; layout.type = current.type; layout.world = current.world;
        layout.ox = current.ox; layout.oy = current.oy; layout.oz = current.oz;
        layout.rot = current.rot; layout.seed = current.seed;
        int[] proceduralBounds = new int[]{-Blueprint.W, Blueprint.MIN_Y, Blueprint.Z_BACK, Blueprint.W, Blueprint.MAX_Y, Blueprint.Z_FRONT};
        if (schematicConfigured(layout.type)) {
            String rotationSetting = plugin.getConfig().getString(cfg(layout.type, "schematic-rotation"), "RANDOM");
            if (!rotationSetting.equalsIgnoreCase("RANDOM")) layout.rot = 0;
            int[] configuredBounds = configuredBox(layout.type, "schematic-bounds");
            if (configuredBounds == null) {
                plugin.getLogger().severe("Cannot reset structure #" + current.id + ": schematic-bounds must contain six valid integers.");
                return false;
            }
            layout.bounds = rotBox(configuredBounds, layout.rot, layout.ox, layout.oy, layout.oz);
            int[] keep = configuredBox(layout.type, "schematic-keep-box");
            int[] vault = configuredBox(layout.type, "schematic-vault-box");
            if (keep != null && !boxContained(keep, configuredBounds)) keep = null;
            if (vault != null && !boxContained(vault, configuredBounds)) vault = null;
            layout.keepBox = rotBox(keep != null ? keep : configuredBounds, layout.rot, layout.ox, layout.oy, layout.oz);
            layout.vaultBox = rotBox(vault != null ? vault : configuredBounds, layout.rot, layout.ox, layout.oy, layout.oz);
            if (!loadConfiguredMarkers(layout, layout.type, layout.rot, layout.ox, layout.oy, layout.oz)) return false;
        } else {
            layout.bounds = rotBox(proceduralBounds, layout.rot, layout.ox, layout.oy, layout.oz);
            layout.keepBox = rotBox(Blueprint.KEEP_BOX, layout.rot, layout.ox, layout.oy, layout.oz);
            layout.vaultBox = rotBox(Blueprint.VAULT_BOX, layout.rot, layout.ox, layout.oy, layout.oz);
            Blueprint bp = Blueprint.generate(layout.type, layout.seed);
            for (Blueprint.Mark mark : bp.marks) {
                int[] r = rot(mark.x(), mark.z(), layout.rot);
                layout.marks.computeIfAbsent(mark.kind(), ignored -> new ArrayList<>())
                        .add(new int[]{layout.ox + r[0], layout.oy + mark.y(), layout.oz + r[1]});
            }
        }

        Connection connection = c();
        boolean previousAutoCommit = true;
        try {
            previousAutoCommit = connection.getAutoCommit();
            connection.setAutoCommit(false);
            try (PreparedStatement update = connection.prepareStatement("UPDATE structures SET rot=?,bounds=?,keep_box=?,vault_box=? WHERE id=?")) {
                update.setInt(1, layout.rot); update.setString(2, box(layout.bounds)); update.setString(3, box(layout.keepBox));
                update.setString(4, box(layout.vaultBox)); update.setInt(5, layout.id); update.executeUpdate();
            }
            try (PreparedStatement delete = connection.prepareStatement("DELETE FROM structure_blocks WHERE structure_id=?")) {
                delete.setInt(1, layout.id); delete.executeUpdate();
            }
            try (PreparedStatement insert = connection.prepareStatement("INSERT INTO structure_blocks(structure_id,kind,x,y,z) VALUES(?,?,?,?,?)")) {
                for (Map.Entry<String, List<int[]>> entry : layout.marks.entrySet()) {
                    for (int[] pos : entry.getValue()) {
                        insert.setInt(1, layout.id); insert.setString(2, entry.getKey());
                        insert.setInt(3, pos[0]); insert.setInt(4, pos[1]); insert.setInt(5, pos[2]);
                        insert.addBatch();
                    }
                }
                insert.executeBatch();
            }
            connection.commit();
        } catch (SQLException ex) {
            try { connection.rollback(); } catch (SQLException ignored) { }
            plugin.getLogger().severe("Could not refresh structure #" + current.id + " marker metadata: " + ex.getMessage());
            return false;
        } finally {
            try { connection.setAutoCommit(previousAutoCommit); } catch (SQLException ignored) { }
        }
        current.rot = layout.rot; current.bounds = layout.bounds; current.keepBox = layout.keepBox; current.vaultBox = layout.vaultBox;
        current.marks.clear();
        for (Map.Entry<String, List<int[]>> entry : layout.marks.entrySet()) {
            List<int[]> copy = new ArrayList<>();
            for (int[] pos : entry.getValue()) copy.add(pos.clone());
            current.marks.put(entry.getKey(), copy);
        }
        return true;
    }

    /** Admin: place a structure at the player's feet, ignoring spacing and terrain rules. */
    public boolean spawnAt(Player p, StructureType type) {
        Location l = p.getLocation();
        return createAt(type, l.getWorld(), l.getBlockX(), l.getBlockY(), l.getBlockZ(), ThreadLocalRandom.current().nextLong(), ThreadLocalRandom.current().nextInt(4));
    }

    public boolean blocksTeleportInto(Location to) {
        Structure s = at(to, 0);
        if (s == null) return false;
        if (s.state == State.LOCKED || s.state == State.TRIAL) return inBox(to, s.keepBox);
        if (s.state == State.KEEPER || s.state == State.BUILDING) return inBox(to, s.vaultBox);
        return false;
    }

    // ------------------------------------------------------------ generation

    private String cfg(StructureType t, String key) { return "structures.types." + t.name() + "." + key; }

    @EventHandler
    public void chunkLoad(ChunkLoadEvent e) {
        // ChunkLoadEvent is the plugin-side equivalent of a natural structure placement hook:
        // only newly generated chunks are eligible, never chunks loaded from an existing world.
        if (!e.isNewChunk() || !plugin.getConfig().getBoolean("structures.enabled", true)) return;

        World w = e.getWorld();
        int chunkX = e.getChunk().getX();
        int chunkZ = e.getChunk().getZ();
        int ox = chunkX * 16 + 8;
        int oz = chunkZ * 16 + 8;

        // Derive the roll from the world seed and chunk coordinates. This keeps the decision
        // stable across restarts and independent of chunk-generation/load order.
        SplittableRandom random = new SplittableRandom(chunkRollSeed(w.getSeed(), chunkX, chunkZ));
        double chance = Math.max(0.0, Math.min(1.0,
                plugin.getConfig().getDouble("structures.chunk-chance", 0.00035)));
        if (random.nextDouble() >= chance) return;

        StructureType type = pickType(w, ox, oz, random);
        if (type == null) return;
        long structureSeed = random.nextLong();
        int rotation = random.nextInt(4);
        Bukkit.getScheduler().runTask(plugin,
                () -> tryGenerate(type, w, ox, oz, structureSeed, rotation));
    }

    private static long chunkRollSeed(long worldSeed, int chunkX, int chunkZ) {
        long value = worldSeed
                ^ ((long) chunkX * 341873128712L)
                ^ ((long) chunkZ * 132897987541L)
                ^ 0x534F554C48554E54L;
        value = (value ^ (value >>> 30)) * 0xBF58476D1CE4E5B9L;
        value = (value ^ (value >>> 27)) * 0x94D049BB133111EBL;
        return value ^ (value >>> 31);
    }

    private StructureType pickType(World w, int x, int z, SplittableRandom random) {
        String biome = w.getBiome(x, 64, z).getKey().toString().toLowerCase();
        boolean cold = biome.contains("snow") || biome.contains("frozen") || biome.contains("ice") || biome.contains("peak") || biome.contains("grove");
        int total = 0;
        Map<StructureType, Integer> weights = new LinkedHashMap<>();
        for (StructureType t : StructureType.values()) {
            if (!plugin.getConfig().getBoolean(cfg(t, "enabled"), true)) continue;
            if (!plugin.getConfig().getStringList(cfg(t, "worlds")).contains(w.getName())) continue;
            if (t == StructureType.FROZEN_RELIQUARY && !cold) continue;
            int weight = plugin.getConfig().getInt(cfg(t, "weight"), 10);
            if (weight <= 0) continue;
            weights.put(t, weight);
            total += weight;
        }
        if (total == 0) return null;
        int roll = random.nextInt(total);
        for (Map.Entry<StructureType, Integer> en : weights.entrySet()) {
            roll -= en.getValue();
            if (roll < 0) return en.getKey();
        }
        return null;
    }

    private void tryGenerate(StructureType type, World w, int ox, int oz, long structureSeed, int rotation) {
        double spacing = plugin.getConfig().getDouble("structures.min-spacing", 1500);
        double fromOrigin = plugin.getConfig().getDouble(cfg(type, "min-distance-from-origin"), 400);
        if (Math.hypot(ox, oz) < fromOrigin) return;

        boolean uniqueCitadel = type == StructureType.VOID_CITADEL;
        if (uniqueCitadel && (hasCitadelClaim(w) || !pendingCitadelWorlds.add(w.getUID()))) return;
        for (Structure s : structures.values()) {
            if (s.world.equals(w.getName()) && Math.hypot(s.ox - ox, s.oz - oz) < spacing) {
                if (uniqueCitadel) pendingCitadelWorlds.remove(w.getUID());
                return;
            }
        }
        for (Location p : pending) if (p.getWorld().equals(w) && Math.hypot(p.getX() - ox, p.getZ() - oz) < spacing) {
            if (uniqueCitadel) pendingCitadelWorlds.remove(w.getUID());
            return;
        }
        Location origin = new Location(w, ox, 0, oz);
        pending.add(origin);

        // Load every chunk the footprint may touch (any rotation fits within 31 blocks), then judge the terrain.
        List<CompletableFuture<Chunk>> loads = new ArrayList<>();
        for (int cx = (ox - 31) >> 4; cx <= (ox + 31) >> 4; cx++)
            for (int cz = (oz - 31) >> 4; cz <= (oz + 31) >> 4; cz++)
                loads.add(w.getChunkAtAsync(cx, cz));
        CompletableFuture.allOf(loads.toArray(new CompletableFuture[0])).whenComplete((v, ex) ->
                Bukkit.getScheduler().runTask(plugin, () -> {
                    pending.remove(origin);
                    if (uniqueCitadel) pendingCitadelWorlds.remove(w.getUID());
                    if (ex != null) return;
                    int[] xs = {-18, 0, 18, -18, 0, 18, -18, 0, 18};
                    int[] zs = {-12, -12, -12, 8, 8, 8, 28, 28, 28};
                    int min = Integer.MAX_VALUE, max = Integer.MIN_VALUE;
                    for (int i = 0; i < xs.length; i++) {
                        int h = w.getHighestBlockYAt(ox + xs[i], oz + zs[i], HeightMap.MOTION_BLOCKING_NO_LEAVES);
                        Block top = w.getBlockAt(ox + xs[i], h, oz + zs[i]);
                        if (top.isLiquid() || top.getType().isAir()) return; // water, lava or void: reject
                        min = Math.min(min, h);
                        max = Math.max(max, h);
                    }
                    if (max - min > plugin.getConfig().getInt("structures.max-terrain-variation", 6)) return;
                    for (Structure s : structures.values()) {
                        if (s.world.equals(w.getName()) && Math.hypot(s.ox - ox, s.oz - oz) < spacing) return;
                    }
                    createAt(type, w, ox, max + 1, oz, structureSeed, rotation);
                }));
    }

    private static int[] rot(int x, int z, int r) {
        return switch (r & 3) {
            case 1 -> new int[]{-z, x};
            case 2 -> new int[]{-x, -z};
            case 3 -> new int[]{z, -x};
            default -> new int[]{x, z};
        };
    }

    private int[] rotBox(int[] b, int r, int ox, int oy, int oz) {
        int[] a = rot(b[0], b[2], r), c = rot(b[3], b[5], r);
        return new int[]{ox + Math.min(a[0], c[0]), oy + b[1], oz + Math.min(a[1], c[1]),
                ox + Math.max(a[0], c[0]), oy + b[4], oz + Math.max(a[1], c[1])};
    }

    private static boolean boxContained(int[] inner, int[] outer) {
        return inner[0] >= outer[0] && inner[1] >= outer[1] && inner[2] >= outer[2]
                && inner[3] <= outer[3] && inner[4] <= outer[4] && inner[5] <= outer[5];
    }

    /** Reads [minX,minY,minZ,maxX,maxY,maxZ] relative to the schematic paste origin. */
    private int[] configuredBox(StructureType type, String key) {
        List<Integer> values = plugin.getConfig().getIntegerList(cfg(type, key));
        if (values.size() != 6) return null;
        int[] box = values.stream().mapToInt(Integer::intValue).toArray();
        if (box[0] > box[3] || box[1] > box[4] || box[2] > box[5]) return null;
        return box;
    }

    /**
     * For a custom schematic, all mechanics markers must be explicitly mapped in config.yml.
     * Each entry is a relative [x,y,z] coordinate, and every kind accepts a list of coordinates.
     */
    private boolean loadConfiguredMarkers(Structure s, StructureType type, int rotation, int ox, int oy, int oz) {
        org.bukkit.configuration.ConfigurationSection section = plugin.getConfig().getConfigurationSection(cfg(type, "markers"));
        if (section == null) {
            plugin.getLogger().severe("Refusing to generate custom schematic " + type.name() + ": no markers section is configured.");
            return false;
        }
        boolean valid = true;
        Set<String> seenMarkers = new HashSet<>();
        for (String kind : section.getKeys(false)) {
            List<?> coordinates = section.getList(kind);
            if (coordinates == null) continue;
            for (Object entry : coordinates) {
                if (!(entry instanceof List<?> xyz) || xyz.size() < 3
                        || !(xyz.get(0) instanceof Number x) || !(xyz.get(1) instanceof Number y) || !(xyz.get(2) instanceof Number z)) {
                    plugin.getLogger().warning("Invalid marker coordinate in structures.types." + type.name() + ".markers." + kind + "; expected nested [x,y,z] lists.");
                    valid = false;
                    continue;
                }
                int[] r = rot(x.intValue(), z.intValue(), rotation);
                int[] absolute = new int[]{ox + r[0], oy + y.intValue(), oz + r[1]};
                String markerKey = kind.toUpperCase(Locale.ROOT) + ":" + absolute[0] + "," + absolute[1] + "," + absolute[2];
                if (!seenMarkers.add(markerKey)) {
                    plugin.getLogger().severe("Duplicate " + kind + " marker at " + Arrays.toString(absolute) + " for " + type.name() + ".");
                    valid = false;
                    continue;
                }
                s.marks.computeIfAbsent(kind.toUpperCase(Locale.ROOT), ignored -> new ArrayList<>()).add(absolute);
            }
        }
        for (String required : List.of("ALTAR", "ARENA", "KEEPER_SPAWN", "CHEST", "SEAL1", "SEAL2")) {
            if (s.marks(required).isEmpty()) {
                plugin.getLogger().severe("Custom schematic " + type.name() + " is missing required marker kind " + required + ". Configure it before using this structure.");
                valid = false;
            }
        }
        Set<String> secretChestPositions = new HashSet<>();
        for (int[] pos : s.marks("SECRET_CHEST")) secretChestPositions.add(pos[0] + "," + pos[1] + "," + pos[2]);
        for (int[] pos : s.marks("CHEST")) {
            if (secretChestPositions.contains(pos[0] + "," + pos[1] + "," + pos[2])) {
                plugin.getLogger().severe("A coordinate cannot be both CHEST and SECRET_CHEST in " + type.name() + ".");
                valid = false;
            }
        }
        for (Map.Entry<String, List<int[]>> entry : s.marks.entrySet()) {
            for (int[] pos : entry.getValue()) {
                if (pos[0] < s.bounds[0] || pos[1] < s.bounds[1] || pos[2] < s.bounds[2]
                        || pos[0] > s.bounds[3] || pos[1] > s.bounds[4] || pos[2] > s.bounds[5]) {
                    plugin.getLogger().severe("Custom marker " + entry.getKey() + " at " + Arrays.toString(pos) + " lies outside configured schematic-bounds for " + type.name() + ".");
                    valid = false;
                }
            }
        }
        return valid;
    }

    private boolean createAt(StructureType type, World w, int ox, int oy, int oz, long seed, int rot) {
        if (type == StructureType.VOID_CITADEL && hasCitadelClaim(w)) {
            plugin.getLogger().warning("Refusing to create a second Void Citadel in world " + w.getName());
            return false;
        }
        Blueprint bp = Blueprint.generate(type, seed);
        Structure s = new Structure();
        int effectiveRotation = rot;
        if (schematicConfigured(type)) {
            String configuredRotation = plugin.getConfig().getString(cfg(type, "schematic-rotation"), "RANDOM");
            effectiveRotation = configuredRotation.equalsIgnoreCase("RANDOM") ? rot : 0;
        }
        s.type = type; s.world = w.getName(); s.ox = ox; s.oy = oy; s.oz = oz; s.rot = effectiveRotation; s.seed = seed;
        int[] proceduralBounds = new int[]{-Blueprint.W, Blueprint.MIN_Y, Blueprint.Z_BACK, Blueprint.W, Blueprint.MAX_Y, Blueprint.Z_FRONT};
        int[] configuredBounds = schematicConfigured(type) ? configuredBox(type, "schematic-bounds") : null;
        s.bounds = rotBox(configuredBounds != null ? configuredBounds : proceduralBounds, s.rot, ox, oy, oz);
        int[] configuredKeep = schematicConfigured(type) ? configuredBox(type, "schematic-keep-box") : null;
        int[] configuredVault = schematicConfigured(type) ? configuredBox(type, "schematic-vault-box") : null;
        if (schematicConfigured(type) && configuredBounds == null) {
            plugin.getLogger().severe("Refusing to generate " + type.name() + ": configure schematic-bounds as [minX,minY,minZ,maxX,maxY,maxZ] relative to the clipboard origin.");
            return false;
        }
        int[] safeFallbackBox = configuredBounds != null ? configuredBounds : proceduralBounds;
        if (schematicConfigured(type) && configuredKeep != null && !boxContained(configuredKeep, safeFallbackBox)) {
            plugin.getLogger().warning("Invalid schematic-keep-box for " + type.name() + "; using the full structure bounds.");
            configuredKeep = null;
        }
        if (schematicConfigured(type) && configuredVault != null && !boxContained(configuredVault, safeFallbackBox)) {
            plugin.getLogger().warning("Invalid schematic-vault-box for " + type.name() + "; using the full structure bounds.");
            configuredVault = null;
        }
        s.keepBox = rotBox(configuredKeep != null ? configuredKeep : (schematicConfigured(type) ? safeFallbackBox : Blueprint.KEEP_BOX), s.rot, ox, oy, oz);
        s.vaultBox = rotBox(configuredVault != null ? configuredVault : (schematicConfigured(type) ? safeFallbackBox : Blueprint.VAULT_BOX), s.rot, ox, oy, oz);

        if (schematicConfigured(type)) {
            if (!loadConfiguredMarkers(s, type, s.rot, ox, oy, oz)) return false;
        } else {
            for (Blueprint.Mark m : bp.marks) {
                int[] r = rot(m.x(), m.z(), s.rot);
                s.marks.computeIfAbsent(m.kind(), k -> new ArrayList<>()).add(new int[]{ox + r[0], oy + m.y(), oz + r[1]});
            }
        }
        try (PreparedStatement p = c().prepareStatement("INSERT INTO structures(type,world,ox,oy,oz,rot,seed,state,secret_open,bounds,keep_box,vault_box,created_ms) VALUES(?,?,?,?,?,?,?,'BUILDING',0,?,?,?,?)")) {
            p.setString(1, type.name()); p.setString(2, w.getName());
            p.setInt(3, ox); p.setInt(4, oy); p.setInt(5, oz); p.setInt(6, s.rot); p.setLong(7, seed);
            p.setString(8, box(s.bounds)); p.setString(9, box(s.keepBox)); p.setString(10, box(s.vaultBox));
            p.setLong(11, System.currentTimeMillis());
            p.executeUpdate();
            try (Statement q = c().createStatement(); ResultSet r = q.executeQuery("SELECT last_insert_rowid()")) {
                r.next();
                s.id = r.getInt(1);
            }
            if (type == StructureType.VOID_CITADEL) {
                try (PreparedStatement claim = c().prepareStatement("INSERT OR IGNORE INTO structure_unique_worlds(world,structure_id,claimed_ms) VALUES(?,?,?)")) {
                    claim.setString(1, w.getUID().toString());
                    claim.setInt(2, s.id);
                    claim.setLong(3, System.currentTimeMillis());
                    if (claim.executeUpdate() == 0) {
                        plugin.db().update("DELETE FROM structures WHERE id=?", s.id);
                        plugin.getLogger().warning("A Void Citadel already exists in " + w.getName() + "; discarded duplicate generation attempt.");
                        return false;
                    }
                }
            }
            for (Map.Entry<String, List<int[]>> en : s.marks.entrySet()) {
                for (int[] pos : en.getValue()) {
                    plugin.db().update("INSERT INTO structure_blocks(structure_id,kind,x,y,z) VALUES(?,?,?,?,?)", s.id, en.getKey(), pos[0], pos[1], pos[2]);
                }
            }
        } catch (SQLException e) {
            plugin.getLogger().severe("Could not save structure: " + e.getMessage());
            return false;
        }
        structures.put(s.id, s);
        plugin.getLogger().info("Generating " + type.display + " #" + s.id + " at " + ox + ", " + oy + ", " + oz + " in " + w.getName());
        startBuild(s);
        return true;
    }

    private void startBuild(Structure s) {
        if (activeSchematicBuilds.containsKey(s.id)) return;
        World w = Bukkit.getWorld(s.world);
        if (w == null) { plugin.getLogger().warning("World " + s.world + " not loaded; build of #" + s.id + " postponed."); return; }
        int minCx = s.bounds[0] >> 4, maxCx = s.bounds[3] >> 4, minCz = s.bounds[2] >> 4, maxCz = s.bounds[5] >> 4;
        long chunkCount = (long) (maxCx - minCx + 1) * (maxCz - minCz + 1);
        long maxChunks = plugin.getConfig().getLong("structures.max-schematic-chunks", 1024L);
        if (schematicConfigured(s.type) && chunkCount > maxChunks) {
            plugin.getLogger().severe("Refusing schematic build #" + s.id + ": configured bounds require " + chunkCount + " chunks, exceeding structures.max-schematic-chunks=" + maxChunks);
            return;
        }
        if (schematicConfigured(s.type)) {
            pasteSchematic(s, w, minCx, maxCx, minCz, maxCz);
            return;
        }
        List<CompletableFuture<Chunk>> loads = new ArrayList<>();
        for (int cx = minCx; cx <= maxCx; cx++)
            for (int cz = minCz; cz <= maxCz; cz++) {
                w.addPluginChunkTicket(cx, cz, plugin);
                loads.add(w.getChunkAtAsync(cx, cz));
            }
        CompletableFuture.allOf(loads.toArray(new CompletableFuture[0])).whenComplete((v, ex) ->
                Bukkit.getScheduler().runTask(plugin, () -> {
                    if (ex != null) {
                        releaseTickets(w, minCx, maxCx, minCz, maxCz);
                        plugin.getLogger().severe("Could not load chunks for structure #" + s.id + ": " + ex.getMessage());
                        return;
                    }
                    place(s, w, minCx, maxCx, minCz, maxCz);
                }));
    }


    /** True when this structure family has a schematic override configured. */
    private boolean schematicConfigured(StructureType type) {
        String file = plugin.getConfig().getString(cfg(type, "schematic"), "").trim();
        return !file.isEmpty();
    }

    /**
     * Loads a clipboard off-thread, then pastes it as small 16x16x1 slices on the server thread.
     * Each slice is a separate WorldEdit operation so one call cannot process the entire schematic.
     */
    private void pasteSchematic(Structure s, World w, int minCx, int maxCx, int minCz, int maxCz) {
        String relative = plugin.getConfig().getString(cfg(s.type, "schematic"), "").trim();
        java.io.File folder = new java.io.File(plugin.getDataFolder(), "structures");
        if (!folder.exists()) folder.mkdirs();
        java.io.File file = new java.io.File(folder, relative);
        try {
            if (!file.getCanonicalPath().startsWith(folder.getCanonicalPath() + java.io.File.separator))
                throw new IllegalArgumentException("Schematic path must stay inside plugins/SoulHunter/structures");
            if (!file.isFile()) throw new java.io.FileNotFoundException(file.getAbsolutePath());
            org.bukkit.plugin.Plugin worldEdit = Bukkit.getPluginManager().getPlugin("WorldEdit");
            if (worldEdit == null || !worldEdit.isEnabled())
                throw new IllegalStateException("WorldEdit is not enabled; install a compatible WorldEdit build or clear this structure's schematic setting.");
            com.sk89q.worldedit.extent.clipboard.io.ClipboardFormat format =
                    com.sk89q.worldedit.extent.clipboard.io.ClipboardFormats.findByFile(file);
            if (format == null) throw new IllegalArgumentException("Unsupported schematic format: " + file.getName());

            plugin.getLogger().info("Reading schematic " + file.getName() + " for structure #" + s.id + " off-thread.");
            java.util.concurrent.CompletableFuture.supplyAsync(() -> {
                try (com.sk89q.worldedit.extent.clipboard.io.ClipboardReader reader =
                             format.getReader(new java.io.FileInputStream(file))) {
                    return reader.read();
                } catch (Exception ex) {
                    throw new java.util.concurrent.CompletionException(ex);
                }
            }).whenComplete((clipboard, error) -> {
                if (!plugin.isEnabled()) return;
                Bukkit.getScheduler().runTask(plugin, () -> {
                    if (error != null) {
                        plugin.getLogger().severe("Could not read schematic for structure #" + s.id + ": " + rootMessage(error));
                        plugin.getLogger().warning("Structure #" + s.id + " remains BUILDING. Fix the schematic/config and reset it; no procedural fallback is applied to avoid mixing designs.");
                        return;
                    }
                    long volume = (long) clipboard.getRegion().getWidth() * clipboard.getRegion().getHeight() * clipboard.getRegion().getLength();
                    if (!clipboardFitsBounds(s, clipboard)) return;
                    long maxVolume = plugin.getConfig().getLong("structures.max-schematic-blocks", 40_000_000L);
                    if (volume > maxVolume) {
                        plugin.getLogger().severe("Schematic volume " + volume + " exceeds configured limit " + maxVolume + " for structure #" + s.id);
                        return;
                    }
                    loadSchematicChunks(s, w, minCx, maxCx, minCz, maxCz, clipboard);
                });
            });
        } catch (Throwable ex) {
            plugin.getLogger().severe("Schematic setup failed for structure #" + s.id + ": " + ex.getMessage());
        }
    }

    private void loadSchematicChunks(Structure s, World w, int minCx, int maxCx, int minCz, int maxCz,
                                     com.sk89q.worldedit.extent.clipboard.Clipboard clipboard) {
        long chunkCount = (long) (maxCx - minCx + 1) * (maxCz - minCz + 1);
        plugin.getLogger().info("Loading " + chunkCount + " chunks for schematic structure #" + s.id + ".");
        List<CompletableFuture<Chunk>> loads = new ArrayList<>();
        for (int cx = minCx; cx <= maxCx; cx++) {
            for (int cz = minCz; cz <= maxCz; cz++) {
                w.addPluginChunkTicket(cx, cz, plugin);
                loads.add(w.getChunkAtAsync(cx, cz));
            }
        }
        CompletableFuture.allOf(loads.toArray(new CompletableFuture[0])).whenComplete((v, error) -> {
            if (!plugin.isEnabled()) return;
            Bukkit.getScheduler().runTask(plugin, () -> {
                if (error != null) {
                    releaseTickets(w, minCx, maxCx, minCz, maxCz);
                    plugin.getLogger().severe("Could not load chunks for schematic structure #" + s.id + ": " + rootMessage(error));
                    return;
                }
                startChunkedSchematicPaste(s, w, minCx, maxCx, minCz, maxCz, clipboard);
            });
        });
    }

    /** Ensures configured protection/chunk-ticket bounds fully contain the transformed clipboard volume. */
    private boolean clipboardFitsBounds(Structure s, com.sk89q.worldedit.extent.clipboard.Clipboard clipboard) {
        com.sk89q.worldedit.regions.Region region = clipboard.getRegion();
        com.sk89q.worldedit.math.BlockVector3 min = region.getMinimumPoint();
        com.sk89q.worldedit.math.BlockVector3 max = region.getMaximumPoint();
        com.sk89q.worldedit.math.BlockVector3 origin = clipboard.getOrigin();
        int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
        for (int x : new int[]{min.getBlockX(), max.getBlockX()})
            for (int y : new int[]{min.getBlockY(), max.getBlockY()})
                for (int z : new int[]{min.getBlockZ(), max.getBlockZ()}) {
                    int[] rotated = rot(x - origin.getBlockX(), z - origin.getBlockZ(), s.rot);
                    int dx = s.ox + rotated[0];
                    int dy = s.oy + y - origin.getBlockY();
                    int dz = s.oz + rotated[1];
                    minX = Math.min(minX, dx); minY = Math.min(minY, dy); minZ = Math.min(minZ, dz);
                    maxX = Math.max(maxX, dx); maxY = Math.max(maxY, dy); maxZ = Math.max(maxZ, dz);
                }
        boolean fits = minX >= s.bounds[0] && minY >= s.bounds[1] && minZ >= s.bounds[2]
                && maxX <= s.bounds[3] && maxY <= s.bounds[4] && maxZ <= s.bounds[5];
        if (!fits) {
            plugin.getLogger().severe("Refusing schematic paste for structure #" + s.id + ": transformed clipboard bounds ["
                    + minX + "," + minY + "," + minZ + " -> " + maxX + "," + maxY + "," + maxZ
                    + "] exceed configured protection/chunk bounds [" + Arrays.toString(s.bounds) + "]. Correct schematic-bounds first.");
        }
        return fits;
    }

    private static String rootMessage(Throwable error) {
        Throwable current = error;
        while (current.getCause() != null) current = current.getCause();
        return current.getMessage() == null ? current.toString() : current.getMessage();
    }

    private void startChunkedSchematicPaste(Structure s, World w, int minCx, int maxCx, int minCz, int maxCz,
                                             com.sk89q.worldedit.extent.clipboard.Clipboard clipboard) {
        try {
            com.sk89q.worldedit.session.ClipboardHolder holder = new com.sk89q.worldedit.session.ClipboardHolder(clipboard);
            int turns = s.rot; // persisted with the structure so resets/restarts keep markers and paste aligned
            if (turns != 0) holder.setTransform(new com.sk89q.worldedit.math.transform.AffineTransform().rotateY(-90 * turns));

            com.sk89q.worldedit.regions.Region region = clipboard.getRegion();
            com.sk89q.worldedit.math.BlockVector3 min = region.getMinimumPoint();
            com.sk89q.worldedit.math.BlockVector3 max = region.getMaximumPoint();
            int chunksX = (max.getBlockX() - min.getBlockX() + 16) / 16;
            int chunksZ = (max.getBlockZ() - min.getBlockZ() + 16) / 16;
            ActiveSchematicBuild build = new ActiveSchematicBuild(s, w, minCx, maxCx, minCz, maxCz,
                    min.getBlockX(), min.getBlockY(), min.getBlockZ(), max.getBlockX(), max.getBlockY(), max.getBlockZ(),
                    chunksX, chunksZ, holder, !plugin.getConfig().getBoolean(cfg(s.type, "paste-air"), true));
            activeSchematicBuilds.put(s.id, build);
            plugin.getLogger().info("Starting tick-sliced paste for structure #" + s.id + " across " + build.totalSlices + " regions.");

            build.task = new BukkitRunnable() {
                @Override public void run() {
                    boolean complete = false;
                    try (com.sk89q.worldedit.EditSession edit = com.sk89q.worldedit.WorldEdit.getInstance()
                            .newEditSession(com.sk89q.worldedit.bukkit.BukkitAdapter.adapt(w))) {
                        int slicesPerTick = Math.max(1, Math.min(128, plugin.getConfig().getInt("structures.schematic-slices-per-tick", 8)));
                        for (int i = 0; i < slicesPerTick && build.nextSlice < build.totalSlices; i++, build.nextSlice++) {
                            long layerCount = (long) (build.maxY - build.minY + 1);
                            int yIndex = (int) (build.nextSlice % layerCount);
                            long chunkIndex = build.nextSlice / layerCount;
                            int chunkZIndex = (int) (chunkIndex % build.chunksZ);
                            int chunkXIndex = (int) (chunkIndex / build.chunksZ);
                            int x0 = build.minX + chunkXIndex * 16;
                            int z0 = build.minZ + chunkZIndex * 16;
                            int y = build.minY + yIndex;
                            int x1 = Math.min(x0 + 15, build.maxX);
                            int z1 = Math.min(z0 + 15, build.maxZ);
                            com.sk89q.worldedit.regions.CuboidRegion slice = new com.sk89q.worldedit.regions.CuboidRegion(
                                    com.sk89q.worldedit.math.BlockVector3.at(x0, y, z0),
                                    com.sk89q.worldedit.math.BlockVector3.at(x1, y, z1));
                            com.sk89q.worldedit.function.operation.Operation operation = build.holder.createPaste(edit)
                                    .to(com.sk89q.worldedit.math.BlockVector3.at(s.ox, s.oy, s.oz))
                                    .copyRegion(slice)
                                    .ignoreAirBlocks(build.ignoreAir)
                                    .ignoreStructureVoidBlocks(true)
                                    .copyEntities(false)
                                    .copyBiomes(false)
                                    .build();
                            com.sk89q.worldedit.function.operation.Operations.complete(operation);
                        }
                        complete = build.nextSlice >= build.totalSlices;
                    } catch (Throwable ex) {
                        cancel();
                        activeSchematicBuilds.remove(s.id);
                        releaseTickets(w, minCx, maxCx, minCz, maxCz);
                        plugin.getLogger().severe("Chunked schematic paste failed for structure #" + s.id + " at slice " + build.nextSlice + ": " + ex.getMessage());
                        plugin.getLogger().warning("Structure #" + s.id + " remains BUILDING. It will be pasted again from the start after restart or admin reset.");
                        return;
                    }
                    long progressInterval = Math.max(1L, build.totalSlices / 10L);
                    if (!complete && build.nextSlice - build.lastProgressSlice >= progressInterval) {
                        build.lastProgressSlice = build.nextSlice;
                        int percent = (int) (build.nextSlice * 100L / build.totalSlices);
                        plugin.getLogger().info("Schematic paste for structure #" + s.id + " is " + percent + "% complete (" + build.nextSlice + "/" + build.totalSlices + " slices).");
                    }
                    if (complete) {
                        cancel();
                        activeSchematicBuilds.remove(s.id);
                        finishBuild(s, w, minCx, maxCx, minCz, maxCz);
                        plugin.getLogger().info("Pasted schematic in tick-sliced regions for " + s.type.display + " #" + s.id + " (" + build.totalSlices + " slices).");
                    }
                }
            };
            build.task.runTaskTimer(plugin, 1L, 1L);
        } catch (Throwable ex) {
            activeSchematicBuilds.remove(s.id);
            releaseTickets(w, minCx, maxCx, minCz, maxCz);
            plugin.getLogger().severe("Could not start chunked schematic paste for structure #" + s.id + ": " + ex.getMessage());
        }
    }

    private void releaseTickets(World w, int minCx, int maxCx, int minCz, int maxCz) {
        for (int cx = minCx; cx <= maxCx; cx++)
            for (int cz = minCz; cz <= maxCz; cz++) w.removePluginChunkTicket(cx, cz, plugin);
    }

    private void place(Structure s, World w, int minCx, int maxCx, int minCz, int maxCz) {
        Blueprint bp = Blueprint.generate(s.type, s.seed);
        List<Map.Entry<Long, String>> entries = new ArrayList<>(bp.blocks.entrySet());
        Map<String, BlockData> cache = new HashMap<>();
        int budget = plugin.getConfig().getInt("structures.blocks-per-tick", 2500);
        new BukkitRunnable() {
            int index = 0;
            @Override public void run() {
              try {
                int changed = 0, scanned = 0;
                while (index < entries.size() && changed < budget && scanned < 20000) {
                    Map.Entry<Long, String> en = entries.get(index++);
                    scanned++;
                    long k = en.getKey();
                    int[] r = rot(Blueprint.ux(k), Blueprint.uz(k), s.rot);
                    int y = s.oy + Blueprint.uy(k);
                    if (y < w.getMinHeight() || y >= w.getMaxHeight()) continue;
                    Block b = w.getBlockAt(s.ox + r[0], y, s.oz + r[1]);
                    BlockData data = cache.computeIfAbsent(en.getValue(), key -> Bukkit.createBlockData(key));
                    if (b.getType() == data.getMaterial()) continue;
                    b.setBlockData(data, false);
                    changed++;
                }
                if (index >= entries.size()) {
                    cancel();
                    finishBuild(s, w, minCx, maxCx, minCz, maxCz);
                }
              } catch (Exception ex) {
                cancel();
                releaseTickets(w, minCx, maxCx, minCz, maxCz);
                plugin.getLogger().severe("Build of structure #" + s.id + " failed at block " + index + ": " + ex);
                plugin.getLogger().warning("Structure #" + s.id + " remains BUILDING and will be resumed after a restart or admin reset.");
              }
            }
        }.runTaskTimer(plugin, 1L, 1L);
    }

    private Container ensureLootContainer(Structure s, Block block, String markerKind) {
        if (block.getState() instanceof Container container) return container;
        if (block.getType().isAir()) {
            block.setType(Material.CHEST, false);
            if (block.getState() instanceof Container container) return container;
        }
        plugin.getLogger().severe("Structure #" + s.id + " marker " + markerKind + " at " + block.getX() + "," + block.getY() + "," + block.getZ()
                + " is not a container or air. Use a chest/barrel/shulker box, or point the marker at an empty block.");
        return null;
    }

    private void finishBuild(Structure s, World w, int minCx, int maxCx, int minCz, int maxCz) {
        for (int[] pos : s.marks("CHEST")) {
            if (ensureLootContainer(s, w.getBlockAt(pos[0], pos[1], pos[2]), "CHEST") == null) {
                plugin.getLogger().severe("Structure #" + s.id + " remains BUILDING until its reward-container markers are corrected.");
                releaseTickets(w, minCx, maxCx, minCz, maxCz);
                return;
            }
        }
        for (int[] pos : s.marks("SECRET_CHEST")) {
            if (ensureLootContainer(s, w.getBlockAt(pos[0], pos[1], pos[2]), "SECRET_CHEST") == null) {
                plugin.getLogger().severe("Structure #" + s.id + " remains BUILDING until its secret-container markers are corrected.");
                releaseTickets(w, minCx, maxCx, minCz, maxCz);
                return;
            }
        }
        for (int[] pos : s.marks("SECRET_CHEST")) {
            Block chestBlock = w.getBlockAt(pos[0], pos[1], pos[2]);
            Container container = (Container) chestBlock.getState();
            container.getInventory().clear();
            fillContainer(chestBlock, LootTable.roll(plugin, plugin.getConfig().getStringList(cfg(s.type, "secret-loot")), false));
        }
        for (int[] pos : s.marks("CHEST")) { // make sure vault containers start empty
            Block b = w.getBlockAt(pos[0], pos[1], pos[2]);
            if (b.getState() instanceof Container container) container.getInventory().clear();
        }
        for (int cx = minCx; cx <= maxCx; cx++)
            for (int cz = minCz; cz <= maxCz; cz++) w.removePluginChunkTicket(cx, cz, plugin);
        setState(s, State.LOCKED);
        plugin.getLogger().info(s.type.display + " #" + s.id + " is ready.");
    }

    private void fillContainer(Block b, List<ItemStack> items) {
        if (!(b.getState() instanceof Container container)) return;
        Inventory inv = container.getInventory();
        List<Integer> slots = new ArrayList<>();
        for (int i = 0; i < inv.getSize(); i++) slots.add(i);
        Collections.shuffle(slots);
        int i = 0;
        for (ItemStack item : items) {
            if (i >= slots.size()) break;
            inv.setItem(slots.get(i++), item);
        }
    }

    // ------------------------------------------------------------- geometry

    private static boolean inBox(Location l, int[] b) {
        return l.getBlockX() >= b[0] && l.getBlockX() <= b[3] && l.getBlockY() >= b[1] && l.getBlockY() <= b[4]
                && l.getBlockZ() >= b[2] && l.getBlockZ() <= b[5];
    }

    private Structure at(Location l, int margin) {
        if (l.getWorld() == null) return null;
        for (Structure s : structures.values()) {
            if (!s.world.equals(l.getWorld().getName())) continue;
            int[] b = s.bounds;
            if (l.getBlockX() >= b[0] - margin && l.getBlockX() <= b[3] + margin && l.getBlockY() >= b[1] - margin
                    && l.getBlockY() <= b[4] + margin && l.getBlockZ() >= b[2] - margin && l.getBlockZ() <= b[5] + margin) return s;
        }
        return null;
    }

    private Location centerOf(Structure s) {
        World w = Bukkit.getWorld(s.world);
        return new Location(w, (s.bounds[0] + s.bounds[3]) / 2.0, (s.bounds[1] + s.bounds[4]) / 2.0, (s.bounds[2] + s.bounds[5]) / 2.0);
    }

    private boolean isMark(Structure s, String kind, Block b) {
        for (int[] p : s.marks(kind)) if (p[0] == b.getX() && p[1] == b.getY() && p[2] == b.getZ()) return true;
        return false;
    }

    private void clearMarks(Structure s, String kind) {
        World w = Bukkit.getWorld(s.world);
        if (w == null) return;
        for (int[] p : s.marks(kind)) w.getBlockAt(p[0], p[1], p[2]).setType(Material.AIR, false);
    }

    // --------------------------------------------------------------- protection

    private boolean bypass(Player p) { return p.hasPermission("soulhunter.structures.bypass"); }

    @EventHandler(ignoreCancelled = true)
    public void breakBlock(BlockBreakEvent e) {
        if (!bypass(e.getPlayer()) && at(e.getBlock().getLocation(), 1) != null) {
            e.setCancelled(true);
            e.getPlayer().sendMessage(ChatColor.RED + "The ancient stone will not yield.");
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void placeBlock(BlockPlaceEvent e) {
        if (!bypass(e.getPlayer()) && at(e.getBlock().getLocation(), 1) != null) e.setCancelled(true);
    }

    private Location inventoryLocation(Inventory inventory) {
        Location location = inventory.getLocation();
        if (location != null) return location;
        org.bukkit.inventory.InventoryHolder holder = inventory.getHolder();
        if (holder instanceof org.bukkit.block.DoubleChest doubleChest) return doubleChest.getLocation();
        if (holder instanceof org.bukkit.block.BlockState blockState) return blockState.getLocation();
        return null;
    }

    private boolean inventoryHasMark(Structure structure, String kind, Inventory inventory, Location location) {
        if (location != null && isMark(structure, kind, location.getBlock())) return true;
        org.bukkit.inventory.InventoryHolder holder = inventory.getHolder();
        if (holder instanceof org.bukkit.block.DoubleChest doubleChest) {
            if (doubleChest.getLeftSide() instanceof org.bukkit.block.BlockState left && isMark(structure, kind, left.getBlock())) return true;
            if (doubleChest.getRightSide() instanceof org.bukkit.block.BlockState right && isMark(structure, kind, right.getBlock())) return true;
        }
        if (holder instanceof org.bukkit.block.BlockState blockState && isMark(structure, kind, blockState.getBlock())) return true;
        return false;
    }

    @EventHandler(ignoreCancelled = true)
    public void protectLootContainerOpen(InventoryOpenEvent e) {
        if (!(e.getPlayer() instanceof Player player) || bypass(player)) return;
        Location location = inventoryLocation(e.getInventory());
        if (location == null) return;
        Structure s = at(location, 1);
        if (s == null) return;
        if (inventoryHasMark(s, "CHEST", e.getInventory(), location) && (s.state != State.OPEN || !s.lootFilled)) {
            e.setCancelled(true);
            player.sendMessage(ChatColor.RED + "The vault container is sealed.");
        } else if (inventoryHasMark(s, "SECRET_CHEST", e.getInventory(), location) && !s.secretOpen) {
            e.setCancelled(true);
            player.sendMessage(ChatColor.RED + "A hidden ward seals this container.");
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void protectLootTransfers(InventoryMoveItemEvent e) {
        Location source = inventoryLocation(e.getSource());
        Location destination = inventoryLocation(e.getDestination());
        if ((source != null && at(source, 1) != null) || (destination != null && at(destination, 1) != null)) {
            e.setCancelled(true);
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void bucket(PlayerBucketEmptyEvent e) {
        if (!bypass(e.getPlayer()) && at(e.getBlock().getLocation(), 1) != null) e.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void fireProtection(BlockBurnEvent e) {
        if (at(e.getBlock().getLocation(), 1) != null) e.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void igniteProtection(BlockIgniteEvent e) {
        if (at(e.getBlock().getLocation(), 1) != null) e.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void fluidProtection(BlockFromToEvent e) {
        if (at(e.getBlock().getLocation(), 1) != null || at(e.getToBlock().getLocation(), 1) != null) e.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void spreadProtection(BlockSpreadEvent e) {
        if (at(e.getBlock().getLocation(), 1) != null) e.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void entityBlockChange(EntityChangeBlockEvent e) {
        if (at(e.getBlock().getLocation(), 1) != null) e.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void entityExplode(EntityExplodeEvent e) {
        e.blockList().removeIf(b -> at(b.getLocation(), 1) != null);
    }

    @EventHandler(ignoreCancelled = true)
    public void blockExplode(BlockExplodeEvent e) {
        e.blockList().removeIf(b -> at(b.getLocation(), 1) != null);
    }

    @EventHandler(ignoreCancelled = true)
    public void pistonExtend(org.bukkit.event.block.BlockPistonExtendEvent e) {
        if (at(e.getBlock().getLocation(), 2) != null) { e.setCancelled(true); return; }
        for (Block b : e.getBlocks()) if (at(b.getLocation(), 2) != null) { e.setCancelled(true); return; }
    }

    @EventHandler(ignoreCancelled = true)
    public void pistonRetract(org.bukkit.event.block.BlockPistonRetractEvent e) {
        if (at(e.getBlock().getLocation(), 2) != null) { e.setCancelled(true); return; }
        for (Block b : e.getBlocks()) if (at(b.getLocation(), 2) != null) { e.setCancelled(true); return; }
    }

    @EventHandler(ignoreCancelled = true)
    public void teleport(PlayerTeleportEvent e) {
        if (e.getTo() == null || bypass(e.getPlayer())) return;
        if (blocksTeleportInto(e.getTo())) {
            e.setCancelled(true);
            e.getPlayer().sendMessage(ChatColor.RED + "An ancient ward repels you.");
        }
    }

    // ------------------------------------------------------------- mechanics

    @EventHandler(priority = EventPriority.LOW)
    public void interact(PlayerInteractEvent e) {
        if (e.getHand() != EquipmentSlot.HAND || !e.getAction().isRightClick() || e.getClickedBlock() == null) return;
        Block b = e.getClickedBlock();
        Structure s = at(b.getLocation(), 0);
        if (s == null) return;
        Player p = e.getPlayer();
        if (isMark(s, "ALTAR", b)) {
            e.setCancelled(true);
            e.setUseItemInHand(Event.Result.DENY);
            altar(s, p);
        } else if (isMark(s, "SECRET_BUTTON", b)) {
            e.setCancelled(true);
            e.setUseItemInHand(Event.Result.DENY);
            if (!s.secretOpen && s.state != State.BUILDING) {
                s.secretOpen = true;
                persistState(s);
                clearMarks(s, "SECRET_SEAL");
                p.playSound(b.getLocation(), Sound.BLOCK_STONE_BUTTON_CLICK_ON, 1f, 0.6f);
                p.getWorld().playSound(b.getLocation(), Sound.BLOCK_PISTON_EXTEND, 1f, 0.7f);
                p.sendMessage(ChatColor.GRAY + "Stone grinds somewhere within the wall...");
            }
        }
    }

    private void altar(Structure s, Player p) {
        switch (s.state) {
            case BUILDING -> p.sendMessage(ChatColor.GRAY + "The structure is still taking shape.");
            case TRIAL -> p.sendMessage(ChatColor.GRAY + "The altar is consumed by an ongoing trial.");
            case KEEPER -> {
                p.sendMessage(ChatColor.GOLD + "The gates stand open. Defeat the Vault Keeper within.");
                if (keepersAlive(s) == 0) spawnKeepers(s); // lost to a despawn or crash
            }
            case OPEN -> p.sendMessage(ChatColor.GRAY + "The altar is silent. The vault has been opened.");
            case LOCKED -> {
                List<int[]> arena = s.marks("ARENA");
                World w = Bukkit.getWorld(s.world);
                if (arena.isEmpty() || w == null) return;
                int[] a = arena.get(0);
                Location center = new Location(w, a[0] + 0.5, a[1], a[2] + 0.5);
                TrialManager.Tier tier = TrialManager.Tier.CATACLYSM;
                try {
                    tier = TrialManager.Tier.valueOf(plugin.getConfig().getString(cfg(s.type, "tier"), s.type.defaultTier.name()).toUpperCase());
                } catch (IllegalArgumentException ignored) { tier = s.type.defaultTier; }
                double radius = plugin.getConfig().getDouble(cfg(s.type, "arena-radius"), 15);
                boolean started = plugin.trials().start(p, tier, s.type.theme, center, radius, (success, survivors) -> {
                    if (success) unlock(s, survivors);
                    else if (s.state == State.TRIAL) setState(s, State.LOCKED);
                });
                if (started) setState(s, State.TRIAL);
            }
        }
    }

    private void unlock(Structure s, Set<UUID> survivors) {
        clearMarks(s, "SEAL1");
        World w = Bukkit.getWorld(s.world);
        if (w != null) {
            for (int[] p : s.marks("SEAL1")) Fx.particle(new Location(w, p[0] + 0.5, p[1] + 0.5, p[2] + 0.5), Particle.POOF, 3, 0.3, 0.3, 0.3, 0.02);
            w.playSound(centerOf(s), Sound.BLOCK_END_PORTAL_SPAWN, 1.5f, 0.8f);
        }
        setState(s, State.KEEPER);
        spawnKeepers(s);
        for (UUID id : survivors) {
            Player p = Bukkit.getPlayer(id);
            if (p != null) p.sendMessage(ChatColor.GOLD + "" + ChatColor.BOLD + "The gates grind open. " + ChatColor.GRAY + "A Vault Keeper stirs within...");
        }
    }

    private int keepersAlive(Structure s) {
        World w = Bukkit.getWorld(s.world);
        if (w == null) return 0;
        int n = 0;
        for (Entity e : w.getNearbyEntities(centerOf(s), 45, 40, 45)) {
            Integer id = e.getPersistentDataContainer().get(keeperKey, PersistentDataType.INTEGER);
            if (id != null && id == s.id && e.isValid() && !e.isDead()) n++;
        }
        return n;
    }

    private void spawnKeepers(Structure s) {
        World w = Bukkit.getWorld(s.world);
        if (w == null) return;
        int ordinal = TrialManager.Tier.valueOf(plugin.getConfig().getString(cfg(s.type, "tier"), s.type.defaultTier.name()).toUpperCase()).ordinal();
        for (int[] p : s.marks("KEEPER_SPAWN")) {
            Vindicator k = (Vindicator) w.spawnEntity(new Location(w, p[0] + 0.5, p[1], p[2] + 0.5), EntityType.VINDICATOR);
            double hp = 120 + 80 * ordinal;
            AttributeInstance max = k.getAttribute(Attribute.MAX_HEALTH);
            if (max != null) max.setBaseValue(hp);
            k.setHealth(hp);
            k.setCustomName(ChatColor.GOLD + "" + ChatColor.BOLD + "Vault Keeper");
            k.setCustomNameVisible(true);
            k.setPersistent(true);
            k.setRemoveWhenFarAway(false);
            k.setCanPickupItems(false);
            k.getEquipment().setHelmet(new ItemStack(Material.NETHERITE_HELMET));
            k.getEquipment().setChestplate(new ItemStack(Material.NETHERITE_CHESTPLATE));
            k.getEquipment().setItemInMainHand(new ItemStack(Material.NETHERITE_AXE));
            k.getEquipment().setHelmetDropChance(0f);
            k.getEquipment().setChestplateDropChance(0f);
            k.getEquipment().setItemInMainHandDropChance(0f);
            k.addPotionEffect(new PotionEffect(PotionEffectType.STRENGTH, PotionEffect.INFINITE_DURATION, 1, false, false));
            k.addPotionEffect(new PotionEffect(PotionEffectType.RESISTANCE, PotionEffect.INFINITE_DURATION, 1, false, false));
            k.getPersistentDataContainer().set(keeperKey, PersistentDataType.INTEGER, s.id);
        }
    }

    @EventHandler
    public void keeperDeath(EntityDeathEvent e) {
        Integer id = e.getEntity().getPersistentDataContainer().get(keeperKey, PersistentDataType.INTEGER);
        if (id == null) return;
        e.getDrops().clear();
        e.setDroppedExp(0);
        Structure s = structures.get(id);
        if (s == null || s.state != State.KEEPER) return;
        int others = 0;
        for (Entity o : e.getEntity().getWorld().getNearbyEntities(centerOf(s), 45, 40, 45)) {
            Integer oid = o.getPersistentDataContainer().get(keeperKey, PersistentDataType.INTEGER);
            if (oid != null && oid == id && !o.equals(e.getEntity()) && o.isValid() && !o.isDead()) others++;
        }
        if (others == 0) Bukkit.getScheduler().runTask(plugin, () -> openVault(s));
    }

    /**
     * Opens the vault and fills its chests once. loot_filled is committed after all chest writes.
     * If the server stops during this synchronous method, players cannot access the chests before it
     * returns; a restart can safely clear/re-roll the unfinished fill rather than permanently lose loot.
     */
    private void openVault(Structure s) {
        if (s.state == State.KEEPER) setState(s, State.OPEN);
        else if (s.state != State.OPEN || s.lootFilled) return;
        World w = Bukkit.getWorld(s.world);
        if (w == null) return;
        clearMarks(s, "SEAL2");
        boolean specialGiven = false;
        List<String> table = plugin.getConfig().getStringList(cfg(s.type, "loot"));
        int filledContainers = 0;
        for (int[] pos : s.marks("CHEST")) {
            Block chestBlock = w.getBlockAt(pos[0], pos[1], pos[2]);
            if (!(chestBlock.getState() instanceof Container container)) {
                plugin.getLogger().severe("Structure #" + s.id + " expected a loot container at " + pos[0] + "," + pos[1] + "," + pos[2] + "; vault loot was not marked complete.");
                continue;
            }
            container.getInventory().clear();
            List<ItemStack> loot = LootTable.roll(plugin, table, !specialGiven);
            for (ItemStack it : loot) if (plugin.items().isSpecial(it)) specialGiven = true;
            fillContainer(chestBlock, loot);
            filledContainers++;
        }
        if (filledContainers != s.marks("CHEST").size() || filledContainers == 0) return;
        s.lootFilled = true;
        persistState(s);
        w.playSound(centerOf(s), Sound.BLOCK_VAULT_OPEN_SHUTTER, 2f, 0.7f);
        for (Player p : w.getPlayers()) {
            if (p.getLocation().distanceSquared(centerOf(s)) < 50 * 50) {
                p.sendMessage(ChatColor.GOLD + "" + ChatColor.BOLD + "The Vault Keeper falls. " + ChatColor.GRAY + "The treasure vault grinds open.");
            }
        }
    }
}
