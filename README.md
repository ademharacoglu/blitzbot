![Blitzbot: builds your Litematica schematics in Minecraft, block by block](docs/banner.png)

# Blitzbot

A client-side Fabric mod for Minecraft 26.3 that builds your `.litematic` schematics for you. It walks, bridges, places every block with the right rotation, restocks from shulker boxes, fills containers and cleans up after itself.

![Menu](docs/menu.png)

| While building | Options |
| --- | --- |
| ![Building a house](docs/building.png) | ![Options](docs/options.png) |

## What it does

- Builds from a file, or from the placement you made with the **Litematica** stick. Move the placement and Blitzbot follows.
- Paves large full layers in long runs instead of block by block.
- Places crafters, hoppers, pistons, observers, rails, stairs, signs and so on with the right rotation and settings.
- Fills hoppers, crafters, droppers and chests with the items from the schematic.
- Handles water, lava, waterlogged blocks, gravity blocks and hanging blocks.
- Works in survival: carries what it needs, restocks from shulker boxes, eats, and hits monsters that come close.
- **Platform**: lays a floor of any block under the build first.
- **Statue Mode**: helper blocks that end up shut in by the build stay there.
- **Speed**: 1 to 100 blocks a second. Above 20 the whole single player world runs faster while it builds. Servers stay at 20.
- Options for the look: themes, panel size, corner and opacity, sounds and volume.

## Install

1. Install [Fabric Loader](https://fabricmc.net/use/) for Minecraft 26.3 and [Fabric API](https://modrinth.com/mod/fabric-api).
2. Put the `blitzbot-….jar` from [Releases](../../releases) into your `mods` folder. Remove any older `blitzschnell` or `autobuilder` jar.
3. Optional: [Litematica](https://modrinth.com/mod/litematica) and MaLiLib, to place schematics with the stick.

Settings from the older versions are taken over.

## Use

| Key | Does |
| --- | --- |
| `J` | Open the menu |
| `;` (right of `L`) | Start or stop |
| `U` | Pause or continue |
| `H` | Show or hide the block outlines |

Open the menu, switch the builder on in **Options**, pick a schematic (or place one in Litematica), check **Materials**, press **Start**. All keys can be changed in Minecraft's controls.

## Servers

Many servers forbid automatic building, and you can be banned for it. Blitzbot is off on every new server until you allow it there. Ask first.

## Build it yourself

Needs Java 25.

```
./gradlew build
```

The jar is in `build/libs`. `./gradlew runClientGameTest` plays the test builds in a real game.

## License

[MIT](LICENSE)
