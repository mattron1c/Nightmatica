<p align="center"><img src="docs/images/banner.png" alt="Nightmatica: save, move and paste huge Minecraft builds"></p>

<p align="center">
  <a href="https://github.com/mattron1c/Nightmatica/releases/latest"><img src="https://img.shields.io/github/v/release/mattron1c/Nightmatica?style=for-the-badge&label=release&color=4f6bff&labelColor=0d1230" alt="Latest release"></a>
  <a href="https://github.com/mattron1c/Nightmatica/releases"><img src="https://img.shields.io/github/downloads/mattron1c/Nightmatica/total?style=for-the-badge&color=8f7dff&labelColor=0d1230" alt="Downloads"></a>
  <img src="https://img.shields.io/badge/minecraft-1.21%20to%2026.3-6fe0b0?style=for-the-badge&labelColor=0d1230" alt="Minecraft 1.21 to 26.3">
  <img src="https://img.shields.io/badge/loader-fabric-dbd0b4?style=for-the-badge&labelColor=0d1230" alt="Fabric">
  <a href="LICENSE"><img src="https://img.shields.io/github/license/mattron1c/Nightmatica?style=for-the-badge&color=4f6bff&labelColor=0d1230" alt="License"></a>
</p>

<p align="center">
  <a href="#download"><b>Download</b></a> ·
  <a href="#quick-start"><b>Quick start</b></a> ·
  <a href="#on-a-server"><b>Servers</b></a> ·
  <a href="docs/GUIDE.md"><b>Full guide</b></a> ·
  <a href="CHANGELOG.md"><b>Changelog</b></a> ·
  <a href="https://github.com/mattron1c/Nightmatica/issues"><b>Report a bug</b></a>
</p>

Nightmatica is a client-side schematic mod for Fabric. Select an area, save it, and paste it somewhere else. It is built for areas that other tools run out of memory on: hundreds of millions of blocks still end up in **one file**, and the game keeps running while it saves.

It is written from scratch. It does not contain or need Litematica or MaLiLib.

## What it does

|  |  |
|---|---|
| **Saves huge areas** | Each 16×16×16 section is packed the moment it is read. A 100-million-block test map used about 4 MB of memory. |
| **Pastes in about a second** | In singleplayer, whole chunks are written at once on all CPU cores. |
| **Replaces the area completely** | Air in the schematic clears what was there. Turn it off to choose what gets replaced. |
| **Reads and writes three formats** | `.nightmatic`, `.schem` (WorldEdit, FAWE) and `.litematic`, converted either way with one click. |
| **Ghost blocks** | Blocks that are still missing show see-through in the world, and wrong ones turn red. Go layer by layer to build by hand. |
| **Swaps blocks** | Replace one block with another in a loaded schematic, then save the result as a copy. |
| **Shows it in 3D first** | Every schematic gets a model you can turn and zoom. |
| **Keeps your Litematica files** | It imports your existing schematics, and they stay after you remove Litematica. |
| **Undo and verify** | Undo your last 5 pastes, or outline every block that differs from the schematic. |

<p align="center">
  <img src="docs/images/library.png" width="49%" alt="Library page with a 3D preview of the selected schematic">
  <img src="docs/images/placement.png" width="49%" alt="Placement page with position, rotation and paste options">
</p>

## Download

