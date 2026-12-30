# Changelog

## [0.1.4] — 2026-12-30

### Added

- Preview and repair historical Nether replay gaps in an isolated copy. Explicitly opt into estimates based on the nearest trustworthy lower biome grid when original evidence is unavailable.
- Inspect Distant Horizons data, prepare a separate instance without the selected dimension’s cache and compare matching coordinates. Preserve the original databases and transaction files.
- Expose both workflows through the CLI and desktop application.

### Changed

- Share generation metadata checks, packed palette validation and biome remapping with World Mirror Format 0.2.1. Keep metadata schema 3, index 1 and receipt 2.
- Check bundled registries in `selftest` and remove the unused NBT library probe and dependencies.

### Fixed

- Preserve air sections, roof biomes and valid light in recorded terrain while retaining whole-column placeholder protection.
- Encode 26.3 block states and properties in the native format. Reject unsafe analysis exports and downgrades before writing.
- Read both native biome grids and lowercase status in 26.4 and 26.4.1 saves. Keep the original version on imported older chunks.
- Preserve native modified UTF-8 strings on region and recovery writes. Read four-byte Unicode sequences from older Toolkit exports.
- Reject inconsistent save versions, unsupported destinations, invalid coordinates, malformed light or block entities and incomplete analysis exports before import.
- Require verifiable evidence for backup recovery even when the repair report is missing. Keep estimated results separate from recorded observations.

## [0.1.3] — 2026-12-17

### Changed

- Require World Mirror metadata schema 3 and chunk-index schema 1 for mirror imports. Upgrade older saves in World Mirror before importing; previews preserve the original metadata, index and region files.
- Use World Mirror Format 0.2.0 and scoped schema 2 capture receipts. Preserve explicit legacy receipt decoding without treating unknown schemas as legacy data.
- Record the normalized replay input digest before destination biome conversion and blending, separately from the installed payload proof.

### Fixed

- Recheck the reviewed destination content and indexed claim under the save lock before publication, and retain conflicting or unverifiable recovery evidence.
- Verify interrupted import receipts against their mirror, dimension, coordinates and installed content before repairing the chunk index.
- Commit new index writes to the main database with full synchronization while preserving committed WAL data in read-only legacy previews.

## [0.1.2] — 2026-11-14

### Added

- Add `import-chunks --world-graph` to supply routing information when the destination's graph is unavailable and `--replay-source` to confirm the world recorded at an endpoint with multiple logical sources.

### Changed

- Require World Mirror metadata schema 2 for mirror imports. Migrate older saves in the mod before importing.
- Validate replay provenance against the destination's upstream root through mirrors and snapshots. `--allow-source-mismatch` can confirm missing evidence. A known mismatch, an invalid lineage, or a cycle blocks the import.
- Preserve the destination's SQLite namespace and recheck its identity under the save lock. For the native graph, verify upstream identities on disk and hold the graph lease while applying the import.
- Use the stored replay and seed source rules for timestamp imports. Replace seed terrain, including all-air chunks, only when it matches its generation receipt and no entity or POI slot protects it.
- Convert void-mirror biome palettes to vanilla equivalents in seeded mirrors. Where enabled, mark imported Overworld borders for blending and preserve existing blending data.
- Use World Mirror Format 0.1.4.

### Fixed

- Keep dry runs from creating or modifying SQLite sidecars in the destination.
- Store a capture receipt in the installed region entry so retrying an interrupted import can finish its SQLite index update.
- Reject oversized or deeply nested NBT and invalid collection lengths before applying an import.
- Refuse imports while destination or native graph recovery is pending, including unfinished local route adoptions. Reject import paths through symbolic links or Windows directory junctions.

## [0.1.1] — 2026-11-13

### Added

- Add `import-chunks --no-backup` for imports into saves that already have a backup.
- Add `import-chunks --replace-unindexed` to replace nonempty mirror chunks without SQLite records and index their replay capture times.

### Changed

- Use World Mirror Format 0.1.3 for scoped source priorities, overwrite decisions, and region verification. Local builds can include a format checkout with Gradle's `--include-build` option.
- Plan mirror imports with region-bounded index queries. Recheck the plan under the save lock and read back the MCA entries before updating SQLite.

### Fixed

- Treat zero-byte MCA placeholders as empty regions and continue to reject truncated headers with data.
- Restore a region after a failed read-back. If an index write fails and the previous indexed claims are still present, restore the corresponding region so the import can be retried.
- Recover verified, already-installed chunks and pending metadata without rewriting their MCA files. Repeating a completed import leaves identical chunks untouched, including all-air chunks.
- Reject aliased dimension paths, invalid region coordinates, and overlapping MCA slots before replacing destination data.
