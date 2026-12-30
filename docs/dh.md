# Distant Horizons in a closed local save

Use the **Distant Horizons** tab or the `dh` commands to inspect retained terrain after changing a mirror’s generator. The optional `world-mirror-dh` module owns the SQLite and FullData readers, offline comparisons and test-copy preparation. It uses Toolkit’s native save layout, NBT and region-header readers. The World Mirror game mod handles vanilla generation settings and its own seed-conversion records. Distant Horizons (DH) owns its cache, scheduling, generation and rendering.

Changing a seed or restoring a void generator can leave existing LOD records at the same coordinates. Keep the original cache. It may contain the only surviving view of terrain outside the saved chunks. Toolkit never deletes an existing cache, rewrites FullData, marks records for regeneration or transfers test results back into a save.

## Inspect a closed world

Close Minecraft and any other program writing the save. In the GUI, choose the folder containing `level.dat` and select **Inspect**. Clear the dimension field for all three vanilla dimensions and discovered custom databases. Select **Detailed JSON** to see the referenced block counts and example keys. The commands below use a CLI installation on Windows.

```powershell
$cli = '.\bin\world-mirror-cli.bat'
$world = 'D:\Minecraft\saves\mirror'
$dimension = 'minecraft:overworld'
& $cli dh inspect --world $world
& $cli dh inspect --world $world --dimension $dimension --json
& $cli dh inspect --world $world --dimension $dimension --at 0,-34,20
```

The optional `--at` takes database coordinates `DetailLevel,PosX,PosZ`. At level `d`, the side length is `64 × 2^d` blocks or `4 × 2^d` chunks. Floor-divide block X and Z by the block width, including for negative coordinates. The example covers blocks X −2176 through −2113 and Z 1280 through 1343.

### Reading the evidence

- The report shows the Minecraft version, current native generator and biome source, and available World Mirror generation fields such as `mode`, `revision`, `seedEpoch`, `dataVersion` and `settingsDigest`. It omits the seed. These fields describe the current conversion record. They cannot date a DH row or prove which seed generated it.
- Each dimension lists the latest database schema entry when available. Groups split rows by detail level, data format and compression. The inclusive block bounds describe an envelope that can contain gaps. Regenerate counts preserve true, false and null separately.
- For each row, the reader decodes the 62 × 62 center and four 64-column edges, counting corners once. If a shared corner differs between edges, the east or west value wins in DH 3.5 read order. `referencedBlockRows` counts rows using each block ID. A dictionary entry that no point references contributes nothing. A terrain column has at least one non-air point, an air column has only air points, and a missing column has no points.
- Raw and effective histograms count columns. Under the DH 3.5 `SURFACE_THEN_CHUNKS` and `FEATURES` interpretation, format 2 values 8 and 9 become 5. A whole row meets the stage requirement when all 4,096 columns reach 8 at detail 0 or 5 at coarser levels. Downsampled (−1) and empty (0) columns fail that check. The report models these settings explicitly. It cannot observe the active generator queue, camera distance, pauses or rendered output.
- MCA coverage counts occupied chunk slots in the terrain region headers. Counts are grouped into none, partial, full and unknown. A damaged header makes coverage unknown for that dimension. A nonempty slot does not establish matching block contents. DH can retain valid terrain where there are no saved chunks.

| Assessment | Evidence |
| --- | --- |
| `VALID_TERRAIN` | Complete decoded columns, at least one non-air point, required stage reached and no reference to the dimension’s owned mirror biome. This describes the cache contents only. |
| `SUSPECT_STALE` | Every column contains only air points in the old mirror biome, no matching MCA slots exist, and the current normal seeded Overworld has a recorded seed epoch and matching native noise generator and biome preset. This is a reason to compare a fresh copy. |
| `INSUFFICIENT_EVIDENCE` | Other readable cases, including air alone, missing columns, ambiguous generation evidence and incomplete stages. The stale heuristic is intentionally limited to the normal seeded Overworld. |
| `UNPARSEABLE` | Invalid data, unavailable schema fields, an unresolved rollback journal, unsupported format or decompression failure. A database error can stop a dimension before all rows have been visited. |

The reader targets local `data/DistantHorizons.sqlite` per dimension. It supports FullData record formats 2 and 3 with uncompressed (0), LZ4 frame (1), Zstd stream (2), XZ/LZMA2 (3) and Zstd block (4) blobs. It bounds compressed and decoded blobs at 16 MiB and rejects impossible point counts, invalid mapping references and unknown stages. Older layouts without the required columns and separate multiplayer caches are outside this reader’s scope. A missing database is shown as `MISSING`. Parsing or MCA errors and unavailable comparisons produce a nonzero CLI result.

## Prepare an isolated test and compare

1. Keep the source closed. If World Mirror has a pending recovery or relocation, finish it in the original instance and close it again before preparing a playable copy. Read-only inspection remains available. Choose **Prepare new instance…** and enter a new game directory outside save folders. Its parent must already exist. Select one dimension. Preparation always omits that dimension’s entire DH database from the playable copy, even if a single key was inspected.
2. Configure a separate launcher instance to use that game directory. Match the original Minecraft version, loader, relevant mods, data packs and DH generation settings. Keep the test copy separate from the original instance’s World Mirror routing graph because it retains the original mirror identity. The launcher, mods and global configuration are outside the save and are not copied.
3. Open `saves/dh-test` there, enable DH generation and spend time near the coordinates of interest. Only DH performs generation. Wait for activity to settle and close the game before comparison.
4. In the GUI select the source, the test world, the same dimension and optionally the same FullData key. Click **Compare**. Keep the original untouched between preparation and comparison.

```powershell
$instance = 'D:\Minecraft-tests\dh-test-01'
& $cli dh prepare --world $world --instance $instance --dimension $dimension

# After running DH in the test instance and closing it
$copy = Join-Path $instance 'saves\dh-test'
& $cli dh compare --world $world --copy $copy --dimension $dimension --json
& $cli dh compare --world $world --copy $copy --dimension $dimension --at 0,-34,20
```

Preparation preserves the selected database and its existing `-wal`, `-shm` and `-journal` files byte for byte in `dh-baseline` under the same relative paths. The manifest `dh-baseline/baseline.json` records the dimension and generation context. The playable copy retains all other world files except `session.lock`. It uses independent files so edits or SQLite recovery there cannot write through to the original. Allow space for the whole save and separate working copies of the selected databases.

Comparison opens the two specified saves in source-then-test order. It joins rows by the exact detail, X and Z key. The JSON includes counts and one example for each result. `AIR_TO_TERRAIN` and `TERRAIN_TO_AIR` capture complete air transitions. `GEOMETRY_CHANGED` includes changes to block state, biome or vertical point extents. `STAGES_CHANGED` includes changes to effective or raw stages and Regenerate. `SAME` ignores palette order, unused mappings, lighting, compression and timestamps. `OLD_ONLY` and `NEW_ONLY` indicate one-sided coverage. A missing new row can mean DH has yet to request that area. An unreadable pair is `UNPARSEABLE`.

### Snapshot safeguards

An existing `session.lock` is held with a shared read lock. A missing lock file is never created. Toolkit rejects linked or special entries, checks the file inventory before and after reading, and verifies copied bytes. The Java temporary directory must be outside both worlds. SQLite opens a private snapshot in read-only mode, including committed WAL data. Temporary snapshots and unpublished staging directories are discarded. The final game directory is published only after verification and an existing destination is refused. These safeguards rely on a closed world and do not coordinate with arbitrary external writers.