Get the jar for your Minecraft version from the **[latest release](https://github.com/mattron1c/Nightmatica/releases/latest)**. You also need [Fabric Loader](https://fabricmc.net/use/installer/) and [Fabric API](https://modrinth.com/mod/fabric-api).

| Minecraft | Jar |
|---|---|
| 1.21, 1.21.1 | [Nightmatica-V8-mc1.21-1.21.1.jar](https://github.com/mattron1c/Nightmatica/releases/download/v8/Nightmatica-V8-mc1.21-1.21.1.jar) |
| 1.21.2, 1.21.3 | [Nightmatica-V8-mc1.21.2-1.21.3.jar](https://github.com/mattron1c/Nightmatica/releases/download/v8/Nightmatica-V8-mc1.21.2-1.21.3.jar) |
| 1.21.4 | [Nightmatica-V8-mc1.21.4.jar](https://github.com/mattron1c/Nightmatica/releases/download/v8/Nightmatica-V8-mc1.21.4.jar) |
| 1.21.5 | [Nightmatica-V8-mc1.21.5.jar](https://github.com/mattron1c/Nightmatica/releases/download/v8/Nightmatica-V8-mc1.21.5.jar) |
| 1.21.6 to 1.21.8 | [Nightmatica-V8-mc1.21.6-1.21.8.jar](https://github.com/mattron1c/Nightmatica/releases/download/v8/Nightmatica-V8-mc1.21.6-1.21.8.jar) |
| 1.21.9, 1.21.10 | [Nightmatica-V8-mc1.21.9-1.21.10.jar](https://github.com/mattron1c/Nightmatica/releases/download/v8/Nightmatica-V8-mc1.21.9-1.21.10.jar) |
| 1.21.11 | [Nightmatica-V8-mc1.21.11.jar](https://github.com/mattron1c/Nightmatica/releases/download/v8/Nightmatica-V8-mc1.21.11.jar) |
| 26.1 to 26.1.2 | [Nightmatica-V8-mc26.1-26.1.2.jar](https://github.com/mattron1c/Nightmatica/releases/download/v8/Nightmatica-V8-mc26.1-26.1.2.jar) |
| 26.2 | [Nightmatica-V8-mc26.2.jar](https://github.com/mattron1c/Nightmatica/releases/download/v8/Nightmatica-V8-mc26.2.jar) |
| 26.3 | [Nightmatica-V8-mc26.3.jar](https://github.com/mattron1c/Nightmatica/releases/download/v8/Nightmatica-V8-mc26.3.jar) |

Older versions, back to V1, are on the [releases page](https://github.com/mattron1c/Nightmatica/releases).

## Quick start

1. Hold a **stick**. Left-click sets the first corner and right-click sets the second, up to 512 blocks away.
2. Press **N**, open **Save**, type a name and click **Save now**.
3. To paste, open **Library**, double-click the schematic, move it in **Placement** and click **Paste**.

Made a mistake? `/nm undo` puts the old blocks back. All commands, settings and formats are in the **[guide](docs/GUIDE.md)**.

## On a server

<p align="center"><img src="docs/images/server-banner.png" alt="NightmaticaSRV, the server half of Nightmatica"></p>

**NightmaticaSRV** is an optional plugin for servers you run. With it, the mod uploads your schematic and the server pastes it through [FastAsyncWorldEdit](https://modrinth.com/plugin/fastasyncworldedit), without sending any chat commands.

<p align="center"><img src="docs/images/how-it-works.png" alt="The mod uploads the schematic to NightmaticaSRV, which pastes it through FastAsyncWorldEdit"></p>

1. Put `NightmaticaSRV-V3.jar` in `plugins/`, next to FastAsyncWorldEdit. It is attached to the [latest release](https://github.com/mattron1c/Nightmatica/releases/latest).
2. Remove the old `FAWE-Night` jar if you have it. NightmaticaSRV replaces it.
3. Restart, join with the mod and click **Paste**.

It needs Paper 1.21.11 and Java 21. By default only operators can use it. See the **[server guide](server/README.md)** for commands, permissions and speed tips.

Without the plugin you can still paste if you are an operator: the mod then uses `/fill` and `/setblock`, which is slower.

## How fast is it?

Measured on the developer's desktop PC. Your times depend on your CPU, disk and world.

| Test | Time |
|---|---|
| Singleplayer: save 17 million blocks from chunks that are not loaded | about 1 s |
| Singleplayer: paste 17 million blocks (4 million changed) | 0.9 s, or 0.2 to 0.6 s once the chunks are loaded |
| Server: paste 33 million blocks, FAWE on 20 threads | about 1 s |
| Server: the same paste, FAWE on 1 thread | 39 s |

On a server, FAWE's `parallel-threads` setting makes the biggest difference. The [server guide](server/README.md#speed) explains how to set it.

## More pictures

<p align="center">
  <img src="docs/images/home.png" width="49%" alt="Home page">
  <img src="docs/images/viewer.png" width="49%" alt="Large 3D viewer showing an island">
  <img src="docs/images/save.png" width="49%" alt="Save page with format choices">
  <img src="docs/images/appearance.png" width="49%" alt="Appearance page with eight accent colours and glass settings">
  <img src="docs/images/tools.png" width="49%" alt="Tools page with the material list and block swap">
  <img src="docs/images/search.png" width="49%" alt="Quick search over pages, actions and schematics">
</p>

## Questions

<details>
<summary><b>Can I save a build from a server I don't own?</b></summary>
<br>

Yes, as far as your game can see it. A server only sends the chunks near you, so fly over the area until every chunk has been read. Chest contents are only included for chests you opened. Follow the server's rules, and ask before copying someone's build.
</details>

<details>
<summary><b>Does it open my Litematica files?</b></summary>
<br>

Yes. Library → Litematica lists them, and one button converts the whole folder. Your original files are not changed.
</details>

<details>
<summary><b>Which format should I use?</b></summary>
<br>

`.nightmatic` is the smallest and fastest, and has no size limit. Use `.schem` for WorldEdit or FAWE on a server without NightmaticaSRV, and `.litematic` to share with Litematica users.
</details>

<details>
<summary><b>Does it work on Forge, NeoForge or Bedrock?</b></summary>
<br>

No, only on Fabric for Java Edition.
</details>

## Building

You need JDK 21 and JDK 25.

```bash
./gradlew dist                        # the mod, all versions, into dist/
./gradlew build -Ponly=1.21.11,26.3   # only some versions
cd server && ./gradlew jar            # NightmaticaSRV, into server/build/libs/
```

One source tree serves every Minecraft version. Lines like `//#if MC >= 12106` pick code per version, and `compat/` hides most differences.

## License

[AGPL-3.0](LICENSE). You may use, change and share Nightmatica. If you publish a changed version, publish its source under the same license.

Not affiliated with Mojang, Microsoft, Litematica, WorldEdit or FastAsyncWorldEdit.
