# Pack configuration

ReSource reads `config/resourceunified/pack.json` when Minecraft starts (override path with `-Dresourceunified.packConfig=/path/to/pack.json`). The file is optional. To use a custom profile, install the same file on the dedicated server and each client, then restart them. Data packs control ore placement and can supply additional recipes. Changes to ordinary data-pack recipes and `worldgen.json` take effect with `/reload`.

## Native ore placement

ReSource uses the original pack's natural deposits as its baseline. If two mods supply tin in the same biome, both original placements run with their own heights, vein sizes and frequencies. A world with neither placement generates zero tin by default.

In newly generated chunks, supported veins and disks place the supplier's original block first. This lets later features in the same or a neighbouring chunk use that block in their rules. After decoration finishes, surviving placements of a shared material become the matching ReSource blocks. An ore with a single native supplier keeps its original block and mining behaviour. For example, if a later pack feature consumes one of ten tin blocks, nine become ReSource tin.

On an already generated chunk, commands and mod-triggered regeneration use the configured feature's output directly. Loading a finished chunk preserves existing blocks.

ReSource resolves vanilla ore veins, scattered veins, single-block ore replacements and Mekanism veins through the common block or block-item tag `c:ores/<material>` and the target's host rock. The built-in salt mappings also support simple-state vanilla and Mekanism disks. Naturally placed Mekanism rock salt yields four salt dust or the deposit with Silk Touch. The compacted salt storage block still packs and unpacks nine units.

For an untagged source or a special host or grade, map the original block to an exact ReSource output. For example, `data/resourceunified/tags/block/ore_replacements/deepslate_silver_ore.json` may contain:

```json
{"values": [{"id": "example:silver_in_deepslate", "required": false}]}
```

Custom features can also place recognised ores directly during chunk decoration. ReSource matches the block they actually write using its ore tag and host rock or an explicit replacement tag. Untagged or ambiguous blocks, block entities, states with properties, vanilla blocks, protected-mod blocks and structure templates retain their native identities. Pack authors can preserve additional native ores with the block tag `resourceunified:preserve_native_ores`, or preserve specific native items from automatic unification and EMI hiding with the item tag `resourceunified:preserve_native_materials`. When JAMD is installed, ReSource also guards JAMD ore target tables against uninstalled optional ore providers by replacing missing non-vanilla targets with zero-probability air placeholders so remaining dimension features keep their placement seeds. Restart the world after changing ore mappings.

To explicitly add a supplemental built-in deposit, put the chosen biomes in `resourceunified:extra_deposits/<material>`. Its regular `resourceunified:has_ore/<material>` biome and ore-provider checks still apply. The optional block tag `resourceunified:ore_sources/<material>` identifies untagged ore providers for supplemental deposits. Packs that supply their own placements can continue to use ordinary biome modifiers.

## Centralized ore & worldgen management

Pack authors who want to unify compatible single-provider modded ores alongside multi-provider ores can set `"unify_single_provider_ores": true` at the root of `config/resourceunified/pack.json` (default `false`). Even when enabled, `minecraft`, any `protected_mods`, `#resourceunified:preserve_native_ores`, block entities and non-default block states keep their original blocks; mining drops still follow the material's active ownership.

To adjust supported ores, create `config/resourceunified/worldgen.json`. Set `-Dresourceunified.worldgenConfig=/path/to/worldgen.json` to use a different file. Run `/reload` to update the rules for new chunks and EMI/JEI ore pages.

```json
{
  "schema_version": 1,
  "rules": [
    { "target": "tin", "enabled": false },
    {
      "target": "osmium",
      "count_multiplier": 1.5,
      "min_y": 8,
      "max_y": 40,
      "dimensions": ["minecraft:overworld"]
    },
    { "target": "#c:ores/uranium", "exclude_dimensions": ["minecraft:the_nether"], "max_y": 0 },
    { "target": "@examplemod", "count_multiplier": 0.5 }
  ]
}
```

