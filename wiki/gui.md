# GUI design

The core mod will use vanilla chest inventories so it can remain server-side.

## Design rules

- Use item names and lore to explain actions and repository state.
- Use vanilla item textures by default; resource packs may provide optional cosmetic replacements.
- Do not require a custom client screen for the core mod.
- Keep repository, commit, release, and schematic lists paginated when they exceed one chest page.
- Validate every click on the server; never trust client-supplied repository IDs or references.

## Planned screens

- Main repository menu
- Commit history
- Local release list
- Schematic export menu

The exact slot layout will be recorded here when implemented.
