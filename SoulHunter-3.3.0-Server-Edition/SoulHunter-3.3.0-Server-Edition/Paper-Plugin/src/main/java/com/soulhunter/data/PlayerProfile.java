package com.soulhunter.data;

import com.soulhunter.soul.SoulType;
import java.util.UUID;

/** Persistent per-player Soul state. */
public final class PlayerProfile {
    public final UUID uuid;
    public SoulType soul;
    public int level;
    public int fragments;
    public int deaths;
    public boolean ghost;
    /** ItemType name of the one special item this player owns, or null. */
    public String specialItem;
    public int specialLevel;
    /** Serial of the owned special item, or null. */
    public String specialSerial;

    public PlayerProfile(UUID uuid, SoulType soul, int level, int fragments, int deaths, boolean ghost,
                         String specialItem, int specialLevel, String specialSerial) {
        this.uuid = uuid;
        this.soul = soul;
        this.level = level;
        this.fragments = fragments;
        this.deaths = deaths;
        this.ghost = ghost;
        this.specialItem = specialItem;
        this.specialLevel = specialLevel;
        this.specialSerial = specialSerial;
    }
}
