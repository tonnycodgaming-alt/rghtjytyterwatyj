package com.soulhunter.trials;

import com.soulhunter.SoulHunterPlugin;
import com.soulhunter.items.LootTable;
import com.soulhunter.util.Fx;
import com.soulhunter.util.Targets;
import org.bukkit.*;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.boss.BarColor;
import org.bukkit.boss.BarStyle;
import org.bukkit.boss.BossBar;
import org.bukkit.entity.*;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.inventory.EntityEquipment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Vector;

import java.util.*;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.BiConsumer;

/**
 * Soul Trials: five stages, three difficulty tiers, random modifiers, player-count scaling and the Soulkeeper boss.
 *
 * A trial is anchored to a centre point and a radius. Everything that leaves the arena is pulled back (mobs) or
 * eliminated after a grace period (players). Death, quitting or teleporting out loses the attempt.
 */
public final class TrialManager implements Listener {
    public enum Tier { CORRUPTED, CATACLYSM, APOCALYPSE }

    public enum Modifier {
        CORRUPTION("Corruption", "Enemies have extra health."),
        BLOOD_MOON("Blood Moon", "Enemies deal more damage."),
        SOUL_DRAIN("Soul Drain", "Soul abilities are suppressed in periodic windows."),
        REINFORCEMENTS("Reinforcements", "Extra enemy waves join each stage."),
        ANCIENT_FURY("Ancient Fury", "The Soulkeeper is far more aggressive."),
        UNSTABLE_ARENA("Unstable Arena", "Dangerous zones erupt across the arena.");

        public final String display;
        public final String description;
        Modifier(String display, String description) { this.display = display; this.description = description; }
    }

    public enum Theme {
        DEFAULT("Corrupted", ChatColor.DARK_RED),
        FROZEN("Frostbound", ChatColor.AQUA),
        VOID("Voidtouched", ChatColor.DARK_PURPLE),
        FORTRESS("Fallen", ChatColor.RED),
        VAULT("Warded", ChatColor.GOLD);

        public final String prefix;
        public final ChatColor color;
        Theme(String prefix, ChatColor color) { this.prefix = prefix; this.color = color; }
    }

    private enum Phase { COUNTDOWN, FIGHT }

    private static final String[] STAGE_NAMES = {"", "Soulbound Horde", "Corrupted Warriors", "Soul Hunters", "Ancient Guardians", "Soulkeeper"};
    private static final String[] ARMOR = {"IRON", "DIAMOND", "NETHERITE"};

    private record Slam(Location loc, double radius, double damage, int at, boolean boss) { }

    private final class Run {
        final UUID id = UUID.randomUUID();
        final Tier tier;
        final Theme theme;
        final World world;
        final Location center;
        final double radius;
        final int scaleN;
        final Set<UUID> participants = new LinkedHashSet<>();
        final List<Modifier> modifiers = new ArrayList<>();
        final Set<UUID> mobs = new HashSet<>();
        final Set<UUID> adds = new HashSet<>();
        final List<Slam> slams = new ArrayList<>();
        final Map<UUID, Integer> outside = new HashMap<>();
        final BossBar bar;
        final BiConsumer<Boolean, Set<UUID>> callback;
        double healthMult, damageMult;
        Phase phase = Phase.COUNTDOWN;
        int countdown = 100;
        int stage = 0, ticks = 0, stageTotal = 1;
        boolean reinforcePending;
        int reinforceAt;
        boolean ended;
        UUID bossId;
        boolean p2Done, p3Done, enraged;
        int shieldUntil, nextSlam, nextHazard = 400;
        BukkitTask task;

        Run(Tier tier, Theme theme, Location center, double radius, int scaleN, BiConsumer<Boolean, Set<UUID>> callback) {
            this.tier = tier;
            this.theme = theme;
            this.center = center;
            this.world = center.getWorld();
            this.radius = radius;
            this.scaleN = scaleN;
            this.callback = callback;
            this.bar = Bukkit.createBossBar(ChatColor.DARK_PURPLE + "Soul Trial", BarColor.PURPLE, BarStyle.SEGMENTED_10);
        }
    }

    private final SoulHunterPlugin plugin;
    private final NamespacedKey trialKey;
    private final List<Run> runs = new ArrayList<>();
    private final Map<UUID, Run> runOf = new HashMap<>();

    public TrialManager(SoulHunterPlugin plugin) {
        this.plugin = plugin;
        this.trialKey = new NamespacedKey(plugin, "trial_run");
    }

    // ------------------------------------------------------------- queries

    public boolean isInTrial(Player p) { return runOf.containsKey(p.getUniqueId()); }

    public boolean sameTrial(Player a, Player b) {
        Run ra = runOf.get(a.getUniqueId());
        return ra != null && ra == runOf.get(b.getUniqueId());
    }

    public boolean isTrialEntity(Entity e) {
        return e.getPersistentDataContainer().has(trialKey, PersistentDataType.STRING);
    }

