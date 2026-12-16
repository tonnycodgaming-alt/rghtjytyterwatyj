# Release gate — SoulHunter 3.3.0

**Decision: NOT APPROVED FOR PRODUCTION — compilation and runtime tests are still outstanding.**

Source-level additions: Drowned God is a craftable special trident weapon, registered through the existing ItemType/recipe/SQLite serial system. It is not a soul. Normal right-click preserves vanilla trident throwing; sneak + right-click triggers the tidal surge. Its recipe and combat values are configurable. All seven special weapon types now have enabled crafting recipes, and the recipes are unlocked in the vanilla crafting recipe book for each player. Any player may start a ritual, with one active ritual server-wide and a per-player cooldown; moderators alone may cancel.

Inherited 3.2.1 checks and limitations remain in `Paper-Plugin/README.md` and `SERVER-INSTALL-GUIDE.md`. No claim is made that Paper API compilation, resource-pack rendering, combat balance, multiplayer, restart persistence, or structure/trial/ritual runtime behavior has been verified for 3.3.0.

Release blockers:
- Build with the included GitHub Actions workflow (Temurin 25) and resolve any compiler errors.
- Test on the exact Paper API/server version declared in `Paper-Plugin/pom.xml`.
- Test all weapon recipes in the crafting-table recipe book, recipe auto-fill, crafting, item ownership, stock limits, and one-special-item enforcement.
- Test player-started rituals, per-player cooldowns, one-active-ritual enforcement, moderator-only cancellation, altar cleanup, and restart persistence.
- Test Drowned God throwing, pickup/recovery, melee, projectile hits, tidal surge, cooldowns, and server restart.
- Run the full disposable-server test plan in `SERVER-INSTALL-GUIDE.md`.
- Verify resource-pack compatibility with the target Minecraft client.