Supported `target` selectors are material names (`"tin"`), exact block IDs (`"mekanism:osmium_ore"`), block tags (`"#c:ores/uranium"`), mod namespaces (`"@mekanism"`), or `"*"`. Rules apply from broadest to most specific. Wildcards come first, followed by namespaces, then material names and tags, then block IDs. Rules of equal specificity apply in declaration order. Multiple per-dimension rules for the same ore combine their allowed dimensions. Exact IDs can target the original or replacement ore. Broad selectors such as `*` and `@mekanism` match recognised ores. Stone and deepslate outputs of a shared feature are evaluated separately.

For supported ore features, `count_multiplier` accepts `0.0` to `16.0` (`0.0` disables placement). Setting both `min_y` and `max_y` resamples placement heights uniformly within the band. A single bound clips the original distribution. Vanilla giant copper and iron veins form during terrain generation. Here the bounds filter existing positions, multipliers below one thin the ore and multipliers above one cannot add positions. These rules also cover raw metal blocks in those veins. Custom generators that bypass the supported placement and terrain hooks may ignore the rules. Omitting `worldgen.json` leaves the generators' rates and heights unchanged.

## Stored ingots and raw materials

When a chunk or world saved data loads, ReSource checks saved material stacks (ingots, raw materials, nuggets, dusts, gems and plain storage blocks) in vanilla chests, trapped chests, barrels and shulker boxes, Iron Chests, Sophisticated Storage (chests, barrels, limited barrels and shulker boxes), Functional Storage (standard/framed drawers, compacting drawers, armory cabinets, picked-up drawers and Ender Drawers saved data), Storage Drawers (standard, compacting, taped and detached drawers) and Sophisticated Backpacks (placed backpacks and global `backpack_storage` saved data, preserving stack-upgrade counts). A missing supplier's ordinary material can use its verified ReSource equivalent. If only the original item can represent its data, ReSource keeps the stack in a labelled holder (with a tooltip naming its original item ID, supplier mod and sealed count) and restores the original when it is available again. Opening the world with the supplier installed lets ReSource learn additional tagged materials for that world.

To remove ReSource itself from a played world, keep the target suppliers installed and run `/resourceunified migrate remove` before uninstalling. This covers distant, unopened chests and offline players (including backup player files). Already-saved chests, player inventories, equipment and ender chests also carry a portable representation for their ReSource materials: without ReSource, an ordinary stack with an available saved equivalent loads as that supplier's item, while a stack saved as a vanilla holder retains its contents until ReSource is installed again.

Recognised ingots, raw materials, nuggets, dusts, gems and plain storage blocks in supported machine slots also survive removal of their material supplier while the machine or storage mod stays installed. This covers vanilla furnaces and crafters, and supported machines from Mekanism, Energized Power, FTBiC, Oritech, Ender IO and ReMatter. Refined Storage item disks and storage blocks, AE2 item cells, Mekanism QIO drives and EnderDrives item disks keep their saved quantities: compatible stacks remain usable on the next load, and items with unavailable components are kept with those components until their supplier returns.


If a supplier has already been removed and the player never logged in, the removal command checks the old supplier's saved IDs too. It transfers compatible stacks to an available return item. If the stack or its components require a missing supplier, the command keeps the world intact and identifies the affected save.

## Default material processing

Automatic ownership is decided for the material. For a mined material, ReSource looks for independent ore or raw-material suppliers. For alloys such as bronze it looks for suppliers of the primary refined material. ReSource's own entries, processing intermediates and generated compatibility parts do not establish another independent source. With a single tin supplier, its ore, drops and ingots remain original. When multiple suppliers provide tin, compatible forms can share ReSource identities. A distinct recipe component, processing grade or machine function must still match before two items can be treated as equivalent.

ReSource checks simple shaped and shapeless packing recipes against the catalogue's unpacking pairs, even when duplicate removal is disabled. When four-unit and nine-unit recipes conflict, the higher value normally wins. A cheaper protected packing recipe limits the return from adjustable recipes. Check custom machine conversions and any conflicting protected recipes separately. Deduplication preserves recipe IDs referenced by crafting advancements and custom recipe unlock criteria.

