# Changelog

## 0.9.3

- Added a responsive single-player progress screen (`WorldUpdateProgressScreen`) during automatic in-place world migration (`auto_on_open`) and live progress bars, percentages, stages, and file/region/chunk counters in both automatic and manual world import screens, with a clear notice that one-time migration on large worlds can take several minutes.
- Added periodic `INFO` migration progress logging across client and dedicated servers (on stage transitions and every 3 seconds) using timeless world-focused status messages without versioned profile suffixes.
- Massively accelerated large-world migration (17.5× faster on a 38,405-chunk test save: `201.0 s → 11.5 s`, and 356× fewer provenance files: `13,170 → 37` — eliminating the primary Windows NTFS/Defender bottleneck):
  - Disabled per-chunk synchronous `dsync` flushes on temporary `prepared/` `RegionFile` writes (keeping full verification and atomic installation guarantees).
  - Bundled chunk provenance ledgers per `.mca` region (`.resourceunified-origins/<region>.nbt`, schema v2) with full backwards-compatible reading and cleanup of legacy per-chunk provenance directories, and batched parent-directory syncs per unique directory.
  - Parallelized `.mca` region conversion, neighbor relighting, backup/staging copies, manifest hashing, and tree syncs across a bounded worker pool, combined streaming copy+SHA-256 hashing during snapshot/install, cached reusable `MaterialOrigins.CapturePlan`, and added lazy palette pre-scans in `MaterialNbt` and `WorldFiles`.
- Added optional `"profile_aliases"` in `config/resourceunified/direct-import/profile.json` so modpacks can switch `"profile"` to a timeless identifier while keeping saves previously migrated under versioned profile IDs compatible and upgradable.
- Consolidated ReSource's upgraded material artwork directly into the mod JAR (emissive glow layers and animations for Uranium, Lumium, Charged Hexsteel, Charged Ender, and Quantum Alloy, plus cohesive material palettes across ores, ingots, blocks, and processing forms), redesigned all 21 raw ore item icons (`aluminum`, `boron`, `chromium`, `cinnabar`, `desh`, `iesnium`, `infinity`, `iridium`, `lead`, `naquadah`, `nickel`, `novite`, `osmium`, `platinum`, `plutonium`, `silicon`, `silver`, `tin`, `titanium`, `uranium`, `zinc`) in ReSource's clean cel-shaded ore-in-rock style, and unified 472 additional item icons — 233 ore-processing forms (`ore_chunk`, `crushed_ore`, `washed_ore`, `concentrate`, `clump`, `processing_clump`, `small_processing_clump`, `arcane_cluster`, `dirty_dust`, `shard`, `crystal`, `processing_gem` + synced emissive glow layers), 113 dusts (`dust`, `small_dust`, `tiny_dust`), 59 single faceted nuggets, 22 seamless 3D coiled wires, 15 gem cut variants (emerald step-cut & hex crystal-cut), 11 enriched infusion wafers, 6 machined external-hex screws, 6 nuclear/energy/small pellets, 4 fragments, glossy black `silicon` orb, `bio_fuel`, and `rubber` — with strict binary alpha (`0`/`255`) across all 702 item textures.

## 0.9.2

- Added opt-in `"auto_match_mode": "providers"` in `config/resourceunified/direct-import/profile.json` so modpacks can automatically migrate existing worlds from any earlier pack version carrying the retiring provider mods (even with grown `DataPacks`, customized `serverconfig/`, or extra player mods) while keeping byte-verified backups, rollback safety, and idempotency.
- Fixed `MaterialNbt` so non-item recipe references (`recipeId` and `RecipesUsed`) referencing retired providers do not block world migration.

## 0.9.1

- Added native `ReMatter` machine recipe compatibility and refined standalone pack integration behavior.

## 0.9.0

