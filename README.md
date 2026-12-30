# world-mirror-toolkit

Version **0.1.4** · Java 21 · Offline tools for Minecraft worlds

Use `export-analysis` and `import-chunks` for new recordings. Use [Nether replay recovery](docs/replay-repair.md) or [Distant Horizons diagnostics](docs/dh.md) for an existing save. Close Minecraft and preserve the original world before opening it again. A native save can discard the embedded packets needed for recovery.

The replay reader accepts zipped `.mcpr` files, unpacked ReplayMod directories, or raw `recording.tmcpr` streams with adjacent `metaData.json`.

The exporter selects the Minecraft schema from replay metadata, validates the numeric protocol and DataVersion, decodes configuration and play packets in their own states, and writes version-matched block states, replay registry biomes, light, block entities, and dimension-separated region files. The original chunk and light bytes remain in `ReplayRecovered` for auditing.

See [the compatibility matrix](docs/compatibility.md) for verified versions and limits.

## Build and run

With Java 21 installed, download the CLI ZIP from [GitHub Releases](https://github.com/billstark001/world-mirror-toolkit/releases), extract it, and run `bin/world-mirror-cli` on Linux or macOS or `bin\world-mirror-cli.bat` on Windows.

The GUI distribution provides the same recovery preview and distant terrain tools through `bin/world-mirror-gui` or `bin\world-mirror-gui.bat`. Both recovery workflows write only to new, isolated directories. The CLI also supports ordinary analysis export and in-place chunk import.

For local development before publishing Format 0.2.1, check out the mod repository alongside Toolkit and run the following command.

```powershell
gradle --include-build ../world-mirror/world-mirror-format check :world-mirror-cli:installDist :world-mirror-gui:installDist
```

With the published Format dependency, build and use the CLI as follows.

```powershell
gradle :world-mirror-cli:installDist
.\world-mirror-cli\build\install\world-mirror-cli\bin\world-mirror-cli.bat schemas
.\world-mirror-cli\build\install\world-mirror-cli\bin\world-mirror-cli.bat export-analysis -i D:\path\to\replays -o D:\path\to\analysis-world --world longest
.\world-mirror-cli\build\install\world-mirror-cli\bin\world-mirror-cli.bat import-chunks --src D:\path\to\analysis-world --dst D:\path\to\save --mode mirror --dry-run
.\world-mirror-cli\build\install\world-mirror-cli\bin\world-mirror-cli.bat import-chunks --src D:\path\to\analysis-world --dst D:\path\to\save --mode mirror
```

`--version` can be supplied as an explicit assertion. It must match `metaData.json`. `--registry-mappings` can override the bundled, version-specific mapping JSON; its DataVersion must match the schema.

`-i` accepts one or more replay paths or a directory of `.mcpr` files. The exporter matches full chunks across recordings by server identity, login hashed seed, dimension, and coordinates, retaining the latest captured chunk. `--world longest` exports only the world with the longest accumulated play time. The default `--world all` writes one subdirectory per world when there is more than one. A fresh, empty output directory is required.

Supported exports default to `dimensions/minecraft/{overworld,the_nether,the_end}`. The legacy layout uses `region`, `DIM-1` and `DIM1`. Use `--layout legacy|namespaced` to override it. Each exported world has `level.dat` with the standard DataVersion and Version fields, plus `worldmirror_toolkit_export.json` with source, world identity, layout, capture times, and replay provenance. The minimal `level.dat` is for version detection during import; the export is still an analysis save.

`import-chunks` reads one exported world root and an existing destination save. Its modes are deliberately separate:

| Mode | Destination metadata | Default overwrite policy |
| --- | --- | --- |
| `default` | Reads Minecraft `level.dat`; ignores World Mirror metadata and SQLite even if present | Missing chunks plus existing chunks with no blocks, regardless of biomes |
| `mirror` | Requires supported `worldmirror_meta.json`; reads and updates `data/world_mirror.sqlite` | Missing or physically empty chunks, plus newer replay chunks when an existing index record has comparable time and no stronger source priority |

Mirror imports preserve nonempty chunks with no matching index record by default. Use `--replace-unindexed` with the mirror timestamp policy to overwrite those chunks and record their replay capture times. The dry run reports them under `unindexed_replaced`. Indexed nonempty chunks still follow their timestamp and source priority. Both modes can fill missing and physically empty chunks, including biome-only chunks. A zero-byte MCA file is an empty region. `--policy empty-only` limits mirror imports to missing and physically empty chunks. `--policy timestamp` is mirror-only. The destination layout defaults from its own `level.dat`. Use `--destination-layout` to override it.

Mirror mode requires metadata schema 3 and chunk-index schema 1. Open World Mirror to upgrade older saves before importing; Toolkit does not silently upgrade destination metadata or an existing legacy index. The import uses the destination's stable node ID to verify the target and its `sourceId` to open the SQLite namespace. It checks the replay endpoint against the logical source at the root of the mirror's upstream lineage. When the destination's game routing config is unavailable, pass `--world-graph path/to/world-graph.json`.

Both mirrors and snapshots can carry an upstream edge. Toolkit checks the entire chain and its remote root. For the native graph beside `saves` or `downloaded_worlds`, the importer verifies each file-backed upstream against its saved identity and holds World Mirror's graph lease before locking the destination. With an external graph, it rechecks the supplied graph against the preview before writing. Use `--allow-source-mismatch` to confirm an import only when provenance is unavailable, such as a detached destination or a missing upstream. A known mismatch, invalid lineage, or cycle still prevents the import.

If the endpoint has multiple logical worlds, pass `--replay-source remote:…` with the ID of the world the replay actually recorded. The selected source must be an endpoint candidate and match the mirror's upstream root. If routing evidence is unavailable, verify the target manually before using `--allow-source-mismatch`.

Toolkit keeps World Mirror's older on-disk readers in `io.github.billstark001.worldmirror.legacy`. It treats unversioned mirror metadata and zero-byte MCA placeholders as v0. Metadata schemas 0, 1 and 2 require migration in the mod. Existing legacy capture receipts remain readable through the legacy reader; unknown or future receipt schemas never fall back to legacy decoding.

An all-air seed chunk in a mirror still needs valid, unmodified generation evidence before either policy can replace it. Entity or POI slots protect the terrain, and timestamp imports respect newer and higher-priority indexed updates to seed terrain.

The command prints a plan before writing. Import and recovery recognize saves from 26.1.2, 26.2, 26.3, 26.4 and 26.4.1. They refuse downgrades, unknown version pairs and unsupported generation metadata. When importing an older export into a newer save, `--yes` confirms the version difference. The chunk retains its original DataVersion for Minecraft to upgrade. Check this on a separate copy before opening the destination. A confirmation never translates network packets or fabricates higher-resolution samples. `--dry-run` only prints the plan. A real import takes the save's `session.lock`, rechecks the plan, and backs up affected region files, mirror metadata, and SQLite before writing. Keep Minecraft closed during import. Each region is reopened and the imported NBT is verified before SQLite is updated. Current capture receipts use schema 2 and bind the mirror, dimension, coordinates, source observation and installed payload. The normalized input digest is computed before biome conversion or blending; the installed payload has its own proof. After an interrupted import, `verify_only` counts entries whose receipt and installed content can finish recording their index or metadata without rewriting MCA. A changed destination or index requires a fresh preview. `index` writes a JSONL packet-event index. The `schemas` and `selftest` commands report bundled support.

Use `--no-backup` when a backup already exists. The importer keeps a temporary rollback file only for the region it is updating and removes it when that region finishes.

Mirror index writes use SQLite's `DELETE` journal mode and `FULL` synchronization, so a successful commit is readable from the main database file. Previews of older WAL databases copy and read the committed WAL together with the database; they do not discard journal data or checkpoint the destination.

Capture times are ordered only for the same verified logical origin and input writer. Replay and online capture clocks are not interchangeable. Matching input content also does not prove that the prepared destination is unchanged: an untouched, verified Replay publication still goes through the current biome and blending rules when a newer observation is imported.

## Module boundaries

Toolkit owns third-party data formats, including ReplayMod packet streams and Distant Horizons cache records. The mod owns native world creation, seed operations and legacy mirror upgrades. Both hosts depend on Format for portable palette transforms, ownership evidence, metadata and index contracts. Neither application loads the other. Keep game-version and protocol adapters in the host that consumes them. CLI and GUI share services and never implement competing repair policies.

Use one current internal API per operation. Preserve only documented released file encodings and supported game variants. Reject unknown formats explicitly. The `legacy` package owns recognition and conversion of historical encodings. Keep the imported observation time, installed payload proof and upstream input baseline separate.

## Modules

| Module | Role |
| --- | --- |
| `world-mirror-core` | Binary primitives, save paths and isolated output validation |
| `world-mirror-schema` | Versioned packet schemas and mapping generator |
| `world-mirror-replay` | ReplayMod input and metadata |
| `world-mirror-protocol` | Protocol framing, state, dimension context and chunk packet extraction |
| `world-mirror-anvil` | Typed disk NBT, versioned section codecs, analysis exports, import planning and historical replay recovery |
| `world-mirror-dh` | Optional offline FullData inspection, comparison and isolated instance preparation |
| `world-mirror-cli` | Command line interface |
| `world-mirror-gui` | Desktop replay recovery and DH workflows |

The toolkit uses `world-mirror-format:0.2.1` for metadata paths, SQLite, update assessments, capture receipts and region verification. During development, add `--include-build ../world-mirror/world-mirror-format` to the Gradle command. Gradle can resolve published Format releases through Ivy.

## Contributing

Use JDK 21, Gradle 8.13, and Node.js 22.17 or newer. Run `npm ci` to install the pinned ClangFormat version, `npm run format` to format Java, and `gradle check` to run the Java limits and tests. CI checks formatting before `gradle lintJava`. Each formatted Java file is limited to 500 physical lines, including comments and blank lines. `if`, loops, `try`, `switch`, and `synchronized` each add one level of control flow, up to four. `else if` stays at the same level. Method, lambda, and class bodies start at depth zero.

The import command uses `ChunkImporter` to create and execute previews. `ChunkImportPlanner` checks the source, destination, routing and each chunk's eligibility. `ChunkImportExecutor` rechecks the plan under the destination save lock, verifies installed region data, and then commits the mirror index. `MirrorImportIndex` owns index access and `MirrorImportMetadata` validates the destination identity and advances `lastSyncTime`. Keep these stages in order and cover recovery cases with the shared import test fixture.

## Scope

The `export-analysis` output is an analysis save for inspection and import. It does not reconstruct incremental block updates, entities, POI, or heightmaps. The latest full chunk packet is retained per source, world identity, dimension, and coordinate. A hashed seed can collide across unrelated worlds on the same server, so inspect the export manifest when provenance is uncertain. See [roadmap](docs/roadmap.md) and [schema format](docs/schema.md).
