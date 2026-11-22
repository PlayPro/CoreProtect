package net.coreprotect.database.clickhouse;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Objects;
import java.util.UUID;

public final class ClickHouseWriterRegistration implements AutoCloseable {

    private static final String WRITER_FILE = ".clickhouse-writer";

    private final Path writerFile;
    private FileChannel writerChannel;
    private FileLock writerLock;
    private boolean acquired;
    private boolean closed;
    private volatile CatalogAccess catalog;
    private volatile boolean catalogOwnershipLost;
    private volatile boolean localOwnershipLost;

    ClickHouseWriterRegistration(Path controlDirectory) {
        writerFile = Objects.requireNonNull(controlDirectory, "controlDirectory").resolve(WRITER_FILE);
    }

    synchronized void acquire() throws SQLException {
        ensureOpen();
        if (writerLock != null && writerLock.isValid()) {
            return;
        }
        try {
            Files.createDirectories(writerFile.toAbsolutePath().getParent());
            FileChannel channel = FileChannel.open(writerFile, StandardOpenOption.CREATE, StandardOpenOption.READ, StandardOpenOption.WRITE);
            try {
                FileLock lock = tryLock(channel);
                writerChannel = channel;
                writerLock = lock;
                acquired = true;
            }
            catch (IOException | SQLException | RuntimeException | Error failure) {
                try {
                    channel.close();
                }
                catch (IOException closeFailure) {
                    failure.addSuppressed(closeFailure);
                }
                throw failure;
            }
        }
        catch (IOException exception) {
            throw new SQLException("Failed to open the local ClickHouse writer registration", exception);
        }
    }

    private static FileLock tryLock(FileChannel channel) throws IOException, SQLException {
        FileLock lock;
        try {
            lock = channel.tryLock();
        }
        catch (OverlappingFileLockException exception) {
            throw new SQLException("This CoreProtect installation already has an active ClickHouse writer", exception);
        }
        if (lock == null) {
            throw new SQLException("This CoreProtect installation already has an active ClickHouse writer");
        }
        return lock;
    }

    synchronized UUID schemaOwner() throws SQLException {
        UUID stored = lookupGateOwner();
        try {
            Object fileKey = Files.readAttributes(writerFile, java.nio.file.attribute.BasicFileAttributes.class).fileKey();
            String identity = stored + "\n" + writerFile.toRealPath() + "\n" + fileKey;
            return UUID.nameUUIDFromBytes(identity.getBytes(StandardCharsets.UTF_8));
        }
        catch (IOException exception) {
            throw new SQLException("Unable to read ClickHouse schema owner identity", exception);
        }
    }

    synchronized UUID lookupGateOwner() throws SQLException {
        ensureOwned();
        try {
            if (writerChannel.size() == 0) {
                ByteBuffer value = StandardCharsets.US_ASCII.encode(UUID.randomUUID().toString());
                writerChannel.position(0);
                while (value.hasRemaining()) {
                    writerChannel.write(value);
                }
                writerChannel.force(true);
            }
            if (writerChannel.size() != 36) {
                throw new SQLException("Invalid ClickHouse schema owner identity in " + writerFile);
            }
            ByteBuffer value = ByteBuffer.allocate(36);
            writerChannel.position(0);
            while (value.hasRemaining() && writerChannel.read(value) >= 0) {
            }
            value.flip();
            return UUID.fromString(StandardCharsets.US_ASCII.decode(value).toString());
        }
        catch (IOException | IllegalArgumentException exception) {
            throw new SQLException("Unable to read ClickHouse writer identity", exception);
        }
    }

    void verifyOwned() throws SQLException {
        verifyWriteOwnership();
    }

    synchronized void ensureOwned() throws SQLException {
        ensureOpen();
        if (writerLock == null || !writerLock.isValid()) {
            if (acquired) {
                localOwnershipLost = true;
            }
            throw new OwnershipException("ClickHouse writer registration is not owned by this CoreProtect installation");
        }
    }

    void bindCatalog(ClickHouseJdbc jdbc, String database, String prefix, ClickHouseCatalogLock exclusiveLock) {
        catalog = new CatalogAccess(Objects.requireNonNull(jdbc, "jdbc"), Objects.requireNonNull(database, "database"),
                ClickHouseIdentifiers.requirePrefix(prefix), exclusiveLock);
    }

    public boolean hasExclusiveCatalogLock() {
        CatalogAccess access = catalog;
        return access != null && access.exclusiveLock != null;
    }

    public boolean catalogOwnershipLost() {
        return catalogOwnershipLost;
    }

    public synchronized boolean ownershipLost() {
        if (catalogOwnershipLost || localOwnershipLost) {
            return true;
        }
        if (acquired && !closed && (writerLock == null || !writerLock.isValid())) {
            localOwnershipLost = true;
            return true;
        }
        return false;
    }

    public void verifyWriteOwnership() throws SQLException {
        ensureOwned();
        CatalogAccess access = catalog;
        if (access != null) {
            requireCatalogOwnership();
            try (Connection connection = access.jdbc.openAuxiliaryConnection()) {
                verifyCatalog(connection, access);
            }
        }
    }

    public void verifyWriteOwnership(Connection connection) throws SQLException {
        Objects.requireNonNull(connection, "connection");
        ensureOwned();
        CatalogAccess access = catalog;
        if (access != null) {
            requireCatalogOwnership();
            verifyCatalog(connection, access);
        }
    }

    private void requireCatalogOwnership() throws ClickHouseCatalogLock.OwnershipException {
        if (catalogOwnershipLost) {
            throw new ClickHouseCatalogLock.OwnershipException("CoreProtect lost ClickHouse write ownership.");
        }
    }

    private void verifyCatalog(Connection connection, CatalogAccess access) throws SQLException {
        try {
            if (access.exclusiveLock == null) {
                ClickHouseCatalogLock.requireSharedAccess(connection, access.database, access.prefix);
            }
            else {
                access.exclusiveLock.verify(connection);
            }
        }
        catch (ClickHouseCatalogLock.OwnershipException exception) {
            catalogOwnershipLost = true;
            throw exception;
        }
    }

    private static final class CatalogAccess {

        private final ClickHouseJdbc jdbc;
        private final String database;
        private final String prefix;
        private final ClickHouseCatalogLock exclusiveLock;

        private CatalogAccess(ClickHouseJdbc jdbc, String database, String prefix, ClickHouseCatalogLock exclusiveLock) {
            this.jdbc = jdbc;
            this.database = database;
            this.prefix = prefix;
            this.exclusiveLock = exclusiveLock;
        }
    }

    @Override
    public synchronized void close() throws SQLException {
        if (closed) {
            return;
        }
        IOException failure = null;
        try {
            if (writerLock != null) {
                writerLock.release();
            }
        }
        catch (IOException exception) {
            failure = exception;
        }
        try {
            if (writerChannel != null) {
                writerChannel.close();
            }
        }
        catch (IOException exception) {
            if (failure == null) {
                failure = exception;
            }
            else {
                failure.addSuppressed(exception);
            }
        }
        finally {
            writerLock = null;
            writerChannel = null;
            closed = true;
        }
        if (failure != null) {
            throw new SQLException("Failed to close the local ClickHouse writer registration", failure);
        }
    }

    private void ensureOpen() {
        if (closed) {
            throw new IllegalStateException("ClickHouse writer registration is closed");
        }
    }

    static final class OwnershipException extends SQLException {

        private static final long serialVersionUID = 1L;

        private OwnershipException(String message) {
            super(message);
        }
    }

}
