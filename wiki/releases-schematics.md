# Releases and schematics

## Local releases

Releases are local Git tags that resolve to commits; git4mc creates them as **annotated tags at the current `HEAD`**. Release notes are stored as the tag message. Creating a release does not commit uncommitted workspace changes, and the first commit is required.

- `releases` lists tags that resolve to commits, sorted by name.
- `load-release` restores the tagged snapshot into the workspace and updates the working-tree `build.snapshot` without changing `HEAD`, so the difference can appear as an uncommitted change.
- Release export reads the snapshot from the tag's committed tree, not from the live workspace, and always resolves the exact `refs/tags/<name>` path. Use `export-release <name>` or `export-release <repo> <name>` for exact-tag export; a same-named branch cannot change the selected bytes, even though general ref reads prefer the branch.
- There is no GitHub Releases or remote-push integration.

## Sparse vanilla structure snapshots

`build.snapshot` is populated with **gzip-compressed vanilla structure-template NBT**. Repository snapshots use sparse palette/block records rather than full chunk copies: only exact vanilla-air records are omitted, while cave air, void air, and modded air-like states are retained as real records. Schematic exports use a separate **dense** path: the exported `.nbt` and `.snbt` files carry an explicit record for every position in the exported volume, and positions omitted from the sparse snapshot are filled with exact vanilla air only — retained air-like records are never normalized. Both formats include block entities and non-player entities, while players are excluded. Capture conservatively omits incomplete rider trees that cross the capture boundary; restore preflights entity UUIDs — duplicates within a snapshot, or collisions with live entities that clearing will not discard, are rejected before any world write — and verifies that every root and passenger was actually registered. Workspace snapshots record their own size: a repository's configurable base (task 35) sets the region size — default 64 × 256 × 64 — capture uses the current bounds, and restore places a snapshot at its **recorded** size (validated against the dimension and the world border), so older commits, releases, and exports of any recorded size stay loadable. Configured sizes are ceiling-checked (a footprint of at most 256 blocks per horizontal axis, a block volume of at most 256 × 256 × 256, positive components); zero-sized templates are rejected at every boundary (write, decode, and export).

Palette semantics match vanilla: a modern `palettes` list is used when present, and the legacy `palette` key is consulted only when it is absent. A block record's state index is resolved by list index in every palette, so every index must be valid in every supplied palette; a dense export reuses the smallest index that is exact vanilla air in all palettes, or appends one common air entry at the same new index in every palette. Dense exports have limits separate from repository snapshots: the fully expanded tag — the SNBT export included — is bounded at 512 MiB uncompressed, and the gzip-compressed `.nbt` at 128 MiB; both are enforced after expansion, not on the sparse input.

The platform (foundation) layer is **saved content**: captures record it, commits and releases store it, schematic exports include it, and restores lay it back — ROADMAP item 7 ("exclude the foundation from saved content") was rejected/withdrawn by user decision on 2027-01-01, and no exclusion logic exists anywhere. A repository configured with the `git4mc:none` no-platform sentinel simply has no foundation layer to record.

A current-workspace export captures the live region and updates the working-tree snapshot without creating a commit or changing `HEAD`. An export with a ref reads the stored revision and does not recapture the live world.

## Files and downloads

Exports are written under `<world>/data/git4mc/schematics/` and named `<repository>-<revision>-<hash>.nbt`, where `<hash>` is a SHA-256 digest over the repository name, the revision key (`workspace` for a live capture, `ref:<ref>` for a ref export, `release:<name>` for a release export), and the exported bytes. Identical inputs rewrite the same file in place; different revision keys or different snapshot bytes never reuse a filename, even when the readable prefix matches. Two manual delivery methods are available:

1. Copy the `.nbt` file directly from the server save; neither HTTP nor a client mod is needed.
2. Enable `/git4mc http enable [port]` and open the download URI printed by an export. The listener supports read-only `GET` requests for files in the export directory, with no directory listing.

HTTP is disabled by default and uses `127.0.0.1:8080` by default. Its configuration is persisted in `<world>/data/git4mc/http.properties`. Loopback-only binding is enforced both in configuration and at bind time: the host must be a loopback literal (`127.x.x.x` or `::1`) or the literal name `localhost`, and wildcard addresses (`0.0.0.0`, `::`, `*`) and any other host are rejected; the listener re-checks the resolved address before opening the socket. An invalid persisted configuration is ignored and the listener stays disabled rather than binding. The built-in listener is not a remote download service: remote players need a separately reachable HTTP setup or manual file copying. Port 0 selects an available port, so use the URI printed by the export to discover it. No automatic client downloader is implemented.

Release loading (including quoted slash-containing names), workspace and release export, HTTP download byte-fidelity, and entity-only restore with a full rider tree (via console-summoned entities) were runtime-verified at console scope on a fresh isolated server (task 12 and task 14 handoff notes). This page describes no client-dependent steps.
