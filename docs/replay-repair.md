# Recover Nether biomes from historical replay imports

Use **Nether replay recovery** in the GUI or `repair-replay` in the CLI for an offline World Mirror save affected by [issue 19](https://github.com/billstark001/world-mirror/issues/19). An older replay exporter dropped pure-air terrain sections along with their biome grids and light. A later Minecraft save may contain an explicit plains grid in those positions. Plains alone cannot establish that the original biome was lost.

The tool creates a **separate copy**. The source mirror remains intact. Keep Minecraft and other writers closed during recovery. The output retains the original mirror identity, so keep it outside `saves` and `downloaded_worlds`. Do not register both copies in the same world graph. Allow space for the whole save plus a backup of the affected files.

## Preview

If you have the original recording, use the current `export-analysis` command to build a fresh export. Choose the world root containing `worldmirror_toolkit_export.json` for the intended recording. The preview reads the mirror index through a private SQLite snapshot and prints JSON.

```powershell
$tool = '.\bin\world-mirror-cli.bat'
& $tool export-analysis -i D:\evidence\session.mcpr -o D:\work\fresh
$inputs = @('repair-replay', '--save', 'D:\worlds\mirror', '--export', 'D:\work\fresh', '--bounds=-32,-64,31,31')
$plan = & $tool @inputs | ConvertFrom-Json
$plan | Select-Object changedChunks, changedSections, inferredSections
$plan.chunks | Format-Table x, z, source, sections, reason
```

`--bounds` takes inclusive Nether **chunk** coordinates in the order minimum X, minimum Z, maximum X, maximum Z. Omit it for the full dimension. Only `replay_import` rows in the mirror’s own namespace are candidates. Each entry lists the affected section Y values from 0 through 15, or a reason for skipping the column. Multiply a section Y by 16 to get its lowest block Y.

| Preview source | Evidence and limits |
| --- | --- |
| `EXPORT` | The tool checks the endpoint and hashed seed against the world ID, verifies the recording, event, coordinates and capture time, and compares terrain and biome samples. Each wire ID must map to just one name and each name to one ID across the same recording, including fresh Nether columns outside the selected area. |
| `EMBEDDED` | If the export lacks that coordinate, the tool can decode `ReplayRecovered.RawLevelChunkData` and `RawLightData`. It infers ID-to-name pairs by matching the samples in retained sections of the same recording, start time and version, including sections outside the selected bounds. Every required ID must be observed and the mapping must be unambiguous. This is a reconstruction from evidence. The embedded bytes do not include the full server registry. |
| `BACKUP` | Use `--backup` with a separate, unpacked earlier mirror. It must have the same mirror identity, owner, capture time and input baseline (origin, source, time and digest). If both copies retain packets, their event, terrain bytes and light bytes must match. The backup must also have its own packet evidence or a sealed input digest matching its complete terrain. |
| `SKIPPED` | No supported source, no eligible gaps, pending conflict, local change, mismatched observation, invalid proof or incompatible data. A contradicted source is never silently replaced by an estimate. |

The mirror’s index namespace selects its rows. If a world graph is present, recovery follows intermediate mirrors and checks the saved baseline origin against the upstream root. A fresh export also needs an unambiguous binding from its endpoint to that root. An unknown server cannot identify a fresh export.

A detached mirror without a graph needs the original event and identical terrain and light packet bytes for each exported column. Minecraft can remove those bytes when it resaves a column. In that case, a fresh export requires both a verified graph and a sealed input baseline whose digest matches the full export column. The same server can host several worlds at the same time, and an address and timestamp alone cannot identify the right one.

Omit `--export` and `--backup` to check embedded packets alone. The tool restores only proven pure-air gaps or a matching all-air section with a single plains biome. It preserves existing lighting and uses packet light for recovered gaps. It never copies a whole column over a local edit. Unknown versions, mismatched chunk DataVersions, duplicate heights and early generation stages are excluded. It performs no data fixing or world upgrade.

A backup can still supply a missing air section if its own packet survives and its retained samples identify every required biome. Recovery checks those labels across the same recording in the backup. An omitted section that contained blocks disqualifies the column as a source of labels. A conflicting backup, an indexed but missing backup column or a pending conflict blocks repair at that coordinate. A backup without independent proof can corroborate a verified export or embedded packet.

The tool rejects a backup if any retained recovery report contains estimates. Removing the reports does not establish evidence. If Minecraft removed the packet during a resave, only a matching sealed input digest can verify the backup on its own. A change to a sealed payload also invalidates its existing receipt.

## Optional estimate

Add `--infer-from-below` to the preview to allow `INFERRED` entries for existing sections without source evidence. The option is off by default. It only changes an explicit `minecraft:air` section with a singleton `minecraft:plains` palette and a trusted lower section containing vanilla Nether biomes. The tool repeats that section’s top horizontal face at each height, preserving variations across X and Z. It stops at a missing section or an untrusted biome and never assigns a universal fallback biome. A whole column without terrain is ineligible.

For DataVersions 4790, 4903 and 5023, the face has 4 × 4 samples and the result has 64 samples per section. Resaved 26.4 and 26.4.1 chunks (5136 and 5141) require all 16 terrain sections and use a 16 × 16 face with 4,096 samples per section. Their existing `noise_biomes` and light remain unchanged. This support concerns saved terrain. See [replay compatibility](compatibility.md) for recording formats.

Estimated biomes can differ from the recording and can also replace legitimate plains. Review those coordinates separately. To exclude estimates, rerun the preview without the flag and use the new fingerprint.

## Publish and check

After reviewing the preview, use the same inputs, its fingerprint and a new output directory whose parent already exists. The physical source save must have an existing `session.lock`. A busy save or pending World Mirror transaction blocks publication.

```powershell
& $tool @inputs --out D:\work\recovered --apply $plan.fingerprint
```

The tool takes the native leases, stages a private copy and rechecks the approved plan. In the staged copy, it backs up the affected original regions, metadata, `level.dat` and SQLite files under `backups/toolkit-replay-*/`. It compares the backup bytes, verifies all region slots after writing, checks every changed biome sample, validates the sealed terrain and publishes the index through `publishVerified` using the complete previous rows. It preserves source and observation times and any verified input baseline. Previously absent baselines stay absent. New completion times describe the verified write. `import-chunks` retains its normal source and timestamp rules.

The output appears only after the checks pass. Review `backups/toolkit-replay-*/repair-report.json` for the exact preview, including estimates. Rescan the copy before opening it. If the result is unsuitable, retain the original untouched mirror. The backup inside the copy contains affected files only.
