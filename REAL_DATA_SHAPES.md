# Real Data Shapes — ATM10 v8.6 Corpus Analysis (M46 / M47 / M48)

This document records the real-world JSON data shapes observed in the **All the Mods 10 (ATM10) v8.6** pack (Minecraft 1.21.1 / NeoForge 21.1.266) for the three modules flipped to default ON in Waves 24–26:
- **M46** (`enableDataMapPreparse`): NeoForge data maps (`data/*/data_maps/**/*.json`)
- **M47** (`enableAdvancementPredecode`): Advancements (`data/*/advancement/**/*.json`)
- **M48** (`enableTagLoaderLoadPreparse`): Tags (`data/*/tags/**/*.json`)

## Corpus Summary

The corpus was assembled from **76 ATM10 v8.6 mod JARs** (exact `projectID`/`fileID` entries from the ATM10 v8.6 `manifest.json`, covering data-heavy mods such as Create, Mekanism, AE2, Occultism, Ender IO, Immersive Engineering, Twilight Forest, Regions Unexplored, Modern Industrialization, AllTheOres, Chipped, Productive Bees, Apotheosis, Farmer's Delight, Oritech, FramedBlocks, etc.) plus **all instance-level `overrides/`** from `All-the-Mods-10-8.6.zip` (KubeJS data and datapacks).

| Category | Module | Real Files | Sources | Total Size | Max JSON Depth | Parse Errors | Non-Object Roots | Duplicate Keys | `neoforge:conditions` Files |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|
| Data Maps | M46 | 53 | 21 | 65,721 B | 5 | 0 | 0 | 0 | 2 (3.8%) |
| Advancements | M47 | 9,838 | 41 | 6,697,960 B | 12 | 0 | 0 | 1 | 967 (9.8%) |
| Tags | M48 | 6,460 | 50 | 2,051,613 B | 3 | 0 | 0 | 0 | 0 (0.0%) |
| **Total** | | **16,351** | | **8,815,294 B** | | **0** | **0** | **1** | **969** |

**Safety verdict:** **No divergences or un-pre-screened failure classes were found.** Every `neoforge:conditions` occurrence in the corpus (including depth-2 per-entry conditions in data maps and all 9 condition types across 967 advancements) is pre-screened before any worker decode is attempted.

---

## 1. M46 — Data Maps (`data/*/data_maps/**/*.json`)

- **Files:** 53 across 21 sources (top sources: Twilight Forest 8, Mekanism 8, Modern Industrialization 6, `atm10-8.6-overrides` 5, Create 4).
- **Largest files:**
  1. `data/neoforge/data_maps/item/compostables.json` (Regions Unexplored) — 16,009 B
  2. `data/twilightforest/data_maps/block/crumble_horn.json` (Twilight Forest) — 7,783 B
  3. `data/neoforge/data_maps/entity_type/parrot_imitations.json` (Twilight Forest) — 4,157 B
- **Conditions (`neoforge:conditions`):**
  - **2 files** (3.8%), both at **nesting depth 2** (inside `values.<entry>.neoforge:conditions`, e.g., `apotheosis:data_maps/dimension_type/invader_spawn_rules.json`).
  - Condition types observed: `neoforge:mod_loaded` (2).
  - **M46 pre-screening:** `DataMapPreparseHelper.containsConditionsKey(JsonElement)` walks all nested objects and arrays, so depth-2 per-entry conditions are caught and routed to vanilla `readData`.
- **Structural shapes observed:**
  - `replace` omitted: 53 (100% of sampled files; `replace: true` / `false` remain valid schema shapes and are already tested).
  - `values` keys: 724 direct registry IDs, **13 `#tag` references** (e.g. `"#minecraft:coal_ores"` in Twilight Forest `ore_map_color.json`).
  - `values` entry shapes: 728 plain JSON objects, 9 string values, 2 per-entry `neoforge:conditions` objects.
  - `remove` list: 1 file (`data/neoforge/data_maps/item/furnace_fuels.json` in Farmer's Delight, 2 direct removals).
  - Empty files / parse errors / non-object roots / duplicate keys: 0.

---

## 2. M47 — Advancements (`data/*/advancement/**/*.json`)

- **Files:** 9,838 across 41 sources (top sources: Create 1,150, Occultism 1,131, Ender IO 984, Immersive Engineering 731, Regions Unexplored 673).
  - Note: 23 of these files live under the legacy 1.20 plural path `data/*/advancements/` (ignored by Minecraft 1.21.1 `ServerAdvancementManager`, which reads `advancement/`).
- **Largest files:**
  1. `data/twilightforest/advancement/arborist.json` (Twilight Forest) — 55,477 B
  2. `data/regions_unexplored/advancement/regions_explored.json` (Regions Unexplored) — 30,313 B
  3. `data/twilightforest/advancement/twilight_hunter.json` (Twilight Forest) — 26,196 B
- **Conditions (`neoforge:conditions`):**
  - **967 files** (9.8%), all at **nesting depth 0** (top-level).
  - **9 distinct condition types** observed:
    1. `neoforge:tag_empty` — 891
    2. `neoforge:not` — 875
    3. `neoforge:mod_loaded` — 222
    4. `neoforge:item_exists` — 193
    5. `comforts:hammock_enabled` — 34
    6. `comforts:sleeping_bag_enabled` — 32
    7. `farmersdelight:vanilla_crates_enabled` — 3
    8. `twilightforest:uncrafting_table_enabled` — 1
    9. `neoforge:and` — 1
  - **M47 pre-screening:** `AdvancementPredecodeSession.containsConditionsKey(JsonElement)` detects `neoforge:conditions` at any depth up to `MAX_CONDITION_SCAN_DEPTH = 64` (corpus max depth is 12). Every one of the 9 condition types is pre-screened before any worker calls `Advancement.CONDITIONAL_CODEC`.
- **Structural shapes observed:**
  - **Recipe-unlock advancements** (no `display`): 8,809 files (89.5%), typically with `parent: "minecraft:recipes/root"`, `criteria` (`minecraft:inventory_changed` + `minecraft:recipe_unlocked`), `requirements` OR-groups (`[["has_the_recipe", "has_item"]]`, 8,656 files), and `rewards.recipes` (8,817 files).
  - **Progression advancements** (with `display`): 1,029 files (10.5%); 30 root advancements (no `parent`); 740 with `sends_telemetry_event`; 48 with `rewards.experience`; 14 with `rewards.loot`; 470 modded criteria triggers.
  - **Duplicate keys:** 1 file (`data/productivebees/advancements/husbandry/bee_cage/overworld_nest/treat_on_nest.json` has a duplicate `"conditions"` key in a criterion object; note it is also under the legacy plural `advancements/` directory).
  - Empty files / parse errors / non-object roots: 0.

---

## 3. M48 — Tags (`data/*/tags/**/*.json`)

- **Files:** 6,460 across 50 sources (top sources: Chipped 598, Modern Industrialization 490, Twilight Forest 393, AllTheOres 392, Occultism 356; plus 79 in `atm10-8.6-overrides` KubeJS/datapacks).
- **Largest files:**
  1. `data/minecraft/tags/block/mineable/pickaxe.json` (Create) — 17,240 B
  2. `data/minecraft/tags/block/mineable/pickaxe.json` (mod-352039) — 16,696 B
  3. `data/minecraft/tags/block/mineable/pickaxe.json` (Immersive Engineering) — 15,333 B
- **Conditions (`neoforge:conditions`):**
  - **0 files** (0.0%). In Minecraft/NeoForge 1.21.1, tags use per-entry `{"id": "...", "required": false}` optional entries rather than `neoforge:conditions`. M48 still pre-screens `neoforge:conditions` defensively at any depth up to 64.
- **Structural shapes observed:**
  - `replace` flag: omitted in 5,475 files (84.8%), `replace: false` in 913 files (14.1%), **`replace: true` in 72 files (1.1%)** (including KubeJS overrides).
  - `values` entries:
    - Direct ID strings (`"ns:id"`): 47,398
    - `#tag` reference strings (`"#ns:tag"`): 2,713
    - **Optional direct objects** (`{"id": "ns:id", "required": false}`): **1,114**
    - **Optional `#tag` objects** (`{"id": "#ns:tag", "required": false}`): **280**
    - **Explicit required objects** (`{"id": "ns:id", "required": true}`): **46**
  - **Empty `"values": []`:** 115 files (1.8%).
  - **`remove` lists:** 38 files (71 direct removals, **16 `#tag` removals**).
  - Empty files / parse errors / non-object roots / duplicate keys: 0.

---

## Coverage Gap Assessment & Wave 28 Real-Data Fixtures

| Module | Already Covered by Synthetic Tests | Newly Added in Wave 28 (`*RealDataParityTest`) |
|---|---|---|
| **M46** | `replace: false`, direct values, `{value, replace}` wrapper, `remove` (direct), malformed JSON, top-level/nested `neoforge:conditions` | `#tag` keys in `values` (13 in corpus), depth-2 per-entry `neoforge:conditions` (`neoforge:mod_loaded`) pre-screen verification, plain-object & string value codecs, `remove` list parity |
| **M47** | Minimal `minecraft:impossible`, `parent`, `neoforge:false`, missing criteria, `[]`, wrong requirements, duplicate `JsonElement` identity | All **9 real condition types** (`neoforge:tag_empty`, `neoforge:not`, `neoforge:mod_loaded`, `neoforge:item_exists`, `neoforge:and`, `comforts:hammock_enabled`, `comforts:sleeping_bag_enabled`, `farmersdelight:vanilla_crates_enabled`, `twilightforest:uncrafting_table_enabled`) pre-screened before worker decode; recipe-unlock shape (`requirements` OR-group + `rewards.recipes`); progression shape (`sends_telemetry_event` + `rewards.experience`/`loot`); duplicate-key JSON |
| **M48** | `replace: true`, direct `remove`, malformed JSON, `#tag` ref, missing `#tag` ref | Optional direct entries (`required: false`, 1,114 in corpus), optional `#tag` entries (280), explicit `required: true` object entries (46), empty `"values": []` (115), `#tag` removals in `remove` (16), explicit `replace: false` vs omitted, full multi-pack merge parity |
