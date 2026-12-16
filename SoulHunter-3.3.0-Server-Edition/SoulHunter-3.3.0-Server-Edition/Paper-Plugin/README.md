# SoulHunter 3.3.0 — Paper plugin source

**Status: SOURCE REVIEWED; NOT COMPILED OR LIVE-TESTED.** The source still requires a real Maven build against the declared Paper 26.2 and WorldEdit 7.4.5 dependencies, followed by disposable-server testing. Back up worlds and `soulhunter.db` first.

Build: JDK 25 + Maven 3.9+, then `mvn clean package` -> `target/SoulHunter-3.3.0.jar`.

## API check against Paper 26.2 (done from the published javadocs/changelog)
- `org.bukkit.ChatColor`, `ItemMeta#setDisplayName/setLore` and `setCustomName(String)` still exist in 26.2 (deprecated, not removed),
  so expect deprecation warnings, not errors. Paper 26.2's removals are Adventure-4-only APIs, which this plugin does not use.
- Your pom targets `26.2.build.135-stable` (Paper publishes 26.2.build.N-stable builds); the shade plugin was bumped to 3.6.1 for Java 25 class files.
- Still unverified by a real compile: exact Particle/Sound constant names and a few generics. Run `mvn clean package` and send me any errors.

## What changed from 3.0.0
**Bug fixes**
- Client keybind messages were VarInt-length-prefixed but parsed as raw text, so they never matched. Both formats now work.
- Ritual reveal messages repeated every second for a whole minute; now sent once. Ritual claim timers could fire after
  being cancelled; now properly cancelled. Ritual now persists across restarts.
- Cooldowns were consumed even when an ability failed (no target, no safe teleport spot). Now only on success.
- Soul Lantern made items glow forever; now reverts after 8s. Void Compass could point at the Soulkeeper boss; now ignored.
- `give()` registered items with a random UUID and never enforced stock; replaced with a real serial-number registry.
- Trident Festival used a real Trident item (thrown on use, counted as one of its own 10 tridents); now a Nautilus Shell base.
- Admin commands crashed on bad numbers/unknown souls; all input is now validated. Tab completion added.
- Upgrade costs were hard-coded; now read from config. Profiles are cached instead of re-read on every call.

**Spec features implemented**
- Golem Soul: Destruction Eye (18 blocks), HP 80/100/120, damage 10/13/16, 15-block protection, never attacks its owner
  or other Soul Golems, only attacks hostile mobs and players in combat with its owner. `/souladmin givegolem`.
- Weapons per spec (incl. Sovereign/Endbringer self-resistance, Dragon Breath), relics, 5-copy relic stock,
  admin grant/remove/retire/reissue, persistent serial-numbered ownership, soulbound items.
- One-special-item rule across pickups, drops, containers, ender chests, shulkers/bundles, hoppers, item frames,
  crafting, structure loot, ritual rewards. Items survive death (returned on respawn).
- Custom recipes (config-driven) for Soulreaper, Frostbite, Voidbreaker, Trident Festival. Bloodthorn, Soul Sovereign,
  Endbringer (needs a Dragon Egg) are ritual-only. Relics come from structures only.
- Soul Trials: 6 modifiers (2-3 per run), 1-10 player scaling (adds enemies, mild health), 5 stages, phased Soulkeeper
  (summons, telegraphed slams, shield phases, enrage), arena leash, teleport-out blocked, death/quit forfeits, no vanilla
  drops, fair per-player rewards, cooldown refunded if a restart interrupts a run.
- Rare structures: Soul Sanctum, Ancient Vault, Corrupted Fortress, Void Citadel, Frozen Reliquary. Procedural, seeded,
  4 rotations x 3 variants each. Saved in SQLite, spacing enforced, trial altar -> entrance seal -> Vault Keeper(s) ->
  vault seal -> chests filled exactly once, hidden side room, full block/explosion/teleport protection.

## Review-pass additions (inherited from 3.2.0)
- Ritual start no longer buries the starter inside the altar block (suffocation).
- Structure terrain sampling ignores tree leaves; blueprint clear height raised so Void Citadel spires are fully protected.
- Pistons cannot move protected structure blocks; arena blocks are protected from trial participants (`trials.protect-arena-blocks`).
- Weapon/Soul area attacks no longer hit villagers, wandering traders, allays or any tamed pet.
- In-process procedural build errors release chunk tickets and leave BUILDING state for restart recovery. Vault loot uses a persisted fill marker so an interrupted synchronous container fill can be safely retried after restart.
- `/souladmin reload` reloads config and recipes; startup and reload log warnings for typos in loot tables, tiers and worlds.
- `/soul info` explains your Soul's current-level abilities.

## Known limitations (please read)
- **Structures are procedural block builds, not hand-designed art.** They are recognisable but simple. For final-quality
  buildings, create them in a world editor and swap in schematics.
