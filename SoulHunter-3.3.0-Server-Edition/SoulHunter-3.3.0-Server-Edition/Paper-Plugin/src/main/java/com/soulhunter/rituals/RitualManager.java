package com.soulhunter.rituals;

import com.soulhunter.SoulHunterPlugin;
import com.soulhunter.items.ItemType;
import com.soulhunter.items.SpecialItems;
import com.soulhunter.util.Fx;
import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.scheduler.BukkitTask;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.UUID;

/**
 * Contested Soul Rituals. Any player may start a ritual for a ritual-exclusive weapon, subject to a personal
 * cooldown and global single-ritual limit; coordinates are revealed in stages, then the first player who holds
 * the altar for the claim time receives the weapon.
 * The active ritual is persisted and resumes after a restart. Claims in progress do not.
 */
public final class RitualManager implements Listener {
    private final SoulHunterPlugin plugin;
    private Location altar;
    private ItemType reward;
    private long started;
    private boolean revealedX, revealedZ, revealedExact, announcedReady;
    private UUID claimant;
    private BukkitTask ticker, claimTask;

    public RitualManager(SoulHunterPlugin plugin) {
        this.plugin = plugin;
        load();
    }

    public boolean active() { return altar != null; }

    public static boolean isRitualWeapon(ItemType t) {
        return t == ItemType.BLOODTHORN || t == ItemType.SOUL_SOVEREIGN || t == ItemType.ENDBRINGER;
    }

    // ----------------------------------------------------------- lifecycle

    public boolean start(Player starter, ItemType weapon) {
        if (altar != null) {
            starter.sendMessage(ChatColor.RED + "A ritual is already active.");
            return false;
        }
        if (!isRitualWeapon(weapon)) {
            starter.sendMessage(ChatColor.RED + "Rituals can only award Bloodthorn, Soul Sovereign or Endbringer.");
            return false;
        }
        long startCooldown = plugin.db().cooldownRemaining(starter.getUniqueId(), "ritual-start");
        if (startCooldown > 0) {
            long hours = (startCooldown + 3_599_999L) / 3_600_000L;
            starter.sendMessage(ChatColor.RED + "You can start another ritual in about " + hours + " hour(s).");
            return false;
        }
        if (!plugin.items().stockAvailable(weapon)) {
            starter.sendMessage(ChatColor.RED + weapon.display + " has no remaining stock.");
            return false;
        }
        altar = starter.getLocation().getBlock().getLocation();
        if (!altar.getBlock().getType().isAir()) {
            starter.sendMessage(ChatColor.RED + "Stand in a clear, empty block space before starting the ritual.");
            altar = null;
            return false;
        }
        reward = weapon;
        started = System.currentTimeMillis();
        revealedX = revealedZ = revealedExact = announcedReady = false;
        claimant = null;
        altar.getBlock().setType(Material.CRYING_OBSIDIAN, false);
        starter.teleport(altar.clone().add(0.5, 1, 0.5)); // do not leave the starter inside the altar block
        long cooldownHours = Math.max(0, plugin.getConfig().getLong("ritual.player-start-cooldown-hours", 24));
        if (cooldownHours > 0) plugin.db().setCooldown(starter.getUniqueId(), "ritual-start", cooldownHours * 3_600_000L);
        save();
        beginTicking();
        Bukkit.broadcastMessage(ChatColor.LIGHT_PURPLE + "" + ChatColor.BOLD + "A Soul Ritual has begun! " + ChatColor.GRAY
                + "A legendary weapon is at stake. Coordinates will be revealed over time.");
        return true;
    }

