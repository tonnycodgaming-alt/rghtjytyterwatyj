package com.soulhunter.items;

import com.soulhunter.SoulHunterPlugin;
import com.soulhunter.data.Database;
import com.soulhunter.data.PlayerProfile;
import com.soulhunter.util.Fx;
import com.soulhunter.util.Targets;
import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.*;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.ProjectileHitEvent;
import org.bukkit.event.entity.ProjectileLaunchEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.*;
import org.bukkit.event.player.*;
import org.bukkit.inventory.*;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.util.Vector;

import java.util.*;

/**
 * Legendary weapons, relics and the Trident Festival.
 *
 * Rules enforced here:
 *  - one special item per player (inventory, containers, drops, pickups, crafting, structure loot);
 *  - limited stock per item type, tracked in SQLite with a serial number per copy;
 *  - items are soulbound to their owner and invalid/retired copies are stripped.
 */
public final class SpecialItems implements Listener {
    public enum IssueResult { OK, HAS_ITEM, NO_STOCK, FULL_INVENTORY, ERROR }

    private final SoulHunterPlugin plugin;
    private final NamespacedKey idKey, serialKey, ownerKey, levelKey, compKey;
    private final List<NamespacedKey> recipeKeys = new ArrayList<>();
    private final Map<UUID, List<ItemStack>> deathHold = new HashMap<>();

    public SpecialItems(SoulHunterPlugin plugin) {
        this.plugin = plugin;
        idKey = new NamespacedKey(plugin, "special_item");
        serialKey = new NamespacedKey(plugin, "special_serial");
        ownerKey = new NamespacedKey(plugin, "special_owner");
        levelKey = new NamespacedKey(plugin, "special_level");
        compKey = new NamespacedKey(plugin, "component");
    }

    // ------------------------------------------------------------ item model

    public ItemType type(ItemStack s) {
        if (s == null || !s.hasItemMeta()) return null;
        String v = s.getItemMeta().getPersistentDataContainer().get(idKey, PersistentDataType.STRING);
        return ItemType.parse(v);
    }

    public String serial(ItemStack s) {
        if (s == null || !s.hasItemMeta()) return null;
        return s.getItemMeta().getPersistentDataContainer().get(serialKey, PersistentDataType.STRING);
    }

    public boolean isSpecial(ItemStack s) { return type(s) != null; }

    public Component componentOf(ItemStack s) {
        if (s == null || !s.hasItemMeta()) return null;
        return Component.parse(s.getItemMeta().getPersistentDataContainer().get(compKey, PersistentDataType.STRING));
    }

    /** Builds a special item. serial/owner are null for an unbound copy (recipe results, structure loot). */
    public ItemStack build(ItemType t, String serial, UUID owner, int level) {
        ItemStack stack = new ItemStack(t.material);
        ItemMeta m = stack.getItemMeta();
        String name = t.color + "" + ChatColor.BOLD + t.display + (t.kind == ItemType.Kind.FESTIVAL ? ChatColor.GRAY + " [Lv " + level + "]" : "");
        m.setDisplayName(name);
        List<String> lore = new ArrayList<>();
        lore.add(ChatColor.GRAY + t.description);
        lore.add("");
        lore.add(ChatColor.DARK_GRAY + "SoulHunter " + (t.kind == ItemType.Kind.WEAPON ? "Legendary Weapon" : t.kind == ItemType.Kind.RELIC ? "Relic" : "Special Item"));
        lore.add(serial == null ? ChatColor.YELLOW + "Unbound: binds to the first player who claims it" : ChatColor.DARK_GRAY + "Soulbound");
        m.setLore(lore);
        m.getPersistentDataContainer().set(idKey, PersistentDataType.STRING, t.name());
        m.getPersistentDataContainer().set(levelKey, PersistentDataType.INTEGER, level);
        if (serial != null) m.getPersistentDataContainer().set(serialKey, PersistentDataType.STRING, serial);
        if (owner != null) m.getPersistentDataContainer().set(ownerKey, PersistentDataType.STRING, owner.toString());
        m.setMaxStackSize(1);
        m.setEnchantmentGlintOverride(true);
        m.addItemFlags(ItemFlag.HIDE_ATTRIBUTES);
        if (t.kind == ItemType.Kind.WEAPON) m.setUnbreakable(true);
        if (plugin.getConfig().getBoolean("settings.use-custom-models", false)) {
            m.setItemModel(new NamespacedKey("soulhunter", t.name().toLowerCase()));
        }
        stack.setItemMeta(m);
        return stack;
    }