- Added optional centralized ore & worldgen management (`config/resourceunified/worldgen.json`, schema v1) supporting material (`"tin"`), exact block, tag (`"#c:ores/uranium"`), mod (`"@mekanism"`) and wildcard (`"*"`) rules with `enabled`, `count_multiplier`, `min_y`/`max_y`, `dimensions` and `exclude_dimensions`, plus opt-in `"unify_single_provider_ores"` in `pack.json` (still respecting `protected_mods`, vanilla and `#resourceunified:preserve_native_ores`).
- Added a built-in live ore distribution scanner (`/resourceunified scan-ores [radius_chunks]`) measuring real chunk ore counts, blocks/chunk, min/max/peak Y and per-mod totals, exporting `logs/resourceunified-ore-scan-<dim>.json` and `.csv`.
- Added a public stable Java API (`dev.latrox.resourceunified.api.ReSourceApi`) for mods and scripts, Villager & Wandering Trader offer normalization (`VillagerMaterialTrades`, preserving custom components, uses, prices, demand and XP flags), recovery tooltips on `Preserved Material` and stored migration parcels, broader material recovery across nuggets, dusts, gems and plain storage blocks alongside ingots and raw materials, and extended storage protection and offline migration to Sophisticated Storage/Core/Backpacks/In-Motion (chests, barrels, limited barrels, shulker boxes, tanks, decoration tables, placed backpacks, picked-up/taped `item_contents_storage`, Ender-linked `linked_storage_groups`, `moving_storage_data`, `backpack_storage`, `settings_templates`, `backpack_templates`, `mounted_storage`, Mob Catcher captured entities, remembered memory filters, installed upgrades, render caches, and decorative barrel/paintbrush block materials & remaining parts), Functional Storage (wooden/framed drawers, compacting drawers, armory cabinets, picked-up drawers, Ender Drawers saved data), Storage Drawers (standard/compacting/taped/detached/framed drawers, trims, controllers, and framing tables), Mekanism (locked bins `lock_type`/`mekanism:lock`, Personal Storage `personal_storage/*.dat`, Entangloporter `frequency/inventory/*`, Logistical Transporters, Robit entities, Digital Miner overflow & replace targets, Portable QIO Dashboards, Cardboard Boxes, Configuration Cards, and overflow/filter/formula/target components), Refined Storage (`configuration_card_state`, Crafting/Pattern Grid matrices & inputs/outputs, External Storage tracked resources, and Autocrafter in-flight tasks), and Applied Energistics 2 / ExtendedAE / AE2ImportExportCard (`facade_item`, `cable_bus` block-state facades, Molecular Assembler `myPlan`, `exported_upgrades`, ExtendedAE Assembler Matrix/Buffer/Caner/Crystal Assembler/ME Packing Tape packages, and Import/Export Card filter configs).
- Added full standalone JEI 26.1.2 parity (`ReSourceJeiPlugin`): dynamic live `Ore Generation` recipe category synced from server placements (hidden when externally managed), localized search aliases for replaced supplier items, and dynamic ingredient visibility sync.
- Added a native NeoForge scrollable in-game configuration screen (`IConfigScreenFactory` / `ReSourceConfigScreen`) using vanilla `HeaderAndFooterLayout` + `ScrollableLayout` widgets that merges edits non-destructively into `config/resourceunified/pack.json` and locks server-authoritative toggles during remote multiplayer.
- Expanded built-in machine recipe output adapters across Vanilla, Mekanism, More Machines for Mekanism, Energized Power, Ender IO, Oritech, FTB Industrial Contraptions, Occultism, Infinity Nexus, Integrated Dynamics, Create, Applied Energistics 2, Immersive Engineering, Modern Industrialization, Thermal/CoFH, Industrial Foregoing and PneumaticCraft (with built-in exact-item input expansion across all of those serializers except Modern Industrialization). Added `ingredient_paths` and `counted_ingredient_paths` to custom `recipe_adapters`, plus datapack-loaded adapters under `data/<namespace>/resourceunified/recipe_adapters/*.json`.
- Changed partial `pack.json` selections to merge cleanly with automatic unification by default (`unification_mode`: `"auto_with_overrides"` vs `"explicit_only"`), added `/resourceunified audit` (writing `logs/resourceunified-audit.json` with detected families and unhandled material serializers), and added a read-only pre-check to skip copying unaffected recipe JSONs on reload.
- Added automatic recipe deduplication for functionally identical vanilla and supported machine recipes on unified materials (preserving distinct multi-input ratios, ordered machine slots, non-item `tag_empty` conditions, and genuine vanilla recipes), plus subset-redundancy cleanup, top-level `protected_recipes` in `pack.json`, and automatic protection for recipe IDs referenced by questbooks and guidebooks (Embers Questing, FTB Quests, Patchouli, Modonomicon, GuideME / AE2 Guide; `defaults.deduplicate_recipes`, enabled by default).
- Added full standalone EMI integration driven by server-synced replacements (`emi.hide_replaced_items`, `emi.canonicalize_slots`, `emi.search_aliases`, `emi.worldgen_pages`): duplicate item hiding, display-only recipe slot and BoM tree projection, `@mod` and `@/regex/` provider attribution, localized replaced-item search aliases, EMI tag-page deduplication, loot/worldgen output index redirection, and dynamic EMI ore-generation pages built from live server placements.
- Added survival/adventure player inventory normalization (`inventory` gameplay use, including offhand, bypassing creative and spectator players), generic anvil repair compatibility (client & server synced, respecting vanilla's 40-level cap), a `#resourceunified:preserve_native_materials` item opt-out tag, and a generic JAMD missing-provider target guard.
- Removed hardcoded third-party mod exceptions from default protection (`protected_mods` now defaults to `[]`, protecting only `minecraft` unless configured in `pack.json`) and removed the partial German translation so localization ships clean English (`en_us`) only.
- Fixed gem-grade cinnabar ore smelting/blasting outputs, multi-dimension `worldgen.json` rule merging, client-only EMI toggles and Config GUI multiplayer sync compatibility, server-stopped static state isolation, synchronous EMI/JEI datapack availability sync, Refined Storage tolerance for unrelated removed mods, symlinked `saves/` parent directories during migration transactions, sealed parcel count scaling across digital/bulk storage, inline slot key preservation on reverse migration, and `OreHammer` unbreakable crafting remainders.
- Fixed automatic pickup, inventory and loot conversions to honour `defaults.allowed_stack_components` (preserving custom names and lore), aligned ore and storage-block harvest tiers with their originating providers (`osmium`, `fluorite`, `nickel` and `salt_ore`/`raw_salt_block` → Stone; `silver` and `platinum` → Iron; `naquadah` → Netherite via `#neoforge:needs_netherite_tool`), cleaned semi-transparent edge-alpha halos across 680 item textures to binary alpha (`0`/`255`) for solid 3D dropped-item edges, added an optional-target mixin plugin (`require = 0`) with zero missing-class warnings, opened the NeoForge dependency range to `[26.1.2.130,)`, enabled reproducible JAR builds with a custom mod icon and manifest metadata, completed `neoforge.mods.toml` (including optional `jei`), and added 95 JUnit 5 unit tests to `./gradlew build`.

## 0.8.18

- This release pairs the 0.8.17 standalone implementation with updated pack integrations for ore generation and silver processing.

## 0.8.17

- Machine slots and queued Ender IO item outputs retain recognised ingots and raw materials when their supplier is removed.
- Applied Energistics 2 cells, Refined Storage item disks and storage blocks, Mekanism QIO drives, and EnderDrives item disks retain stored quantities across supplier changes. Compatible stacks combine. Supplier-specific components are saved for recovery when the supplier returns.

## 0.8.16

- Player inventories, equipment and ender chests now retain recognised ingots and raw materials across supplier changes. The same protection applies to stacks inside carried shulker boxes and bundles.
- Player saves now use the same portable item representation as chests. The world removal command also restores items in offline players' primary and backup saves.

## 0.8.15

- Chests retain recognised ingots and raw materials when their supplier is removed. Ordinary stacks with a compatible equivalent remain usable. Stacks with supplier-specific data retain their identity and quantity for recovery when the supplier returns.
- ReSource writes portable material stacks when supported chests are saved. If ReSource itself is later removed, Minecraft can read a supplier item or a labelled vanilla item holding the material. The world removal command also processes unopened chests.

## 0.8.14

- When a mod is removed, existing terrain keeps recognised ore blocks at their saved positions. Compatible ores use the matching ReSource block and host rock. Ores with no matching block or with unique state or block entity data are held in place and can be restored by reinstalling their supplier.

## 0.8.13

- Managed packs can name the source items that a manual world conversion should merge. For those items and their block forms, conversion follows the same mappings as an automatic save upgrade.

## 0.8.12

- In managed packs, manual world conversions now use the same verified item, block and component choices as automatic world upgrades. This preserves supplier-specific processing grades when several metals share an item ID.

## 0.8.11

- World migration restores a saved part to its sole remaining supplier when the pack explicitly selects that supplier, including parts made from shared metals.

## 0.8.10

- Materials supplied by a single originating mod keep their native ore, raw items and compatible processing results. Machine parts generated for that material no longer make it a shared resource.
- Pack updates can restore saved ReSource stacks and blocks to their original supplier while keeping shared materials unified. Supported existing saves are backed up on their first normal open.

## 0.8.9

- Pack authors can enable automatic conversion for a recognised save on its first normal open after a pack update. The world stays in its existing folder. ReSource verifies its backup before replacing world data.
- The same procedure runs on a dedicated server when it starts the selected world. A fresh world takes the ordinary creation path.

## 0.8.8

- Pack authors can enable **Import world** for a verified source profile. Single-player and dedicated servers convert a separate copy before the first load and keep a backup. Retired providers can already be absent.
- Packs choose which material providers to retire. Existing JAOPCA storage blocks and their saved contents retain their identities in packs that keep JAOPCA.

## 0.8.7

- Added a world migration path for material providers. The migration captures the world's active ore placement and material processing rules and records which JARs can be removed.
- Extended material mapping to single-supplier forms owned by a departing provider. The in-game result now lists the providers to remove after a successful conversion.

## 0.8.6

- New worlds start with ReSource enabled. The one-time migration prompt appears when adding ReSource to an existing save. World owners can still prepare removal by command or through the menu.
- Recognised ores placed directly by custom features can now use the same material mappings as ordinary veins. Original placement settings still control their locations and abundance.
- Default processing selects compatible forms for ore families, including mining drops, recipe inputs and supported machine outputs. A single ingot supplier keeps its original ingot.
- Natural rock salt keeps its four-unit mining yield, separately from compacted nine-unit salt storage.

## 0.8.5

- Simplified the world migration dialog. World owners see the action for their current world in English or German. The optional preview is available by command.

## 0.8.4

- Added a world migration screen on first entry for the world owner or server operator. The screen can also be opened with `/resourceunified migrate ui`.
- Added commands to preview, apply and reverse material unification across saved chunks, inventories and supported storage systems. Each conversion runs after the final world save and keeps a separate world backup.

## 0.8.3

- New chunks keep supplier ore blocks available to later world-generation features, including features in neighbouring chunks. Surviving ore blocks take their ReSource form when decoration finishes.

## 0.8.2

- Supported native ore placements now produce the matching ReSource block at the source coordinates. Each contributing mod keeps its own generation rate and host rock. Built-in supplemental veins require explicit pack placement.
- EMI filters unused ReSource forms using the current world's mining drops and recipes, and refreshes the list on data-pack reload.

## 0.8.1

- Built-in ore deposits now require a matching ore block from another installed mod. The check applies to new chunks and keeps existing blocks and stored items loadable.

## 0.8.0

- Added an optional pack configuration for custom material forms, supplier preferences, machine outputs, loot and item pickup.
- Added client and server profile checks and a cobalt example with optional Energized Power recipes.
- Updated the raw uranium, raw novite and coal dust item textures.
- Included the code and asset license notices in the mod JAR.

## 0.7.1

- Updated the ore inclusions for 30 material families. Uranium illuminates nearby blocks at light level 3. Fluorite has emissive facets.

## 0.7.0

- Expanded ore families, processing forms and reversible material storage.
- Added five tiers of reusable ore hammers and data pack controls for material-specific ore placement.
