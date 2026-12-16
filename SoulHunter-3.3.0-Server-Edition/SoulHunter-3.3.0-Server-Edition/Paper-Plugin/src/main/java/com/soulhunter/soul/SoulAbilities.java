package com.soulhunter.soul;

import com.soulhunter.SoulHunterPlugin;
import com.soulhunter.data.PlayerProfile;
import com.soulhunter.util.Fx;
import com.soulhunter.util.Targets;
import org.bukkit.*;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.block.Block;
import org.bukkit.entity.*;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityTargetLivingEntityEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Vector;

import java.util.*;

/** The eight Souls and their three-level abilities. */
public final class SoulAbilities implements Listener {
    private final SoulHunterPlugin plugin;
    private final NamespacedKey golemKey;
    private final Map<UUID, Long> bloodArmedUntil = new HashMap<>();
    private final Map<UUID, Long> vampireUntil = new HashMap<>();
    /** owner -> (enemy player -> expiry ms). Soul Golems only attack players who are in combat with their owner. */
    private final Map<UUID, Map<UUID, Long>> combat = new HashMap<>();
    /** owner -> their living Soul Golem. */
    private final Map<UUID, UUID> golems = new HashMap<>();
    private BukkitTask guardTask;

    public SoulAbilities(SoulHunterPlugin plugin) {
        this.plugin = plugin;
        this.golemKey = new NamespacedKey(plugin, "soul_golem_owner");
        guardTask = Bukkit.getScheduler().runTaskTimer(plugin, this::guardTick, 10L, 10L);
    }

    public void shutdown() {
        if (guardTask != null) guardTask.cancel();
        for (UUID id : new ArrayList<>(golems.values())) {
            Entity e = Bukkit.getEntity(id);
            if (e != null) e.remove();
        }
        golems.clear();
    }

    public boolean isSoulGolem(Entity e) {
        return e instanceof IronGolem && e.getPersistentDataContainer().has(golemKey, PersistentDataType.STRING);
    }

    private UUID golemOwner(Entity e) {
        String s = e.getPersistentDataContainer().get(golemKey, PersistentDataType.STRING);
        return s == null ? null : UUID.fromString(s);
    }

    // ------------------------------------------------------------------ cast

    public boolean cast(Player p) {
        PlayerProfile profile = plugin.profile(p);
        if (profile.ghost) {
            p.sendMessage(ChatColor.RED + "Ghosts cannot use Soul abilities. Revive with /soul revive.");
            return false;
        }
        if (plugin.trials().isSoulDrained(p)) {
            p.sendMessage(ChatColor.DARK_PURPLE + "Soul Drain suppresses your Soul right now.");
            return false;
        }
        SoulType s = profile.soul;
        String key = "soul:" + s.name();
        long remaining = plugin.db().cooldownRemaining(p.getUniqueId(), key);
        if (remaining > 0) {
            p.sendMessage(ChatColor.RED + "Your " + s + " Soul is on cooldown for " + (remaining / 1000 + 1) + "s.");
            return false;
        }
        int level = Math.max(1, Math.min(3, profile.level));
        boolean fired = switch (s) {
            case BLOOD -> blood(p);
            case GUARDIAN -> guardian(p, level);
            case VAMPIRE -> vampire(p, level);
            case TRACKER -> tracker(p, level);
            case TELEPORT -> teleport(p, level);
            case FROST -> frost(p, level);
            case TITAN -> titan(p, level);
            case GOLEM -> golem(p, level);
        };
        if (fired) {
            int cd = plugin.getConfig().getInt("souls.cooldown-seconds." + s.name(), 30);
            plugin.db().setCooldown(p.getUniqueId(), key, cd * 1000L);
        }
        return fired;
    }

    private void effect(LivingEntity e, PotionEffectType t, int ticks, int amp) {
        e.addPotionEffect(new PotionEffect(t, ticks, amp));
    }

    private boolean blood(Player p) {
        bloodArmedUntil.put(p.getUniqueId(), System.currentTimeMillis() + 15_000L);
        Fx.particle(p.getLocation().add(0, 1, 0), Particle.CRIMSON_SPORE, 30, 0.5, 0.8, 0.5, 0.02);
        p.sendMessage(ChatColor.RED + "Blood is armed for your next melee hit (15s).");
        return true;
    }

    private boolean guardian(Player p, int level) {
        effect(p, PotionEffectType.RESISTANCE, 100 + level * 40, Math.min(2, level - 1));
        effect(p, PotionEffectType.ABSORPTION, 100 + level * 40, level - 1);
        Fx.particle(p.getLocation().add(0, 1, 0), Particle.TOTEM_OF_UNDYING, 45, 1, 1, 1, 0.1);
        return true;
    }

