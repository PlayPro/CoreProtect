# Slimefun integration for CoreProtect CE v25.0

This checkout uses the source tree from the official `v25.0` tag
(`3fa1da01f0b90d7a9f65d2e68fa17c49c6eb8b37`), with the integration changes
applied on top. It has not been built or verified on a real server in this
workspace. Use a disposable server and backups; do not deploy to production.
The experimental tests in `src/ciTest` are not wired into the release's default
Maven build and have not been validated against the release.

## Finding items

```
/co lookup u:Steve t:7d a:item sf:ELECTRIC_MOTOR
/co lookup u:Steve t:7d a:container sf:ELECTRIC_MOTOR
```

`sf:` searches stored item metadata for a complete, case-insensitive Slimefun
ID. A time range and an item, container or inventory action are required. The
scan is limited to 2,000 candidate rows; narrow the user, radius, material or
time range. Pages rerun the scan, and concurrent changes can affect results.
Count, summary, purge, rollback and restore cannot use the `sf:` filter. Item
records without decodable Slimefun IDs will not match. Standard logging,
permissions and retention still apply. This release does not include the newer
development-branch graphical command UI.

To inspect currently loaded legacy BlockMenu stored slots without modifying the
machine, look at it within six blocks and run `/co sfmachine` or
`/co sfmachine ELECTRIC_MOTOR`. The command requires `coreprotect.lookup`,
`coreprotect.lookup.container` and `coreprotect.inspect`; it is a live view,
not machine history.

## Experimental machine rollback (enabled)

For a directly player-broken, already-loaded legacy `BlockMenu` machine, the
plugin attempts to capture the block ID, block-info JSON, and stored inventory
slots before Slimefun handles the break. Rollback attempts to restore that
record and re-register its ticker. Data from breaks before installation was not
captured and cannot be recovered. The capture, restore, ticker and database
integration have not been tested on a real server; they are **not** general
Slimefun support.

Only a single recorded block break at the selected location is supported. The
restore is refused for conflicting block records, existing block or Slimefun
data, pending deletion, missing/disabled Slimefun item, different slot layout,
Folia, `/co restore`, or disabled `rollback-items`. Container history at a
captured machine location is skipped. Explosion and indirect breaks, machine
placement rollback, universal menus, addon-specific state, and arbitrary
inventory transaction rollback are unsupported. A failed restore can leave a
partially changed machine: inspect the log and the location before retrying.

To avoid copying original drops, the integration records the UUID and full item
stack of the Slimefun machine drop and its menu drops observed synchronously
during that same break event. On rollback, every original entity must still be
loaded, unchanged and in the same world. The full set of menu drops must match
the captured slots and the single machine item must match its Slimefun ID. The
original entities are rechecked and removed before the ticker is enabled. If an
item was picked up, merged, changed, despawned, unloaded, not recognized, or
captured before receipts were implemented, rollback is refused; no equivalent
items are taken from players. Some machine/addon drop paths are not recognized.

This mechanism is experimental, not an atomic world/database transaction: an
exception or crash during restoration or drop removal can leave partial state,
including possible duplication or loss. Machine processing may also race
Slimefun's asynchronous ticker. Persistence after restart is unverified. Do not
use this code on a production server.

## Disposable-server test

1. Back up worlds, player data, Slimefun data and the CoreProtect database. Use
   copies on a disposable Paper/Spigot server and do not use valuable items.
2. Create a legacy machine and put distinctive disposable items in its stored
   slots. Wait until it is saved, then break it as a player. Leave all original
   drops on the ground unchanged and loaded; wait for pending Slimefun deletions
   and CoreProtect writes to finish.
3. Select only that break, for example `/co rollback u:NAME t:1m r:2 a:block`,
   excluding the earlier placement. Check warnings, machine type, data, stored
   slots and ticker behavior; verify that only the original recorded drops are
   removed. Restart and check again. Use disposable items.
4. Repeat after picking up, merging, moving or despawning an original drop.
   Rollback must be refused without removing any other items. Also test
   conflicts, occupied destination, disabled Slimefun and queued deletion on
   copies; failed attempts must not be marked as successful. Test PlugMan only
   on copies, including active queues and simulated database failure.

## PlugMan and shutdown safety

A data-directory file lock prevents two CoreProtect instances from using the
same directory concurrently, including across classloaders. On startup, the plugin
creates `plugins/CoreProtect/unclean-shutdown.lock` and removes it only after a
clean shutdown and queue drain. If shutdown fails, times out, or the process
crashes, the marker remains and the next load is refused. Inspect the console,
the database and backups before removing that marker manually. The separate
`instance.lock` file is used for the operating-system lock and should be left in
place.

This is a fail-closed guard, not a durable queue: it cannot recover records that
were still in memory when a classloader was discarded or a process crashed. It
does not guarantee lossless PlugMan reloads, and has not been validated on a real
server. Prefer normal server restarts and verified backups.
