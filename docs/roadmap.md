# Roadmap

## Phase 1: keep parity with the Python draft

- Maintain `.tmcpr` streaming input.
- Maintain JSONL event indexing.
- Decode high-confidence `ClientboundLevelChunkWithLightPacket` data.
- Write analysis `.mca` files.
- Remove byte-offset heuristic scanners.

Status: complete for the 26.1.2 replay sample.

## Phase 2: convert packet chunks into conventional Anvil chunks

- Map network global state IDs to the target version’s native block-state representation.
- Decode `PalettedContainer` sections into disk `sections[].block_states`.
- Reconstruct biome grids from the recording for every terrain section in an accepted column.
- Write light arrays into the right section tags.
- Generate heightmaps or copy reliable network heightmaps.

The exporter writes block states, light and replay biome grids for 26.1.2, 26.2 and 26.3. The 26.3 tests use synthetic recordings. Heightmaps remain open.

## Phase 3: stateful replay merge

- Track world identity, dimension changes, and dimension-type heights from login/respawn and registry packets.
- Merge block update packets after chunk load.
- Merge block entity update packets after chunk load.
- Track entity spawn/metadata/position packets into entity NBT.

Status: world identity, dimension, and dimension-type height tracking are verified for the 26.2 replay; dimension tracking was also verified for 26.1.2. Incremental block/entity merge remains open.

## Phase 4: playable save output

- Expand the minimal versioned `level.dat` into a complete playable save.
- Generate entities and POI regions when data is available.
- Add explicit `analysis` vs `playable` modes.
- Provide a data-fixer boundary: this toolkit should not start Minecraft, but it can optionally prepare resources for an external fixer pipeline.

## Shared contracts and offline recovery

The mod and Toolkit use World Mirror Format for portable terrain algorithms and storage contracts. Toolkit keeps ReplayMod and Distant Horizons integration in offline services shared by the CLI and GUI. The mod owns native save upgrades and world generation. See the [module boundaries](../README.md#module-boundaries).

Historical replay repair and DH comparison operate on independent copies. Keep estimated biomes visibly distinct from original evidence. Further replay versions need matching packet definitions, registry mappings and native readback tests.