    public ItemStack component(Component c, int amount) {
        ItemStack stack = new ItemStack(c.material, amount);
        ItemMeta m = stack.getItemMeta();
        m.setDisplayName(c.color + c.display);
        m.setLore(List.of(ChatColor.GRAY + "SoulHunter crafting material"));
        m.getPersistentDataContainer().set(compKey, PersistentDataType.STRING, c.name());
        m.setEnchantmentGlintOverride(true);
        stack.setItemMeta(m);
        return stack;
    }

    // ------------------------------------------------------- stock & issuing

    public int stockLimit(ItemType t) { return plugin.getConfig().getInt("items.stock." + t.name(), -1); }

    public boolean stockAvailable(ItemType t) {
        int limit = stockLimit(t);
        return limit < 0 || plugin.db().issuedCount(t.name()) < limit;
    }

    public String stockLine(ItemType t) {
        int limit = stockLimit(t);
        int used = plugin.db().issuedCount(t.name());
        return t.display + ": " + (limit < 0 ? used + " issued (unlimited)" : used + "/" + limit + " issued");
    }

    private boolean oneItemRule() { return plugin.getConfig().getBoolean("settings.one-special-item-per-player", true); }

    /** Registers a new copy to the player and gives it to them. */
    public IssueResult issue(Player p, ItemType t, int level, boolean ignoreStock) {
        PlayerProfile pr = plugin.profile(p);
        if (oneItemRule() && pr.specialItem != null) return IssueResult.HAS_ITEM;
        if (!ignoreStock && !stockAvailable(t)) return IssueResult.NO_STOCK;
        if (p.getInventory().firstEmpty() == -1) return IssueResult.FULL_INVENTORY;
        String serial = UUID.randomUUID().toString();
        if (!plugin.db().insertItem(serial, t.name(), p.getUniqueId(), level)) return IssueResult.ERROR;
        pr.specialItem = t.name();
        pr.specialLevel = level;
        pr.specialSerial = serial;
        plugin.saveProfile(pr);
        p.getInventory().addItem(build(t, serial, p.getUniqueId(), level));
        return IssueResult.OK;
    }

    /** Binds an unbound copy to a player. Returns the bound stack, or null when they may not own it. */
    private ItemStack tryBind(Player p, ItemType t) {
        PlayerProfile pr = plugin.profile(p);
        if (oneItemRule() && pr.specialItem != null) return null;
        if (!stockAvailable(t)) return null;
        String serial = UUID.randomUUID().toString();
        if (!plugin.db().insertItem(serial, t.name(), p.getUniqueId(), 1)) return null;
        pr.specialItem = t.name();
        pr.specialLevel = 1;
        pr.specialSerial = serial;
        plugin.saveProfile(pr);
        return build(t, serial, p.getUniqueId(), 1);
    }

    private boolean validFor(Player p, ItemStack s) {
        String serial = serial(s);
        if (serial == null) return false;
        Database.SpecialRow row = plugin.db().getItem(serial);
        if (row == null || !"ACTIVE".equals(row.state())) return false;
        if (!row.owner().equals(p.getUniqueId().toString())) return false;
        return serial.equals(plugin.profile(p).specialSerial);
    }

    /** Binds unbound items the player now carries and strips invalid ones. */
    public void scanAndBind(Player p) {
        PlayerInventory inv = p.getInventory();
        ItemStack[] contents = inv.getContents();
        for (int i = 0; i < contents.length; i++) {
            ItemStack replacement = process(p, contents[i]);
            if (replacement != contents[i]) inv.setItem(i, replacement);
        }
        ItemStack cursor = p.getItemOnCursor();
        ItemStack replacedCursor = process(p, cursor);
        if (replacedCursor != cursor) p.setItemOnCursor(replacedCursor);
    }

    /** Returns the same stack when nothing changes, a bound stack when bound, or null to delete. */
    private ItemStack process(Player p, ItemStack s) {
        ItemType t = type(s);
        if (t == null) return s;
        if (serial(s) == null) {
            ItemStack bound = tryBind(p, t);
            if (bound != null) {
                p.sendMessage(t.color + "" + ChatColor.BOLD + t.display + ChatColor.GRAY + " has bound itself to you.");
                return bound;
            }
            p.sendMessage(ChatColor.RED + "The " + t.display + " crumbles to dust. You cannot own it.");
            return null;
        }
        if (!validFor(p, s) && plugin.getConfig().getBoolean("items.strip-invalid", true)) {
            p.sendMessage(ChatColor.RED + "A " + t.display + " that is not registered to you was removed from your inventory.");
            return null;
        }
        return s;
    }