    public boolean isSoulDrained(Player p) {
        Run r = runOf.get(p.getUniqueId());
        return r != null && drained(r);
    }

    private boolean drained(Run r) {
        return r.modifiers.contains(Modifier.SOUL_DRAIN) && r.stage > 0 && r.ticks % 1200 >= 900;
    }

    public String status(Player p) {
        Run r = runOf.get(p.getUniqueId());
        if (r == null) {
            long cd = plugin.db().cooldownRemaining(p.getUniqueId(), "trial");
            return cd > 0 ? ChatColor.RED + "No active trial. Your cooldown ends in " + formatTime(cd) + "." : ChatColor.GREEN + "No active trial. You are ready to begin one.";
        }
        StringBuilder mods = new StringBuilder();
        for (Modifier m : r.modifiers) mods.append(m.display).append(' ');
        return ChatColor.LIGHT_PURPLE + r.tier.name() + " trial, stage " + r.stage + "/5 (" + STAGE_NAMES[Math.max(1, r.stage)] + "), "
                + r.participants.size() + " player(s) alive. Modifiers: " + mods.toString().trim();
    }

    private String formatTime(long ms) {
        long s = ms / 1000;
        return (s / 3600) + "h " + ((s % 3600) / 60) + "m";
    }

    // --------------------------------------------------------------- start

    /** Command entry point: arena centred on the player. */
    public boolean start(Player player, Tier tier) {
        double radius = plugin.getConfig().getDouble("trials.arena-radius", 24);
        return start(player, tier, Theme.DEFAULT, player.getLocation().getBlock().getLocation().add(0.5, 0, 0.5), radius, null);
    }

    public boolean start(Player starter, Tier tier, Theme theme, Location center, double radius, BiConsumer<Boolean, Set<UUID>> callback) {
        if (runOf.containsKey(starter.getUniqueId())) {
            starter.sendMessage(ChatColor.RED + "You are already inside a Soul Trial.");
            return false;
        }
        for (Run other : runs) {
            if (other.world.equals(center.getWorld()) && other.center.distanceSquared(center) < Math.pow(other.radius + radius + 10, 2)) {
                starter.sendMessage(ChatColor.RED + "A Soul Trial is already active nearby.");
                return false;
            }
        }
        long cd = plugin.db().cooldownRemaining(starter.getUniqueId(), "trial");
        if (cd > 0) {
            starter.sendMessage(ChatColor.RED + "Your Soul Trial cooldown ends in " + formatTime(cd) + ".");
            return false;
        }

        int max = plugin.getConfig().getInt("trials.max-players", 10);
        int joinRadius = plugin.getConfig().getInt("trials.join-radius", 14);
        List<Player> group = new ArrayList<>();
        group.add(starter);
        for (Player other : center.getWorld().getPlayers()) {
            if (group.size() >= max) break;
            if (other.equals(starter) || other.getGameMode() == GameMode.SPECTATOR) continue;
            if (other.getLocation().distanceSquared(center) > (double) joinRadius * joinRadius) continue;
            if (runOf.containsKey(other.getUniqueId())) continue;
            if (plugin.db().cooldownRemaining(other.getUniqueId(), "trial") > 0) {
                other.sendMessage(ChatColor.RED + "You are on Soul Trial cooldown and cannot join this attempt.");
                continue;
            }
            group.add(other);
        }

        Run r = new Run(tier, theme, center.clone(), radius, group.size(), callback);
        int modCount = Math.min(Modifier.values().length, plugin.getConfig().getInt("trials.tiers." + tier.name() + ".modifiers", 2));
        List<Modifier> pool = new ArrayList<>(List.of(Modifier.values()));
        Collections.shuffle(pool);
        r.modifiers.addAll(pool.subList(0, modCount));

        double perPlayerHealth = plugin.getConfig().getDouble("trials.player-health-scale", 0.06);
        r.healthMult = plugin.getConfig().getDouble("trials.tiers." + tier.name() + ".health-multiplier", 1.0) * (1 + perPlayerHealth * (group.size() - 1));
        r.damageMult = plugin.getConfig().getDouble("trials.tiers." + tier.name() + ".damage-multiplier", 1.0);
        if (r.modifiers.contains(Modifier.CORRUPTION)) r.healthMult *= 1.25;
        if (r.modifiers.contains(Modifier.BLOOD_MOON)) r.damageMult *= 1.25;

        long cooldownMs = plugin.getConfig().getInt("trials.cooldown-hours", 2) * 3_600_000L;
        for (Player p : group) {
            r.participants.add(p.getUniqueId());
            runOf.put(p.getUniqueId(), r);
            r.bar.addPlayer(p);
            plugin.db().setCooldown(p.getUniqueId(), "trial", cooldownMs);
            plugin.db().addActiveTrial(p.getUniqueId());
        }
        runs.add(r);

        StringBuilder mods = new StringBuilder();
        for (Modifier m : r.modifiers) mods.append("\n  " + ChatColor.DARK_PURPLE + m.display + ChatColor.GRAY + ": " + m.description);
        for (Player p : group) {
            p.sendMessage(ChatColor.DARK_PURPLE + "" + ChatColor.BOLD + "Soul Trial: " + tier + ChatColor.GRAY + " (" + group.size() + " player(s)). Dying, leaving the arena or logging out forfeits the attempt.");
            p.sendMessage(ChatColor.GRAY + "Modifiers:" + mods);
            p.playSound(p.getLocation(), Sound.ENTITY_WITHER_SPAWN, 0.6f, 0.8f);
        }
        r.task = Bukkit.getScheduler().runTaskTimer(plugin, () -> {
            try {
                tick(r);
            } catch (Exception ex) {
                plugin.getLogger().severe("Soul Trial crashed and was cancelled (cooldowns refunded): " + ex);
                ex.printStackTrace();
                end(r, false, true);
            }
        }, 10L, 10L);
        return true;
    }

