package com.soulhunter.data;

import com.soulhunter.SoulHunterPlugin;
import com.soulhunter.soul.SoulType;
import java.io.File;
import java.sql.*;
import java.util.*;

/**
 * SQLite storage. All calls run on the main thread (the database is a small local file).
 * Structure tables live in {@link com.soulhunter.structures.StructureManager} and use {@link #conn()}.
 */
public final class Database {
    public record SpecialRow(String serial, String itemId, String owner, int level, String state) {}

    private final SoulHunterPlugin plugin;
    private Connection c;

    public Database(SoulHunterPlugin plugin) { this.plugin = plugin; }

    public Connection conn() { return c; }

    public void open() throws SQLException {
        try { Class.forName("org.sqlite.JDBC"); } catch (ClassNotFoundException ignored) { }
        plugin.getDataFolder().mkdirs();
        File file = new File(plugin.getDataFolder(), "soulhunter.db");
        c = DriverManager.getConnection("jdbc:sqlite:" + file.getAbsolutePath());
        try (Statement s = c.createStatement()) {
            s.execute("PRAGMA journal_mode=WAL");
            s.executeUpdate("CREATE TABLE IF NOT EXISTS players(uuid TEXT PRIMARY KEY, soul TEXT NOT NULL, level INTEGER NOT NULL DEFAULT 1, fragments INTEGER NOT NULL DEFAULT 0, deaths INTEGER NOT NULL DEFAULT 0, ghost INTEGER NOT NULL DEFAULT 0, special_item TEXT, special_level INTEGER NOT NULL DEFAULT 1)");
            s.executeUpdate("CREATE TABLE IF NOT EXISTS cooldowns(uuid TEXT NOT NULL, key TEXT NOT NULL, until_ms INTEGER NOT NULL, PRIMARY KEY(uuid,key))");
            s.executeUpdate("CREATE TABLE IF NOT EXISTS kills(killer TEXT NOT NULL, victim TEXT NOT NULL, at_ms INTEGER NOT NULL, PRIMARY KEY(killer,victim))");
            s.executeUpdate("CREATE TABLE IF NOT EXISTS special_items(serial TEXT PRIMARY KEY, item_id TEXT NOT NULL, owner TEXT NOT NULL, level INTEGER NOT NULL DEFAULT 1, state TEXT NOT NULL DEFAULT 'ACTIVE')");
            s.executeUpdate("CREATE TABLE IF NOT EXISTS active_trials(uuid TEXT PRIMARY KEY)");
            s.executeUpdate("CREATE TABLE IF NOT EXISTS ritual(id INTEGER PRIMARY KEY CHECK(id=1), item_id TEXT NOT NULL, world TEXT NOT NULL, x INTEGER NOT NULL, y INTEGER NOT NULL, z INTEGER NOT NULL, started_ms INTEGER NOT NULL)");
        }
        // Migration from 3.0.0: add the serial column if it does not exist yet.
        try (Statement s = c.createStatement()) {
            s.executeUpdate("ALTER TABLE players ADD COLUMN special_serial TEXT");
        } catch (SQLException ignored) { /* column already exists */ }
    }

    // ---------------------------------------------------------------- profiles

    public PlayerProfile get(UUID id) {
        try (PreparedStatement p = c.prepareStatement("SELECT * FROM players WHERE uuid=?")) {
            p.setString(1, id.toString());
            try (ResultSet r = p.executeQuery()) {
                if (r.next()) {
                    return new PlayerProfile(id, SoulType.valueOf(r.getString("soul")), r.getInt("level"),
                            r.getInt("fragments"), r.getInt("deaths"), r.getInt("ghost") != 0,
                            r.getString("special_item"), r.getInt("special_level"), r.getString("special_serial"));
                }
            }
        } catch (Exception e) {
            plugin.getLogger().severe("Profile read failed: " + e.getMessage());
        }
        return null;
    }