    // ----------------------------------------------------------- admin tools

    /** Returns the copy to stock (deletes the registration) and strips it from the owner. */
    public boolean removeFor(UUID owner) {
        PlayerProfile pr = plugin.profileById(owner);
        if (pr == null || pr.specialSerial == null) return false;
        plugin.db().deleteItem(pr.specialSerial);
        pr.specialItem = null;
        pr.specialSerial = null;
        pr.specialLevel = 1;
        plugin.saveProfile(pr);
        Player online = Bukkit.getPlayer(owner);
        if (online != null) scanAndBind(online);
        return true;
    }

    /** Permanently retires every active copy of a type. Retired copies never return to stock. */
    public int retire(ItemType t) {
        int n = 0;
        for (Database.SpecialRow row : plugin.db().itemsOfType(t.name())) {
            if (!"ACTIVE".equals(row.state())) continue;
            plugin.db().setItemState(row.serial(), "RETIRED");
            UUID owner = UUID.fromString(row.owner());
            PlayerProfile pr = plugin.profileById(owner);
            if (pr != null && row.serial().equals(pr.specialSerial)) {
                pr.specialItem = null;
                pr.specialSerial = null;
                pr.specialLevel = 1;
                plugin.saveProfile(pr);
            }
            Player online = Bukkit.getPlayer(owner);
            if (online != null) scanAndBind(online);
            n++;
        }
        return n;
    }

    /** Gives the owner a fresh physical copy of their registered item (for lost items). */
    public boolean reissue(Player p) {
        PlayerProfile pr = plugin.profile(p);
        if (pr.specialSerial == null) return false;
        Database.SpecialRow row = plugin.db().getItem(pr.specialSerial);
        ItemType t = row == null ? null : ItemType.parse(row.itemId());
        if (t == null || !"ACTIVE".equals(row.state())) return false;
        p.getInventory().addItem(build(t, row.serial(), p.getUniqueId(), row.level()));
        return true;
    }

    public boolean upgradeFestival(Player p) {
        PlayerProfile d = plugin.profile(p);
        if (!ItemType.TRIDENT_FESTIVAL.name().equals(d.specialItem)) {
            p.sendMessage(ChatColor.RED + "You do not own the Trident Festival.");
            return false;
        }
        if (d.specialLevel >= 3) {
            p.sendMessage(ChatColor.RED + "Trident Festival is already at maximum level.");
            return false;
        }
        List<Integer> costs = plugin.getConfig().getIntegerList("trident-festival.upgrade-costs");
        int cost = costs.get(Math.min(costs.size() - 1, d.specialLevel - 1));
        if (d.fragments < cost) {
            p.sendMessage(ChatColor.RED + "You need " + cost + " Soul Fragments (you have " + d.fragments + ").");
            return false;
        }
        PlayerInventory inv = p.getInventory();
        int slot = -1;
        for (int i = 0; i < inv.getSize(); i++) {
            if (d.specialSerial != null && d.specialSerial.equals(serial(inv.getItem(i)))) { slot = i; break; }
        }
        if (slot < 0) {
            p.sendMessage(ChatColor.RED + "Carry the Trident Festival in your inventory to upgrade it.");
            return false;
        }
        d.fragments -= cost;
        d.specialLevel++;
        plugin.db().setItemLevel(d.specialSerial, d.specialLevel);
        plugin.saveProfile(d);
        inv.setItem(slot, build(ItemType.TRIDENT_FESTIVAL, d.specialSerial, p.getUniqueId(), d.specialLevel));
        p.sendMessage(ChatColor.GREEN + "Trident Festival upgraded to level " + d.specialLevel + ".");
        return true;
    }

    // ------------------------------------------------------------ activation

    @EventHandler(priority = EventPriority.NORMAL)
    public void interact(PlayerInteractEvent e) {
        if (e.getHand() != EquipmentSlot.HAND) return;
        ItemType t = type(e.getItem());
        if (t == null) return;
        if (!e.getAction().isRightClick()) return;
        if (t == ItemType.DROWNED_GOD_TRIDENT && !e.getPlayer().isSneaking()) return; // preserve vanilla trident throwing
        if (e.useItemInHand() == Event.Result.DENY) return; // altar or other plugin logic already handled this click
        Block clicked = e.getClickedBlock();
        Player p = e.getPlayer();
        if (clicked != null && clicked.getType().isInteractable() && !p.isSneaking()) return; // let chests/doors work
        e.setCancelled(true);
        activate(p, t, e.getItem());
    }