Explicit supplier selections in `pack.json` override automatic processing for the selected material form while leaving automatic unification active for all other shared materials by default (`"unification_mode": "auto_with_overrides"`). Set `"unification_mode": "explicit_only"` if you want `pack.json` selections to be the sole source of unification (disabling automatic ore, tag and form unification). Pack authors can protect additional mods from automatic unification, ore replacement, deduplication and migration with the top-level `protected_mods` array (for example `"protected_mods": ["create", "thermal"]`; only `minecraft` is protected by default when omitted), pin specific recipe IDs against deduplication with the top-level `protected_recipes` array (for example `"protected_recipes": ["examplemod:custom_steel"]`), and control strict multiplayer profile matching via `"require_client_config_match"` (default `true` when `pack.json` is present; purely client-side `emi.*` display options never trigger multiplayer disconnects). Individual native items can also be excluded via the item tag `resourceunified:preserve_native_materials`. A pack that manages all material rules in its own scripts or data packs can declare the empty item tag `data/resourceunified/tags/item/externally_managed_materials.json` with `{"values":[]}`. This leaves ore placement under control of the active generators. For machine serializers with their own input or result format, pack authors can declare verified JSON paths in `pack.json` (`recipe_adapters`) or in data packs under `data/<namespace>/resourceunified/recipe_adapters/*.json`.

If that pack also supplies a verified world-import profile, it can list original item IDs in `data/resourceunified/tags/item/migration/explicit_sources.json`. A manual world conversion then uses the profile’s exact mapping for each listed source and for its placed block when the profile declares a block mapping. Both ends of a mapping must exist in the corresponding registry. Use entries with `"required": false` for optional mods.

## Changing an existing world

### Keeping ore blocks after removing a supplier

With ReSource 0.8.14 or later installed, open the world normally. When Minecraft reads a saved chunk, ReSource checks its ore blocks before missing IDs can turn into air. A recognised stone, deepslate or other host variant uses its matching ReSource ore. If the pack assigns that form to an exclusive supplier, its ore returns when the supplier is reinstalled and the chunk loads. Shared forms keep the pack's common ore.

An ore with no safe equivalent keeps its original state and block entity data in a protected **Preserved Ore** block. It stays in place until the supplier returns. Reinstalling a compatible version restores that block when the chunk next loads.

ReSource recognises IDs from its compatibility list and the world's material mappings. For other mods, open the world once with both ReSource and the supplier installed before removing the supplier. ReSource then records ores identified by the loaded tags and supported world generation features. Already saved air has no original ID to recover. Use a backup from before the supplier was removed for those chunks. This feature covers terrain blocks. The manual conversion below handles supported item stacks and storage.

### Converting a world

Creating a world with ReSource starts normal play immediately. ReSource records this at the first world save, on both single-player and dedicated servers. To retire an installed material provider in a new world, open the dialog manually.

