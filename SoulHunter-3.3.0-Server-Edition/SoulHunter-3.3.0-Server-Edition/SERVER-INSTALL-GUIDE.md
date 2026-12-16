# SoulHunter 3.3.0 — Server Edition installation guide

## Release status

This is a Paper plugin source release. It is **not yet production-certified**: the current build environment has Java 21 and no Maven, while the project targets Java 25. Use the included GitHub Actions workflow to compile it, then complete the disposable-server checks below.

## GitHub Actions build

1. Extract this archive.
2. Create a GitHub repository and upload the contents of the extracted `SoulHunter-3.3.0-Server-Edition` folder. Ensure `.github/workflows/build.yml` is at the repository root, not nested under another directory.
3. Push to GitHub, or open Actions → Build SoulHunter → Run workflow.
4. Wait for the workflow to finish. Download the artifact named `SoulHunter-3.3.0-Server-Edition`.
5. Inside the artifact, verify `Paper-Plugin/target/SoulHunter-3.3.0.jar` exists. Install that JAR, not the source ZIP.

The workflow uses Eclipse Temurin JDK 25 and Maven. Local build: install JDK 25+ and Maven 3.9+, then run `cd Paper-Plugin` followed by `mvn -B clean package`.

## Install on a test server

1. Confirm your server is Paper and matches the API version declared in `Paper-Plugin/pom.xml`; use Java 25+.
2. Stop the server and make a complete backup of the world and `plugins/SoulHunter/soulhunter.db` if upgrading an existing installation.
3. Copy `SoulHunter-3.3.0.jar` into the server's `plugins/` folder.
4. Start once to create/update `plugins/SoulHunter/config.yml` and the SQLite database. Stop the server and review the config.
5. The resource pack ZIP is separate: distribute it using your server's resource-pack configuration if desired. No Fabric mod is required for server-side gameplay.
6. Restart and inspect the complete console log for errors or warnings.

## Drowned God special weapon

The Drowned God is a craftable special trident, not a selectable soul. The default recipe is shown in `Paper-Plugin/src/main/resources/config.yml` under `recipes.DROWNED_GOD_TRIDENT`: one vanilla trident, one Heart of the Sea, two nautilus shells, and four prismarine shards. Normal right-click throws the trident; sneak + right-click activates its tidal surge. Melee/throw bonus damage, surge radius/damage, cooldown and slowness duration are configurable under `drowned-god`.

The existing one-special-item rule applies, so a player who already owns another registered special item cannot claim a second one. The supplied resource pack does not yet contain a dedicated Drowned God texture/model; the weapon uses the vanilla trident appearance and remains fully usable without the pack.

## Required disposable-server tests

- Compile through GitHub Actions and resolve any compiler errors before installing.
- Start on the exact target Paper version with no WorldEdit; verify plugin startup, SQLite creation, and all commands.
- Verify all eight existing souls and their abilities/progression remain available.
- Craft Drowned God; verify it binds to the crafter, persists through restart, and obeys the one-special-item rule.
- Test vanilla throwing, pickup/recovery, melee damage, projectile-hit bonus, sneak-right-click surge, and cooldown behavior. Test PvP and PvE separately and tune config values.
- Test the existing special-item, ritual, structure and trial systems using the full test plan in `Paper-Plugin/README.md`.
- If using WorldEdit schematics, install a build compatible with the exact Paper version and test in a disposable world. Custom schematic paths/markers remain blank by default; procedural structures are the safe default.
- Test resource-pack rendering on the exact Minecraft client version.

A successful Maven build proves compilation only. Do not call this production-ready until runtime, restart, multiplayer, performance and resource-pack tests pass on the actual server version.


### Player-started rituals and crafting recipes
Players can start one of the three ritual weapon events with `/soulritual start BLOODTHORN`, `/soulritual start SOUL_SOVEREIGN`, or `/soulritual start ENDBRINGER`. Each player has a 24-hour cooldown by default; change `ritual.player-start-cooldown-hours` in `config.yml` to adjust it. Only moderators can cancel. The ritual's Crying Obsidian altar appears in the clear block space where the player starts it. Structure trial altars are separate Lodestones in the courtyard in front of each keep.

Weapon recipes are automatically unlocked in the vanilla crafting recipe book on join. Players open a crafting table, click the recipe-book icon, and select a SoulHunter weapon to see its recipe and fill the grid.

## Operations and backups

Use `SERVER-OPS-RUNBOOK.md` for the recommended production settings, permissions, command reference, pre-launch smoke test and performance guidance. Backup helpers are included in `scripts/backup-server.ps1` (Windows) and `scripts/backup-server.sh` (Linux); stop the server cleanly before running either script.