    private boolean vampire(Player p, int level) {
        int ticks = 100 + level * 20;
        effect(p, PotionEffectType.STRENGTH, ticks, 0);
        effect(p, PotionEffectType.REGENERATION, 80 + level * 20, level - 1);
        vampireUntil.put(p.getUniqueId(), System.currentTimeMillis() + ticks * 50L);
        Fx.particle(p.getLocation().add(0, 1, 0), Particle.DAMAGE_INDICATOR, 15, 0.5, 0.8, 0.5, 0.05);
        return true;
    }

    private boolean tracker(Player p, int level) {
        Player target = null;
        double best = Double.MAX_VALUE;
        for (Player x : p.getWorld().getPlayers()) {
            if (x.equals(p) || x.getGameMode() == GameMode.SPECTATOR) continue;
            double d = x.getLocation().distanceSquared(p.getLocation());
            if (d < best) { best = d; target = x; }
        }
        if (target == null) {
            p.sendMessage(ChatColor.GRAY + "No player to track in this world.");
            return false;
        }
        p.setCompassTarget(target.getLocation());
        p.sendMessage(ChatColor.GOLD + "Nearest player: " + target.getName() + " (" + (int) Math.sqrt(best) + " blocks).");
        if (level >= 2) effect(target, PotionEffectType.GLOWING, (level - 1) * 100, 0); // 5s at II, 10s at III
        return true;
    }

    private boolean teleport(Player p, int level) {
        double range = 8.0 * level;
        Location eye = p.getEyeLocation();
        Vector dir = eye.getDirection();
        RayTraceResult hit = p.getWorld().rayTraceBlocks(eye, dir, range, FluidCollisionMode.NEVER, true);
        double max = hit == null ? range : Math.max(0, hit.getHitPosition().distance(eye.toVector()) - 0.6);
        Location destination = null;
        for (double d = max; d >= 1.0; d -= 0.5) {
            Location candidate = eye.clone().add(dir.clone().multiply(d));
            Block head = candidate.getBlock();
            Block feet = head.getRelative(0, -1, 0);
            Block below = feet.getRelative(0, -1, 0);
            if (head.isPassable() && feet.isPassable() && !feet.isLiquid() && below.getType() != Material.LAVA && below.getType() != Material.MAGMA_BLOCK) {
                destination = new Location(p.getWorld(), feet.getX() + 0.5, feet.getY(), feet.getZ() + 0.5, p.getLocation().getYaw(), p.getLocation().getPitch());
                break;
            }
        }
        if (destination == null) {
            p.sendMessage(ChatColor.RED + "No safe teleport location found.");
            return false;
        }
        Location from = p.getLocation();
        if (!p.teleport(destination)) {
            p.sendMessage(ChatColor.RED + "Something blocks your teleport here.");
            return false;
        }
        Fx.particle(from.add(0, 1, 0), Particle.PORTAL, 40, 0.4, 0.8, 0.4, 0.2);
        Fx.particle(destination.clone().add(0, 1, 0), Particle.PORTAL, 50, 0.5, 1, 0.5, 0.2);
        p.getWorld().playSound(destination, Sound.ENTITY_ENDERMAN_TELEPORT, 1f, 1f);
        return true;
    }

    private boolean frost(Player p, int level) {
        double radius = 4 + level * 2;
        for (LivingEntity t : Targets.enemies(plugin, p, p.getLocation(), radius)) {
            effect(t, PotionEffectType.SLOWNESS, 60 + level * 20, level);
            t.setFreezeTicks(Math.max(t.getFreezeTicks(), 140));
            Fx.particle(t.getLocation().add(0, 1, 0), Particle.SNOWFLAKE, 15, 0.4, 0.5, 0.4, 0.02);
        }
        Fx.ring(p.getLocation(), radius, Color.AQUA);
        return true;
    }

    private boolean titan(Player p, int level) {
        effect(p, PotionEffectType.STRENGTH, 100 + level * 30, level - 1);
        effect(p, PotionEffectType.RESISTANCE, 80 + level * 20, 0);
        p.setVelocity(p.getLocation().getDirection().multiply(1.1).setY(0.45));
        Fx.particle(p.getLocation(), Particle.EXPLOSION, 3, 0.5, 0.2, 0.5, 0);
        return true;
    }

    // ----------------------------------------------------------------- golem

    private double levelValue(String path, int level, double fallback) {
        List<Double> list = plugin.getConfig().getDoubleList(path);
        if (list.isEmpty()) return fallback;
        return list.get(Math.min(list.size() - 1, level - 1));
    }

