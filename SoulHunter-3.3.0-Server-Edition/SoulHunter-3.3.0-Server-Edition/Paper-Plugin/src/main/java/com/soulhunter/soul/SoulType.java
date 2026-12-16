package com.soulhunter.soul;

public enum SoulType {
    BLOOD, GUARDIAN, VAMPIRE, TRACKER, TELEPORT, FROST, TITAN, GOLEM;

    /** Case-insensitive parse; returns null when unknown. */
    public static SoulType parse(String input) {
        if (input == null) return null;
        try {
            return SoulType.valueOf(input.trim().toUpperCase().replace(' ', '_'));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