    public void activateHeld(Player p) {
        ItemStack held = p.getInventory().getItemInMainHand();
        ItemType t = type(held);
        if (t == null) {
            p.sendMessage(ChatColor.RED + "Hold your special item first.");
            return;
        }
        activate(p, t, held);
    }

    private int cooldownSeconds(ItemType t) {
        if (t == ItemType.TRIDENT_FESTIVAL) return plugin.getConfig().getInt("trident-festival.cooldown-seconds", 60);
        if (t == ItemType.DROWNED_GOD_TRIDENT) return plugin.getConfig().getInt("drowned-god.cooldown-seconds", 45);
        return plugin.getConfig().getInt("items.cooldown-seconds." + t.name(), t.defaultCooldown);
    }

    private void activate(Player p, ItemType t, ItemStack stack) {
        if (!validFor(p, stack)) {
            p.sendMessage(ChatColor.RED + "This item is not registered to you.");
            return;
        }
        String key = "item:" + t.name();
        long remaining = plugin.db().cooldownRemaining(p.getUniqueId(), key);
        if (remaining > 0) {
            p.sendMessage(ChatColor.RED + t.display + " is on cooldown for " + (remaining / 1000 + 1) + "s.");
            return;
        }
        boolean fired = switch (t) {
            case SOULREAPER -> { effect(p, PotionEffectType.STRENGTH, 4, 0); yield true; }
            case FROSTBITE -> areaHit(p, 4, 0, 0, PotionEffectType.SLOWNESS, 2.5, 1, Particle.SNOWFLAKE);
            case VOIDBREAKER -> areaHit(p, 4, 4, 1.4, null, 0, 0, Particle.PORTAL);
            case BLOODTHORN -> {
                effect(p, PotionEffectType.STRENGTH, 5, 0);
                effect(p, PotionEffectType.SPEED, 4, 0);
                Fx.particle(p.getLocation().add(0, 1, 0), Particle.CRIT, 40, 0.6, 0.8, 0.6, 0.1);
                yield true;
            }
            case SOUL_SOVEREIGN -> {
                effect(p, PotionEffectType.RESISTANCE, 2.5, 0);
                yield areaHit(p, 4, 3, 0, PotionEffectType.WEAKNESS, 3, 0, Particle.SOUL);
            }
            case ENDBRINGER -> {
                effect(p, PotionEffectType.RESISTANCE, 4, 0);
                Location impact = p.getLocation();
                Fx.ring(impact, 5, Color.fromRGB(170, 0, 255));
                Fx.particle(impact.clone().add(0, 0.35, 0), Particle.DRAGON_BREATH, 150, 2.5, 0.35, 2.5, 0.025);
                Fx.particle(impact.clone().add(0, 0.15, 0), Particle.PORTAL, 90, 2.0, 0.2, 2.0, 0.15);
                p.getWorld().playSound(impact, Sound.ENTITY_ENDER_DRAGON_GROWL, 1f, 0.75f);
                p.getWorld().playSound(impact, Sound.ITEM_MACE_SMASH_GROUND, 1.2f, 0.8f);
                yield areaHit(p, 5, 6, 1.6, null, 0, 0, Particle.DRAGON_BREATH);
            }
            case HEART_OF_THE_FALLEN -> {
                effect(p, PotionEffectType.RESISTANCE, 5, 1);
                effect(p, PotionEffectType.REGENERATION, 4, 1);
                Fx.particle(p.getLocation().add(0, 1, 0), Particle.HEART, 12, 0.5, 0.6, 0.5, 0);
                yield true;
            }
            case VOID_COMPASS -> trackRavager(p);
            case SOUL_LANTERN -> soulLantern(p);
            case ANCIENT_CORE -> {
                effect(p, PotionEffectType.RESISTANCE, 5, 1);
                effect(p, PotionEffectType.STRENGTH, 4, 0);
                Fx.particle(p.getLocation().add(0, 1, 0), Particle.TOTEM_OF_UNDYING, 30, 0.6, 0.8, 0.6, 0.2);
                yield true;
            }
            case TRIDENT_FESTIVAL -> festival(p);
            case DROWNED_GOD_TRIDENT -> drownedSurge(p);
        };
        if (fired) plugin.db().setCooldown(p.getUniqueId(), key, cooldownSeconds(t) * 1000L);
    }

