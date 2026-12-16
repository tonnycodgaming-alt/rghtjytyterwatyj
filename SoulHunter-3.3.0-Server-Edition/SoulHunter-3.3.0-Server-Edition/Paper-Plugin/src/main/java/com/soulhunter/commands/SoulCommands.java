package com.soulhunter.commands;

import com.soulhunter.SoulHunterPlugin;
import com.soulhunter.data.PlayerProfile;
import com.soulhunter.items.Component;
import com.soulhunter.items.ItemType;
import com.soulhunter.items.SpecialItems;
import com.soulhunter.soul.SoulType;
import com.soulhunter.structures.StructureManager;
import com.soulhunter.structures.StructureType;
import com.soulhunter.trials.TrialManager;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Location;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

import java.util.*;
import java.util.concurrent.ThreadLocalRandom;
import java.util.stream.Collectors;

public final class SoulCommands implements CommandExecutor, TabCompleter {
    private final SoulHunterPlugin plugin;

    public SoulCommands(SoulHunterPlugin plugin) { this.plugin = plugin; }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] a) {
        return switch (command.getName().toLowerCase()) {
            case "soul" -> soul(sender, a);
            case "souladmin" -> admin(sender, a);
            case "soultrial" -> trial(sender, a);
            case "soulritual" -> ritual(sender, a);
            case "soulitem" -> item(sender, a);
            case "soulstructure" -> structure(sender, a);
            default -> false;
        };
    }

    private static int parseInt(String s, int fallback) {
        try { return Integer.parseInt(s); } catch (NumberFormatException e) { return fallback; }
    }

    // ------------------------------------------------------------------ /soul

    private boolean soul(CommandSender s, String[] a) {
        if (!(s instanceof Player p)) { s.sendMessage("Players only."); return true; }
        PlayerProfile d = plugin.profile(p);
        String sub = a.length == 0 ? "status" : a[0].toLowerCase();
        switch (sub) {
            case "status" -> p.sendMessage(ChatColor.LIGHT_PURPLE + "Soul: " + d.soul + " | Level: " + d.level + "/3 | Fragments: " + d.fragments
                    + " | Deaths: " + d.deaths + "/" + plugin.getConfig().getInt("settings.ghost-deaths", 10) + (d.ghost ? " | GHOST" : ""));
            case "cast" -> plugin.abilities().cast(p);
            case "info" -> p.sendMessage(ChatColor.LIGHT_PURPLE + "" + d.soul + " Soul, level " + d.level + ": " + ChatColor.GRAY + describe(d));
            case "upgrade" -> {
                List<Integer> costs = plugin.getConfig().getIntegerList("souls.upgrade-costs");
                if (d.level >= 3) { p.sendMessage(ChatColor.RED + "Your Soul is already at maximum level."); break; }
                int cost = costs.get(Math.min(costs.size() - 1, d.level - 1));
                if (d.fragments < cost) { p.sendMessage(ChatColor.RED + "You need " + cost + " fragments (you have " + d.fragments + ")."); break; }
                d.fragments -= cost;
                d.level++;
                plugin.saveProfile(d);
                p.sendMessage(ChatColor.GREEN + "Your " + d.soul + " Soul is now level " + d.level + ".");
            }
            case "reroll" -> {
                int cost = plugin.getConfig().getInt("souls.reroll-cost", 8);
                if (d.fragments < cost) { p.sendMessage(ChatColor.RED + "You need " + cost + " fragments (you have " + d.fragments + ")."); break; }
                List<SoulType> options = new ArrayList<>(List.of(SoulType.values()));
                options.remove(d.soul);
                d.soul = options.get(ThreadLocalRandom.current().nextInt(options.size()));
                d.level = 1;
                d.fragments -= cost;
                plugin.saveProfile(d);
                p.sendMessage(ChatColor.GREEN + "Your new Soul is " + d.soul + " (level 1).");
            }
            case "revive" -> {
                int cost = plugin.getConfig().getInt("souls.revive-cost", 8);
                if (!d.ghost) { p.sendMessage(ChatColor.RED + "You are not a Ghost."); break; }
                if (d.fragments < cost) { p.sendMessage(ChatColor.RED + "You need " + cost + " fragments (you have " + d.fragments + ")."); break; }
                d.fragments -= cost;
                d.ghost = false;
                d.deaths = 0;
                plugin.saveProfile(d);
                p.sendMessage(ChatColor.GREEN + "You have been revived.");
            }
            default -> p.sendMessage(ChatColor.YELLOW + "/soul status|upgrade|reroll|cast|revive");
        }
        return true;
    }

    /** Human-readable summary of what the player's Soul does at their current level. */
    private String describe(PlayerProfile d) {
        int l = Math.max(1, Math.min(3, d.level));
        List<Double> hp = plugin.getConfig().getDoubleList("souls.golem.health");
        List<Double> dmg = plugin.getConfig().getDoubleList("souls.golem.damage");
        return switch (d.soul) {
            case BLOOD -> "Arms your next melee hit (15s window): +" + (2 + l) + " damage and brief Regeneration.";
            case GUARDIAN -> "Resistance " + "I".repeat(l) + " and Absorption " + "I".repeat(l) + " for " + (5 + 2 * l) + "s.";
            case VAMPIRE -> "Strength for " + (5 + l) + "s, Regeneration " + "I".repeat(l) + ", and " + (15 + 10 * l) + "% life-steal while active.";
            case TRACKER -> "Points your compass at the nearest player" + (l >= 2 ? " and marks them with Glowing for " + (l - 1) * 5 + "s." : ".");
            case TELEPORT -> "Blink up to " + 8 * l + " blocks toward where you look.";
            case FROST -> "Slows enemies within " + (4 + 2 * l) + " blocks (Slowness " + "I".repeat(l + 1) + ") and freezes them.";
            case TITAN -> "Strength " + "I".repeat(l) + ", Resistance I and a forward leap.";
            case GOLEM -> "Fires a Destruction Eye and summons a Soul Golem with " + hp.get(Math.min(hp.size() - 1, l - 1)).intValue() + " HP and "
                    + dmg.get(Math.min(dmg.size() - 1, l - 1)).intValue() + " damage.";
        };
    }

    // ------------------------------------------------------------ /souladmin

    private boolean admin(CommandSender s, String[] a) {
        if (!s.hasPermission("soulhunter.admin")) { s.sendMessage(ChatColor.RED + "No permission."); return true; }
        if (a.length == 0) {
            s.sendMessage(ChatColor.YELLOW + "/souladmin set|fragments|reset|giveitem|removeitem|retire|reissue|stock|givecomponent|givegolem|cooldown|reload ...");
            return true;
        }
        String sub = a[0].toLowerCase();
        if (sub.equals("reload")) {
            plugin.reloadConfig();
            plugin.items().registerRecipes();
            for (Player online : Bukkit.getOnlinePlayers()) plugin.items().discoverCraftingRecipes(online);
            plugin.validateConfig();
            s.sendMessage(ChatColor.GREEN + "SoulHunter config and recipes reloaded. Check the console for config warnings.");
            return true;
        }
        if (sub.equals("stock")) {
            for (ItemType t : ItemType.values()) s.sendMessage(ChatColor.GRAY + plugin.items().stockLine(t));
            return true;
        }
        if (sub.equals("retire")) {
            ItemType t = a.length > 1 ? ItemType.parse(a[1]) : null;
            if (t == null) { s.sendMessage(ChatColor.RED + "/souladmin retire <ITEM>"); return true; }
            s.sendMessage(ChatColor.GREEN + "Retired " + plugin.items().retire(t) + " copy/copies of " + t.display + ". They will not return to stock.");
            return true;
        }
        if (a.length < 2) { s.sendMessage(ChatColor.RED + "Missing player name."); return true; }
        Player target = Bukkit.getPlayerExact(a[1]);
        if (target == null) { s.sendMessage(ChatColor.RED + "Player must be online."); return true; }
        PlayerProfile d = plugin.profile(target);
        switch (sub) {
            case "fragments" -> {
                if (a.length < 3) { s.sendMessage(ChatColor.RED + "/souladmin fragments <player> <amount>"); return true; }
                d.fragments = Math.max(0, parseInt(a[2], d.fragments));
            }
            case "set" -> {
                SoulType t = a.length > 2 ? SoulType.parse(a[2]) : null;
                if (t == null) { s.sendMessage(ChatColor.RED + "Unknown Soul. Options: " + Arrays.toString(SoulType.values())); return true; }
                d.soul = t;
                d.level = Math.max(1, Math.min(3, a.length > 3 ? parseInt(a[3], 1) : 1));
            }
            case "givegolem" -> {
                d.soul = SoulType.GOLEM;
                d.level = Math.max(1, Math.min(3, a.length > 2 ? parseInt(a[2], 1) : 1));
            }
            case "reset" -> { d.deaths = 0; d.ghost = false; d.fragments = 0; d.level = 1; }
            case "cooldown" -> {
                for (SoulType t : SoulType.values()) plugin.db().clearCooldown(target.getUniqueId(), "soul:" + t.name());
                for (ItemType t : ItemType.values()) plugin.db().clearCooldown(target.getUniqueId(), "item:" + t.name());
                plugin.db().clearCooldown(target.getUniqueId(), "trial");
                s.sendMessage(ChatColor.GREEN + "Cleared all cooldowns for " + target.getName() + ".");
                return true;
            }
            case "giveitem" -> {
                ItemType t = a.length > 2 ? ItemType.parse(a[2]) : null;
                if (t == null) { s.sendMessage(ChatColor.RED + "Unknown item. Options: " + Arrays.toString(ItemType.values())); return true; }
                int level = a.length > 3 ? Math.max(1, Math.min(3, parseInt(a[3], 1))) : 1;
                boolean force = a.length > 4 && a[4].equalsIgnoreCase("force");
                SpecialItems.IssueResult r = plugin.items().issue(target, t, level, force);
                s.sendMessage(r == SpecialItems.IssueResult.OK ? ChatColor.GREEN + "Gave " + t.display + " to " + target.getName() + "." : ChatColor.RED + "Could not give item: " + r
                        + (r == SpecialItems.IssueResult.NO_STOCK ? " (add 'force' to override stock)" : ""));
                return true;
            }
            case "removeitem" -> {
                s.sendMessage(plugin.items().removeFor(target.getUniqueId()) ? ChatColor.GREEN + "Removed " + target.getName() + "'s special item and returned it to stock." : ChatColor.RED + "They own no special item.");
                return true;
            }
            case "reissue" -> {
                s.sendMessage(plugin.items().reissue(target) ? ChatColor.GREEN + "Reissued their registered item." : ChatColor.RED + "Nothing to reissue.");
                return true;
            }
            case "givecomponent" -> {
                Component c = a.length > 2 ? Component.parse(a[2]) : null;
                if (c == null) { s.sendMessage(ChatColor.RED + "Unknown component. Options: " + Arrays.toString(Component.values())); return true; }
                target.getInventory().addItem(plugin.items().component(c, Math.max(1, Math.min(64, a.length > 3 ? parseInt(a[3], 1) : 1))));
                s.sendMessage(ChatColor.GREEN + "Gave " + c.display + ".");
                return true;
            }
            default -> { s.sendMessage(ChatColor.RED + "Unknown admin action."); return true; }
        }
        plugin.saveProfile(d);
        s.sendMessage(ChatColor.GREEN + "Updated " + target.getName() + ".");
        return true;
    }

    // ------------------------------------------------------------ /soultrial

    private boolean trial(CommandSender s, String[] a) {
        if (!(s instanceof Player p)) { s.sendMessage("Players only."); return true; }
        String sub = a.length == 0 ? "status" : a[0].toLowerCase();
        switch (sub) {
            case "start" -> {
                if (!plugin.getConfig().getBoolean("trials.allow-command-start", true) && !p.hasPermission("soulhunter.admin")) {
                    p.sendMessage(ChatColor.RED + "Trials can only be started at structure altars on this server.");
                    return true;
                }
                try {
                    plugin.trials().start(p, TrialManager.Tier.valueOf(a.length > 1 ? a[1].toUpperCase() : "CORRUPTED"));
                } catch (IllegalArgumentException e) {
                    p.sendMessage(ChatColor.RED + "Tier must be corrupted, cataclysm or apocalypse.");
                }
            }
            case "cancel" -> p.sendMessage(plugin.trials().cancel(p) ? ChatColor.YELLOW + "Trial cancelled; your cooldown was refunded." : ChatColor.RED + "You are not in a trial.");
            default -> p.sendMessage(plugin.trials().status(p));
        }
        return true;
    }

    // ----------------------------------------------------------- /soulritual

    private boolean ritual(CommandSender s, String[] a) {
        String sub = a.length == 0 ? "status" : a[0].toLowerCase();
        switch (sub) {
            case "start" -> {
                if (!(s instanceof Player p)) { s.sendMessage("Players only."); return true; }
                ItemType t = a.length > 1 ? ItemType.parse(a[1]) : null;
                if (t == null) { s.sendMessage(ChatColor.RED + "/soulritual start <BLOODTHORN|SOUL_SOVEREIGN|ENDBRINGER>"); return true; }
                plugin.rituals().start(p, t);
            }
            case "cancel" -> {
                if (!s.hasPermission("soulhunter.moderator")) { s.sendMessage(ChatColor.RED + "Only moderators can cancel a ritual."); return true; }
                plugin.rituals().cancel();
                s.sendMessage(ChatColor.YELLOW + "Ritual cancelled.");
            }
            default -> s.sendMessage(plugin.rituals().statusLine());
        }
        return true;
    }

    // ------------------------------------------------------------ /soulitem

    private boolean item(CommandSender s, String[] a) {
        if (!(s instanceof Player p)) { s.sendMessage("Players only."); return true; }
        String sub = a.length == 0 ? "info" : a[0].toLowerCase();
        switch (sub) {
            case "upgrade" -> plugin.items().upgradeFestival(p);
            case "stock" -> { for (ItemType t : ItemType.values()) p.sendMessage(ChatColor.GRAY + plugin.items().stockLine(t)); }
            default -> {
                PlayerProfile d = plugin.profile(p);
                p.sendMessage(ChatColor.LIGHT_PURPLE + "Special item: " + (d.specialItem == null ? "None" : d.specialItem + " (level " + d.specialLevel + ")"));
            }
        }
        return true;
    }

    // ------------------------------------------------------- /soulstructure

    private boolean structure(CommandSender s, String[] a) {
        if (!s.hasPermission("soulhunter.admin")) { s.sendMessage(ChatColor.RED + "No permission."); return true; }
        StructureManager sm = plugin.structures();
        String sub = a.length == 0 ? "list" : a[0].toLowerCase();
        switch (sub) {
            case "list" -> {
                if (sm.all().isEmpty()) s.sendMessage(ChatColor.GRAY + "No structures have generated yet.");
                for (StructureManager.Structure st : sm.all()) {
                    s.sendMessage(ChatColor.GRAY + "#" + st.id + " " + st.type.display + " [" + st.state + "] " + st.world + " " + st.ox + ", " + st.oy + ", " + st.oz);
                }
            }
            case "spawn" -> {
                if (!(s instanceof Player p)) { s.sendMessage("Players only."); return true; }
                StructureType t = a.length > 1 ? StructureType.parse(a[1]) : null;
                if (t == null) { s.sendMessage(ChatColor.RED + "Types: " + Arrays.toString(StructureType.values())); return true; }
                if (!sm.spawnAt(p, t)) {
                    s.sendMessage(ChatColor.RED + "Could not create " + t.display + ". Check the server log, schematic bounds/markers, and whether a unique structure already exists.");
                    return true;
                }
                s.sendMessage(ChatColor.GREEN + "Queued " + t.display + " at your position. Large schematics may take several minutes to finish; keep clear of the marked structure area.");
            }
            case "nearest" -> {
                if (!(s instanceof Player p)) { s.sendMessage("Players only."); return true; }
                StructureManager.Structure best = null;
                double bestDist = Double.MAX_VALUE;
                for (StructureManager.Structure st : sm.all()) {
                    if (!st.world.equals(p.getWorld().getName())) continue;
                    double d = Math.hypot(st.ox - p.getLocation().getX(), st.oz - p.getLocation().getZ());
                    if (d < bestDist) { bestDist = d; best = st; }
                }
                if (best == null) s.sendMessage(ChatColor.GRAY + "No generated structure in this world yet. Use /soulstructure spawn <type> to place one.");
                else s.sendMessage(ChatColor.GOLD + "Nearest: #" + best.id + " " + best.type.display + " [" + best.state + "] at " + best.ox + ", " + best.oy + ", " + best.oz
                        + " (" + (int) bestDist + " blocks away). The trial altar is a lodestone in the courtyard in front of the keep.");
            }
            case "tp" -> {
                if (!(s instanceof Player p)) { s.sendMessage("Players only."); return true; }
                StructureManager.Structure st = a.length > 1 ? sm.get(parseInt(a[1], -1)) : null;
                Location l = st == null ? null : sm.location(st);
                if (l == null) { s.sendMessage(ChatColor.RED + "Unknown structure or world not loaded."); return true; }
                p.teleport(l.add(0, 1, 40));
            }
            case "reset" -> s.sendMessage(a.length > 1 && sm.reset(parseInt(a[1], -1)) ? ChatColor.GREEN + "Structure is rebuilding." : ChatColor.RED + "Unknown structure.");
            case "remove" -> s.sendMessage(a.length > 1 && sm.remove(parseInt(a[1], -1)) ? ChatColor.GREEN + "Removed from tracking (blocks remain in the world)." : ChatColor.RED + "Unknown structure.");
            default -> s.sendMessage(ChatColor.YELLOW + "/soulstructure list|nearest|spawn <type>|tp <id>|reset <id>|remove <id>");
        }
        return true;
    }

    // --------------------------------------------------------- tab completion

    private static List<String> filter(Collection<String> options, String prefix) {
        return options.stream().filter(o -> o.toLowerCase().startsWith(prefix.toLowerCase())).sorted().collect(Collectors.toList());
    }

    private static List<String> names(Enum<?>[] values) {
        return Arrays.stream(values).map(Enum::name).collect(Collectors.toList());
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] a) {
        String cmd = command.getName().toLowerCase();
        String last = a[a.length - 1];
        if (a.length == 1) {
            return switch (cmd) {
                case "soul" -> filter(List.of("status", "info", "upgrade", "reroll", "cast", "revive"), last);
                case "souladmin" -> filter(List.of("set", "fragments", "reset", "giveitem", "removeitem", "retire", "reissue", "stock", "givecomponent", "givegolem", "cooldown", "reload"), last);
                case "soultrial" -> filter(List.of("start", "status", "cancel"), last);
                case "soulritual" -> filter(List.of("start", "status", "cancel"), last);
                case "soulitem" -> filter(List.of("info", "upgrade", "stock"), last);
                case "soulstructure" -> filter(List.of("list", "nearest", "spawn", "tp", "reset", "remove"), last);
                default -> List.of();
            };
        }
        if (cmd.equals("souladmin") && a.length == 2 && !a[0].equalsIgnoreCase("retire") && !a[0].equalsIgnoreCase("stock")) {
            return filter(Bukkit.getOnlinePlayers().stream().map(Player::getName).collect(Collectors.toList()), last);
        }
        if (cmd.equals("souladmin") && a.length == 3) {
            return switch (a[0].toLowerCase()) {
                case "set" -> filter(names(SoulType.values()), last);
                case "giveitem" -> filter(names(ItemType.values()), last);
                case "givecomponent" -> filter(names(Component.values()), last);
                default -> List.of();
            };
        }
        if (cmd.equals("souladmin") && a.length == 2 && a[0].equalsIgnoreCase("retire")) return filter(names(ItemType.values()), last);
        if (cmd.equals("soultrial") && a.length == 2 && a[0].equalsIgnoreCase("start")) return filter(List.of("corrupted", "cataclysm", "apocalypse"), last);
        if (cmd.equals("soulritual") && a.length == 2 && a[0].equalsIgnoreCase("start")) return filter(List.of("BLOODTHORN", "SOUL_SOVEREIGN", "ENDBRINGER"), last);
        if (cmd.equals("soulstructure") && a.length == 2 && a[0].equalsIgnoreCase("spawn")) return filter(names(StructureType.values()), last);
        return List.of();
    }
}