If the pack enables automatic updates, open the world normally. ReSource backs up and converts a supported save before it loads. See [automatic conversion](#convert-a-supported-save-on-normal-open).

For manual conversion using the current instance's live material rules, keep its original provider mods installed during the change. On first entry, the world owner or a server operator can choose **Unify materials** or **Later** when the pack has eligible materials. Choosing **Unify materials** saves and closes the world to start the conversion. **Later** or Escape closes the dialog and lets you keep playing.

Open the dialog again with `/resourceunified migrate ui`. In a unified world it offers **Prepare removal**. For an optional preview, run the appropriate command below in chat or in the dedicated server console.

| Action | Command |
| --- | --- |
| Check saved world data against the current install rules (operator/owner; bare `preview` defaults to `install`) | `/resourceunified migrate preview install` |
| Convert supplier ores, raw materials and other supported forms (operator/owner) | `/resourceunified migrate install` |
| Check the return targets for this world (operator/owner) | `/resourceunified migrate preview remove` |
| Prepare the world for playing without ReSource (operator/owner) | `/resourceunified migrate remove` |

A preview checks a copy while the server is running. An install or removal command stops the server or closes the single-player world. After the final save, ReSource keeps a verified backup, converts a separate copy and installs the result at the usual world path. Backups and the latest result are in `.resourceunified-migrations/<world-folder>/` beside the world. The result file is named `last-result.txt`. After a preview, `resourceunified-materials.json` in the same directory lists the individual source and return IDs. Check the reason for a `REFUSED` result before retrying. If the world changed while the preview was being copied, wait for activity to settle and repeat the preview.

A successful preview also writes `preview.json` to that directory. Its `before` and `after` sections count mapped item and block IDs in supported NBT records, grouped by storage type. Keep references and fallback files separate from active inventories. The counts exclude binary stores and statistics. Standalone migration follows the current provider selections, including `explicit_only`. Keep the original suppliers installed for exact recovery of unchanged entries.

In single-player, reopen the world with ReSource after **Materials unified**. Before uninstalling, choose **Prepare removal** and wait for **Ready to remove ReSource**. On a dedicated server, check the server log or `last-result.txt` for `READY install` or `READY remove` respectively. After successful removal preparation, remove the JAR from the server and clients and keep the original provider mods available. If you reopen the world with ReSource and continue playing, prepare removal again. Removing a mod from a profile can also require adjusting other mods or data packs that depend on it.

### Convert a supported save on normal open

Set `"auto_on_open": true` in the pack's verified `config/resourceunified/direct-import/profile.json` to enable this mode. The default is `false`. Ship the matching material mappings and retained provider data alongside the profile.

Players open the existing world in the usual way. A dedicated server opens the world selected by its normal launch settings. ReSource checks the saved world against the pack author's supported source versions, takes a verified backup and converts the save before Minecraft reads its contents. The save keeps its folder and name. The backup is under `.resourceunified-migrations/<world>/<run>/backup/` next to the world folder. Keep it with a copy of the pack version used to create the save.

Each world is handled when it is opened. Creating a world uses the pack's current settings. Automatic conversion uses the rules supplied with the pack update and the information available in the save. A previous instance's global settings may have lived outside the save. Pack authors should provide a matching rule snapshot for installations that used different ore or processing rules.

When a later pack version changes which mod supplies a material, its import profile can list the supported earlier versions in `previous_material_profiles`. Each entry specifies the previous `core_version` and the SHA-256 digests of its profile, material mappings and retained data pack in `profile_sha256`, `mapping_sha256` and `retained_sha256`. For a previous version, take `mapping_sha256` from the exact `resourceunified-materials.json` written into a world by that version. JSON field order affects this digest. ReSource uses those fingerprints to recognise a supported upgrade before reading the saved blocks and items. The upgrade keeps the world’s saved data-pack selection and order, including the priority of pack-specific recipe overrides.

The optional `auto_match_mode` field controls how `auto_on_open` authenticates legacy saves:

- `"strict"` (default): requires an exact match against `source_variants` (`world_mods_sha256`, `world_packs_sha256`, and `world_trees`).
- `"providers"`: allows automatic in-place conversion for any unmigrated save matching `data_version` whose saved `fml.LoadingModList` contains at least one retired provider from `providers` (and does not contain `resourceunified`), regardless of earlier modpack versions, extra/disabled client mods, grown `Data.DataPacks` history, modified `serverconfig/` files, or additional user datapacks in `saves/<world>/datapacks/`. Vanilla saves, already-migrated saves, and worlds without any listed retired provider remain untouched; incompatible `data_version` saves are rejected; and the full byte-verified backup, transactional rollback, and receipt idempotency guarantees remain active. When `auto_match_mode` is `"providers"`, `source_variants` is optional unless manual folder import is also used.

The optional `profile_aliases` list declares earlier `profile` IDs accepted alongside the current `profile` when reading existing migration receipts (for example, when renaming a versioned profile ID to a timeless pack ID while keeping existing migrated worlds eligible for future `previous_material_profiles` upgrades).

The optional `source_identity_mods` list names mods specific to the source pack. In `"strict"` mode, their presence identifies a customised installation even when the save omits its data pack list so ReSource can stop before loading an unsupported variant.

### Manually import a copy from a supported pack version

In a pack configured for manual import, choose **Import world** in the single-player world list and select the closed source world folder containing `level.dat`. Keep that folder in its source instance so the importer can check its configuration and installed mod versions. The target instance creates a verified backup and a separate playable copy. Choosing the same source again reopens the existing imported copy. Backups and receipts are under `.resourceunified-imports/<run>/` beside the destination world.

On a dedicated server, set the JVM property `-Dresourceunified.importWorld=/absolute/path/to/source/world` for the first start. The destination name comes from `level-name` or `--world`. Use a new world name. After the first successful start, launch the server normally. Worlds in other folders can continue using their existing profile.

Pack authors can supply a default snapshot for new worlds in `config/resourceunified/provider-preset.zip`. A converted world's own snapshot takes precedence. If the pack has specific recipe or world-generation overrides that must win over the default, list their data pack IDs in `config/resourceunified/provider-preset-before.txt`, one per line. Restart after editing the list. ReSource positions the default snapshot below the first listed pack present in the selected order. Other packs keep their relative order.

The pack author supplies `config/resourceunified/direct-import/profile.json`, `resourceunified-materials.json` and `resourceunified-retained.zip` in the same direct-import directory. The profile pins the two companion files, the source mod versions, the world data version, the selected data packs and the relevant configuration. Each supported source variant needs its own verified fingerprints. The original source world and settings must be available. The retiring mods' JARs can be absent from both instances. An unknown source configuration requires a matching profile from the pack author or the in-place conversion below.

### Retiring material providers

The default retirement list is empty. A pack that plans to retire AllTheOres and JAOPCA through the in-place workflow must supply `config/resourceunified/retirement.json` before launch:

```json
{"schema_version": 1, "providers": ["alltheores", "jaopca"]}
```

Include the provider IDs the pack intends to remove. A pack that keeps its providers can omit this file. For an in-place conversion, keep the selected providers installed until the successful conversion receipt lists them. ReSource resolves their registered materials and captures the loaded recipes, material tags and ore placement rules for this world. For a recipe unifier, ReSource can retain observable recipe edits and removed duplicates. A recipe that needs a departing serializer or whose modified result cannot be reconstructed stops the conversion. Processing machines and any mods required by the remaining pack stay installed. A declared dependency on a departing provider or an unsupported material form stops the conversion.

After **Unify materials**, wait for the successful result naming the providers to remove. On a server the list follows `READY install` in the migration receipt. Close the game or server and remove the named JARs from every participating profile. Start the converted world with ReSource. A managed data pack inside the world supplies the captured rules for future chunks and crafting. Keep the whole world folder when transferring it between machines. Convert each existing world that still contains supplier items before removing the JARs from its profile. Mods and scripts with hard-coded supplier checks need their pack update installed for the next start.

To use the captured rules as the default for new worlds in the same modpack, copy the converted world's `datapacks/resourceunified-retained.zip` to `config/resourceunified/provider-preset.zip` in the instance. Restart with ReSource and the surviving mods. This optional server-side file also works in single-player. A world with its own migration pack uses its own rules. A fresh profile with no preset follows its installed generators.

To remove ReSource later, reinstall the original provider mods with the same configuration, open the converted world with ReSource still installed, and use **Prepare removal**. A successful return conversion removes the world's retained data pack. Keep the paired pre-conversion world and instance configuration for restoring the original setup.

The conversion covers saved regions in all dimensions, offline players, item entities, nested containers, and supported mod storage formats. It keeps amounts, positions and compatible item data. Old stock with identifiable provenance can return to its original supplier. Newly crafted or mixed stock uses the world's selected compatible return target. If a saved ReSource material has no compatible return item or block, removal stops with a diagnostic. Removing the JAR before conversion can permanently lose data when Minecraft next saves. A backup can be restored with the mod profile that created it.

## EMI and JEI visibility

On clients with EMI or JEI, the sidebar follows active material forms, natural mining drops and server-synced replacements. In JEI, unused ReSource items and plain replaced supplier items are dynamically hidden while active canonical materials remain visible, replaced items are registered as localized search aliases (`emi.search_aliases`), and live **Ore Generation** pages (`emi.worldgen_pages`) are displayed directly in JEI (automatically hidden when `#resourceunified:externally_managed_materials` is present). In EMI, ReSource additionally:

- hides plain duplicate supplier items from the EMI sidebar (`emi.hide_replaced_items`, default `true`) while keeping the canonical item findable under the replaced providers' mod IDs and display names in `@mod` and `@/regex/` searches, as well as under replaced items' localized names (`emi.search_aliases`, default `true`);
- projects replaced items to their canonical material in recipe slots and BoM recipe trees while preserving the underlying recipe ingredients for crafting transfer and missing-item checks (`emi.canonicalize_slots`, default `true`);
- deduplicates unified equivalents on EMI tag viewer pages while keeping real tag members intact for tag resolution;
- redirects loot-table and world-generation viewer outputs (`ali:*_loot`, `jeresources:mob`, `jeiworldgen:world_generation`) to the active canonical material; and
- generates live EMI ore-generation pages (`emi.worldgen_pages`, default `true`) directly from the connected server's active ore placements (inactive when `#resourceunified:externally_managed_materials` is present).

Reloading data packs updates the list. A pack that gives an item a scripted use outside EMI/JEI can include it in the item tag `resourceunified:emi/always_visible` (file `data/resourceunified/tags/item/emi/always_visible.json`), or opt a native item out of unification and hiding via `resourceunified:preserve_native_materials`. The visibility rule applies to the browser. Stored stacks keep their IDs.

## Choose a supplier

When developing a data pack, `/reload` applies live recipe, ingredient, `worldgen.json`, and EMI/JEI visibility and ore-page updates on connected clients. Restart the world after changing datapack ore replacement tags, biome modifiers, or custom material declarations in `pack.json`.

This profile prefers Energized Power for tin ingots. On a server without that mod, crafting and loot use the ReSource ingot. Picking up an equivalent plain ingot applies the same rule.

```json
{
  "schema_version": 1,
  "profile_id": "workshop",
  "selections": [
    {
      "material": "tin",
      "form": "ingot",
      "supplier_preference": ["energizedpower", "resourceunified"],
      "missing_provider": "fallback",
      "uses": ["recipes", "loot", "pickup", "inventory"]
    }
  ]
}
```

ReSource looks up candidates in the form's common item tag, such as `c:ingots/tin`. The order in `supplier_preference` determines priority. If a namespace contributes multiple items to a tag, specify the intended item with `candidates`, for example `{"mekanism": "mekanism:ingot_tin"}`. An explicit item ID can also appear directly in the preference list. Use `extra_items` to include untagged item IDs in the selection, `exclude_items` for materials with a distinct function and `exclude_recipes` for individual recipe exceptions.

| `missing_provider` | When a preferred supplier is unavailable |
| --- | --- |
| `fallback` | Try the remaining preferences, then an explicit `fallback` item, then the material's registered ReSource form. |
| `warn` | Try the remaining preferences and report the missing supplier. If none resolves, retain the original output. |
| `keep_original` | Keep the original output when the first preference is unavailable. |
| `fail` | Report an error if no preference resolves or a pinned item in a loaded mod is missing. |

Set `uses` to an empty array to inspect a selection before applying it. Supported gameplay uses are `recipes`, `loot`, `pickup` and `inventory` (all four enabled by default; `inventory` normalizes plain replaced items in survival and adventure player inventories while leaving creative and spectator players untouched). A top-level `defaults` object accepts shared supplier preferences, missing-provider policy, uses, `deduplicate_recipes` and component rules. Each selection can override these defaults.

## Add a material

Declare additional materials in the top-level `materials` array. The following entry registers cobalt ingots, nuggets and storage blocks, including the recipes for packing and unpacking them.

```json
{
  "id": "cobalt",
  "display_name": "Cobalt",
  "forms": ["ingot", "nugget", "block"],
  "color": "#3B74D6"
}
```

Other supported forms include `ore`, `deepslate_ore`, `nether_ore`, `end_ore`, `raw`, `raw_block`, `gem`, `dust`, `small_dust`, `tiny_dust`, `plate`, `rod`, `wire`, `gear` and `screw`. Choose the forms used by your pack. For ores, set `mining_tier` (`none`, `stone`, `iron` [default], or `diamond`) and `light_level` (`0..15`, default `0`) as needed, toggle generated default recipes via `"recipes": {"smelting": true, "blasting": true, "packing": true, "unpacking": true}`, and supply placement rules in a data pack. Generated models, translations and loot tables can be overridden. Keep the material ID and forms alongside worlds that use them. Back up the world and configuration together before changing a declaration.

## Machine recipes and stack data

The `recipes` rule applies to supported vanilla item outputs and built-in machine output adapters for Mekanism, More Machines for Mekanism, Energized Power, Ender IO, Oritech, FTB Industrial Contraptions, Occultism, Infinity Nexus, Integrated Dynamics, Create, Applied Energistics 2, Immersive Engineering, Modern Industrialization, Thermal/CoFH, Industrial Foregoing and PneumaticCraft. Exact-item recipe inputs in all of those serializers except Modern Industrialization (whose custom item-input schema can be configured via `recipe_adapters` if needed) are expanded to accept the canonical item alongside the original, damaged tools or armor whose repair ingredient was unified can be repaired in an anvil using the canonical material, and Villager and Wandering Trader offers normalize plain replaced items while preserving custom components, trade uses, demand, prices and XP flags. When multiple mods register functionally identical vanilla or supported machine recipes for a unified material—or when a narrower single-item recipe is strictly covered by a broader surviving recipe—ReSource deduplicates them automatically while preserving differing output counts, experience, cooking times, energy, byproducts, components, conditions, custom recipe fields, genuine vanilla recipes, explicit `protected_recipes`, and recipe IDs referenced by questbooks or guidebooks (Embers Questing, FTB Quests, Patchouli, Modonomicon, GuideME / AE2 Guide; controlled via `defaults.deduplicate_recipes`, default `true`). A data pack can add machine recipes guarded by `neoforge:mod_loaded`; the [cobalt example](../examples/independent-cobalt-pack/README.md) includes compressor and pulverizer recipes for Energized Power 3.0.10.

For another recipe format, add an entry such as `{"recipe_type":"examplemod:press","item_result_paths":["result","byproducts[]"],"ingredient_paths":["catalyst"],"counted_ingredient_paths":["inputs[]"]}` either to the top-level `recipe_adapters` array in `pack.json` or as a data-pack file under `data/<namespace>/resourceunified/recipe_adapters/*.json` (accepting a single object or `{"adapters":[...]}`; `pack.json` overrides data packs, which override built-in defaults). At least one of `item_result_paths`, `ingredient_paths` or `counted_ingredient_paths` must be non-empty. Check the machine's recipe format and list only paths holding item outputs or standard item ingredients (`counted_ingredient_paths` targets wrapper objects containing an `ingredient` field). A dot selects a nested field and `[]` traverses an array. This keeps the recipe's energy cost, fluids and output chances in the hands of the machine that owns it.

By default, conversion preserves stack counts, custom names and lore. A stack carrying other components or exceeding the target stack limit keeps its original identity. Items with different functional defaults, such as armor-trim materials, also keep their identity. Pack authors can review component exceptions through `allowed_stack_components` and `ignored_prototype_components`. The maximum stack size is enforced for every profile.

## Check the running profile & public API

Use `/resourceunified status` (all players) for the active profile and loaded worldgen rule count, `/resourceunified inspect tin` (all players) for explicit selections and active automatic unification for `tin`, `/resourceunified audit` (operator or single-player owner) to inspect shared families, loaded adapters and unhandled material recipe serializers (written to `logs/resourceunified-audit.json`), and `/resourceunified scan-ores [radius_chunks]` (operator or single-player owner, radius `1..6`, default `3`) to measure live ore counts, blocks/chunk, Y-ranges, peak Y and per-mod totals across loaded chunks (`logs/resourceunified-ore-scan-<dim>.json` and `.csv`). Clients can also click **Config** in NeoForge's Mods screen to edit core toggles in `config/resourceunified/pack.json` without overwriting existing custom declarations (in remote multiplayer, server-authoritative toggles are locked and only local EMI/JEI toggles are saved).

Only one ore scan runs per server. The command spreads work across server ticks and skips unloaded chunks without generating terrain. Check `chunks_scanned` and `unloaded_chunks_skipped` in the JSON report before comparing counts. A report export failure is reported in chat and in the server log.

`logs/resourceunified-pack-report.json` lists resolutions and skipped changes. Startup configuration errors include the JSON field in `logs/resourceunified-pack-diagnostics.json` (and `logs/resourceunified-worldgen-diagnostics.json` for `worldgen.json`). By default the multiplayer connection checks both material declarations and gameplay configuration before joining.

Other mods and KubeJS scripts can query `dev.latrox.resourceunified.api.ReSourceApi` (`canonicalItemId`, `canonicalItem`, `resolveCanonical`, `isReplaced`, `activeReplacements`, `activeForms`, `activeOreGeneration`, `isProtectedNamespace`, `isExternallyManaged`, `activeProfileId`).