    // ---------------------------------------------------------------- tick

    private void tick(Run r) {
        if (r.ended) return;
        r.ticks += 10;
        maintainPlayers(r);
        if (r.ended) return;
        maintainMobs(r);
        tickModifiers(r);
        resolveSlams(r);

        if (r.phase == Phase.COUNTDOWN) {
            r.countdown -= 10;
            if (r.stage == 0) r.bar.setTitle(ChatColor.DARK_PURPLE + "Soul Trial begins in " + Math.max(0, r.countdown / 20) + "s");
            if (r.countdown <= 0) spawnStage(r);
            return;
        }
        if (r.stage < 5) {
            if (r.mobs.isEmpty()) {
                if (r.reinforcePending) spawnReinforcements(r);
                else {
                    r.phase = Phase.COUNTDOWN;
                    r.countdown = 80;
                    r.bar.setTitle(ChatColor.GREEN + "Stage " + r.stage + " cleared");
                    r.bar.setProgress(1);
                    for (UUID id : r.participants) {
                        Player p = Bukkit.getPlayer(id);
                        if (p != null) p.playSound(p.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 0.7f, 0.8f);
                    }
                }
            } else {
                if (r.reinforcePending && r.ticks >= r.reinforceAt) spawnReinforcements(r);
                r.bar.setProgress(Math.max(0.02, Math.min(1.0, (double) r.mobs.size() / Math.max(1, r.stageTotal))));
            }
            if (r.stage == 4 && r.ticks % 160 == 0) guardianPulse(r);
        } else {
            bossTick(r);
        }
        int limit = plugin.getConfig().getInt("trials.max-minutes", 25) * 1200;
        if (r.ticks > limit) {
            message(r, ChatColor.RED + "The trial collapses: time ran out.");
            end(r, false, false);
        }
    }

    private void maintainPlayers(Run r) {
        for (UUID id : new ArrayList<>(r.participants)) {
            Player p = Bukkit.getPlayer(id);
            if (p == null || !p.isOnline()) { eliminate(r, id, null); continue; }
            boolean outside = !p.getWorld().equals(r.world)
                    || p.getLocation().distanceSquared(r.center) > Math.pow(r.radius + 2, 2);
            if (outside) {
                int t = r.outside.merge(id, 10, Integer::sum);
                if (t == 10 || t % 60 == 0) p.sendMessage(ChatColor.RED + "Return to the arena! You will forfeit in " + Math.max(0, (200 - t) / 20) + "s.");
                if (t >= 200) eliminate(r, id, ChatColor.RED + "You abandoned the trial and forfeited your attempt.");
            } else {
                r.outside.remove(id);
            }
            if (r.ended) return;
        }
    }

    private void maintainMobs(Run r) {
        r.mobs.removeIf(id -> {
            Entity e = Bukkit.getEntity(id);
            return e == null || !e.isValid() || e.isDead();
        });
        r.adds.removeIf(id -> !r.mobs.contains(id));
        for (UUID id : r.mobs) {
            Entity e = Bukkit.getEntity(id);
            if (e == null) continue;
            if (!e.getWorld().equals(r.world) || e.getLocation().distanceSquared(r.center) > r.radius * r.radius) {
                e.teleport(spawnPoint(r)); // trial enemies never leave their arena
            }
            if (e instanceof Mob m && m.getTarget() == null) {
                Player t = randomParticipant(r);
                if (t != null) m.setTarget(t);
            }
        }
    }

