# Slimefun integration

This branch adds Slimefun item ID lookup for item and container records that
CoreProtect has stored with decodable item metadata:

```
/co lookup u:Steve t:7d a:item sf:ELECTRIC_MOTOR #ui
/co lookup u:Steve t:7d a:container sf:ELECTRIC_MOTOR #ui
/co sfmachine ELECTRIC_MOTOR
```

The ID filter is case-insensitive and requires a time range and item, container,
or inventory action. It scans at most 2,000 candidates. `/co sfmachine` is a
read-only inspection of an already-loaded legacy BlockMenu; look directly at the
machine within six blocks. The optional ID filters items in its slots, not the
machine itself. Records absent from the CoreProtect database cannot be found.

## Experimental machine rollback

When a player directly breaks an already-loaded legacy BlockMenu, the plugin
attempts to capture its Slimefun ID, block-info and stored slots. A rollback of
that recorded break attempts to restore the block, captured slots and ticker.
This does not cover Folia, explosions, indirect breaks, universal menus, all
addon storage, machine placement rollback, restore/undo, or historical inventory
transactions. A machine record created before capture was installed does not
contain this state and may be replayed as an ordinary block; do not include such
records in a rollback. Capture may race Slimefun's asynchronous ticker.

To avoid duplicating drops, the code attempts to record the actual item entity
UUIDs produced by the machine break. Rollback requires all those original drops
(including the machine item) to remain loaded, unchanged, and in the same world;
if any was picked up, merged, moved to another world, unloaded, despawned, or
not recognized, the machine rollback is refused. No replacement items are taken
from players. Pre-existing snapshots without drop receipts are also refused.

Captured records that cannot be serialized exactly, or cannot be matched to
original drops, are not safe to restore as vanilla blocks. If block metadata is
unreadable, rollback at that location is refused. Machine rollback also respects
the existing `rollback-items` setting; it is not attempted when that setting is
off. The `sf:` filter is lookup-only and remains rejected by rollback and purge.

The world, Slimefun storage and database do not form an atomic transaction.
Errors or crashes during restoration can leave partial state or lose/duplicate
items; inspect the logs and location before retrying. A failure in one machine
can abort the remaining rollback after other changes have already been applied.
Neither general Slimefun compatibility nor lossless PlugMan reload has been
established. Do not use machine rollback on a production world until it has been
tested against your exact server, Slimefun and addon versions.

Test only on a disposable server with backups. Put distinctive disposable items
in a supported machine, break it, leave all original drops loaded on the ground,
and wait for both CoreProtect logging and Slimefun deletion to finish. Roll back
only the break (excluding the earlier placement), verify the slots, behavior and
original drops, then restart and verify persistence. Repeat with an original drop
picked up or changed: rollback must be refused without touching other items.