    public void save(PlayerProfile p) {
        String sql = "INSERT INTO players(uuid,soul,level,fragments,deaths,ghost,special_item,special_level,special_serial) VALUES(?,?,?,?,?,?,?,?,?) "
                + "ON CONFLICT(uuid) DO UPDATE SET soul=excluded.soul, level=excluded.level, fragments=excluded.fragments, deaths=excluded.deaths, "
                + "ghost=excluded.ghost, special_item=excluded.special_item, special_level=excluded.special_level, special_serial=excluded.special_serial";
        try (PreparedStatement s = c.prepareStatement(sql)) {
            s.setString(1, p.uuid.toString());
            s.setString(2, p.soul.name());
            s.setInt(3, p.level);
            s.setInt(4, p.fragments);
            s.setInt(5, p.deaths);
            s.setInt(6, p.ghost ? 1 : 0);
            s.setString(7, p.specialItem);
            s.setInt(8, p.specialLevel);
            s.setString(9, p.specialSerial);
            s.executeUpdate();
        } catch (Exception e) {
            plugin.getLogger().severe("Profile save failed: " + e.getMessage());
        }
    }

    // --------------------------------------------------------------- cooldowns

    /** Milliseconds left on a cooldown, or 0 when ready. */
    public long cooldownRemaining(UUID id, String key) {
        try (PreparedStatement q = c.prepareStatement("SELECT until_ms FROM cooldowns WHERE uuid=? AND key=?")) {
            q.setString(1, id.toString());
            q.setString(2, key);
            try (ResultSet r = q.executeQuery()) {
                if (r.next()) return Math.max(0, r.getLong(1) - System.currentTimeMillis());
            }
        } catch (SQLException e) {
            plugin.getLogger().warning("Cooldown read failed: " + e.getMessage());
        }
        return 0;
    }

    public void setCooldown(UUID id, String key, long millis) {
        try (PreparedStatement p = c.prepareStatement("INSERT INTO cooldowns(uuid,key,until_ms) VALUES(?,?,?) ON CONFLICT(uuid,key) DO UPDATE SET until_ms=excluded.until_ms")) {
            p.setString(1, id.toString());
            p.setString(2, key);
            p.setLong(3, System.currentTimeMillis() + millis);
            p.executeUpdate();
        } catch (SQLException e) {
            plugin.getLogger().warning("Cooldown write failed: " + e.getMessage());
        }
    }

    public void clearCooldown(UUID id, String key) {
        try (PreparedStatement p = c.prepareStatement("DELETE FROM cooldowns WHERE uuid=? AND key=?")) {
            p.setString(1, id.toString());
            p.setString(2, key);
            p.executeUpdate();
        } catch (SQLException e) {
            plugin.getLogger().warning("Cooldown clear failed: " + e.getMessage());
        }
    }

    // ------------------------------------------------------------------- kills

    /** Records a kill and returns true only if it is eligible for a fragment (anti-farm window). */
    public boolean awardKill(UUID killer, UUID victim, int hours) {
        long now = System.currentTimeMillis();
        long cutoff = now - hours * 3_600_000L;
        try (PreparedStatement q = c.prepareStatement("SELECT at_ms FROM kills WHERE killer=? AND victim=?")) {
            q.setString(1, killer.toString());
            q.setString(2, victim.toString());
            try (ResultSet r = q.executeQuery()) {
                if (r.next() && r.getLong(1) > cutoff) return false;
            }
        } catch (SQLException e) {
            return false;
        }
        try (PreparedStatement p = c.prepareStatement("INSERT INTO kills(killer,victim,at_ms) VALUES(?,?,?) ON CONFLICT(killer,victim) DO UPDATE SET at_ms=excluded.at_ms")) {
            p.setString(1, killer.toString());
            p.setString(2, victim.toString());
            p.setLong(3, now);
            p.executeUpdate();
            return true;
        } catch (SQLException e) {
            return false;
        }
    }

    // ----------------------------------------------------------- special items

