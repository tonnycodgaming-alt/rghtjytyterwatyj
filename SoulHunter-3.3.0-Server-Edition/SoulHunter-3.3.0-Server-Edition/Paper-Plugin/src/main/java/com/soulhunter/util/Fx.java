package com.soulhunter.util;

import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.World;

/** Particle helpers that tolerate particles which require extra data on newer versions. */
public final class Fx {
    private Fx() { }

    public static void particle(Location loc, Particle p, int count, double dx, double dy, double dz, double speed) {
        World w = loc.getWorld();
        if (w == null) return;
        try {
            w.spawnParticle(p, loc, count, dx, dy, dz, speed);
        } catch (IllegalArgumentException e) {
            try {
                Class<?> type = p.getDataType();
                if (type == Float.class) w.spawnParticle(p, loc, count, dx, dy, dz, speed, 1.0f);
                else if (type == Particle.DustOptions.class) w.spawnParticle(p, loc, count, dx, dy, dz, 0, new Particle.DustOptions(Color.PURPLE, 1.5f));
            } catch (Exception ignored) { /* purely cosmetic */ }
        }
    }

    public static void dust(Location loc, Color color, float size, int count, double spread) {
        World w = loc.getWorld();
        if (w == null) return;
        w.spawnParticle(Particle.DUST, loc, count, spread, spread, spread, 0, new Particle.DustOptions(color, size));
    }

    /** Draws a horizontal ring — used for telegraphing area attacks. */
    public static void ring(Location center, double radius, Color color) {
        int points = Math.max(16, (int) (radius * 8));
        for (int i = 0; i < points; i++) {
            double a = 2 * Math.PI * i / points;
            dust(center.clone().add(Math.cos(a) * radius, 0.15, Math.sin(a) * radius), color, 1.4f, 1, 0);
        }
    }
}
