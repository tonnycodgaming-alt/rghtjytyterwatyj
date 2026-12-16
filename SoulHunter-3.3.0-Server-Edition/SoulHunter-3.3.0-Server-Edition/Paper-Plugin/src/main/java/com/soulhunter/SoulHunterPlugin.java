package com.soulhunter;

import com.soulhunter.commands.SoulCommands;
import com.soulhunter.data.Database;
import com.soulhunter.data.PlayerProfile;
import com.soulhunter.items.SpecialItems;
import com.soulhunter.rituals.RitualManager;
import com.soulhunter.soul.SoulAbilities;
import com.soulhunter.soul.SoulType;
import com.soulhunter.structures.StructureManager;
import com.soulhunter.trials.TrialManager;
import com.soulhunter.items.Component;
import com.soulhunter.items.ItemType;
import com.soulhunter.structures.StructureType;
import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.ChatColor;
import org.bukkit.Bukkit;
import org.bukkit.command.PluginCommand;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.plugin.messaging.PluginMessageListener;

import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

public final class SoulHunterPlugin extends JavaPlugin implements Listener, PluginMessageListener {
    private static final String CHANNEL = "soulhunter:ability";

    private Database database;
    private SoulAbilities abilities;
    private SpecialItems items;
    private TrialManager trials;
    private RitualManager rituals;
    private StructureManager structures;
    private final Map<UUID, PlayerProfile> cache = new HashMap<>();

