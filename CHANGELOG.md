# Changelog

## Mod

### Nightmatica V8

*2026-12-23*

- New menu: liquid glass, bold small caps, drawn icons and an icon dock.
- Ghost blocks show what is still missing from the loaded schematic, optionally one layer at a time.
- Swap one block for another in a loaded schematic and save the result as a copy.
- Saved areas: name a selection and pick it again later.
- Quick search (Ctrl+K) for pages, actions, schematics and areas.
- The material list shows how many of each block you carry.
- Fixed: boxes disappeared on 1.21.11 and newer while ticks were frozen, and piled up in memory.
- Fixed: on 1.21 to 1.21.10 the box faces hid water behind them.

### Nightmatica V7

*2026-12-21*

- **Replace everything in the area** (Placement, on by default): air in the schematic now clears what was there. On a server this needs NightmaticaSRV V3.
- Singleplayer pasting uses all CPU cores. 17 million blocks take about 0.9 s instead of 1.4 s, and less once the chunks are loaded.
- Fixed: pasting a schematic placed completely above or below the world caused an error.
- Fixed: a paste that failed halfway could not be undone.
- Fixed: undoing right after cancelling could restore the wrong blocks.
- Fixed: undo history and verify outlines carried over into other worlds.
- Fixed: opening a server menu right after clicking a chest could save the menu's items as the chest's contents.

### Nightmatica V6

*2026-12-19*

- One mod for Minecraft 1.21 to 26.3, as ten jars. Architectury is no longer needed.
- Singleplayer saving reads region files directly on all worker threads: 17 million unloaded blocks take about 1 s instead of 5 s.
- Singleplayer pasting writes whole chunks at once.
- New cards and home tiles, smoother gradients, and a sidebar that fits low windows.

### Nightmatica V5

*2026-11-12*

- Fixed `.schem` files that FAWE rejected with "Missing position for entity minecraft:bat".
- Entities from Litematica files now land in the right place. Files converted by older versions are converted again on start-up, with a backup.
- `.litematic` files that were cut off while saving load as far as their data goes.
- Tab completion handles names with spaces and slashes.

### Nightmatica V4

*2026-11-12*

- `.schem` files store entities the way WorldEdit and FAWE expect.
- Uploading and pasting through the server plugin, then called FAWE-Night.
- Schematics saved by V1 to V3 are upgraded on first start, with a backup.

### Nightmatica V3

*2026-11-11*

- Litematica tab. Your Litematica schematics are copied, so they stay after you remove Litematica.
- 3D preview of every schematic, with a large viewer.
- More animations and effects, each with its own switch.

### Nightmatica V2

*2026-11-11*

- New menu with a sidebar, library cards, search and favorites.
- One-click conversion between `.nightmatic`, `.schem` and `.litematic`.
- Clear area, verify placement, material list and batch convert.
- Ambient particles and two original music tracks.
- Faster saving, and more settings.

### Nightmatica V1

*2026-11-11*

- First version: select, save and paste huge areas.
- `.nightmatic`, `.schem` and `.litematic` support.

## Server plugin

### NightmaticaSRV V3

*2026-12-23*

First release under the name NightmaticaSRV. It replaces FAWE-Night V2.

- Fixed: old blocks stayed wherever the schematic has air, even with "Paste air" on.
- Pastes use all of FAWE's threads. With 20 threads, 33 million blocks took about 1 s.
- Recently used schematics stay in memory, so pasting one again skips loading it.
- A paste waits at most 5 s for a lagging server, and its message says how long it waited.
- Fixed: with the boss bar off, the mod gave up on pastes longer than two minutes.
- Permissions are now `nightmatica.*`. The old `fawenight.*` ones still work.

### NightmaticaSRV V2

*2026-11-12*

Named FAWE-Night at the time, and that is the name it shows in `/plugins`.

- Repairs `.schem` files that FAWE rejects with "Missing position for entity".
- Loads `.litematic` files that were cut off while saving.

**Known problem:** old blocks stay where the schematic has air. Use NightmaticaSRV V3 instead.

### NightmaticaSRV V1

*2026-11-12*

Named FAWE-Night at the time, and that is the name it shows in `/plugins`.

- First server plugin: uploads from the mod, server-side pasting, `.nightmatic` and `.litematic` in FAWE.

**Known problem:** old blocks stay where the schematic has air. Use NightmaticaSRV V3 instead.
