# Releases and schematics

## Local releases

A local release will contain:

- a human-readable name;
- a Git tag/reference;
- an immutable snapshot of the repository state;
- optional release notes.

Releases will be listed in a scrollable or paginated chest GUI. A release can be loaded into the active workspace or exported as a schematic. GitHub Releases integration is not required for this feature.

## Schematic export

The first export format will be documented here before implementation. The export will support the active build and a selected local release.

Two delivery options are planned:

1. an HTTP link for manual download without a client mod;
2. an optional minimal client mod that downloads the file directly.

The server must generate the file; a server-only mod cannot write directly to a vanilla client's filesystem.
