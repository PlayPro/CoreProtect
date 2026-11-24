package net.coreprotect.model.rollback;

import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

import org.bukkit.command.BlockCommandSender;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

public final class SavedRollbackStore {
    private final Map<Object, SavedRollbackEntry> entries = new HashMap<>();
    private final Map<List<Object>, SavedRollbackEntry> byCompatList = new IdentityHashMap<>();
    private long generation;

    public synchronized long generation() {
        return generation;
    }

    public synchronized boolean rememberIfCurrent(CommandSender sender, SavedRollbackEntry entry, Map<String, List<Object>> legacyMirror) {
        if (sender == null || entry == null || entry.origin() == null || !entry.origin().isCurrent(sender, this)) {
            return false;
        }
        pruneClearedConnectionsLocked();
        Object key = entry.origin().senderKey();
        SavedRollbackEntry previous = entries.put(key, entry);
        if (previous != null) {
            byCompatList.remove(previous.compatList());
        }
        byCompatList.put(entry.compatList(), entry);
        if (legacyMirror != null && sender.getName() != null) {
            legacyMirror.put(sender.getName(), entry.compatList());
        }
        return true;
    }

    public synchronized List<Object> resolveForCommand(CommandSender sender, Map<String, List<Object>> legacyMirror) {
        if (sender == null) {
            return null;
        }
        pruneClearedConnectionsLocked();
        Object key = SavedOrigin.senderKey(sender);
        SavedRollbackEntry entry = key != null ? entries.get(key) : null;
        if (entry != null) {
            if (!entry.origin().isCurrent(sender, this)) {
                removeEntryLocked(key, entry, sender.getName(), legacyMirror);
                return null;
            }
            if (!(sender instanceof BlockCommandSender) && legacyMirror != null && sender.getName() != null) {
                List<Object> mirrored = legacyMirror.get(sender.getName());
                if (mirrored != null && mirrored != entry.compatList() && !byCompatList.containsKey(mirrored)) {
                    return SavedOrigin.isRuntimeFenceBroken() ? null : mirrored;
                }
            }
            return entry.compatList();
        }
        if (legacyMirror != null && sender.getName() != null) {
            List<Object> mirrored = legacyMirror.get(sender.getName());
            if (mirrored != null && !byCompatList.containsKey(mirrored)) {
                return SavedOrigin.isRuntimeFenceBroken() ? null : mirrored;
            }
        }
        return null;
    }

    public synchronized RollbackRowSnapshot snapshotFor(CommandSender sender, List<Object> savedRollback) {
        if (savedRollback == null) {
            return null;
        }
        SavedRollbackEntry entry = byCompatList.get(savedRollback);
        if (entry == null) {
            return null;
        }
        Object key = SavedOrigin.senderKey(sender);
        if (key == null || entries.get(key) != entry || !entry.origin().isCurrent(sender, this)) {
            return null;
        }
        return entry.snapshot();
    }

    public synchronized boolean isOriginCurrent(CommandSender sender, List<Object> savedRollback) {
        if (sender == null) {
            return false;
        }
        if (savedRollback == null) {
            return !SavedOrigin.isRuntimeFenceBroken();
        }
        SavedRollbackEntry entry = byCompatList.get(savedRollback);
        if (entry != null) {
            return entries.get(entry.origin().senderKey()) == entry && entry.origin().isCurrent(sender, this);
        }
        return !SavedOrigin.isRuntimeFenceBroken();
    }

    public synchronized boolean consumeIfCurrent(CommandSender sender, List<Object> savedRollback, Map<String, List<Object>> legacyMirror) {
        if (sender == null || savedRollback == null) {
            return false;
        }
        pruneClearedConnectionsLocked();
        SavedRollbackEntry registered = byCompatList.get(savedRollback);
        if (registered != null) {
            Object key = SavedOrigin.senderKey(sender);
            if (key == null || entries.get(key) != registered || !registered.origin().isCurrent(sender, this)) {
                return false;
            }
            if (!(sender instanceof BlockCommandSender) && legacyMirror != null && sender.getName() != null) {
                synchronized (legacyMirror) {
                    if (legacyMirror.get(sender.getName()) != savedRollback) {
                        return false;
                    }
                    legacyMirror.remove(sender.getName());
                }
            }
            else if (legacyMirror != null && sender.getName() != null) {
                synchronized (legacyMirror) {
                    if (legacyMirror.get(sender.getName()) == savedRollback) {
                        legacyMirror.remove(sender.getName());
                    }
                }
            }
            entries.remove(key);
            byCompatList.remove(savedRollback);
            return true;
        }

        if (SavedOrigin.isRuntimeFenceBroken() || legacyMirror == null || sender.getName() == null) {
            return false;
        }
        synchronized (legacyMirror) {
            if (legacyMirror.get(sender.getName()) != savedRollback) {
                return false;
            }
            legacyMirror.remove(sender.getName());
            return true;
        }
    }

    public synchronized void clearConnection(Player player, Map<String, List<Object>> legacyMirror) {
        if (player == null) {
            return;
        }
        pruneClearedConnectionsLocked();
        SavedOrigin.PlayerConnectionKey key = new SavedOrigin.PlayerConnectionKey(player);
        SavedRollbackEntry removed = entries.remove(key);
        if (removed != null) {
            byCompatList.remove(removed.compatList());
            if (legacyMirror != null && player.getName() != null) {
                synchronized (legacyMirror) {
                    if (legacyMirror.get(player.getName()) == removed.compatList()) {
                        legacyMirror.remove(player.getName());
                    }
                }
            }
        }
    }

    public synchronized void clearAll(Map<String, List<Object>> legacyMirror) {
        generation++;
        entries.clear();
        byCompatList.clear();
        if (legacyMirror != null) {
            legacyMirror.clear();
        }
    }

    private void removeEntryLocked(Object key, SavedRollbackEntry entry, String senderName, Map<String, List<Object>> legacyMirror) {
        entries.remove(key);
        byCompatList.remove(entry.compatList());
        if (legacyMirror != null && senderName != null) {
            synchronized (legacyMirror) {
                if (legacyMirror.get(senderName) == entry.compatList()) {
                    legacyMirror.remove(senderName);
                }
            }
        }
    }

    private void pruneClearedConnectionsLocked() {
        Iterator<Map.Entry<Object, SavedRollbackEntry>> iterator = entries.entrySet().iterator();
        while (iterator.hasNext()) {
            Map.Entry<Object, SavedRollbackEntry> mapEntry = iterator.next();
            Object key = mapEntry.getKey();
            if (key instanceof SavedOrigin.PlayerConnectionKey && ((SavedOrigin.PlayerConnectionKey) key).isCleared()) {
                byCompatList.remove(mapEntry.getValue().compatList());
                iterator.remove();
            }
        }
    }
}
