# Independent Cobalt Example Pack

This minimal standalone example demonstrates how a modpack author extends ReSource without writing Java code or depending on any external unification mod.

## What this example contains

1. **`config/resourceunified/pack.json`** (`schema_version: 1`)
   - Declares a new material, **`cobalt`**, before registry freeze on both client and server with nine forms: `ore`, `deepslate_ore`, `raw`, `raw_block`, `ingot`, `nugget`, `dust`, `plate`, and `block`.
   - Generates deterministic registry IDs (`resourceunified:cobalt_ore`, `resourceunified:deepslate_cobalt_ore`, `resourceunified:raw_cobalt`, `resourceunified:raw_cobalt_block`, `resourceunified:cobalt_ingot`, `resourceunified:cobalt_nugget`, `resourceunified:cobalt_dust`, `resourceunified:cobalt_plate`, `resourceunified:cobalt_block`), common `c:*` tags, iron-tier mining tags, ore/storage loot tables, baseline smelting/blasting/packing/unpacking recipes, English display names, and fallback client models (with `#3B74D6` tinting on item forms).
   - Configures supplier preferences for **`tin`**:
     - `tin/ingot` prefers `energizedpower` when present and falls back cleanly to `resourceunified` when Energized Power is absent (`missing_provider: "fallback"`).
     - `tin/plate` and `tin/dust` prefer `resourceunified`, rewriting Energized Power compressor and pulverizer outputs to ReSource forms while preserving yield probabilities.
     - `tin/raw` prefers `resourceunified` for `loot` and `pickup`, normalizing raw tin drops from `energizedpower:tin_ore` while leaving stacks with custom or mod-specific components untouched.
   - Validates `cobalt/ingot` with `missing_provider: "fail"`.

2. **`datapacks/cobalt_processing_adapter/`**
   - Adds Energized Power **Compressor** (`#c:ingots/cobalt` -> `resourceunified:cobalt_plate`) and **Pulverizer** (`#c:raw_materials/cobalt` -> `resourceunified:cobalt_dust`, 100% + 25% bonus) machine recipes guarded by `neoforge:mod_loaded` so the pack loads cleanly whether Energized Power is installed or absent.
   - Adds a tag-driven vanilla blasting recipe for `#c:ores/cobalt`.

## Usage

1. Copy `config/resourceunified/pack.json` into both the server and client `config/resourceunified/` directories so their registry and profile identities match.
2. Copy `datapacks/cobalt_processing_adapter` into your world's `datapacks/` folder (or a global datapack loader).
3. Install ReSource on Minecraft 26.1.2 / NeoForge 26.1.2.130. Optionally install Energized Power `3.0.10` (`energizedpower-3.0.10-26.1.x-neoforge.jar`, verified with this example) alongside ReSource to enable the machine processing recipes and multi-provider `tin` selection.
4. Inspect active resolution and diagnostics in-game with `/resourceunified status` and `/resourceunified inspect tin` (or read `logs/resourceunified-pack-report.json`).

Custom textures or models can be layered on top via any standard resource pack because ReSource mounts its generated fallback assets at the lowest pack priority.
