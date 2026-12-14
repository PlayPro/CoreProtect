package net.coreprotect.services;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/** Prevents a new classloader from silently starting after an incomplete drain. */
public final class PluginDataGuard {
    private final Path marker;
    private final FileChannel lockChannel;
    private final FileLock lock;
    private boolean closed;

    private PluginDataGuard(Path marker, FileChannel lockChannel, FileLock lock) {
        this.marker = marker;
        this.lockChannel = lockChannel;
        this.lock = lock;
    }

    public static PluginDataGuard acquire(Path dataDirectory) throws IOException {
        Files.createDirectories(dataDirectory);
        Path marker = dataDirectory.resolve("unclean-shutdown.lock");
        FileChannel channel = FileChannel.open(dataDirectory.resolve("instance.lock"),
                StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        FileLock held = null;
        try {
            try {
                held = channel.tryLock();
            }
            catch (OverlappingFileLockException e) {
                throw new IOException("Another CoreProtect instance is using this data directory", e);
            }
            if (held == null) {
                throw new IOException("Another CoreProtect instance is using this data directory");
            }
            if (Files.exists(marker)) {
                throw new IOException("Previous CoreProtect shutdown did not finish cleanly: " + marker);
            }
            try (FileChannel journal = FileChannel.open(marker, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
                ByteBuffer message = StandardCharsets.UTF_8.encode("CoreProtect was running or did not complete its shutdown. Inspect logs and backups before removing this file.\n");
                while (message.hasRemaining()) {
                    journal.write(message);
                }
                journal.force(true);
            }
            return new PluginDataGuard(marker, channel, held);
        }
        catch (IOException | RuntimeException e) {
            if (held != null) {
                try {
                    held.release();
                }
                catch (IOException releaseError) {
                    e.addSuppressed(releaseError);
                }
            }
            try {
                channel.close();
            }
            catch (IOException closeError) {
                e.addSuppressed(closeError);
            }
            throw e;
        }
    }

    /** A failed shutdown deliberately keeps the marker for the next load. */
    public synchronized void close(boolean clean) throws IOException {
        if (closed) {
            return;
        }
        closed = true;
        IOException failure = null;
        if (clean) {
            try {
                Files.deleteIfExists(marker);
            }
            catch (IOException e) {
                failure = e;
            }
        }
        try {
            lock.release();
        }
        catch (IOException e) {
            if (failure == null) failure = e;
            else failure.addSuppressed(e);
        }
        try {
            lockChannel.close();
        }
        catch (IOException e) {
            if (failure == null) failure = e;
            else failure.addSuppressed(e);
        }
        if (failure != null) {
            throw failure;
        }
    }
}