    private boolean golem(Player p, int level) {
        double range = plugin.getConfig().getDouble("souls.golem.eye-range", 18);
        double eyeDamage = plugin.getConfig().getDouble("souls.golem.eye-damage", 6);
        double hp = levelValue("souls.golem.health", level, 80);
        double dmg = levelValue("souls.golem.damage", level, 10);
        int lifetime = (int) levelValue("souls.golem.lifetime-seconds", level, 20);

        Location eye = p.getEyeLocation();
        Vector dir = eye.getDirection();
        RayTraceResult r = p.getWorld().rayTrace(eye, dir, range, FluidCollisionMode.NEVER, true, 0.4,
                ent -> ent instanceof LivingEntity && !ent.equals(p) && !isSoulGolem(ent));
        Location impact = r == null
                ? eye.clone().add(dir.clone().multiply(range))
                : r.getHitPosition().toLocation(p.getWorld());

        // The Destruction Eye: a visible beam that detonates harmlessly to terrain.
        double dist = eye.distance(impact);
        for (double d = 1; d < dist; d += 0.6) {
            Fx.particle(eye.clone().add(dir.clone().multiply(d)), Particle.SOUL_FIRE_FLAME, 1, 0, 0, 0, 0);
        }
        Fx.particle(impact, Particle.EXPLOSION, 2, 0.4, 0.4, 0.4, 0);
        Fx.ring(impact, 3, Color.RED);
        p.getWorld().playSound(impact, Sound.ENTITY_GENERIC_EXPLODE, 0.7f, 1.4f);
        for (LivingEntity t : Targets.enemies(plugin, p, impact, 3)) t.damage(eyeDamage, p);

        // Only one Soul Golem per owner.
        UUID previous = golems.remove(p.getUniqueId());
        if (previous != null) {
            Entity old = Bukkit.getEntity(previous);
            if (old != null) old.remove();
        }

        Location spawn = Targets.standable(impact);
        IronGolem g = p.getWorld().spawn(spawn, IronGolem.class, golem -> {
            golem.setPlayerCreated(true);
            golem.setPersistent(false);
            golem.setCustomName(ChatColor.GRAY + "" + ChatColor.BOLD + p.getName() + "'s Soul Golem");
            golem.setCustomNameVisible(true);
            AttributeInstance maxHealth = golem.getAttribute(Attribute.MAX_HEALTH);
            if (maxHealth != null) maxHealth.setBaseValue(hp);
            golem.setHealth(hp);
            AttributeInstance attack = golem.getAttribute(Attribute.ATTACK_DAMAGE);
            if (attack != null) attack.setBaseValue(dmg);
            golem.getPersistentDataContainer().set(golemKey, PersistentDataType.STRING, p.getUniqueId().toString());
        });
        golems.put(p.getUniqueId(), g.getUniqueId());
        Fx.particle(spawn.clone().add(0, 1, 0), Particle.SOUL, 40, 0.6, 1, 0.6, 0.05);
        p.sendMessage(ChatColor.GRAY + "Your Soul Golem answers the call (" + (int) hp + " HP, " + (int) dmg + " damage, " + lifetime + "s).");
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (g.isValid()) {
                Fx.particle(g.getLocation().add(0, 1, 0), Particle.SOUL, 40, 0.6, 1, 0.6, 0.05);
                g.remove();
            }
        }, lifetime * 20L);
        return true;
    }

    /** Every 0.5s: pick targets for each Soul Golem within the protection radius. */
    private void guardTick() {
        if (golems.isEmpty()) return;
        double radius = plugin.getConfig().getDouble("souls.golem.protection-radius", 15);
        long now = System.currentTimeMillis();
        Iterator<Map.Entry<UUID, UUID>> it = golems.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<UUID, UUID> entry = it.next();
            Entity ent = Bukkit.getEntity(entry.getValue());
            Player owner = Bukkit.getPlayer(entry.getKey());
            if (!(ent instanceof IronGolem golem) || !golem.isValid()) { it.remove(); continue; }
            if (owner == null || !owner.isOnline() || owner.isDead()) { golem.remove(); it.remove(); continue; }
            if (!owner.getWorld().equals(golem.getWorld()) || owner.getLocation().distanceSquared(golem.getLocation()) > 40 * 40) {
                golem.teleport(owner.getLocation());
            }
            LivingEntity current = golem.getTarget();
            if (current != null && current.isValid() && current.getLocation().distanceSquared(golem.getLocation()) <= radius * radius) continue;

            Map<UUID, Long> enemies = combat.getOrDefault(entry.getKey(), Map.of());
            LivingEntity best = null;
            double bestDist = Double.MAX_VALUE;
            for (Entity near : golem.getNearbyEntities(radius, radius, radius)) {
                if (!(near instanceof LivingEntity le) || !le.isValid()) continue;
                boolean eligible = false;
                if (near instanceof Monster && !isSoulGolem(near)) eligible = true;
                else if (near instanceof Player pl && !pl.equals(owner)
                        && (pl.getGameMode() == GameMode.SURVIVAL || pl.getGameMode() == GameMode.ADVENTURE)
                        && enemies.getOrDefault(pl.getUniqueId(), 0L) > now) eligible = true;
                if (!eligible) continue;
                double d = near.getLocation().distanceSquared(golem.getLocation());
                if (d < bestDist) { bestDist = d; best = le; }
            }
            if (best != null) golem.setTarget(best);
        }
    }

    // ---------------------------------------------------------------- events

    @EventHandler(ignoreCancelled = true)
    public void bloodHit(EntityDamageByEntityEvent e) {
        if (!(e.getDamager() instanceof Player p)) return;
        Long until = bloodArmedUntil.remove(p.getUniqueId());
        if (until == null || until < System.currentTimeMillis()) return;
        if (e.getEntity() instanceof LivingEntity target && !target.equals(p)) {
            int level = plugin.profile(p).level;
            e.setDamage(e.getDamage() + 2 + level);
            effect(p, PotionEffectType.REGENERATION, 60, 0);
            Fx.particle(target.getLocation().add(0, 1, 0), Particle.DAMAGE_INDICATOR, 10, 0.3, 0.5, 0.3, 0.05);
        } else {
            bloodArmedUntil.put(p.getUniqueId(), until);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void vampireHit(EntityDamageByEntityEvent e) {
        if (!(e.getDamager() instanceof Player p) || !(e.getEntity() instanceof LivingEntity)) return;
        Long until = vampireUntil.get(p.getUniqueId());
        if (until == null || until < System.currentTimeMillis()) return;
        int level = plugin.profile(p).level;
        AttributeInstance max = p.getAttribute(Attribute.MAX_HEALTH);
        double cap = max == null ? 20 : max.getValue();
        p.setHealth(Math.min(cap, p.getHealth() + e.getFinalDamage() * (0.15 + 0.1 * level)));
        Fx.particle(p.getLocation().add(0, 1.5, 0), Particle.HEART, 1, 0.2, 0.2, 0.2, 0);
    }

    /** Tracks who is fighting whom so Soul Golems only attack players that are actually enemies of their owner. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void combatTag(EntityDamageByEntityEvent e) {
        if (!(e.getEntity() instanceof Player victim)) return;
        Player attacker = null;
        if (e.getDamager() instanceof Player a) attacker = a;
        else if (e.getDamager() instanceof Projectile proj && proj.getShooter() instanceof Player a) attacker = a;
        if (attacker == null || attacker.equals(victim)) return;
        long expiry = System.currentTimeMillis() + 20_000L;
        combat.computeIfAbsent(victim.getUniqueId(), k -> new HashMap<>()).put(attacker.getUniqueId(), expiry);
        combat.computeIfAbsent(attacker.getUniqueId(), k -> new HashMap<>()).put(victim.getUniqueId(), expiry);
    }

    @EventHandler(ignoreCancelled = true)
    public void golemTarget(EntityTargetLivingEntityEvent e) {
        if (!isSoulGolem(e.getEntity())) return;
        UUID owner = golemOwner(e.getEntity());
        LivingEntity target = e.getTarget();
        if (target == null) return;
        if (isSoulGolem(target) || target.getUniqueId().equals(owner)) { e.setCancelled(true); return; }
        if (target instanceof Player pl) {
            boolean enemy = combat.getOrDefault(owner, Map.of()).getOrDefault(pl.getUniqueId(), 0L) > System.currentTimeMillis();
            if (!enemy || pl.getGameMode() == GameMode.CREATIVE || pl.getGameMode() == GameMode.SPECTATOR) e.setCancelled(true);
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void golemFriendlyFire(EntityDamageByEntityEvent e) {
        if (!isSoulGolem(e.getDamager())) return;
        UUID owner = golemOwner(e.getDamager());
        if (isSoulGolem(e.getEntity()) || e.getEntity().getUniqueId().equals(owner)) e.setCancelled(true);
    }

    @EventHandler
    public void quit(PlayerQuitEvent e) {
        UUID id = e.getPlayer().getUniqueId();
        bloodArmedUntil.remove(id);
        vampireUntil.remove(id);
        combat.remove(id);
        UUID g = golems.remove(id);
        if (g != null) {
            Entity ent = Bukkit.getEntity(g);
            if (ent != null) ent.remove();
        }
    }
}
