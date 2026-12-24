# Nightmatica guide

Everything the mod can do, in detail. New here? Start with the [README](../README.md).

## Quick start

1. Hold a **stick**, the wand, which you can change in Settings.
   - **Left-click** sets **pos1** and **right-click** sets **pos2**.
   - Both work at any distance up to 512 blocks along your crosshair.
   - The box shows its X / Y / Z side lengths on its edges.
2. Press **N** to open the menu, go to **Save**, type a name and click **☾ Save**.
3. Files go to `.minecraft/nightmatica/`.
4. To paste:
   - Open **Library**, double-click a file and adjust it in **Placement**.
   - Click **☾ Paste**.

## The menu

Press **N**. The dock of icons on the left holds the pages; hover over an icon for its name. The first group is Home, Selection, Save, Library, Placement, Jobs and Tools, the second Appearance, Audio and Settings. **Ctrl+K** or the magnifier searches pages, actions, schematics and saved areas.

- **Header:** the page title, a search box on the Library page, quick search, music and ✕ to close.
- **Library:**
  - Schematics show as cards, with a preview or format icon and a footer showing the name and size. You can switch to a list view.
  - Filter chips: All, ★ Favorites, Nightmatic, Schem, Litematic.
  - Source: Nightmatica, Litematica or WorldEdit folder. Sort: newest, name or size.
  - **Hover a card** to get one-click **⇄ .schem / ⇄ .litematic** buttons. On a .schem or .litematic file you get the other two formats instead.
  - **Click** a card to open the details drawer: Load, Load here, convert to one format or both, Rename, Star, Folder, Delete.
  - **Double-click** a card to load it. **Right-click** it for the full context menu.
- **Tools:**
  - **Clear area:** fills the selection with air. It can be undone.
  - **Verify placement:** outlines every block that differs from the schematic: red is missing, orange is wrong, blue is extra.
  - **Material list:** counts the blocks, shows how many you carry, and can copy the list to your clipboard. Click a block to swap it for another one. The file does not change until you click **Save a copy**, which writes a new file.
  - **Batch convert:** converts a whole folder.
  - Folder shortcuts.
- **Appearance:** eight accent colours, glass settings (light bending, how dark the world gets, detail), animations on/off and speed, ambient particles on/off and count (10–250), click sounds, and world overlay options.
- **Audio:** two original ambient tracks, *Moonlit* and *Drift*, generated for this mod. They fade in while the menu is open and fade out when it closes. You can set the volume, pick a track (or alternate between them) and pause or play. The music button in the header pauses it or skips to the next track.
- Messages show as toasts inside the menu, because chat is hidden while a screen is open.
- A soft chime plays when a long job finishes. You can turn it off in Settings.
- **Shortcuts:**
  - **Ctrl+K**: quick search
  - **Ctrl+F**: Library search
  - **Tab / Shift+Tab**: next or previous page
  - **Backspace**: go back
  - **Esc**: closes dialogs first, then the menu

## Ghost blocks, layers and saved areas

- **Ghost blocks** (Placement): blocks of the loaded schematic that are still missing show see-through within 4 to 32 blocks of you. A block of the wrong kind turns red. The facing of a block is not checked.
- **Layers:** show everything, one layer, or everything up to a layer. Bind *layer up* and *layer down* in Controls to build floor by floor.
- **Saved areas** (Selection): name the current selection and pick it again later. They are kept per world or server in `.minecraft/nightmatica/areas.json`.

## Litematica tab, 3D preview and effects

- **Litematica tab:** appears in the dock once Litematica has been installed, and stays after you remove Litematica.
  - Nightmatica copies Litematica's schematics into `.minecraft/nightmatica/.litematica/` in the background, so they survive removing Litematica or its folder. Copies that are the only ones left are marked **KEPT**.
  - The tab has one-click **All → .schem** and **All → .nightmatic** buttons, plus per-card convert.
  - Copying can be turned off, or run on demand, in Settings.
- **3D preview:** selecting a schematic shows a spinning 3D voxel model in the side panel. Drag to rotate, scroll to zoom, and press ⤢ (or right-click → View in 3D) for a large viewer.
  - Files over 48 MB get a "Build 3D preview" button instead of building automatically.
- **More effects:** twinkling starfield, constellation lines, cursor trail, click sparkles with ripples, card shimmer, button ripples, and icon bounce. Each effect can be switched off in Appearance.

## Why it handles huge areas