- The "Ancient Vault" is not underground; it differs by palette/silhouette and has two keepers.
- Guardians in stage 4 float as stationary sentries (they cannot swim on land); their behaviour needs playtesting.
- Trial arenas are the surrounding terrain; players can still place/break blocks inside a command-started arena.
- Max health is capped at 1024 by Minecraft, so very large parties hit the Soulkeeper health ceiling.
- Dupe-glitched copies of a bound item share one serial; they are stripped only if the registration is retired/removed.
- Custom models require the separately supplied SoulHunter resource pack; install the matching pack and verify its item definitions against the server version.
- This is the Paper Server Edition: no Fabric client mod is shipped or required for the server-side gameplay. The existing plugin message channel is optional; players can use the server commands without a custom client mod.
- Trident Festival upgrade currency is Soul Fragments (spec said "Souls"; change in config/code if you meant otherwise).

## Natural structure generation

SoulHunter structures are placed automatically as the server generates unexplored chunks. Existing chunks are not retroactively populated. The default `structures.chunk-chance: 0.00035` means each new chunk has roughly a 1-in-2,857 candidate roll; a successful roll then chooses an enabled structure by its configured `weight`, checks its allowed `worlds` and biome rules, and applies `min-spacing` plus terrain suitability checks. The default spacing is 1,000 blocks between SoulHunter structures in the same world. Raise `chunk-chance` to find structures more often, or lower it to make exploration rarer; lower `min-spacing` to allow structures closer together. These are separate controls: chance controls candidate frequency, spacing prevents clusters.

## Commands
`/soul status|upgrade|reroll|cast|revive` · `/soulitem info|upgrade|stock` · `/soultrial start|status|cancel`
`/soulritual start <BLOODTHORN|SOUL_SOVEREIGN|ENDBRINGER>|status|cancel`
`/souladmin set|fragments|reset|giveitem|removeitem|retire|reissue|stock|givecomponent|givegolem|cooldown`
`/soulstructure list|nearest|spawn <type>|tp <id>|reset <id>|remove <id>`
Permissions: `soulhunter.admin`, `soulhunter.moderator`, `soulhunter.structures.bypass` (all op by default).


## Custom structure schematics (3.3.0 preparation)

SoulHunter has an optional WorldEdit schematic hook. Clipboard parsing is asynchronous and placement is split into bounded 16×16×1 regions across ticks. The supplied player builds are not enabled by default because their gameplay markers still need to be mapped and the new paste path has not yet passed live Paper testing. WorldEdit is a soft dependency; with no schematic configured, the procedural design is used.

1. Start the server once so `plugins/SoulHunter/structures/` is created.
2. Put your `.schem` or legacy `.schematic` file somewhere inside that folder (subfolders are supported).
3. In `config.yml`, set the relevant `structures.types.<TYPE>.schematic` path relative to that folder.
4. Choose `schematic-rotation: RANDOM` or `NONE`, and set `paste-air` as desired.
5. Restart the server. Existing generated structures are not automatically rebuilt; use `/soulstructure reset <id>` to refresh that structure's saved marker/bounds metadata and rebuild it using its saved random rotation (or zero rotation if `schematic-rotation: NONE`). If the replacement schematic is smaller than the previous build, manually clear any old blocks outside the new bounds first.

### Schematic origin, bounds and gameplay markers

For custom schematics, gameplay markers are now configurable per structure family. Coordinates are relative to the WorldEdit clipboard paste origin `(ox, oy, oz)` before rotation. Each marker kind is a list of `[x,y,z]` triples. `schematic-bounds`, `schematic-keep-box`, and `schematic-vault-box` are six-number lists `[minX,minY,minZ,maxX,maxY,maxZ]`, also relative to that origin. Boxes are rotated with the structure. If keep/vault boxes are omitted, the full configured structure bounds are used as a secure fallback.

Required marker kinds are `ALTAR`, `ARENA`, `KEEPER_SPAWN`, `CHEST`, `SEAL1`, and `SEAL2`. Optional kinds are `SECRET_CHEST`, `SECRET_BUTTON`, and `SECRET_SEAL`. A custom schematic without these required markers is refused and will not be generated. Every marker must lie inside `schematic-bounds`. A marker coordinate should point to the actual block that the code interacts with (for example, `ALTAR` should point to a clickable block, `SECRET_BUTTON` to a button). `CHEST`/`SECRET_CHEST` may point to an existing container (chest, barrel or shulker box), or to an air block where SoulHunter will place a chest. A marker pointing at any other solid block is refused rather than overwriting the build. Before paste, SoulHunter checks that the transformed clipboard bounds fit inside the configured protection/chunk-ticket bounds and refuses the paste if they do not.

Example structure config (replace every coordinate with positions measured in your own schematic; this is only the old procedural layout):

