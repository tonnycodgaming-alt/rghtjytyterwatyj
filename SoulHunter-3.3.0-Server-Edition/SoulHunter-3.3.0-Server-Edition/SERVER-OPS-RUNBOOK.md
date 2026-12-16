# SoulHunter 3.3.0 — Server Operations & QoL Runbook

This is an operator checklist for a Paper SMP. It does not replace the release gate: the plugin still needs a successful GitHub Actions build and real-server tests before production.

## Recommended production policy

- Keep `trials.allow-command-start: false` if trials should be earned through generated structure altars. Operators can still start command trials.
- Keep `structures.enabled: true`; confirm each intended world is listed under every `structures.types.<TYPE>.worlds` entry. The supplied defaults use `world`.
- Keep the default `structures.min-spacing` initially. The `chunk-chance` is a per-new-chunk candidate roll, not a guaranteed structure frequency; terrain, world, spacing and other checks can reject candidates.
- Keep `items.strip-invalid: true` unless you have a tested reason to disable item cleanup.
- Do not change stock limits or crafting recipes on a live server without checking the current item counts and testing the recipe on a copy first.
- Distribute the resource pack through the server's resource-pack settings if you want custom visuals. The plugin's basic gameplay must not depend on a Fabric client mod.

Example production setting:

```yaml
trials:
  allow-command-start: false
```

## Permissions

| Permission | Default | Purpose |
|---|---|---|
| `soulhunter.admin` | Operators | Admin commands and structure administration |
| `soulhunter.moderator` | Operators | Cancel a running ritual |
| `soulhunter.structures.bypass` | Operators | Structure protection bypass |

Player ritual starts do not require a permission. If you use a permissions plugin, grant admin/moderator nodes only to trusted staff. Do not grant `soulhunter.admin` to a normal player group.

## Player command quick reference

```text
/soul
/soul upgrade
/soul reroll
/soul cast
/soul revive
/soulitem info
/soulitem upgrade
/soulitem stock
/soulritual start BLOODTHORN
/soulritual start SOUL_SOVEREIGN
/soulritual start ENDBRINGER
/soulritual status
/soultrial status
```

When command-start trials are enabled, players can use `/soultrial start <corrupted|cataclysm|apocalypse>`. With the recommended production setting disabled, start trials at a structure's Lodestone altar instead.

## Staff command quick reference

```text
/souladmin reload
/souladmin stock
/soulstructure list
/soulstructure nearest
/soulstructure spawn <type>
/soulstructure tp <id>
/soulstructure reset <id>
/soulstructure remove <id>
/soulritual cancel
```

Check `/souladmin` usage in-game for the exact argument order of item/profile management commands.

## Backups and upgrades

1. Announce maintenance and stop the server cleanly.
2. Back up all world folders and `plugins/SoulHunter` (especially `soulhunter.db` and `config.yml`).
3. Use `scripts/backup-server.ps1` on Windows or `scripts/backup-server.sh` on Linux. Both intentionally refuse/avoid a running server because copying a live SQLite database and world files can produce an inconsistent backup.
4. Keep the previous plugin JAR and the backup until the new version has passed the smoke tests.
5. Install the new JAR while the server is stopped. Do not delete or replace the existing SoulHunter data folder when upgrading.
6. Start the server, inspect the full console log, and test with at least two non-op accounts before reopening.

Windows example:

```powershell
.\scripts\backup-server.ps1 -ServerRoot 'D:\Minecraft\Paper'
```

Linux example:

```bash
./scripts/backup-server.sh /srv/minecraft/paper /srv/minecraft/backups
```

## Pre-launch smoke test

- [ ] GitHub Actions build succeeds with the workflow's JDK 25.
- [ ] JAR contains `plugin.yml` and reports version 3.3.0 (`scripts/verify-build.ps1`).
- [ ] Paper starts without missing-class, database, recipe or scheduler errors.
- [ ] All commands and tab completion work; non-ops cannot use staff commands.
- [ ] A normal player can view recipes in the crafting-table recipe book and craft each enabled weapon.
- [ ] The one-special-item rule, stock caps, death handling, pickup, logout/login and restart persistence work.
- [ ] A normal player can start a ritual; a second ritual is blocked; cooldown and cancellation behavior work.
- [ ] Trial activation works at each structure altar; the configured command-start policy is enforced.
- [ ] New chunks can generate structures in each configured world; existing chunks are not retroactively populated.
- [ ] Resource pack is accepted and models/textures are checked on the actual client version.
- [ ] Test with two or more players, including PvP, disconnects, deaths and server restart during/after events.
- [ ] Restore a backup into a separate test server once, to prove the backup is usable.

## Performance and gameplay notes

- Explore/generate new chunks in a disposable copy first. Structures are placed during chunk generation; do not mass-teleport players into unexplored terrain on a live server as a generation test.
- Watch MSPT/TPS while structures generate and while the largest trial is active. Lower `structures.blocks-per-tick` and/or `structures.schematic-slices-per-tick` if generation causes spikes; do not raise them to fix lag.
- Use a world pre-generator if you want a pregenerated border. Structure placement only gets a chance during new chunk generation, so pregeneration is also when these structures can appear.
- Keep regular server/world backups independent of the plugin. SQLite is not a substitute for backing up the Minecraft worlds.
- Keep a staging server on the same Paper build, Java version, plugins and configs as production.

## Known release limitations to resolve before calling it production-ready

- Compilation and runtime compatibility must be proven on the exact target Paper build.
- The supplied resource pack is based on 3.2.1 and does not yet include a dedicated Drowned God model/texture; the trident remains usable with the vanilla appearance.
- The default structures are procedural. Custom schematic overrides require valid bounds and all required marker coordinates; do not enable unverified schematics on production.
- A successful build does not verify recipe-book behavior, combat balance, chunk generation, multiplayer event races or restart recovery. Complete the smoke test above.