| Problem with Litematica-style saving | What Nightmatica does |
|---|---|
| The whole area is held as one huge object in memory | Each 16³ chunk section is packed with its own palette the moment it is read. A section that is all one block (air, stone, water) costs about 4 bytes. A 100-million-block test map uses **about 4 MB** of memory. |
| Saving freezes the game, then runs out of memory | Saving runs as a **job** inside a per-tick time budget (10 ms by default, adjustable), so the game keeps running. Packing and compression run on worker threads. |
| File writing builds the whole file in memory first | `.schem` and `.litematic` are streamed to disk in two passes: measure, then write. Gzip runs in parallel blocks but still produces one standard gzip stream. |
| Splitting a big area means many files | Large areas are split into jobs internally but still produce **one file**. |

Measured with the built-in offline test (`gradlew formatTest`) on a 512×384×512 map of 100,663,296 blocks:

| Format | Write | Read | File |
|---|---|---|---|
| `.nightmatic` | ~25–85 ms | ~20–45 ms | 574 KB |
| `.schem` | ~2–7 s | ~0.5–1.6 s | 1.4 MB |
| `.litematic` | ~0.7–2.4 s | ~0.5–1.3 s | 1.4 MB |

These are timings for the file format only. On a real server, most of the time goes to waiting for chunks to load.

## What gets saved

- **Every block state exactly.** Waterlogged stairs, slabs, fences, leaves and so on keep `waterlogged=true`. Pasting uses no-update placement, so water does not flow out of them and nothing pops off.
- **Block entities**, toggled with *Block entities*: chests, barrels, shulkers, signs, banners, spawners, beds, heads, lecterns and others.
- **Decorative entities**, toggled with *Decorative entities*: item frames with their items, glow frames, paintings, armor stands, minecarts, boats and display entities. Mobs, players, dropped items and projectiles are skipped.

### Singleplayer vs servers

- **Singleplayer:** Nightmatica reads the integrated server's world directly.
  - Chest contents are always complete.
  - Chunks that are not loaded are read straight from the world folder, without loading them.
- **Servers:** Minecraft only sends the client the chunks near you, and it never sends chest contents unless you open the chest. So:
  - Nightmatica reads loaded chunks as you move around.
  - The save stays open until every chunk has been seen. Fly over the area, or turn on **Auto-Tour (OP)**, which `/tp`s you from one unloaded part to the next and back at the end.
  - **Save now** writes the file immediately. Chunks that were never loaded become air, and the file records that it is incomplete.
  - **Container Memory** remembers the items of every chest, barrel or shulker you open on that server and puts them into saves. You can wipe it in Settings.
  - If you disconnect during a server capture, everything captured so far is still written.

## Formats

| Format | Use it for |
|---|---|
| `.schem` (Sponge v3) | **FastAsyncWorldEdit / WorldEdit.** Upload it to your server's `plugins/FastAsyncWorldEdit/schematics/`, run `//schem load <name>`, then run `//paste` (corner at you) or `//paste -o` (exact original position). It also reads Sponge v1, v2 and v3. |
| `.nightmatic` | Nightmatica's own format and the default. Smallest and fastest, with no size limit. It stores a preview image, the author, the original position and the dimension. **FAWE and Litematica cannot read it.** Convert it, or tick `.schem` as well when saving. |
| `.litematic` | Litematica, version 7. Reads files with multiple regions and merges them into one. |

You can tick any combination of formats in **Save**. Every format converts to every other: use the **→ .ext** buttons in the Library, or `/nm convert`.

**Importing Litematica files:** Library → **Litematica** shows your `.minecraft/schematics/` folder. **Convert all to .nightmatic** converts the whole folder, including subfolders, into `.minecraft/nightmatica/litematica/`. The originals are not touched.

Size limits: `.schem` and `.litematic` can hold at most about 2 billion blocks (Java array limits). `.nightmatic` has no such limit.

## Pasting

Load a file from the Library. Choose **Load** to place it at its saved position, or **Load here** to place it at your feet. The Placement tab then gives you:

- corner X/Y/Z fields, nudge buttons (1/8/16/64), **To me** and **Original**
- rotate 90°/180° and mirror X/Z
- **Replace everything in the area** (on by default): air in the schematic clears what was there. Turn it off to show Paste air, Fluids (All / Sources only / None) and Replace (Everything / Only air / Only blocks)
- Skip blocks already correct, Block entities, Entities
- **↶ Undo**, which keeps the last 5 pastes

Paste modes (**Auto** picks one for you):

