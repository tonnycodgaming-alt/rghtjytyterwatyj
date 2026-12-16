# SoulHunter 3.3.0 — hosted Paper deployment kit

## Current release status

This kit contains the SoulHunter 3.3.0 Maven source project, its supplied GitHub Actions
build workflow, the separately packaged resource pack, and the original release/install
notes. It does **not** contain a compiled plugin JAR. The source bundle's release gate
explicitly says it is not approved for production.

Target declared by the project:
- Paper API: `26.2.build.135-stable`
- Minecraft/Paper target in `plugin.yml`: `26.2`
- Java compiler release: `25`
- Maven: `3.9+`
- Optional WorldEdit dependency: `7.4.5` (only needed for custom schematic pastes)

Your hosting provider must offer a Java 25 runtime and the exact Paper 26.2 build/API
compatibility before deployment. Confirm this with the provider first.

## Build the plugin JAR using the included GitHub Actions workflow

1. Create a new private GitHub repository.
2. Upload the *contents of this kit* to the repository root. The repository root must
   contain `.github/` and `Paper-Plugin/` directly.
3. Open the repository's **Actions** tab and run the **Build SoulHunter** workflow,
   or push a commit to trigger it.
4. Wait for the workflow to complete successfully.
5. Open the successful workflow run and download the `SoulHunter-jar` artifact.
6. Extract the artifact and confirm it contains `SoulHunter-3.3.0.jar`.

A green build confirms compilation only. It does not certify runtime/gameplay compatibility.

## Install on your hosting panel

1. Make a full server backup and stop the server.
2. Set the server software to Paper 26.2 and the runtime to Java 25 or newer.
3. Upload **only** `SoulHunter-3.3.0.jar` into the server's `plugins/` directory.
   Do not upload this ZIP, the source folder, or the resource-pack ZIP into `plugins/`.
4. Start once so the plugin can create `plugins/SoulHunter/config.yml` and its SQLite data.
5. Stop the server and review the generated config. Keep every custom schematic path blank.
6. Restart and inspect the complete console log. Test first on a disposable world/server.
7. Install a WorldEdit 7.4.5 build only if you intend to test custom schematic pastes and
   have confirmed it is compatible with your exact Paper build.

## Resource pack

`SoulHunter-ResourcePack-3.3.0-Updated.zip` is a client resource pack, not a plugin.
Distribute it using your host's supported resource-pack mechanism or a trusted HTTPS
download location. Configure the server resource-pack URL/hash using your host's panel
or `server.properties` as supported by the provider. Test with a client on the exact
target Minecraft version. Do not place the resource-pack ZIP in `plugins/`.

## Keep supplied structures disabled

The release notes state that all five custom schematic paths and marker maps are blank.
That is intentional: altar, arena, keeper, seal, loot and secret-room marker coordinates
have not been verified. Do not enable the uploaded schematics on the production world.
The large End base can require hundreds of chunk tickets and substantial memory.

Procedural structures are configured for newly generated chunks only; existing chunks
are not backfilled.

## Required tests before production

Follow `SERVER-INSTALL-GUIDE.md` and do not promote the plugin until the exact target
server has passed startup, command, item, crafting, structure, trial, ritual, persistence,
restart, performance, memory, chunk-ticket and resource-pack tests. Keep a backup and
review logs after each test stage.

## Host-specific final step

The exact upload/restart/resource-pack steps depend on your hosting company and panel.
Get confirmation that Java 25 and Paper 26.2 are available before uploading the JAR.
