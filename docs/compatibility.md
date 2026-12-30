# Replay compatibility matrix

The matrix describes the `export-analysis` command. All listed versions use ReplayMod file format 14 and the clientbound configuration/play packet stream. The CLI reads `mcversion` and numeric `protocol` from `metaData.json`; an explicit `--version` must agree. A matching bundled block-state mapping is required. Mixed-version batches are rejected.

| Minecraft | Protocol | DataVersion | Chunk / login / respawn packet IDs | Block states | Verification |
| --- | ---: | ---: | --- | ---: | --- |
| 26.1.2 | 775 | 4790 | 45 / 49 / 82 | 29,873 | Full local replay exported: 237,240 events, 8,339 chunks, 23 region files, 22 biome names, no decode warnings. |
| 26.2 | 776 | 4903 | 45 / 49 / 82 | 32,366 | Nine supplied replays scanned: 33,105,533 events; longest world exported to 22,221 chunks in 48 regions and imported into a 26.2 mirror. Earlier single-replay validation found 22 biome names and no decode warnings. |
| 26.3 | 777 | 5023 | 46 / 50 / 84 | 35,723 | Packet registration and layouts inspected in the 26.3 named client jar; mappings generated from that jar. Synthetic replay and native readback tested. A full player recording is still needed. |

The configuration registry-data packet is ID 7, and finish-configuration is ID 3 in these schemas. The play-state block-entity-data packet is ID 6; start-configuration is ID 118 in 26.1.2/26.2 and ID 120 in 26.3. Classification always includes the protocol state, since IDs are reused across states.

## Feature coverage

| Capability | 26.1.2 | 26.2 | 26.3 |
| --- | --- | --- | --- |
| `.mcpr`/raw ReplayMod input and metadata validation | Verified | Verified | Synthetic input tested |
| Configuration/play transitions and biome registry | Verified | Verified | Synthetic fixtures only |
| Full chunk packets, block states, light, block entities | Verified | Verified | Synthetic fixtures only |
| Login/respawn dimension changes | Verified | Verified | Synthetic fixtures only |
| Minimal versioned `level.dat`, analysis manifest, and chunk import | Verified on 8,339 chunks | Verified on 22,221 chunks | Synthetic export and import tested |
| Incremental block/entity updates, heightmaps, entities, POI | Unimplemented | Unimplemented | Unimplemented |

## Disk formats and native readback

Terrain import and recovery check the Minecraft name and DataVersion in `level.dat` against the five supported disk formats below. A present `Version.Id` must agree with `DataVersion`. A region may contain supported older columns. A column newer than its save cannot authorize a write. The version check for replay decoding is independent of these disk checks.

Malformed light, block entities and packed palette indices stop an export. Import requires the v2 replay envelope with both original packet buffers and a positive recorded capture time. Re-export from the recording if Minecraft has removed those fields. The MCA timestamp alone cannot identify an observation. A historical export with decode warnings, a partial block entity marked by `ReplayRawViewerNbt` or `ReplayNbtParseError`, a non-full chunk, missing or mismatched coordinates or invalid section data cannot be imported. Re-export from the recording before proceeding. Writers use native modified UTF-8. The legacy reader also recognizes four-byte Unicode code points written by older Toolkit releases.

Replay protocol support is independent of the destination version. Analysis output encodes block states as `Name` and `Properties` for 26.1.2 and 26.2, and `id` and `properties` for 26.3. Imports reject invalid state shapes, duplicate sections and packet-proven gaps. For each accepted column, all terrain sections retain their Y, biome grid and available light. Whole air-only packets without block entities remain excluded as possible server placeholders. A biome grid alone does not authorize a clear.

Synthetic recordings for all three versions were exported and imported, then read and saved through the corresponding vanilla chunk code. Each test column retained 16 terrain sections and 1,024 biome samples, including the roof and intervening air. The stone and horizontal log columns each retained seven solid sections. The same fixtures passed the vanilla 26.4.1 upgrade path. This test exercises native serialization and does not measure rendered fog.

26.4 (5136) and 26.4.1 (5141) are supported for reading the newer saved biome containers. The adapter selects `status`, 4,096 `biomes` samples and, where present, 64 `noise_biomes` samples. Older supported chunks use `Status` and 64 `biomes` samples. A newer destination does not change the source packet schema. There is no 26.4 replay decoder in this release. Use Minecraft’s own upgrade path in an isolated copy.

See [historical replay recovery](replay-repair.md) for evidence and inference limits, and [DH diagnostics](dh.md) for the separate cache format matrix.

Minecraft 1.21.11 and the `1.20.1` schema template are not bundled as supported replay targets. An external schema alone is insufficient when the packet layout or registry mapping differs.

The 26.1.2 recording was imported into a temporary mirror. All 8,339 MCA payloads matched the export, and the SQLite records matched their dimension, coordinates, capture timestamp, and acquisition source. Repeating the import produced an empty write plan and left the region files untouched.

The 26.2 validation used the supplied recording locally. The replay and generated worlds are kept outside version control. Two different login hashed seeds identify two worlds. The larger has 4,137 overworld and 2,263 Nether chunks; the smaller has 515 overworld chunks. Previous dimension-only merging had combined 478 coordinate collisions into one output and produced visible seams. The Nether dimension type starts at section Y=0, while the overworld starts at section Y=-4. The old export applied -4 to both and shifted the Nether down 64 blocks. All 6,915 output chunks were independently checked for DataVersion, dimension-specific `yPos` and section Y bounds, and absence of `ReplayRecovered.Warnings`.

The later nine-replay batch included recordings from another server. Source server and login hashed seed separate them. Accumulated play duration selected the intended world (60,529,628 ms) over its second same-server identity (4,574,140 ms) and the unrelated server (41,811,859 ms). The 22,221 imported MCA payloads matched the export byte for byte, and the mirror SQLite index contained the same number of dimension-scoped rows. This verifies file transfer and index accounting; loading the resulting save in Minecraft remains a separate in-game check.

## Regenerating block mappings

The checked-in `.json.gz` mappings were generated from the named Minecraft jars used by the neighboring mod build. The generator requires JDK 25 for 26.x client jars. Fabric-patched named jars also need Fabric API classes on the dumper classpath. In the mod repository, `:versions:fabric-<version>:printRuntimeClasspath` prints resolved JAR paths; save its output to a file and pass that file as `--fabric-classpath-file`. The generator selects the Fabric API and loader entries, while it obtains Minecraft libraries from the version metadata.

```powershell
# In world-mirror:
.\gradlew.bat :versions:fabric-26.3:printRuntimeClasspath --offline |
  Out-File -Encoding utf8 build\fabric-26.3-classpath.txt

# In world-mirror-toolkit, with the named 26.3 Minecraft JAR path substituted:
.\world-mirror-cli\build\install\world-mirror-cli\bin\world-mirror-cli.bat generate-registry-mappings `
  -v 26.3 --client-jar <named-26.3-minecraft.jar> `
  --java-home <jdk-25-directory> `
  --fabric-classpath-file ..\world-mirror\build\fabric-26.3-classpath.txt `
  -o build\registries_26.3.json
```

The generated DataVersion and block-state count should match the matrix before replacing a bundled resource.
