# SoulHunter 3.3.0 — Server Edition

This is a Paper server plugin project. The Fabric client mod is not required. The eight existing soul types, SQLite persistence, structures, trials, rituals, commands, and existing special items are retained from the supplied 3.2.1 Hosting Deployment Kit source.

## Drowned God special weapon

`DROWNED_GOD_TRIDENT` is a ninth **special item**, not a ninth soul. It is crafted with a vanilla trident, Heart of the Sea, nautilus shells, and prismarine shards using the recipe in `config.yml`. It is issued and tracked by the existing special-item serial/owner/stock system and is subject to the existing one-special-item rule. Normal right-click throws it as a vanilla trident; sneak + right-click activates its configurable tidal surge. Melee and thrown hits receive configurable bonus damage.

The existing resource pack is included separately. The Drowned God uses the vanilla trident appearance until a dedicated resource-pack model/texture is authored; custom visuals are not required for gameplay.

## Build with GitHub Actions

1. Create a GitHub repository and upload the **contents** of this folder (so `.github/` is at the repository root).
2. Push to the default branch, or use Actions → Build SoulHunter → Run workflow.
3. Open the completed workflow run and download the `SoulHunter-3.3.0-Server-Edition` artifact.
4. The plugin JAR is produced from `Paper-Plugin/target/SoulHunter-3.3.0.jar`.

The workflow uses Temurin JDK 25 and Maven. Local build from the repository root:

```bash
cd Paper-Plugin
mvn -B clean package
```

## Install

- Use a Paper server matching the API dependency in `Paper-Plugin/pom.xml` and Java 25+.
- Stop the server and back up the world plus `plugins/SoulHunter/soulhunter.db`.
- Put only `SoulHunter-3.3.0.jar` in the server's `plugins/` directory.
- Start once to generate config/database files, then stop and review `plugins/SoulHunter/config.yml`.
- Install the supplied resource pack separately if you want existing custom visuals. No Fabric mod is needed.
- Start the server and review the console. Test on a disposable world before production.

## Important release status

This is a source-level 3.3.0 implementation package. It has **not** been compiled or tested against a live Paper server in this environment: the available runtime has Java 21 and Maven is not installed, while this project targets Java 25. GitHub Actions is retained as the intended compilation route. A green GitHub build verifies compilation only; it does not certify gameplay, compatibility, balance, or multiplayer behavior.

The inherited 3.2.1 limitations still apply: procedural structures are not bespoke builds; custom schematics are not enabled by default; the supplied pack has no dedicated Drowned God model; and runtime tests listed in `SERVER-INSTALL-GUIDE.md` remain required.


## Player rituals and weapon recipe book

Any player can start a ritual with `/soulritual start BLOODTHORN`, `/soulritual start SOUL_SOVEREIGN`, or `/soulritual start ENDBRINGER`. Only one ritual can run server-wide at a time. Each player has a configurable 24-hour start cooldown (`ritual.player-start-cooldown-hours`). Moderators retain `/soulritual cancel`. The ritual altar is created as a Crying Obsidian block in the empty block space where the starter is standing; it is not a pre-existing structure.

The structure trial altar is different: it is the Lodestone in the courtyard in front of the keep. Right-click it to activate that structure's trial.

Enabled weapon recipes are unlocked automatically in each player's vanilla crafting recipe book after joining. Open a crafting table and use the recipe-book button to browse and select SoulHunter weapon recipes; selecting one shows its ingredients and can place them into the crafting grid when available.

## Server operations

See [`SERVER-OPS-RUNBOOK.md`](SERVER-OPS-RUNBOOK.md) for production policy, permissions, player/staff command references, pre-launch smoke tests, performance notes and backup/upgrade procedures. Backup helpers are provided in `scripts/backup-server.ps1` (Windows) and `scripts/backup-server.sh` (Linux). Run them only after stopping the Minecraft server cleanly.
