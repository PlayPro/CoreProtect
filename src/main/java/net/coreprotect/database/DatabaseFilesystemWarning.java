package net.coreprotect.database;

import java.nio.file.FileStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Set;

import net.coreprotect.utility.Chat;
import net.coreprotect.utility.Color;

public final class DatabaseFilesystemWarning {

    private static final Set<String> WSL_WINDOWS_FILESYSTEMS = Set.of("9p", "drvfs");
    private static final Set<String> UNSUPPORTED_SHARED_FILESYSTEMS = Set.of(
            "nfs", "nfs4", "cifs", "smb", "smb2", "smb3", "smbfs",
            "sshfs", "fuse.sshfs", "vboxsf", "afs", "glusterfs", "ceph",
            "fuse.gcsfuse", "fuse.s3fs"
    );

    private DatabaseFilesystemWarning() {
        throw new IllegalStateException("Utility class");
    }

    public static String detectFileSystemType(Path databasePath) {
        if (databasePath == null) {
            return null;
        }
        Path probe = databasePath.toAbsolutePath().normalize();
        while (probe != null && !Files.exists(probe)) {
            probe = probe.getParent();
        }
        if (probe == null) {
            return null;
        }
        try {
            FileStore store = Files.getFileStore(probe);
            return store == null ? null : store.type();
        }
        catch (Exception ignored) {
            return null;
        }
    }

    public static String warningMessage(DatabaseType type, Path databasePath) {
        if (type == null || !type.isEmbedded() || databasePath == null) {
            return null;
        }
        return warningMessage(type.getDisplayName(), databasePath, detectFileSystemType(databasePath));
    }

    public static String warningMessage(String backendName, Path databasePath, String fileSystemType) {
        if (backendName == null || backendName.isBlank() || databasePath == null || fileSystemType == null) {
            return null;
        }
        String trimmedType = fileSystemType.trim();
        String normalized = trimmedType.toLowerCase(Locale.ROOT);
        if (normalized.isEmpty()) {
            return null;
        }
        Path displayPath = databasePath.toAbsolutePath().normalize();
        if (WSL_WINDOWS_FILESYSTEMS.contains(normalized)) {
            return backendName + " database at " + displayPath
                    + " is stored on a WSL Windows-mounted filesystem (" + trimmedType
                    + "). Embedded databases are unsupported over WSL 9P/DrvFs and may cause disk I/O errors, lag, or corruption."
                    + " Move the server/database to a native Linux filesystem (outside /mnt) or use MySQL/ClickHouse.";
        }
        if (UNSUPPORTED_SHARED_FILESYSTEMS.contains(normalized)) {
            return backendName + " database at " + displayPath
                    + " is stored on a network or shared filesystem (" + trimmedType
                    + "). Embedded databases are unreliable on this filesystem and may cause disk I/O errors, locking issues, or corruption."
                    + " Move the database to a local filesystem or use MySQL/ClickHouse.";
        }
        return null;
    }

    public static void warnIfUnsupported(DatabaseType type, Path databasePath) {
        if (type == null || !type.isEmbedded() || databasePath == null) {
            return;
        }
        warnIfUnsupported(type, databasePath, detectFileSystemType(databasePath));
    }

    public static void warnIfUnsupported(DatabaseType type, Path databasePath, String fileSystemType) {
        if (type == null || !type.isEmbedded() || databasePath == null) {
            return;
        }
        String warning = warningMessage(type.getDisplayName(), databasePath, fileSystemType);
        if (warning != null) {
            Chat.sendConsoleMessage(Color.YELLOW + "[CoreProtect] " + warning);
        }
    }
}