```yaml
schematic-bounds: [-20, -7, -14, 20, 34, 30]
schematic-keep-box: [-3, 0, 1, 3, 4, 4]
schematic-vault-box: [-3, 0, -10, 3, 4, -6]
markers:
  ALTAR: [[0, 0, 16]]
  ARENA: [[0, 0, 16]]
  KEEPER_SPAWN: [[0, 0, -3], [3, 0, -3]]
  CHEST: [[-2, 0, -11], [0, 0, -11], [2, 0, -11]]
  SECRET_CHEST: [[-11, 0, -7]]
  SECRET_BUTTON: [[-9, 2, -7]]
  SEAL1: [[-1, 0, 1], [0, 0, 1], [1, 0, 1]]
  SEAL2: [[-1, 0, -7], [0, 0, -7], [1, 0, -7]]
  SECRET_SEAL: [[-9, 0, -7], [-9, 1, -7]]
```

The abbreviated seal lists above are not a complete physical gate; include every block that must be cleared. The actual coordinates for the uploaded buildings have not been measured or mapped yet. Do not copy this example blindly.

### Schematic safety and current limitations

- Files are restricted to the plugin's `structures/` directory.
- Reward containers cannot be opened before the vault is unlocked (or before an optional secret room is opened), and automated inventory transfers into/out of structure inventories are cancelled. Breaking, explosions, pistons, buckets, fire, ignition, fluid flow, block spread and entity-caused block changes are also protected inside the configured bounds.
- Schematic volume is capped by `structures.max-schematic-blocks` (new installs default to 40,000,000, enough for the supplied 34.1-million-position End base). If upgrading an existing server whose config still says `250000`, raise it manually before using the large builds. The clipboard itself still occupies memory; do not enable a huge schematic on a low-memory server.
- WorldEdit clipboard parsing runs asynchronously. Placement is split into 16×16×1 source-region slices; each tick processes a configurable number of slices (`structures.schematic-slices-per-tick`, default 8), with one short-lived EditSession per tick so the edit buffer is flushed regularly.
- The target footprint's chunks are ticketed and loaded before placement, and the transformed clipboard volume is checked against the configured bounds. `structures.max-schematic-chunks` (default 1,024) prevents accidental oversized ticket ranges. A 444×444 build can keep roughly 784 chunks loaded for several minutes; test memory and chunk-load impact on a disposable server before enabling it.
- Block states and block-entity NBT are pasted; entities and biomes are intentionally not copied.
- A custom schematic failure leaves the structure in `BUILDING` rather than layering a procedural fallback over a partially pasted build. Fix the file/config and restart or reset the structure to retry from the beginning.
- Gameplay markers are not auto-detected from arbitrary schematics. They must be manually configured for altar, keeper, vault, secret-room, loot and protection mechanics to line up.
- If a configured custom schematic is missing, unsupported, oversized, or WorldEdit is unavailable, SoulHunter logs the reason and leaves the structure in BUILDING. It deliberately does not layer a procedural fallback over a possibly partial custom paste.
- Never enable a supplied schematic on a live world until its origin, transformed bounds, marker locations, chest positions, and paste performance have been verified in a disposable copy.


## Endbringer redesign
The Endbringer now uses the vanilla Mace base item with its own SoulHunter item model. Its Dragonfall ability remains a 5-block area impact dealing 6 damage with knockback, Dragon Breath/void particles, Resistance I for 4 seconds and a 120-second cooldown. Its recipe consumes a Dragon Egg. The same item can also still be awarded by the ritual system; ritual claiming retains its Dragon Egg requirement.


## SoulHunter 3.3.0 Server Edition addition

Drowned God is a craftable special trident weapon, not a soul. It is registered in the existing special-item system and SQLite serial/owner tracking. Its recipe and combat values are in `config.yml`. Normal right-click throws it; sneak + right-click activates its tidal surge. It currently uses the vanilla trident appearance; the supplied resource pack does not yet add a dedicated Drowned God model. See the root `SERVER-INSTALL-GUIDE.md` for build and test steps.


## Player rituals and recipe book

Players can start rituals with `/soulritual start BLOODTHORN`, `/soulritual start SOUL_SOVEREIGN`, or `/soulritual start ENDBRINGER`. One ritual may run server-wide at a time, and each player has a configurable start cooldown (`ritual.player-start-cooldown-hours`, default 24). Only moderators can cancel a ritual. The ritual altar is a Crying Obsidian block created in the empty block space where the starter is standing. It is not a pre-built structure altar.

Structure trials use a separate Lodestone altar in the courtyard in front of each keep. Right-click it to start the trial.

Enabled weapon recipes are unlocked for players on join and appear in the vanilla crafting-table recipe book. Click the recipe-book button in a crafting table to browse recipes and select one to view ingredients / fill the crafting grid.