    private void tickModifiers(Run r) {
        if (r.stage == 0) return;
        if (r.modifiers.contains(Modifier.SOUL_DRAIN) && r.ticks % 1200 == 900) {
            message(r, ChatColor.DARK_PURPLE + "Soul Drain: your Soul abilities are suppressed for 15 seconds!");
        }
        if (r.modifiers.contains(Modifier.UNSTABLE_ARENA) && r.ticks >= r.nextHazard) {
            r.nextHazard = r.ticks + 240;
            int zones = 1 + r.scaleN / 3;
            for (int i = 0; i < zones; i++) {
                double a = ThreadLocalRandom.current().nextDouble() * Math.PI * 2;
                double d = ThreadLocalRandom.current().nextDouble() * (r.radius * 0.8);
                Location loc = Targets.standable(r.center.clone().add(Math.cos(a) * d, 3, Math.sin(a) * d));
                r.slams.add(new Slam(loc, 3.5, 5 * r.damageMult, r.ticks + 60, false));
            }
        }
    }

    private void resolveSlams(Run r) {
        Iterator<Slam> it = r.slams.iterator();
        while (it.hasNext()) {
            Slam s = it.next();
            if (r.ticks < s.at) {
                Fx.ring(s.loc, s.radius, Color.RED);
                Fx.particle(s.loc.clone().add(0, 0.5, 0), Particle.FLAME, 3, s.radius / 3, 0.1, s.radius / 3, 0.01);
                continue;
            }
            it.remove();
            Fx.particle(s.loc.clone().add(0, 1, 0), Particle.EXPLOSION, 4, s.radius / 2, 0.5, s.radius / 2, 0);
            r.world.playSound(s.loc, Sound.ENTITY_GENERIC_EXPLODE, 0.8f, s.boss ? 0.7f : 1.1f);
            for (UUID id : r.participants) {
                Player p = Bukkit.getPlayer(id);
                if (p == null || !p.getWorld().equals(s.loc.getWorld())) continue;
                if (p.getLocation().distanceSquared(s.loc) > s.radius * s.radius) continue;
                p.damage(s.damage);
                Vector v = p.getLocation().toVector().subtract(s.loc.toVector());
                if (v.lengthSquared() < 0.01) v = new Vector(0, 0.1, 0);
                p.setVelocity(v.normalize().multiply(s.boss ? 1.1 : 0.6).setY(0.5));
            }
        }
    }

    // -------------------------------------------------------------- stages

    private void spawnStage(Run r) {
        r.stage++;
        r.phase = Phase.FIGHT;
        r.mobs.clear();
        r.bar.setTitle(ChatColor.DARK_PURPLE + "Soul Trial: Stage " + r.stage + "/5 - " + STAGE_NAMES[r.stage]);
        r.bar.setProgress(1);
        message(r, ChatColor.DARK_PURPLE + "Stage " + r.stage + ": " + STAGE_NAMES[r.stage]);
        for (UUID id : r.participants) {
            Player p = Bukkit.getPlayer(id);
            if (p != null) p.playSound(p.getLocation(), Sound.ENTITY_ENDER_DRAGON_GROWL, 0.5f, 1.2f);
        }
        if (r.stage == 5) {
            spawnBoss(r);
            return;
        }
        spawnStageMobs(r, r.stage, baseCount(r, r.stage), true);
        r.stageTotal = Math.max(1, r.mobs.size());
        r.reinforcePending = r.modifiers.contains(Modifier.REINFORCEMENTS);
        r.reinforceAt = r.ticks + 300;
    }

    private int baseCount(Run r, int stage) {
        int base = switch (stage) { case 1 -> 6; case 2 -> 4; case 3 -> 4; case 4 -> 2; default -> 0; };
        double wave = plugin.getConfig().getDouble("trials.tiers." + r.tier.name() + ".wave-multiplier", 1);
        double scale = 1 + plugin.getConfig().getDouble("trials.player-count-scale", 0.35) * (r.scaleN - 1);
        int cap = plugin.getConfig().getInt("trials.max-enemies-per-stage", 60);
        return Math.min(cap, (int) Math.ceil(base * wave * scale));
    }

    private void spawnReinforcements(Run r) {
        r.reinforcePending = false;
        int extra = Math.max(1, (int) Math.ceil(r.stageTotal * 0.5));
        spawnStageMobs(r, r.stage, extra, false);
        r.stageTotal += extra;
        message(r, ChatColor.RED + "Reinforcements arrive!");
    }

