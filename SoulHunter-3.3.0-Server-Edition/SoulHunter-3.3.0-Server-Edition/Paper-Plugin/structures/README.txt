SoulHunter 3.2.1 structure integration staging area.

The supplied schematics are stored in the release bundle under supplied-schematics/ with their original filenames. They are intentionally NOT auto-enabled in config.yml yet.

WorldEdit clipboard parsing is asynchronous. Placement is split into bounded 16x16x1 slices per tick (default 8 slices/tick), and each tick uses a short-lived EditSession. The complete target footprint is still chunk-ticketed and loaded for the duration of the paste; the 444x444 Citadel can therefore keep about 784 chunks loaded for several minutes. Large clipboards also consume memory. Test on a disposable Paper server first.

The plugin's altar, keeper, vault, secret-room, loot and protection markers must be mapped per schematic. Use structures.types.<TYPE>.schematic-bounds and the markers section in config.yml. Required marker kinds: ALTAR, ARENA, KEEPER_SPAWN, CHEST, SEAL1, SEAL2. Optional kinds: SECRET_CHEST, SECRET_BUTTON, SECRET_SEAL. Custom schematic generation refuses to proceed without the required marker configuration.

Before enabling any schematic, verify its origin, transformed bounds, marker locations, chest positions, tile entities, and paste performance in a disposable Paper world. Failed partial pastes remain BUILDING and are retried from the start after restart/reset; the plugin deliberately does not layer procedural blocks over an incomplete custom build.
