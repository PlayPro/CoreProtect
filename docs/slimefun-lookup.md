# Slimefun ID lookup: scope and validation

ID history lookup reads `slimefun:slimefun_item` from item metadata already
stored by CoreProtect; it cannot find an event that CoreProtect did not record.
For a read-only view of a currently loaded Slimefun BlockMenu, point at its
block within six blocks and run `/co sfmachine` or `/co sfmachine ID`. It shows
only the preset's stored inventory slots, not display slots. It requires the
lookup, container lookup and inspect permissions. This is a live view, not
machine transaction history, rollback or a way to find machines elsewhere in
the world. It deliberately does not load absent menus, support universal menus,
or handle addon-specific storage. The Slimefun legacy menu API is optional and
may change between versions.

Neither feature modifies player inventories or Slimefun data. IDs must contain
only ASCII letters, digits, underscores, hyphens or periods (maximum 128
characters). The live view copies the preset's stored slots and their item
metadata in memory; this temporary copy is not a persisted history record and
cannot be used for rollback.

Experimental capture records the ID, block-info JSON and stored slots of an
already-loaded legacy BlockMenu when a player breaks it, attached to that block
break's CoreProtect metadata. It does not cover unloaded or universal menus,
explosions, indirect breaks, other storage systems or later inventory changes.
Slimefun's ticker can mutate machines asynchronously, so capture is not proven
to be an atomic snapshot. Database persistence, item metadata round-trips and
real server behavior have not been verified. This is not an item transaction
history.

Experimental block rollback can use such a snapshot to recreate the underlying
block, Slimefun block-info JSON, stored menu slots and ticker registration. This
is limited to a directly broken, loaded legacy BlockMenu captured by this version;
it is not machine inventory transaction history. Records from before capture was
installed cannot provide the missing state. It is disabled on Folia and requires
`rollback-items: true`. Undo via
`/co restore`, rollback of machine placement, universal inventories, explosions,
indirect breaks, addon-specific storage, in-flight machine operations and
inventory changes are unsupported.

The operation refuses an occupied location, existing Slimefun data or inventory
file, pending deletion, unavailable/disabled machine, changed slot layout, or
multiple selected block records at one location. Narrow the time range if other
block records at the location are selected. Vanilla container records at captured
machine locations are skipped. A failure after world mutation may leave a partial
machine; inspect the server log and location before trying again. As Slimefun
uses an asynchronous ticker and other state outside these records, neither atomic
capture nor complete addon behavior or durability is guaranteed. This feature has
not been verified on a real server and must not be relied on for production.

Examples (existing lookup permissions apply):

```
/co lookup u:Steve t:7d a:item sf:ELECTRIC_MOTOR #ui
/co lookup u:Steve t:7d a:container sf:ELECTRIC_MOTOR #ui
```

The search compares complete IDs case-insensitively after decoding saved metadata.
It refuses more than 2,000 candidate records and requires a time range; add a
user, radius or Minecraft material to narrow it. It performs a fresh scan per
page; concurrent writes can change the results during or between scans. Count,
summary, direct rollback/restore, and editing filters in the result
UI are not supported for this filter. Older or undecodable records may not have
an identifiable ID. Normal CoreProtect logging configuration, retention and
permissions remain in effect.

## Before production

These checks require a **disposable** server and have not been verified by the
source-only tests:

1. Back up worlds, player data, Slimefun data and the CoreProtect database.
   Use copies on an isolated server with the intended Paper/Spigot, Slimefun and
   addon versions. Keep production offline for recovery testing.
2. Create two Slimefun items sharing a Minecraft material, plus a vanilla item of
   that material. Move them through normal inventories and containers, and drop
   and pick them up. Wait for CoreProtect's consumer to flush.
3. Search each ID with `a:item`, `a:container` and, for a named player,
   `a:inventory`; verify exact matching, permissions, pages, zero results and the
   oversized-search error. Test the UI and chat fallbacks for supported clients.
   Open a machine to load its menu, then test `/co sfmachine` with and without
   an ID filter. Confirm display slots are omitted and inventory contents remain
   unchanged; check permission denial and absent/disabled Slimefun.
4. On the disposable copy, place a supported legacy BlockMenu machine, put a
   distinctive item in a stored slot and open its menu. Wait at least a minute
   after placement so the rollback time can exclude that placement. Break the
   machine as a player, wait for the consumer and Slimefun deletion queue, and
   run `/co rollback u:<player> t:<time-since-break> r:2 a:block` while standing
   near it. Check console warnings, the machine ID, all stored slots and item
   metadata, then run the machine and restart the server to check persistence.
   Do not use valuable items: drops from the break are not removed by this
   operation and can be duplicated. Test conflicts and failure paths separately.
   This test does not establish support for other machines or addons.
5. If evaluating PlugMan, use a second isolated copy and repeat with pending
   activity while disabling and enabling the plugin, including database failure
   scenarios. Compare database rows and restart the server afterwards. A passing
   test for one setup does not establish general PlugMan compatibility; prefer
   normal restarts. Never unload a plugin while critical data is unbacked up.