    private void beginTicking() {
        if (ticker != null) ticker.cancel();
        ticker = Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 20L, 20L);
    }

    private long minutesElapsed() { return (System.currentTimeMillis() - started) / 60_000L; }

    private void tick() {
        if (altar == null) return;
        long minutes = minutesElapsed();
        int xMin = plugin.getConfig().getInt("ritual.reveal-x-minute", 5);
        int zMin = plugin.getConfig().getInt("ritual.reveal-z-minute", 10);
        int exactMin = plugin.getConfig().getInt("ritual.reveal-exact-minute", 15);
        int claimMin = plugin.getConfig().getInt("ritual.claim-minute", 30);

        if (!revealedX && minutes >= xMin) {
            revealedX = true;
            Bukkit.broadcastMessage(ChatColor.LIGHT_PURPLE + "Ritual X coordinate: " + ChatColor.WHITE + altar.getBlockX());
        }
        if (!revealedZ && minutes >= zMin) {
            revealedZ = true;
            Bukkit.broadcastMessage(ChatColor.LIGHT_PURPLE + "Ritual Z coordinate: " + ChatColor.WHITE + altar.getBlockZ());
        }
        if (!revealedExact && minutes >= exactMin) {
            revealedExact = true;
            Bukkit.broadcastMessage(ChatColor.LIGHT_PURPLE + "Ritual location: " + ChatColor.WHITE + altar.getBlockX() + ", " + altar.getBlockY() + ", " + altar.getBlockZ()
                    + ChatColor.GRAY + " in " + altar.getWorld().getName());
        }
        if (!announcedReady && minutes >= claimMin) {
            announcedReady = true;
            Bukkit.broadcastMessage(ChatColor.GOLD + "" + ChatColor.BOLD + "The ritual altar can now be claimed!");
        }
        Fx.particle(altar.clone().add(0.5, 1.2, 0.5), Particle.SOUL_FIRE_FLAME, 6, 0.3, 0.6, 0.3, 0.01);
        if (announcedReady) Fx.particle(altar.clone().add(0.5, 1.5, 0.5), Particle.END_ROD, 8, 0.4, 1.2, 0.4, 0.02);
    }

    private void end(boolean removeAltar) {
        if (ticker != null) ticker.cancel();
        if (claimTask != null) claimTask.cancel();
        ticker = null;
        claimTask = null;
        if (altar != null && removeAltar) altar.getBlock().setType(Material.AIR, false);
        altar = null;
        reward = null;
        claimant = null;
        clearSaved();
    }

    public void cancel() { end(true); }

    public void shutdown() {
        if (ticker != null) ticker.cancel();
        if (claimTask != null) claimTask.cancel();
    }

    public String statusLine() {
        if (altar == null) return "No ritual is active.";
        return "Ritual for " + reward.display + " active for " + minutesElapsed() + " minute(s)."
                + (claimant != null ? " A claim is in progress." : "");
    }

    // ------------------------------------------------------------- claiming

    @EventHandler(priority = EventPriority.LOW)
    public void interact(PlayerInteractEvent e) {
        if (altar == null || e.getHand() != EquipmentSlot.HAND || !e.getAction().isRightClick()) return;
        Block b = e.getClickedBlock();
        if (b == null || !b.getLocation().equals(altar)) return;
        e.setUseItemInHand(Event.Result.DENY);
        e.setCancelled(true);
        Player p = e.getPlayer();
        if (minutesElapsed() < plugin.getConfig().getInt("ritual.claim-minute", 30)) {
            p.sendMessage(ChatColor.GRAY + "The altar is not ready yet.");
            return;
        }
        if (claimant != null) {
            p.sendMessage(ChatColor.RED + "Someone is already channelling the altar. Interrupt them!");
            return;
        }
        String problem = eligibility(p);
        if (problem != null) {
            p.sendMessage(ChatColor.RED + problem);
            return;
        }
        claimant = p.getUniqueId();
        long seconds = plugin.getConfig().getLong("settings.ritual-claim-seconds", 10);
        Bukkit.broadcastMessage(ChatColor.GOLD + p.getName() + " is claiming the ritual altar!");
        p.sendMessage(ChatColor.GOLD + "Channelling... stand still for " + seconds + " seconds and do not take damage.");
        claimTask = Bukkit.getScheduler().runTaskLater(plugin, () -> finishClaim(p), seconds * 20L);
    }

    private String eligibility(Player p) {
        SpecialItems items = plugin.items();
        if (plugin.getConfig().getBoolean("settings.one-special-item-per-player", true) && plugin.profile(p).specialItem != null) {
            return "You already own a special item.";
        }
        if (!items.stockAvailable(reward)) return reward.display + " is no longer available.";
        if (reward == ItemType.ENDBRINGER && !p.getInventory().contains(Material.DRAGON_EGG)) {
            return "The Endbringer requires a Dragon Egg in your inventory.";
        }
        return null;
    }

    private void finishClaim(Player p) {
        if (altar == null || claimant == null || !claimant.equals(p.getUniqueId()) || !p.isOnline()) return;
        String problem = eligibility(p);
        if (problem != null) {
            interrupt(p, problem);
            return;
        }
        if (reward == ItemType.ENDBRINGER) p.getInventory().removeItem(new org.bukkit.inventory.ItemStack(Material.DRAGON_EGG, 1));
        SpecialItems.IssueResult result = plugin.items().issue(p, reward, 1, false);
        if (result != SpecialItems.IssueResult.OK) {
            if (reward == ItemType.ENDBRINGER) p.getInventory().addItem(new org.bukkit.inventory.ItemStack(Material.DRAGON_EGG, 1));
            interrupt(p, "The ritual could not complete (" + result + "). Free an inventory slot and try again.");
            return;
        }
        Bukkit.broadcastMessage(ChatColor.LIGHT_PURPLE + "" + ChatColor.BOLD + p.getName() + " has claimed " + reward.display + "!");
        p.getWorld().strikeLightningEffect(altar);
        end(true);
    }

    private void interrupt(Player p, String reason) {
        claimant = null;
        if (claimTask != null) { claimTask.cancel(); claimTask = null; }
        p.sendMessage(ChatColor.RED + reason);
    }

    @EventHandler(ignoreCancelled = true)
    public void move(PlayerMoveEvent e) {
        if (claimant == null || !claimant.equals(e.getPlayer().getUniqueId()) || e.getTo() == null) return;
        Location a = e.getFrom(), b = e.getTo();
        if (a.getX() != b.getX() || a.getZ() != b.getZ()) interrupt(e.getPlayer(), "You moved. The claim was interrupted.");
        else if (altar != null && b.distanceSquared(altar) > 25) interrupt(e.getPlayer(), "You left the altar.");
    }

    @EventHandler(ignoreCancelled = true)
    public void damage(EntityDamageEvent e) {
        if (e.getEntity() instanceof Player p && claimant != null && claimant.equals(p.getUniqueId())) {
            interrupt(p, "You were hit. The claim was interrupted.");
        }
    }

    @EventHandler
    public void quit(PlayerQuitEvent e) {
        if (claimant != null && claimant.equals(e.getPlayer().getUniqueId())) interrupt(e.getPlayer(), "Claim interrupted.");
    }

    // The altar block is indestructible while a ritual is running.
    @EventHandler(ignoreCancelled = true)
    public void breakAltar(BlockBreakEvent e) {
        if (altar != null && e.getBlock().getLocation().equals(altar)) e.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void entityExplode(EntityExplodeEvent e) {
        if (altar != null) e.blockList().removeIf(b -> b.getLocation().equals(altar));
    }

    @EventHandler(ignoreCancelled = true)
    public void blockExplode(BlockExplodeEvent e) {
        if (altar != null) e.blockList().removeIf(b -> b.getLocation().equals(altar));
    }

    // ---------------------------------------------------------- persistence

    private void load() {
        try (Statement s = plugin.db().conn().createStatement(); ResultSet r = s.executeQuery("SELECT item_id,world,x,y,z,started_ms FROM ritual WHERE id=1")) {
            if (!r.next()) return;
            World w = Bukkit.getWorld(r.getString("world"));
            ItemType t = ItemType.parse(r.getString("item_id"));
            if (w == null || t == null) return;
            altar = new Location(w, r.getInt("x"), r.getInt("y"), r.getInt("z"));
            reward = t;
            started = r.getLong("started_ms");
            long minutes = minutesElapsed();
            revealedX = minutes >= plugin.getConfig().getInt("ritual.reveal-x-minute", 5);
            revealedZ = minutes >= plugin.getConfig().getInt("ritual.reveal-z-minute", 10);
            revealedExact = minutes >= plugin.getConfig().getInt("ritual.reveal-exact-minute", 15);
            announcedReady = minutes >= plugin.getConfig().getInt("ritual.claim-minute", 30);
            beginTicking();
            plugin.getLogger().info("Resumed active ritual for " + t.display + ".");
        } catch (SQLException e) {
            plugin.getLogger().warning("Could not load ritual: " + e.getMessage());
        }
    }

    private void save() {
        try (PreparedStatement p = plugin.db().conn().prepareStatement("INSERT OR REPLACE INTO ritual(id,item_id,world,x,y,z,started_ms) VALUES(1,?,?,?,?,?,?)")) {
            p.setString(1, reward.name());
            p.setString(2, altar.getWorld().getName());
            p.setInt(3, altar.getBlockX());
            p.setInt(4, altar.getBlockY());
            p.setInt(5, altar.getBlockZ());
            p.setLong(6, started);
            p.executeUpdate();
        } catch (SQLException e) {
            plugin.getLogger().warning("Could not save ritual: " + e.getMessage());
        }
    }

    private void clearSaved() {
        plugin.db().update("DELETE FROM ritual WHERE id=1");
    }
}
