<p align="center">
  <img src="artwork/listing/resource-logo.png" alt="ReSource Logo" width="160">
</p>

<h1 align="center">ReSource</h1>

<p align="center">
  <strong>Automatic ore &amp; material unification, centralized worldgen control, smart recipe deduplication, EMI/JEI integration, and safe world migration for Minecraft &amp; NeoForge.</strong>
</p>

<p align="center">
  <img src="https://img.shields.io/badge/Minecraft-26.1.2-2e7d32?style=flat-square" alt="Minecraft 26.1.2">
  <img src="https://img.shields.io/badge/NeoForge-26.1.2.130%2B-c65d21?style=flat-square" alt="NeoForge 26.1.2.130+">
  <img src="https://img.shields.io/badge/Java-25-3b82f6?style=flat-square" alt="Java 25">
  <img src="https://img.shields.io/badge/License-LGPL--3.0-475569?style=flat-square" alt="LGPL-3.0-only">
</p>

**ReSource is an ore, material &amp; worldgen unification mod for Minecraft, developed for [LatroX's Xtreme – Tech ReForging](https://www.curseforge.com/minecraft/modpacks/latroxs-xtreme-tech-reforging)** alongside its sister mod **[ReMatter](https://www.curseforge.com/minecraft/mc-mods/rematter)**. It also runs completely standalone in any modpack—drop it into `mods/` and it works right out of the box, with optional full pack configuration.

![ReSource material examples across metals, alloys, and minerals](artwork/listing/screenshots/material-showcase.jpg)
*Examples only — browse all 215 material families (1,000+ items &amp; blocks) in the **[Material Catalog](https://github.com/LatroX-dev/ReSource/wiki/Material-Catalog)**.*

## What ReSource does

- **Automatic multi-mod unification.** Only materials supplied by two or more mods are unified by default—unique single-mod ores keep their native blocks and drops unless enabled in config. ReSource adds zero stray ores on its own.
- **Centralized ore &amp; worldgen control.** Adjust ore spawn rates, Y-ranges, and dimensions across all installed mods from one live-reloadable config (`config/resourceunified/worldgen.json`), and check real chunks with `/resourceunified scan-ores`.
- **Clean recipes &amp; deduplication.** Unifies crafting, smelting, villager trades, anvil repairs, and 17 machine mod families while automatically removing duplicate recipes without breaking questbooks or guidebooks.
- **Built-in EMI &amp; JEI support.** Hides unused and duplicate items, keeps `@mod` search working, cleans up recipe lists, and adds interactive live **Ore Generation** graphs.
- **Safe, reversible world migration.** Keeps saved ores, chests, backpacks, drawers, machines, and digital storage intact across mod changes—with automatic backups, a live progress screen, and a clean removal option. *Note: on large or older worlds, the one-time migration can take a few minutes—keep the game open until it finishes.*
- **In-game Config &amp; Modpack API.** Adjust core toggles from **Mods → ReSource → Config**, or customize materials and recipes via config files or `ReSourceApi`.

![ReSource in-game ores across Stone, Deepslate, Nether, and End with Jade harvest tier info](artwork/listing/screenshots/ores-showcase-ingame.jpg)

## Built-in compatibility

| Area | Supported Mods |
| --- | --- |
| **Machine Recipes (17 families)** | Vanilla, [Mekanism](https://www.curseforge.com/minecraft/mc-mods/mekanism) ([Version Locked](https://www.curseforge.com/minecraft/mc-mods/mekanism-version-locked)), [Mekanism: More Machine](https://www.curseforge.com/minecraft/mc-mods/mekanism-more-machine), [Energized Power](https://www.curseforge.com/minecraft/mc-mods/energized-power), [Ender IO](https://www.curseforge.com/minecraft/mc-mods/ender-io), [Oritech](https://www.curseforge.com/minecraft/mc-mods/oritech), [FTB Industrial Contraptions](https://www.curseforge.com/minecraft/mc-mods/ftb-industrial-contraptions-forge), [Occultism](https://www.curseforge.com/minecraft/mc-mods/occultism), [Infinity Nexus](https://www.curseforge.com/minecraft/mc-mods/infinity-nexus-mod), [Integrated Dynamics](https://www.curseforge.com/minecraft/mc-mods/integrated-dynamics), [Create](https://www.curseforge.com/minecraft/mc-mods/create), [Applied Energistics 2](https://www.curseforge.com/minecraft/mc-mods/applied-energistics-2), [Immersive Engineering](https://www.curseforge.com/minecraft/mc-mods/immersive-engineering), [Modern Industrialization](https://www.curseforge.com/minecraft/mc-mods/modern-industrialization), [Thermal Expansion](https://www.curseforge.com/minecraft/mc-mods/thermal-expansion), [Industrial Foregoing](https://www.curseforge.com/minecraft/mc-mods/industrial-foregoing), [PneumaticCraft: Repressurized](https://www.curseforge.com/minecraft/mc-mods/pneumaticcraft-repressurized), and [ReMatter](https://www.curseforge.com/minecraft/mc-mods/rematter) *(plus custom JSON/datapack `recipe_adapters`)* |
| **Storage &amp; Digital Networks** | Vanilla containers, [Iron Chests](https://www.curseforge.com/minecraft/mc-mods/iron-chests), [Sophisticated Storage](https://www.curseforge.com/minecraft/mc-mods/sophisticated-storage) / [Backpacks](https://www.curseforge.com/minecraft/mc-mods/sophisticated-backpacks) / [In Motion](https://www.curseforge.com/minecraft/mc-mods/sophisticated-storage-in-motion), [Functional Storage](https://www.curseforge.com/minecraft/mc-mods/functional-storage), [Storage Drawers](https://www.curseforge.com/minecraft/mc-mods/storage-drawers), [Applied Energistics 2](https://www.curseforge.com/minecraft/mc-mods/applied-energistics-2) (+ [ExtendedAE](https://www.curseforge.com/minecraft/mc-mods/extendedae)), [Refined Storage](https://www.curseforge.com/minecraft/mc-mods/refined-storage), [Mekanism](https://www.curseforge.com/minecraft/mc-mods/mekanism) (QIO, Bins, Personal Storage, Entangloporters), and [EnderDrives](https://www.curseforge.com/minecraft/mc-mods/enderdrives) |
| **Recipe Viewers &amp; HUD** | [EMI](https://www.curseforge.com/minecraft/mc-mods/emi) / [PF-EMI](https://www.curseforge.com/minecraft/mc-mods/pf-emi) / [SEMI](https://www.curseforge.com/minecraft/mc-mods/semi-seasonal-emi), [Just Enough Items (JEI)](https://www.curseforge.com/minecraft/mc-mods/jei), [Jade](https://www.curseforge.com/minecraft/mc-mods/jade), and [JAMD](https://www.curseforge.com/minecraft/mc-mods/jamd) |
| **Questbook &amp; Guidebook Protection** | [FTB Quests](https://www.curseforge.com/minecraft/mc-mods/ftb-quests), [Ember's Questing](https://www.curseforge.com/minecraft/mc-mods/embers-questing), [Patchouli](https://www.curseforge.com/minecraft/mc-mods/patchouli), [Modonomicon](https://www.curseforge.com/minecraft/mc-mods/modonomicon), and [GuideME](https://www.curseforge.com/minecraft/mc-mods/guideme) |

![ReSource interactive EMI Ore Generation graphs and deduplicated sidebar](artwork/listing/screenshots/emi-worldgen-ingame.jpg)

## Quick start &amp; documentation

1. **Install:** Use **Java 25**, **Minecraft 26.1.2**, and **NeoForge 26.1.2.130+**. Place the ReSource JAR in `mods/` on both client and server.
2. **Explore in-game:** Use **Mods → ReSource → Config** or run `/resourceunified status`, `/resourceunified inspect <material>`, `/resourceunified audit`, and `/resourceunified scan-ores [radius]`.
3. **Customize for your modpack:** Read the **[ReSource Wiki](https://github.com/LatroX-dev/ReSource/wiki)**, the in-repo [pack configuration reference](docs/pack-configuration.md), and the working [Independent Cobalt Example Pack](examples/independent-cobalt-pack/README.md).

### Wiki guides
- [Home &amp; Architecture Overview](https://github.com/LatroX-dev/ReSource/wiki)
- [Material Catalog](https://github.com/LatroX-dev/ReSource/wiki/Material-Catalog)
- [Configuration &amp; Pack Profile (`pack.json`)](https://github.com/LatroX-dev/ReSource/wiki/Configuration-and-Pack-Profile)
- [Central Ore &amp; Worldgen Management (`worldgen.json`)](https://github.com/LatroX-dev/ReSource/wiki/Central-Ore-and-Worldgen-Management)
- [Custom Materials &amp; Machine Recipe Adapters](https://github.com/LatroX-dev/ReSource/wiki/Custom-Materials-and-Recipe-Adapters)
- [EMI &amp; JEI Integration](https://github.com/LatroX-dev/ReSource/wiki/EMI-and-JEI-Integration)
- [World Migration &amp; Storage Protection](https://github.com/LatroX-dev/ReSource/wiki/World-Migration-and-Storage-Protection)
- [Commands, Diagnostics &amp; Troubleshooting](https://github.com/LatroX-dev/ReSource/wiki/Commands-Diagnostics-and-Troubleshooting)
- [Developer API (`ReSourceApi`) &amp; Tags](https://github.com/LatroX-dev/ReSource/wiki/Developer-API)

## Build from source

Requires **JDK 25** and the included Gradle wrapper (`./gradlew build` runs the JUnit 5 test suite and builds a reproducible JAR in `build/libs/`):

```sh
./gradlew build
```

Use `./gradlew runClient` or `./gradlew runServer` for development, and `./gradlew runData` to regenerate data assets.

## Support &amp; license

- [Report a bug or request a feature](https://github.com/LatroX-dev/ReSource/issues)
- [Changelog](CHANGELOG.md)
- Code, data, and documentation use [LGPL-3.0-only](COPYING.LESSER). Textures, models, sounds, and artwork are covered by [LICENSE-ASSETS.md](LICENSE-ASSETS.md).

I build ReSource from my own ideas and development experience, with AI as one of the tools I use along the way. I want the mod to be dependable and genuinely useful in real modpacks, and your feedback helps me decide what to improve next.

— LatroX