    private void spawnStageMobs(Run r, int stage, int count, boolean withMiniBosses) {
        int tierIdx = r.tier.ordinal();
        String armor = ARMOR[tierIdx];
        boolean frozen = r.theme == Theme.FROZEN;
        for (int i = 0; i < count; i++) {
            switch (stage) {
                case 1 -> {
                    EntityType type = switch (i % 3) { case 0 -> EntityType.DROWNED; case 1 -> EntityType.HUSK; default -> EntityType.ZOMBIE; };
                    LivingEntity m = spawnMob(r, type, type == EntityType.DROWNED ? "Drowned" : type == EntityType.HUSK ? "Husk" : "Soulbound", 1.0);
                    if (m != null && tierIdx > 0) dress(m, armor, null, tierIdx == 2 ? 0.5 : 0);
                }
                case 2 -> {
                    switch (i % 4) {
                        case 0 -> { // Brute: slow, tanky, heavily armoured
                            LivingEntity m = spawnMob(r, EntityType.ZOMBIE, "Brute", 1.6);
                            if (m != null) {
                                dress(m, armor, Material.valueOf(armor + "_SWORD"), 1.0);
                                m.addPotionEffect(new PotionEffect(PotionEffectType.RESISTANCE, PotionEffect.INFINITE_DURATION, 0, false, false));
                                m.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS, PotionEffect.INFINITE_DURATION, 0, false, false));
                            }
                        }
                        case 1 -> { // Skirmisher: fast and light
                            LivingEntity m = spawnMob(r, EntityType.HUSK, "Skirmisher", 0.9);
                            if (m != null) {
                                dress(m, "CHAINMAIL", Material.valueOf(armor + "_SWORD"), 0.5);
                                m.addPotionEffect(new PotionEffect(PotionEffectType.SPEED, PotionEffect.INFINITE_DURATION, 1, false, false));
                            }
                        }
                        case 2 -> { // Archer
                            LivingEntity m = spawnMob(r, frozen ? EntityType.STRAY : EntityType.SKELETON, "Archer", 1.2);
                            if (m != null) {
                                dress(m, armor, Material.BOW, 0.5);
                                m.addPotionEffect(new PotionEffect(PotionEffectType.STRENGTH, PotionEffect.INFINITE_DURATION, 0, false, false));
                            }
                        }
                        default -> { // Hexer
                            LivingEntity m = spawnMob(r, EntityType.WITCH, "Hexer", 1.4);
                            if (m != null) m.addPotionEffect(new PotionEffect(PotionEffectType.RESISTANCE, PotionEffect.INFINITE_DURATION, 0, false, false));
                        }
                    }
                }
                case 3 -> {
                    EntityType type = i % 2 == 0 ? EntityType.PILLAGER : EntityType.VINDICATOR;
                    LivingEntity m = spawnMob(r, type, type == EntityType.PILLAGER ? "Soul Marksman" : "Soul Hunter", 1.3);
                    if (m != null && tierIdx > 0) dress(m, armor, null, 0.4);
                }
                case 4 -> {
                    LivingEntity g = spawnMob(r, EntityType.GUARDIAN, "Ancient Guardian", 2.0);
                    if (g != null) {
                        g.setGravity(false);
                        g.teleport(g.getLocation().add(0, 3, 0));
                    }
                }
                default -> { }
            }
        }
        if (withMiniBosses && stage == 3) {
            for (int i = 0; i <= tierIdx; i++) {
                LivingEntity captain = spawnMob(r, EntityType.VINDICATOR, "Soul Hunter Captain", 4.0);
                if (captain != null) {
                    dress(captain, armor, Material.valueOf(armor + "_AXE"), 1.0);
                    captain.setGlowing(true);
                    captain.addPotionEffect(new PotionEffect(PotionEffectType.STRENGTH, PotionEffect.INFINITE_DURATION, 0, false, false));
                    captain.setCustomName(ChatColor.GOLD + "" + ChatColor.BOLD + "Soul Hunter Captain");
                }
            }
        }
    }

    private LivingEntity spawnMob(Run r, EntityType type, String role, double healthFactor) {
        Entity raw = r.world.spawnEntity(spawnPoint(r), type);
        if (!(raw instanceof LivingEntity mob)) { raw.remove(); return null; }
        AttributeInstance hp = mob.getAttribute(Attribute.MAX_HEALTH);
        if (hp != null) {
            double value = Math.min(1024, hp.getBaseValue() * r.healthMult * healthFactor);
            hp.setBaseValue(value);
            mob.setHealth(value);
        }
        AttributeInstance atk = mob.getAttribute(Attribute.ATTACK_DAMAGE);
        if (atk != null) atk.setBaseValue(atk.getBaseValue() * r.damageMult);
        mob.setCustomName(r.theme.color + r.theme.prefix + " " + role);
        mob.setCustomNameVisible(true);
        mob.setRemoveWhenFarAway(false);
        mob.setPersistent(false);
        mob.setCanPickupItems(false);
        mob.addPotionEffect(new PotionEffect(PotionEffectType.FIRE_RESISTANCE, PotionEffect.INFINITE_DURATION, 0, false, false));
        mob.getPersistentDataContainer().set(trialKey, PersistentDataType.STRING, r.id.toString());
        if (mob instanceof Mob m) {
            Player t = randomParticipant(r);
            if (t != null) m.setTarget(t);
        }
        r.mobs.add(mob.getUniqueId());
        return mob;
    }

    private void dress(LivingEntity m, String armorPrefix, Material weapon, double unused) {
        EntityEquipment eq = m.getEquipment();
        if (eq == null) return;
        eq.setHelmet(new ItemStack(Material.valueOf(armorPrefix + "_HELMET")));
        eq.setChestplate(new ItemStack(Material.valueOf(armorPrefix + "_CHESTPLATE")));
        eq.setLeggings(new ItemStack(Material.valueOf(armorPrefix + "_LEGGINGS")));
        eq.setBoots(new ItemStack(Material.valueOf(armorPrefix + "_BOOTS")));
        if (weapon != null) eq.setItemInMainHand(new ItemStack(weapon));
        eq.setHelmetDropChance(0f);
        eq.setChestplateDropChance(0f);
        eq.setLeggingsDropChance(0f);
        eq.setBootsDropChance(0f);
        eq.setItemInMainHandDropChance(0f);
    }

    private void guardianPulse(Run r) {
        for (UUID id : new ArrayList<>(r.mobs)) {
            Entity e = Bukkit.getEntity(id);
            if (!(e instanceof Guardian g)) continue;
            Fx.ring(g.getLocation(), 8, Color.AQUA);
            for (UUID pid : r.participants) {
                Player p = Bukkit.getPlayer(pid);
                if (p == null || !p.getWorld().equals(g.getWorld())) continue;
                if (p.getLocation().distanceSquared(g.getLocation()) > 64) continue;
                p.addPotionEffect(new PotionEffect(PotionEffectType.MINING_FATIGUE, 100, 1));
                p.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS, 60, 1));
                p.damage(3 * r.damageMult);
            }
        }
    }

    // ---------------------------------------------------------------- boss

    private void spawnBoss(Run r) {
        Entity raw = r.world.spawnEntity(Targets.standable(r.center.clone().add(0, 2, 0)), EntityType.RAVAGER);
        Ravager boss = (Ravager) raw;
        double base = plugin.getConfig().getDouble("trials.tiers." + r.tier.name() + ".boss-health", 500);
        double perPlayer = plugin.getConfig().getDouble("trials.boss-health-per-extra-player", 0.2);
        double hp = Math.min(1024, base * (1 + perPlayer * (r.scaleN - 1)));
        AttributeInstance max = boss.getAttribute(Attribute.MAX_HEALTH);
        if (max != null) max.setBaseValue(hp);
        boss.setHealth(hp);
        AttributeInstance atk = boss.getAttribute(Attribute.ATTACK_DAMAGE);
        if (atk != null) atk.setBaseValue(atk.getBaseValue() * r.damageMult * (r.modifiers.contains(Modifier.ANCIENT_FURY) ? 1.25 : 1.0));
        boss.setCustomName(r.theme.color + "" + ChatColor.BOLD + "Soulkeeper " + ChatColor.GRAY + "[" + r.tier + "]");
        boss.setCustomNameVisible(true);
        boss.setRemoveWhenFarAway(false);
        boss.setPersistent(false);
        boss.addPotionEffect(new PotionEffect(PotionEffectType.FIRE_RESISTANCE, PotionEffect.INFINITE_DURATION, 0, false, false));
        boss.getPersistentDataContainer().set(trialKey, PersistentDataType.STRING, r.id.toString());
        r.bossId = boss.getUniqueId();
        r.mobs.add(boss.getUniqueId());
        r.nextSlam = r.ticks + 100;
        r.bar.setTitle(ChatColor.DARK_PURPLE + "" + ChatColor.BOLD + "SOULKEEPER - Phase I");
        Player t = randomParticipant(r);
        if (t != null) boss.setTarget(t);
        r.world.playSound(boss.getLocation(), Sound.ENTITY_RAVAGER_ROAR, 3f, 0.6f);
    }

    private void bossTick(Run r) {
        Entity be = r.bossId == null ? null : Bukkit.getEntity(r.bossId);
        if (!(be instanceof Ravager boss) || !boss.isValid()) return;
        AttributeInstance maxAttr = boss.getAttribute(Attribute.MAX_HEALTH);
        double max = maxAttr == null ? 500 : maxAttr.getValue();
        double pct = Math.max(0, Math.min(1, boss.getHealth() / max));
        r.bar.setProgress(pct);
        boolean fury = r.modifiers.contains(Modifier.ANCIENT_FURY);

        if (!r.p2Done && pct <= 0.66) {
            r.p2Done = true;
            r.bar.setTitle(ChatColor.DARK_PURPLE + "" + ChatColor.BOLD + "SOULKEEPER - Phase II");
            beginShield(r, boss, 160);
            summonAdds(r, boss);
        }
        if (!r.p3Done && pct <= 0.33) {
            r.p3Done = true;
            r.enraged = true;
            r.bar.setTitle(ChatColor.DARK_RED + "" + ChatColor.BOLD + "SOULKEEPER - ENRAGED");
            r.bar.setColor(BarColor.RED);
            AttributeInstance speed = boss.getAttribute(Attribute.MOVEMENT_SPEED);
            if (speed != null) speed.setBaseValue(speed.getBaseValue() * 1.3);
            beginShield(r, boss, 120);
            summonAdds(r, boss);
            message(r, ChatColor.DARK_RED + "The Soulkeeper is enraged!");
        }

        // Defensive phase: invulnerable until the timer ends or every add is dead.
        if (r.shieldUntil > r.ticks) {
            if (r.adds.isEmpty()) {
                r.shieldUntil = 0;
            } else {
                boss.setInvulnerable(true);
                Fx.particle(boss.getLocation().add(0, 1.5, 0), Particle.END_ROD, 12, 1, 1.2, 1, 0.02);
            }
        }
        if (r.shieldUntil <= r.ticks && boss.isInvulnerable()) {
            boss.setInvulnerable(false);
            message(r, ChatColor.GOLD + "The Soulkeeper's shield shatters!");
        }

        // Telegraphed slam attacks.
        if (r.ticks >= r.nextSlam) {
            int interval = r.enraged ? 80 : r.p2Done ? 120 : 160;
            if (fury) interval = (int) (interval * 0.7);
            r.nextSlam = r.ticks + interval;
            int count = 1 + (r.enraged ? 1 : 0) + (r.scaleN >= 5 ? 1 : 0);
            double slamDamage = plugin.getConfig().getDouble("trials.boss-slam-damage", 8) * r.damageMult;
            for (int i = 0; i < count; i++) {
                Player target = randomParticipant(r);
                if (target == null) break;
                r.slams.add(new Slam(target.getLocation().clone(), 4.5, slamDamage, r.ticks + 40, true));
            }
            r.world.playSound(boss.getLocation(), Sound.ENTITY_RAVAGER_ROAR, 1.5f, 0.8f);
        }
        if (boss.getTarget() == null) {
            Player t = randomParticipant(r);
            if (t != null) boss.setTarget(t);
        }
    }

    private void beginShield(Run r, Ravager boss, int durationTicks) {
        r.shieldUntil = r.ticks + durationTicks;
        boss.setInvulnerable(true);
        message(r, ChatColor.GOLD + "The Soulkeeper shields itself! Destroy its servants to break the shield.");
        r.world.playSound(boss.getLocation(), Sound.BLOCK_BEACON_ACTIVATE, 2f, 0.6f);
    }

    private void summonAdds(Run r, Ravager boss) {
        int count = 2 + r.tier.ordinal() + r.scaleN / 2;
        for (int i = 0; i < count; i++) {
            LivingEntity add = spawnMob(r, i % 2 == 0 ? EntityType.VINDICATOR : EntityType.ZOMBIE, "Servant", 1.0);
            if (add != null) {
                dress(add, ARMOR[r.tier.ordinal()], i % 2 == 0 ? Material.valueOf(ARMOR[r.tier.ordinal()] + "_AXE") : Material.valueOf(ARMOR[r.tier.ordinal()] + "_SWORD"), 0);
                r.adds.add(add.getUniqueId());
            }
        }
        message(r, ChatColor.RED + "The Soulkeeper summons " + count + " servants!");
    }

    // ------------------------------------------------------------- helpers

    private Location spawnPoint(Run r) {
        ThreadLocalRandom rnd = ThreadLocalRandom.current();
        double a = rnd.nextDouble() * Math.PI * 2;
        double d = 5 + rnd.nextDouble() * Math.max(2, r.radius * 0.55);
        return Targets.standable(r.center.clone().add(Math.cos(a) * d, 3, Math.sin(a) * d));
    }

    private Player randomParticipant(Run r) {
        List<Player> alive = new ArrayList<>();
        for (UUID id : r.participants) {
            Player p = Bukkit.getPlayer(id);
            if (p != null && p.isOnline() && !p.isDead() && p.getWorld().equals(r.world)) alive.add(p);
        }
        return alive.isEmpty() ? null : alive.get(ThreadLocalRandom.current().nextInt(alive.size()));
    }

    private void message(Run r, String msg) {
        for (UUID id : r.participants) {
            Player p = Bukkit.getPlayer(id);
            if (p != null) p.sendMessage(msg);
        }
    }

    private void eliminate(Run r, UUID id, String msg) {
        if (!r.participants.remove(id)) return;
        runOf.remove(id);
        r.outside.remove(id);
        plugin.db().removeActiveTrial(id);
        Player p = Bukkit.getPlayer(id);
        if (p != null) {
            r.bar.removePlayer(p);
            if (msg != null) p.sendMessage(msg);
        }
        if (r.participants.isEmpty() && !r.ended) {
            end(r, false, false);
        }
    }

    /**
     * Finishes a run. {@code interrupted} runs (shutdown/admin cancel) refund the player cooldown;
     * failed runs keep it; successful runs reward everyone still alive.
     */
    private void end(Run r, boolean success, boolean interrupted) {
        if (r.ended) return;
        r.ended = true;
        if (r.task != null) r.task.cancel();
        Set<UUID> survivors = new LinkedHashSet<>(r.participants);
        for (UUID id : r.mobs) {
            Entity e = Bukkit.getEntity(id);
            if (e != null) e.remove();
        }
        r.mobs.clear();
        r.bar.removeAll();
        for (UUID id : survivors) {
            runOf.remove(id);
            plugin.db().removeActiveTrial(id);
            if (interrupted) plugin.db().clearCooldown(id, "trial");
            Player p = Bukkit.getPlayer(id);
            if (p == null) continue;
            if (success) {
                grantRewards(p, r.tier);
            } else if (interrupted) {
                p.sendMessage(ChatColor.YELLOW + "The trial was interrupted. Your cooldown has been refunded.");
            } else {
                p.sendMessage(ChatColor.RED + "The trial has failed.");
            }
        }
        r.participants.clear();
        runs.remove(r);
        if (r.callback != null) r.callback.accept(success, survivors);
    }

    private void grantRewards(Player p, Tier tier) {
        List<String> entries = plugin.getConfig().getStringList("trials.rewards." + tier.name());
        List<ItemStack> loot = LootTable.roll(plugin, entries, false);
        p.sendMessage(ChatColor.GOLD + "" + ChatColor.BOLD + "Soul Trial complete! " + ChatColor.GRAY + "Rewards:");
        for (ItemStack s : loot) {
            Map<Integer, ItemStack> left = p.getInventory().addItem(s);
            for (ItemStack rest : left.values()) p.getWorld().dropItemNaturally(p.getLocation(), rest);
            String name = s.hasItemMeta() && s.getItemMeta().hasDisplayName() ? s.getItemMeta().getDisplayName() : s.getType().name();
            p.sendMessage(ChatColor.GRAY + " - " + s.getAmount() + "x " + name);
        }
        p.playSound(p.getLocation(), Sound.UI_TOAST_CHALLENGE_COMPLETE, 1f, 1f);
    }

    // ---------------------------------------------------------- admin/state

    public boolean cancel(Player p) {
        Run r = runOf.get(p.getUniqueId());
        if (r == null) return false;
        end(r, false, true);
        return true;
    }

    public void cancelAll() {
        for (Run r : new ArrayList<>(runs)) end(r, false, true);
    }

    /** Called at startup: anyone left in active_trials lost their trial to a restart/crash, so refund them. */
    public void refundInterrupted() {
        List<UUID> ids = plugin.db().drainActiveTrials();
        for (UUID id : ids) plugin.db().clearCooldown(id, "trial");
        if (!ids.isEmpty()) plugin.getLogger().info("Refunded " + ids.size() + " trial attempt(s) interrupted by the last shutdown.");
    }

    // -------------------------------------------------------------- events

    @EventHandler
    public void mobDeath(EntityDeathEvent e) {
        LivingEntity dead = e.getEntity();
        String runId = dead.getPersistentDataContainer().get(trialKey, PersistentDataType.STRING);
        if (runId == null) return;
        e.getDrops().clear();
        e.setDroppedExp(0);
        for (Run r : runs) {
            if (!r.id.toString().equals(runId)) continue;
            r.mobs.remove(dead.getUniqueId());
            if (dead.getUniqueId().equals(r.bossId) && !r.ended) {
                message(r, ChatColor.GOLD + "" + ChatColor.BOLD + "The Soulkeeper has fallen!");
                end(r, true, false);
            }
            return;
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void playerDeath(PlayerDeathEvent e) {
        Player p = e.getEntity();
        Run r = runOf.get(p.getUniqueId());
        if (r != null) eliminate(r, p.getUniqueId(), ChatColor.RED + "You have fallen. The attempt is lost.");
    }

    private boolean protectedArena(Player p, Location at) {
        if (!plugin.getConfig().getBoolean("trials.protect-arena-blocks", true)) return false;
        Run r = runOf.get(p.getUniqueId());
        return r != null && !r.ended && at.getWorld().equals(r.world) && at.distanceSquared(r.center) <= Math.pow(r.radius + 2, 2);
    }

    @EventHandler(ignoreCancelled = true)
    public void arenaBreak(org.bukkit.event.block.BlockBreakEvent e) {
        if (protectedArena(e.getPlayer(), e.getBlock().getLocation())) e.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void arenaPlace(org.bukkit.event.block.BlockPlaceEvent e) {
        if (protectedArena(e.getPlayer(), e.getBlock().getLocation())) e.setCancelled(true);
    }

    @EventHandler
    public void quit(PlayerQuitEvent e) {
        Run r = runOf.get(e.getPlayer().getUniqueId());
        if (r != null) eliminate(r, e.getPlayer().getUniqueId(), null);
    }

    @EventHandler(ignoreCancelled = true)
    public void teleport(PlayerTeleportEvent e) {
        Run r = runOf.get(e.getPlayer().getUniqueId());
        if (r == null || r.ended) return;
        Location to = e.getTo();
        if (to == null) return;
        if (!to.getWorld().equals(r.world) || to.distanceSquared(r.center) > Math.pow(r.radius + 2, 2)) {
            e.setCancelled(true);
            e.getPlayer().sendMessage(ChatColor.RED + "You cannot teleport out of a Soul Trial.");
        }
    }
}