    private void effect(LivingEntity e, PotionEffectType type, double seconds, int amplifier) {
        e.addPotionEffect(new PotionEffect(type, (int) (seconds * 20), amplifier));
    }

    private boolean areaHit(Player p, double radius, double damage, double knock, PotionEffectType eff, double effSeconds, int effAmp, Particle particle) {
        Location origin = p.getLocation();
        for (LivingEntity t : Targets.enemies(plugin, p, origin, radius)) {
            if (damage > 0) t.damage(damage, p);
            if (eff != null) effect(t, eff, effSeconds, effAmp);
            if (knock > 0) {
                Vector v = t.getLocation().toVector().subtract(origin.toVector());
                if (v.lengthSquared() < 1.0E-4) v = origin.getDirection();
                t.setVelocity(v.normalize().multiply(knock).setY(0.4));
            }
            Fx.particle(t.getLocation().add(0, 1, 0), particle, 12, 0.3, 0.5, 0.3, 0.02);
        }
        Fx.particle(origin.clone().add(0, 1, 0), particle, 50, radius / 2, 0.6, radius / 2, 0.05);
        return true;
    }

    private boolean trackRavager(Player p) {
        Ravager best = null;
        double bestDist = Double.MAX_VALUE;
        for (Ravager r : p.getWorld().getEntitiesByClass(Ravager.class)) {
            if (plugin.trials().isTrialEntity(r)) continue; // never point at Soulkeeper bosses
            double d = r.getLocation().distanceSquared(p.getLocation());
            if (d < bestDist) { bestDist = d; best = r; }
        }
        if (best == null) {
            p.sendMessage(ChatColor.GRAY + "The Void Compass finds no Ravager in the loaded chunks of this world.");
            return false;
        }
        p.setCompassTarget(best.getLocation());
        p.sendMessage(ChatColor.DARK_AQUA + "Nearest Ravager: " + (int) Math.sqrt(bestDist) + " blocks away (your compass now points to it).");
        return true;
    }