    @Override
    public void onEnable() {
        saveDefaultConfig();
        try {
            database = new Database(this);
            database.open();
        } catch (SQLException e) {
            getLogger().severe("Could not open SQLite: " + e.getMessage());
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        abilities = new SoulAbilities(this);
        items = new SpecialItems(this);
        trials = new TrialManager(this);
        rituals = new RitualManager(this);
        new java.io.File(getDataFolder(), "structures").mkdirs();
        structures = new StructureManager(this);

        trials.refundInterrupted();
        items.registerRecipes();
        validateConfig();

        for (Object listener : new Object[]{this, abilities, items, trials, rituals, structures}) {
            getServer().getPluginManager().registerEvents((org.bukkit.event.Listener) listener, this);
        }
        getServer().getMessenger().registerIncomingPluginChannel(this, CHANNEL, this);
        getServer().getMessenger().registerOutgoingPluginChannel(this, CHANNEL);

        SoulCommands handler = new SoulCommands(this);
        for (String name : new String[]{"soul", "souladmin", "soultrial", "soulritual", "soulitem", "soulstructure"}) {
            PluginCommand cmd = getCommand(name);
            if (cmd == null) { getLogger().severe("Command missing from plugin.yml: " + name); continue; }
            cmd.setExecutor(handler);
            cmd.setTabCompleter(handler);
        }
        getLogger().info("SoulHunter " + getDescription().getVersion() + " enabled.");
    }

    @Override
    public void onDisable() {
        if (structures != null) structures.shutdown();
        if (trials != null) trials.cancelAll();
        if (abilities != null) abilities.shutdown();
        if (rituals != null) rituals.shutdown();
        if (items != null) items.unregisterRecipes();
        for (PlayerProfile p : cache.values()) if (database != null) database.save(p);
        if (database != null) database.close();
    }

    /** Logs a warning for every config value that would silently misbehave (typos in loot, tiers, worlds). */
    public void validateConfig() {
        List<String> entries = new ArrayList<>();
        ConfigurationSection rewards = getConfig().getConfigurationSection("trials.rewards");
        if (rewards != null) for (String k : rewards.getKeys(false)) entries.addAll(rewards.getStringList(k));
        ConfigurationSection types = getConfig().getConfigurationSection("structures.types");
        if (types != null) {
            for (String k : types.getKeys(false)) {
                entries.addAll(types.getStringList(k + ".loot"));
                entries.addAll(types.getStringList(k + ".secret-loot"));
                if (StructureType.parse(k) == null) getLogger().warning("config: unknown structure type '" + k + "'");
                String tier = types.getString(k + ".tier");
                if (tier != null) {
                    try { TrialManager.Tier.valueOf(tier.toUpperCase()); }
                    catch (IllegalArgumentException e) { getLogger().warning("config: structures.types." + k + ".tier '" + tier + "' is not CORRUPTED/CATACLYSM/APOCALYPSE"); }
                }
                for (String w : types.getStringList(k + ".worlds")) {
                    if (Bukkit.getWorld(w) == null) getLogger().warning("config: structures.types." + k + ".worlds lists '" + w + "' which is not loaded (fine if it loads later)");
                }
                String schematic = types.getString(k + ".schematic", "").trim();
                String schematicRotation = types.getString(k + ".schematic-rotation", "RANDOM");
                if (!schematicRotation.equalsIgnoreCase("RANDOM") && !schematicRotation.equalsIgnoreCase("NONE")) {
                    getLogger().warning("config: structures.types." + k + ".schematic-rotation must be RANDOM or NONE; using NONE for new structures");
                }
                if (!schematic.isEmpty()) {
                    if (types.getIntegerList(k + ".schematic-bounds").size() != 6) {
                        getLogger().warning("config: structures.types." + k + ".schematic is set but schematic-bounds must contain six integers");
                    }
                    ConfigurationSection markers = types.getConfigurationSection(k + ".markers");
                    for (String required : List.of("ALTAR", "ARENA", "KEEPER_SPAWN", "CHEST", "SEAL1", "SEAL2")) {
                        if (markers == null || markers.getList(required) == null || markers.getList(required).isEmpty()) {
                            getLogger().warning("config: structures.types." + k + ".markers." + required + " is required for a custom schematic");
                        }
                    }
                }
            }
        }
        for (String entry : entries) {
            String name = entry.split(":")[0].trim();
            if (ItemType.parse(name) == null && Component.parse(name) == null && Material.matchMaterial(name) == null) {
                getLogger().warning("config: unknown loot/reward entry '" + entry + "'");
            }
        }
    }

    public Database db() { return database; }
    public SoulAbilities abilities() { return abilities; }
    public SpecialItems items() { return items; }
    public TrialManager trials() { return trials; }
    public RitualManager rituals() { return rituals; }
    public StructureManager structures() { return structures; }

    // ---------------------------------------------------------------- profiles

    /** Loads (or randomly creates) the profile of an online player. */
    public PlayerProfile profile(Player p) {
        PlayerProfile profile = cache.get(p.getUniqueId());
        if (profile != null) return profile;
        profile = database.get(p.getUniqueId());
        if (profile == null) {
            SoulType[] types = SoulType.values();
            profile = new PlayerProfile(p.getUniqueId(), types[ThreadLocalRandom.current().nextInt(types.length)], 1, 0, 0, false, null, 1, null);
            database.save(profile);
        }
        cache.put(p.getUniqueId(), profile);
        return profile;
    }

    /** Profile by UUID for online or offline players; null if the player has never joined. */
    public PlayerProfile profileById(UUID id) {
        PlayerProfile cached = cache.get(id);
        return cached != null ? cached : database.get(id);
    }

    public void saveProfile(PlayerProfile p) {
        database.save(p);
    }

    @EventHandler
    public void quit(PlayerQuitEvent e) {
        PlayerProfile p = cache.remove(e.getPlayer().getUniqueId());
        if (p != null) database.save(p);
    }

    @EventHandler
    public void death(PlayerDeathEvent e) {
        Player victim = e.getEntity();
        PlayerProfile vp = profile(victim);
        vp.deaths++;
        if (!vp.ghost && vp.deaths >= getConfig().getInt("settings.ghost-deaths", 10)) {
            vp.ghost = true;
            victim.sendMessage(ChatColor.DARK_PURPLE + "You have become a Ghost. Revive with " + getConfig().getInt("souls.revive-cost", 8) + " Soul Fragments (/soul revive).");
        }
        saveProfile(vp);

        Player killer = victim.getKiller();
        if (killer == null || killer.equals(victim)) return;
        int hours = getConfig().getInt("settings.anti-farm-hours", 24);
        if (database.awardKill(killer.getUniqueId(), victim.getUniqueId(), hours)) {
            int amount = getConfig().getInt("settings.pvp-fragments-per-kill", 1);
            PlayerProfile kp = profile(killer);
            kp.fragments += amount;
            saveProfile(kp);
            killer.sendMessage(ChatColor.LIGHT_PURPLE + "+" + amount + " Soul Fragment" + (amount == 1 ? "" : "s"));
        } else {
            killer.sendMessage(ChatColor.GRAY + "No fragment: you recently killed this player.");
        }
    }

    // --------------------------------------------------------- client keybinds

    @Override
    public void onPluginMessageReceived(String channel, Player player, byte[] message) {
        if (!channel.equals(CHANNEL) || message.length < 1) return;
        String request = decode(message);
        if (request.equals("soul")) abilities.cast(player);
        else if (request.equals("item")) items.activateHeld(player);
    }

    /** The Fabric client writes a VarInt-length-prefixed string; accept that as well as a raw string. */
    private static String decode(byte[] data) {
        int value = 0, shift = 0, i = 0;
        while (i < data.length && i < 5) {
            int b = data[i++];
            value |= (b & 0x7F) << shift;
            if ((b & 0x80) == 0) break;
            shift += 7;
        }
        if (value == data.length - i) return new String(data, i, value, StandardCharsets.UTF_8);
        return new String(data, StandardCharsets.UTF_8).trim();
    }
}