    /** Copies ever issued (ACTIVE + RETIRED). Retired copies never return to stock. */
    public int issuedCount(String itemId) {
        try (PreparedStatement q = c.prepareStatement("SELECT COUNT(*) FROM special_items WHERE item_id=?")) {
            q.setString(1, itemId);
            try (ResultSet r = q.executeQuery()) { if (r.next()) return r.getInt(1); }
        } catch (SQLException e) {
            plugin.getLogger().warning("Stock read failed: " + e.getMessage());
        }
        return Integer.MAX_VALUE;
    }

    public boolean insertItem(String serial, String itemId, UUID owner, int level) {
        try (PreparedStatement p = c.prepareStatement("INSERT INTO special_items(serial,item_id,owner,level,state) VALUES(?,?,?,?, 'ACTIVE')")) {
            p.setString(1, serial);
            p.setString(2, itemId);
            p.setString(3, owner.toString());
            p.setInt(4, level);
            p.executeUpdate();
            return true;
        } catch (SQLException e) {
            return false;
        }
    }

    public SpecialRow getItem(String serial) {
        if (serial == null) return null;
        try (PreparedStatement q = c.prepareStatement("SELECT serial,item_id,owner,level,state FROM special_items WHERE serial=?")) {
            q.setString(1, serial);
            try (ResultSet r = q.executeQuery()) {
                if (r.next()) return new SpecialRow(r.getString(1), r.getString(2), r.getString(3), r.getInt(4), r.getString(5));
            }
        } catch (SQLException e) {
            plugin.getLogger().warning("Item read failed: " + e.getMessage());
        }
        return null;
    }

    public List<SpecialRow> itemsOfType(String itemId) {
        List<SpecialRow> out = new ArrayList<>();
        try (PreparedStatement q = c.prepareStatement("SELECT serial,item_id,owner,level,state FROM special_items WHERE item_id=?")) {
            q.setString(1, itemId);
            try (ResultSet r = q.executeQuery()) {
                while (r.next()) out.add(new SpecialRow(r.getString(1), r.getString(2), r.getString(3), r.getInt(4), r.getString(5)));
            }
        } catch (SQLException e) {
            plugin.getLogger().warning("Item list failed: " + e.getMessage());
        }
        return out;
    }

    public void setItemLevel(String serial, int level) { update("UPDATE special_items SET level=? WHERE serial=?", level, serial); }
    public void setItemState(String serial, String state) { update("UPDATE special_items SET state=? WHERE serial=?", state, serial); }
    public void deleteItem(String serial) { update("DELETE FROM special_items WHERE serial=?", serial); }

    // ------------------------------------------------------------------ trials

    public void addActiveTrial(UUID id) { update("INSERT OR IGNORE INTO active_trials(uuid) VALUES(?)", id.toString()); }
    public void removeActiveTrial(UUID id) { update("DELETE FROM active_trials WHERE uuid=?", id.toString()); }

    /** Returns and clears everyone who was inside a trial when the server last stopped. */
    public List<UUID> drainActiveTrials() {
        List<UUID> out = new ArrayList<>();
        try (Statement s = c.createStatement(); ResultSet r = s.executeQuery("SELECT uuid FROM active_trials")) {
            while (r.next()) out.add(UUID.fromString(r.getString(1)));
        } catch (SQLException e) {
            plugin.getLogger().warning("Active trial read failed: " + e.getMessage());
        }
        try (Statement s = c.createStatement()) { s.executeUpdate("DELETE FROM active_trials"); } catch (SQLException ignored) { }
        return out;
    }

    // ------------------------------------------------------------------ helper

    public void update(String sql, Object... args) {
        try (PreparedStatement p = c.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) p.setObject(i + 1, args[i]);
            p.executeUpdate();
        } catch (SQLException e) {
            plugin.getLogger().warning("SQL failed (" + sql + "): " + e.getMessage());
        }
    }

    public void close() {
        try { if (c != null) c.close(); } catch (SQLException ignored) { }
    }
}