    private boolean soulLantern(Player p) {
        effect(p, PotionEffectType.NIGHT_VISION, 8, 0);
        List<Item> marked = new ArrayList<>();
        for (Entity e : p.getNearbyEntities(20, 20, 20)) {
            if (e instanceof Item item && !item.isGlowing()) {
                item.setGlowing(true);
                marked.add(item);
            }
        }
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            for (Item item : marked) if (item.isValid()) item.setGlowing(false);
        }, 160L);
        p.sendMessage(ChatColor.GREEN + "The lantern reveals " + marked.size() + " nearby item(s).");
        return true;
    }

    /** Tidal surge is the alternate ability; normal right-click remains a vanilla trident throw. */
    private boolean drownedSurge(Player p) {
        double radius = plugin.getConfig().getDouble("drowned-god.surge-radius", 6.0);
        double damage = plugin.getConfig().getDouble("drowned-god.surge-damage", 5.0);
        int slowTicks = plugin.getConfig().getInt("drowned-god.surge-slowness-ticks", 60);
        Location center = p.getLocation();
        Fx.particle(center.clone().add(0, 1, 0), Particle.SPLASH, 90, radius / 2, 0.8, radius / 2, 0.08);
        p.getWorld().playSound(center, Sound.ITEM_TRIDENT_THUNDER, 0.8f, 0.8f);
        for (LivingEntity target : Targets.enemies(plugin, p, center, radius)) {
            target.damage(damage, p);
            target.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS, slowTicks, 0));
            Vector push = target.getLocation().toVector().subtract(center.toVector());
            if (push.lengthSquared() > 0.0001) target.setVelocity(push.normalize().multiply(0.8).setY(0.25));
        }
        return true;
    }

    @EventHandler(ignoreCancelled = true)
    public void drownedMelee(EntityDamageByEntityEvent e) {
        if (!(e.getDamager() instanceof Player player)) return;
        if (type(player.getInventory().getItemInMainHand()) != ItemType.DROWNED_GOD_TRIDENT) return;
        e.setDamage(e.getDamage() + plugin.getConfig().getDouble("drowned-god.melee-bonus-damage", 2.0));
    }

    @EventHandler(ignoreCancelled = true)
    public void drownedProjectileLaunch(ProjectileLaunchEvent e) {
        if (!(e.getEntity() instanceof Trident trident) || !(trident.getShooter() instanceof Player player)) return;
        ItemStack thrown = trident.getItemStack();
        if (type(thrown) != ItemType.DROWNED_GOD_TRIDENT) return;
        trident.setGlowing(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void drownedProjectileHit(ProjectileHitEvent e) {
        if (!(e.getEntity() instanceof Trident trident) || !(trident.getShooter() instanceof Player player)) return;
        if (type(trident.getItemStack()) != ItemType.DROWNED_GOD_TRIDENT) return;
        if (e.getHitEntity() instanceof LivingEntity target) {
            target.damage(plugin.getConfig().getDouble("drowned-god.throw-bonus-damage", 3.0), player);
            Fx.particle(target.getLocation().add(0, 1, 0), Particle.ELECTRIC_SPARK, 18, 0.35, 0.45, 0.35, 0.03);
        }
        trident.getWorld().playSound(trident.getLocation(), Sound.ITEM_TRIDENT_HIT, 0.7f, 0.8f);
    }

    private boolean festival(Player p) {
        PlayerProfile profile = plugin.profile(p);
        int lvl = Math.max(1, Math.min(3, profile.specialLevel));
        int count = plugin.getConfig().getInt("trident-festival.tridents-consumed", 10);
        if (Targets.count(p.getInventory(), Material.TRIDENT) < count) {
            p.sendMessage(ChatColor.RED + "You need " + count + " tridents to activate Trident Festival.");
            return false;
        }
        Targets.take(p.getInventory(), Material.TRIDENT, count);

        double radius = plugin.getConfig().getDouble("trident-festival.radius", 30);
        double damage = levelDouble("trident-festival.level-damage", lvl);
        int bolts = (int) levelDouble("trident-festival.level-lightning-count", lvl);

        Block target = p.getTargetBlockExact(30);
        Location center = target == null
                ? p.getLocation().add(p.getLocation().getDirection().multiply(12))
                : target.getLocation().add(0.5, 1, 0.5);
        Fx.particle(center, Particle.ELECTRIC_SPARK, 180, 8, 5, 8, 0.15);
        for (int i = 0; i < bolts; i++) {
            double a = 2 * Math.PI * i / bolts;
            double dist = Math.min(radius, 6 + i * 2);
            p.getWorld().strikeLightningEffect(center.clone().add(Math.cos(a) * dist, 0, Math.sin(a) * dist));
        }
        for (LivingEntity t : Targets.enemies(plugin, p, center, radius)) {
            if (Math.abs(t.getLocation().getY() - center.getY()) > 12) continue;
            t.damage(damage, p);
            t.setVelocity(t.getVelocity().add(new Vector(0, 0.35, 0)));
        }
        p.sendMessage(ChatColor.BLUE + "You unleashed the Trident Festival!");
        return true;
    }

    private double levelDouble(String path, int level) {
        List<Double> list = plugin.getConfig().getDoubleList(path);
        if (list.isEmpty()) return 1;
        return list.get(Math.min(list.size() - 1, level - 1));
    }

    // ------------------------------------------------- ownership enforcement

    private boolean inventoryAllowsSpecial(Inventory top) {
        // The player's own 2x2 crafting view is the only top inventory a special item may be near,
        // and even there only the result slot may be touched (handled by the caller).
        return top.getType() == InventoryType.CRAFTING;
    }

    @EventHandler(ignoreCancelled = true)
    public void pickup(EntityPickupItemEvent e) {
        if (!(e.getEntity() instanceof Player p)) {
            if (isSpecial(e.getItem().getItemStack())) e.setCancelled(true); // hoppers/mobs never take special items
            return;
        }
        ItemStack stack = e.getItem().getItemStack();
        ItemType t = type(stack);
        if (t == null) return;
        PlayerProfile pr = plugin.profile(p);
        String serial = serial(stack);
        if (serial != null) {
            if (!serial.equals(pr.specialSerial)) {
                e.setCancelled(true);
                p.sendMessage(ChatColor.RED + "This item is soulbound to someone else.");
            }
            return;
        }
        if (oneItemRule() && pr.specialItem != null) {
            e.setCancelled(true);
            p.sendMessage(ChatColor.RED + "You already own a special item.");
            return;
        }
        Bukkit.getScheduler().runTask(plugin, () -> scanAndBind(p));
    }

    @EventHandler(ignoreCancelled = true)
    public void drop(PlayerDropItemEvent e) {
        if (isSpecial(e.getItemDrop().getItemStack())) {
            e.setCancelled(true);
            e.getPlayer().sendMessage(ChatColor.RED + "Special items cannot be dropped.");
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void place(BlockPlaceEvent e) {
        if (isSpecial(e.getItemInHand())) e.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void frames(PlayerInteractEntityEvent e) {
        if (!(e.getRightClicked() instanceof ItemFrame) && !(e.getRightClicked() instanceof ArmorStand)) return;
        if (isSpecial(e.getPlayer().getInventory().getItem(e.getHand()))) e.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void click(InventoryClickEvent e) {
        if (!(e.getWhoClicked() instanceof Player p)) return;
        Inventory top = e.getView().getTopInventory();
        Inventory clicked = e.getClickedInventory();
        ItemStack current = e.getCurrentItem();
        ItemStack cursor = e.getCursor();
        boolean topClick = clicked != null && clicked.equals(top) && !inventoryAllowsSpecialSlot(top, e.getRawSlot());

        // Taking an unbound item out of loot while already owning something.
        if (isUnbound(current) && clicked != null && !clicked.equals(p.getInventory()) && oneItemRule() && plugin.profile(p).specialItem != null) {
            e.setCancelled(true);
            p.sendMessage(ChatColor.RED + "You already own a special item.");
            return;
        }

        boolean blocked = false;
        if (topClick && (isSpecial(cursor) || (e.getAction() == InventoryAction.SWAP_WITH_CURSOR && isSpecial(cursor)))) blocked = true;
        if (clicked != null && clicked.equals(p.getInventory()) && e.isShiftClick() && isSpecial(current) && !inventoryAllowsSpecial(top)) blocked = true;
        if (topClick && e.getClick() == ClickType.NUMBER_KEY) {
            ItemStack hot = p.getInventory().getItem(e.getHotbarButton());
            if (isSpecial(hot)) blocked = true;
        }
        if (topClick && e.getClick() == ClickType.SWAP_OFFHAND && isSpecial(p.getInventory().getItemInOffHand())) blocked = true;
        // item-in-item (shulker boxes, bundles)
        if (isSpecial(cursor) && current != null && (Tag.SHULKER_BOXES.isTagged(current.getType()) || current.getType() == Material.BUNDLE)) blocked = true;
        if (e.getAction() == InventoryAction.COLLECT_TO_CURSOR && isSpecial(cursor)) blocked = true;

        if (blocked) {
            e.setCancelled(true);
            p.sendMessage(ChatColor.RED + "Special items cannot be stored or transferred.");
            return;
        }
        if (isUnbound(current) || isUnbound(cursor)) Bukkit.getScheduler().runTask(plugin, () -> scanAndBind(p));
    }

    /** In the player's 2x2 crafting view only raw slot 0 (the result) may hold a special item. */
    private boolean inventoryAllowsSpecialSlot(Inventory top, int rawSlot) {
        return top.getType() == InventoryType.CRAFTING && rawSlot == 0;
    }

    private boolean isUnbound(ItemStack s) { return type(s) != null && serial(s) == null; }

    @EventHandler(ignoreCancelled = true)
    public void drag(InventoryDragEvent e) {
        if (!(e.getWhoClicked() instanceof Player p)) return;
        if (!isSpecial(e.getOldCursor())) return;
        int topSize = e.getView().getTopInventory().getSize();
        for (int slot : e.getRawSlots()) {
            if (slot < topSize) {
                e.setCancelled(true);
                p.sendMessage(ChatColor.RED + "Special items cannot be stored or transferred.");
                return;
            }
        }
    }

    @EventHandler
    public void moveItem(InventoryMoveItemEvent e) {
        if (isSpecial(e.getItem())) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void death(PlayerDeathEvent e) {
        Player p = e.getEntity();
        List<ItemStack> keep = new ArrayList<>();
        Iterator<ItemStack> it = e.getDrops().iterator();
        while (it.hasNext()) {
            ItemStack s = it.next();
            if (isSpecial(s)) {
                keep.add(s);
                it.remove();
            }
        }
        if (!keep.isEmpty()) deathHold.put(p.getUniqueId(), keep);
    }

    @EventHandler
    public void respawn(PlayerRespawnEvent e) {
        Player p = e.getPlayer();
        Bukkit.getScheduler().runTaskLater(plugin, () -> returnHeld(p), 2L);
    }

    @EventHandler
    public void join(PlayerJoinEvent e) {
        Player p = e.getPlayer();
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            returnHeld(p);
            scanAndBind(p);
            discoverCraftingRecipes(p);
            PlayerProfile pr = plugin.profile(p);
            if (pr.specialSerial != null) {
                boolean found = false;
                for (ItemStack s : p.getInventory().getContents()) if (pr.specialSerial.equals(serial(s))) found = true;
                if (!found && p.getEnderChest().isEmpty()) {
                    p.sendMessage(ChatColor.YELLOW + "Your registered special item is not in your inventory. An administrator can restore it with /souladmin reissue.");
                }
            }
        }, 20L);
    }

    private void returnHeld(Player p) {
        List<ItemStack> held = deathHold.remove(p.getUniqueId());
        if (held == null) return;
        for (ItemStack s : held) p.getInventory().addItem(s);
    }

    // ------------------------------------------------------------- crafting

    @EventHandler
    public void prepareCraft(PrepareItemCraftEvent e) {
        CraftingInventory inv = e.getInventory();
        ItemStack result = inv.getResult();
        ItemType t = type(result);
        if (t != null) {
            HumanEntity who = e.getView().getPlayer();
            if (!(who instanceof Player p)) { inv.setResult(null); return; }
            PlayerProfile pr = plugin.profile(p);
            if ((oneItemRule() && pr.specialItem != null) || !stockAvailable(t)) inv.setResult(null);
            return;
        }
        // Stop SoulHunter materials and items being used in vanilla recipes (e.g. Ancient Fragment -> netherite).
        for (ItemStack s : inv.getMatrix()) {
            if (s != null && (componentOf(s) != null || isSpecial(s))) {
                inv.setResult(null);
                return;
            }
        }
    }

    @EventHandler
    public void craft(CraftItemEvent e) {
        ItemType t = type(e.getRecipe().getResult());
        if (t == null || !(e.getWhoClicked() instanceof Player p)) return;
        ClickType click = e.getClick();
        if (e.isShiftClick() || click == ClickType.DROP || click == ClickType.CONTROL_DROP) {
            e.setCancelled(true);
            p.sendMessage(ChatColor.RED + "Craft legendary items with a normal click.");
            return;
        }
        Bukkit.getScheduler().runTask(plugin, () -> scanAndBind(p));
    }

    public void registerRecipes() {
        unregisterRecipes();
        ConfigurationSection root = plugin.getConfig().getConfigurationSection("recipes");
        if (root == null) return;
        for (String id : root.getKeys(false)) {
            ConfigurationSection sec = root.getConfigurationSection(id);
            ItemType t = ItemType.parse(id);
            if (sec == null || t == null || !sec.getBoolean("enabled", true)) continue;
            try {
                NamespacedKey key = new NamespacedKey(plugin, "recipe_" + t.name().toLowerCase());
                ShapedRecipe recipe = new ShapedRecipe(key, build(t, null, null, 1));
                List<String> shape = sec.getStringList("shape");
                recipe.shape(shape.toArray(new String[0]));
                ConfigurationSection ing = sec.getConfigurationSection("ingredients");
                if (ing == null) throw new IllegalArgumentException("missing ingredients");
                for (String symbol : ing.getKeys(false)) {
                    RecipeChoice choice = choice(ing.getString(symbol));
                    if (choice == null) throw new IllegalArgumentException("unknown ingredient '" + ing.getString(symbol) + "'");
                    recipe.setIngredient(symbol.charAt(0), choice);
                }
                Bukkit.addRecipe(recipe);
                recipeKeys.add(key);
            } catch (Exception ex) {
                plugin.getLogger().warning("Recipe for " + id + " is invalid and was skipped: " + ex.getMessage());
            }
        }
        plugin.getLogger().info("Registered " + recipeKeys.size() + " custom recipe(s).");
    }

    /** Unlock every enabled SoulHunter weapon recipe in the player's vanilla crafting recipe book. */
    public void discoverCraftingRecipes(Player player) {
        if (!recipeKeys.isEmpty()) player.discoverRecipes(new ArrayList<>(recipeKeys));
    }

    public void unregisterRecipes() {
        for (NamespacedKey k : recipeKeys) Bukkit.removeRecipe(k);
        recipeKeys.clear();
    }

    private RecipeChoice choice(String name) {
        if (name == null) return null;
        Component c = Component.parse(name);
        if (c != null) return new RecipeChoice.ExactChoice(component(c, 1));
        Material m = Material.matchMaterial(name);
        return m == null ? null : new RecipeChoice.MaterialChoice(m);
    }
}
