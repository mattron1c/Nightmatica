<p align="center"><img src="../docs/images/server-banner.png" alt="NightmaticaSRV"></p>

# NightmaticaSRV

The server half of [Nightmatica](../README.md). It lets players upload schematics from the mod and paste them through FastAsyncWorldEdit (FAWE).

| Needs | Version |
|---|---|
| Paper | 1.21.11 |
| Java | 21 |
| FastAsyncWorldEdit | tested with 2.15.4 |

## Install

1. Download `NightmaticaSRV-V3.jar` from the [latest release](https://github.com/mattron1c/Nightmatica/releases/latest).
2. Put it in `plugins/`, next to FAWE.
3. Delete any `FAWE-Night` jar. That was this plugin's name in V1 and V2. Copy your settings to `plugins/NightmaticaSRV/config.yml` if you changed any.
4. Restart the server.

## What you get

- **Uploads from the mod.** Files arrive in small pieces, are checked by size and CRC32, and go to FAWE's `schematics/uploads/` folder. A file the server already has is not sent again.
- **Pasting without chat commands.** Pastes run in the background with a progress bar. `//undo` and `/fn undo` revert them.
- **Two more formats in FAWE.** `//schem load` and `//schem save` accept `.nightmatic` and `.litematic`.
- **Repairs.** `.schem` files that FAWE rejects with "Missing position for entity" load, and so do `.litematic` files that were cut off while saving.
- **An optimizer** for the chunk send distance. It lowers the distance while the server lags and leaves players in combat alone. Set `optimizer.enabled: false` to turn it off.

## Commands

`/fn` is short for `/nightmaticasrv`.

| Command | What it does |
|---|---|
| `/fn list [page] [filter]` | List schematics, newest first. Click one to paste it. |
| `/fn info <file>` | Size, blocks and entities |
| `/fn load <file>` | Load into your FAWE clipboard |
| `/fn paste <file> [-a] [-e] [-b] [-o] [-r n] [-mx\|-mz]` | Paste at your feet: with air, entities, biomes, at its original spot, quarter turns, mirrored |
| `/fn preview <file>` | Show the outline of where it would go |
| `/fn convert <file> <schem\|nightmatic\|litematic>` | Convert a file |
| `/fn undo` | Undo your last paste |
| `/fn uploads` | List uploaded files |
| `/fn purge <days>` | Delete uploads older than this (admin) |
| `/fn stats`, `/fn optimize on\|off`, `/fn upgrade`, `/fn reload` | Admin |

> [!IMPORTANT]
> With `/fn paste`, add `-a` to clear old blocks where the schematic has air.

## Permissions

All of them are for operators by default.

| Permission | Allows |
|---|---|
| `nightmatica.use` | List, info, load, preview, convert |
| `nightmatica.upload` | Upload from the mod |
| `nightmatica.paste` | Paste and undo |
| `nightmatica.admin` | Everything, with no block limit |

Players without `nightmatica.admin` keep FAWE's normal limits. The old `fawenight.*` permissions still work.

## Speed

Pasting uses as many threads as FAWE is allowed to use. Open `plugins/FastAsyncWorldEdit/config.yml` and look for:

```yaml
queue:
  parallel-threads: 1
```

Set it to the number of CPU cores your server has, then restart. If your plan has one core, leave it at 1.

On the developer's PC, one 33-million-block paste took 39 s with 1 thread and about 1 s with 20.

## Building

```bash
./gradlew jar      # into build/libs/
```