| Mode | When | How |
|---|---|---|
| Server | The server runs NightmaticaSRV and you may use it | Uploads the schematic and the server pastes it through FAWE. |
| Direct | Singleplayer | Writes blocks straight into the world on the server thread. Very fast. |
| Commands | Server with **OP** | Compresses blocks into `/fill … strict` boxes and sends them at *Commands / tick* (default 15, i.e. 300 per second). Uses `/setblock` with NBT for chests and similar blocks, and `/summon` for entities. |
| Cmd + WorldEdit | Server with **OP** and WorldEdit/FAWE detected | Same as Commands, but very large uniform boxes go through `//pos1 //pos2 //set`, which avoids vanilla's 32,768-block `/fill` limit. |

Notes for servers:
- Pasting on a server needs **OP**, or permission for `/fill`, `/setblock` and `/summon`.
- It only places blocks in **loaded chunks**. *Paste Auto-Tour* teleports you to the parts that are not loaded.
- **Hide paste chat spam** hides the "Successfully filled" messages while a paste runs.
- If the server lags or kicks you, lower *Commands / tick*. Vanilla never spam-kicks ops.
- For the fastest server paste of a huge map, save as `.schem` and use FAWE directly with `//schem load` and `//paste -o`.

## Commands

`/nightmatica` and the short form `/nm` take the same arguments.

| Command | What it does |
|---|---|
| `/nm` or `/nm menu` | Open the menu |
| `/nm pos1` and `/nm pos2` | Set the corner to your feet. Add `look` to use the crosshair block, or `x y z` for exact coordinates. |
| `/nm hpos1` and `/nm hpos2` | Set the corner to the crosshair block |
| `/nm sel info\|clear\|fullheight\|chunks` | Show the selection, clear it, stretch it to full world height, or snap it to chunk borders |
| `/nm sel expand\|contract\|shift <dir> <n>` | Grow, shrink or move the selection |
| `/nm save [name] [format]` | Save the selection |
| `/nm finish` | Same as **Save now** |
| `/nm load <file> [here\|original]` | Load a schematic |
| `/nm unload` | Unload the current schematic |
| `/nm place here\|original\|move …` | Move the placement |
| `/nm rotate` | Rotate the placement |
| `/nm mirror` | Mirror the placement |
| `/nm paste [direct\|commands\|worldedit]` | Paste |
| `/nm undo` | Undo the last paste |
| `/nm ghost` | Ghost blocks on or off |
| `/nm layer <number>\|all\|up\|down` | Which layer the ghost blocks show |
| `/nm area save\|load\|delete <name>` | Saved areas |
| `/nm cancel` | Cancel running jobs |
| `/nm jobs` | List jobs |
| `/nm list` | List files |
| `/nm convert <file> <format>` | Convert one file |
| `/nm import litematica [format]` | Convert your whole Litematica folder |
| `/nm folder` | Open the schematics folder |
| `/nm memory [clear]` | Show or clear Container Memory |
| `/nm status` | Show status |

## Keybinds

To change keybinds, go to Options → Controls → **Nightmatica**.

| Key | Action |
|---|---|
| **N** | Open the menu |
| (unbound by default) | Set pos1 (crosshair) |
| (unbound by default) | Set pos2 (crosshair) |
| (unbound by default) | Save selection |
| (unbound by default) | Paste placement |
| (unbound by default) | Undo |
| (unbound by default) | Move placement to me |
| (unbound by default) | Toggle boxes |
| (unbound by default) | Toggle ghost blocks |
| (unbound by default) | Ghost blocks: layer up / layer down |

## Settings worth knowing

You can change these in the menu or in `config/nightmatica.json`.

- **Time per tick:** how much of each game tick jobs may use. Lower values keep the game smoother on weak PCs; higher values finish jobs faster.
- **Worker threads:** 0 means automatic (CPU cores minus 1, at most 6).
- **Compression:** Fast, Balanced or Small.
- **Write formats in parallel** (on by default): when you save to several formats at once, each one is written on its own thread.
- **Load at original position**: when on, double-click or Load places a schematic where it was saved. When off, it goes at your feet.
- **Confirm before deleting**, **Notify when jobs finish**, **Remember last page**.
- **Wand item and range**, label size, box faces and HUD.

Speed on a 100,663,296-block test area (offline `formatTest`):

| Format | Write | Read |
|---|---|---|
| .nightmatic | 25 ms | 15 ms |
| .schem | 178 ms | 547 ms |
| .litematic | 449 ms | 407 ms |

- `.schem` and `.litematic` have a limit of about 2.1 billion blocks. For bigger areas only `.nightmatic` is written, and you get a warning.
- If a save is cancelled or fails, no half-written `.part` file is left behind.
