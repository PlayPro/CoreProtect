package net.coreprotect.patch;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.TimeUnit;

import net.coreprotect.config.Config;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.consumer.Consumer;
import net.coreprotect.database.Database;
import net.coreprotect.database.DatabaseType;
import net.coreprotect.language.Phrase;
import net.coreprotect.patch.script.PatchScript;
import net.coreprotect.patch.script.__2_10_0;
import net.coreprotect.patch.script.__2_11_0;
import net.coreprotect.patch.script.__2_15_0;
import net.coreprotect.patch.script.__2_16_0;
import net.coreprotect.patch.script.__2_17_0;
import net.coreprotect.patch.script.__2_18_0;
import net.coreprotect.patch.script.__2_18_1;
import net.coreprotect.patch.script.__2_19_0;
import net.coreprotect.patch.script.__2_20_0;
import net.coreprotect.patch.script.__2_21_0;
import net.coreprotect.patch.script.__2_22_0;
import net.coreprotect.patch.script.__2_23_0;
import net.coreprotect.patch.script.__2_23_1;
import net.coreprotect.patch.script.__2_24_0;
import net.coreprotect.patch.script.__2_24_1;
import net.coreprotect.patch.script.__2_25_0;
import net.coreprotect.patch.script.__2_25_1;
import net.coreprotect.patch.script.__2_25_2;
import net.coreprotect.patch.script.__2_26_0;
import net.coreprotect.patch.script.__2_5_0;
import net.coreprotect.patch.script.__2_6_0;
import net.coreprotect.utility.Chat;
import net.coreprotect.utility.Color;
import net.coreprotect.utility.ErrorReporter;
import net.coreprotect.utility.VersionUtils;

public class Patch {

    private static final BuildVersion MINIMUM_SUPPORTED_VERSION = BuildVersion.parse("2.0.0");
    private static final BuildVersion V2_24_0 = BuildVersion.parse("2.24.0");
    private static final List<PatchScript> PATCH_SCRIPTS = sortedPatchScripts(
            new __2_5_0(),
            new __2_6_0(),
            new __2_10_0(),
            new __2_11_0(),
            new __2_15_0(),
            new __2_16_0(),
            new __2_17_0(),
            new __2_18_0(),
            new __2_18_1(),
            new __2_19_0(),
            new __2_20_0(),
            new __2_21_0(),
            new __2_22_0(),
            new __2_23_0(),
            new __2_23_1(),
            new __2_24_0(),
            new __2_24_1(),
            new __2_25_0(),
            new __2_25_1(),
            new __2_25_2(),
            new __2_26_0());
    private static final long CONNECTION_DRAIN_TIMEOUT_MILLIS = 10_000L;
    private static volatile boolean patching = false;
    private static volatile boolean patchNotification = false;
    private static volatile Integer[] firstVersion = null;

    private static List<PatchScript> sortedPatchScripts(PatchScript... scripts) {
        List<PatchScript> sorted = new ArrayList<>(Arrays.asList(scripts));
        sorted.sort(Comparator.comparing(script -> BuildVersion.parse(script.version())));
        return List.copyOf(sorted);
    }

    static List<PatchScript> getPatchScripts() {
        return PATCH_SCRIPTS;
    }

    public static boolean continuePatch() {
        return patching && ConfigHandler.serverRunning && !Thread.currentThread().isInterrupted();
    }

    public static String getFirstVersion() {
        String result = "";
        if (firstVersion != null && firstVersion.length >= 3) {
            if (firstVersion[0] == 0 && firstVersion[1] == 0 && firstVersion[2] == 0) {
                String pluginVersion = VersionUtils.getPluginVersion();
                result = pluginVersion != null ? pluginVersion : "";
            }
            else {
                result = formatDisplayVersion(firstVersion);
            }
        }
        return result;
    }

    static String formatDisplayVersion(Integer[] version) {
        if (version == null) {
            return "";
        }
        StringBuilder builder = new StringBuilder();
        for (int i = 1; i < version.length; i++) {
            if (i > 1) {
                builder.append('.');
            }
            builder.append(version[i] != null ? version[i] : 0);
        }
        return builder.toString();
    }

    static String formatDisplayVersion(BuildVersion version) {
        if (version == null) {
            return "";
        }
        String base = formatDisplayVersion(version.toIntegerArray());
        String display = version.display();
        int plusIndex = display.indexOf('+');
        int preMetadataEnd = plusIndex >= 0 ? plusIndex : display.length();
        int dashIndex = display.indexOf('-');
        if (dashIndex >= 0 && dashIndex < preMetadataEnd) {
            return base + display.substring(dashIndex, preMetadataEnd);
        }
        return base;
    }

    public static Integer[] getDatabaseVersion(Connection connection, boolean lastVersion) throws SQLException {
        return getDatabaseVersion(connection, ConfigHandler.prefix, lastVersion);
    }

    public static Integer[] getDatabaseVersion(Connection connection, String tablePrefix, boolean lastVersion) throws SQLException {
        BuildVersion version = getDatabaseBuildVersion(connection, tablePrefix, lastVersion);
        return version != null ? version.toIntegerArray() : new Integer[] { 0, 0, 0 };
    }

    private static BuildVersion getDatabaseBuildVersion(Connection connection, String tablePrefix, boolean lastVersion) throws SQLException {
        String query = "SELECT version FROM " + tablePrefix + "version ORDER BY rowid " + (lastVersion ? "DESC" : "ASC") + " LIMIT 1";
        try (Statement statement = connection.createStatement(); ResultSet rows = statement.executeQuery(query)) {
            if (!rows.next()) {
                return null;
            }
            try {
                return BuildVersion.parseDatabaseVersion(rows.getString("version"));
            }
            catch (IllegalArgumentException exception) {
                throw new SQLException("Invalid recorded database version", exception);
            }
        }
    }

    static boolean isPatchEligible(PatchScript script, BuildVersion last, BuildVersion current) {
        BuildVersion minimumPluginVersion = BuildVersion.parse(script.minimumPluginVersion());
        BuildVersion scriptVersion = BuildVersion.parse(script.version());
        return minimumPluginVersion.compareTo(current) <= 0
                && (last == null || scriptVersion.compareTo(last) > 0);
    }

    public static void processConsumer() {
        try {
            Chat.console(Phrase.build(Phrase.PATCH_PROCESSING));
            Consumer.setMaintenancePaused(false);
            Thread.sleep(1000);
            while (Consumer.isPaused) {
                Thread.sleep(500);
            }
        }
        catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        catch (Exception e) {
            ErrorReporter.report(e);
        }
    }

    static int runPatcher(Integer[] lastVersion, Integer[] version) {
        BuildVersion last = BuildVersion.parseDatabaseVersion(VersionUtils.formatInternalVersion(lastVersion));
        BuildVersion current = BuildVersion.parse(VersionUtils.formatInternalVersion(version));
        return runPatcher(last, current, getPatchScripts());
    }

    static int runPatcher(BuildVersion lastVersion, BuildVersion version) {
        return runPatcher(lastVersion, version, getPatchScripts());
    }

    static int runPatcher(BuildVersion lastVersion, BuildVersion version, List<PatchScript> scripts) {
        patching = true;
        try {
            Consumer.lockDatabaseMaintenanceInterruptibly();
            try {
                if (!continuePatch() || !Database.awaitConnectionDrain(CONNECTION_DRAIN_TIMEOUT_MILLIS)) {
                    return -1;
                }
                try (Connection connection = Database.getConnection(true, 0);
                        Database.LockBinding boundLock = Database.bindLockConnection(connection)) {
                    if (connection == null) {
                        return -1;
                    }
                    try (Statement statement = connection.createStatement()) {
                        return runPatches(connection, statement, lastVersion, version, scripts);
                    }
                }
            }
            finally {
                Consumer.unlockDatabaseMaintenance();
            }
        }
        catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return -1;
        }
        catch (Exception e) {
            ErrorReporter.report(e);
            return -1;
        }
        finally {
            patching = false;
        }
    }

    private static int runPatches(Connection connection, Statement statement, BuildVersion lastVersion, BuildVersion version, List<PatchScript> scripts) throws SQLException {
        DatabaseType databaseType = resolveDatabaseType();
        if (databaseType.isSQLite() && Database.hasActiveRelationalLock()) {
            Database.revalidateRelationalDatabaseLock();
            try {
                int result = Database.runSchemaChange(connection, schemaConnection -> {
                    try (Statement txStatement = schemaConnection.createStatement()) {
                        int stepResult = executePatchScripts(txStatement, databaseType, lastVersion, version, scripts, false, false);
                        if (stepResult < 0 || !continuePatch()) {
                            throw new PatchStepFailedException();
                        }
                        insertDatabaseVersion(schemaConnection, version.display());
                        return stepResult;
                    }
                });
                Database.revalidateRelationalDatabaseLock();
                return result;
            }
            catch (PatchStepFailedException ignored) {
                if (!Database.isRelationalLockLost()) {
                    try {
                        Database.revalidateRelationalDatabaseLock();
                    }
                    catch (Exception lockFailure) {
                        if (Database.isLockOwnershipFailure(lockFailure)) {
                            throw lockFailure;
                        }
                        ErrorReporter.report(lockFailure);
                    }
                }
                return -1;
            }
        }

        if (databaseType.isSQLite() || databaseType.isDuckDB()) {
            boolean hasDuckDbLock = databaseType.isDuckDB() && Database.hasActiveRelationalLock();
            if (hasDuckDbLock) {
                Database.revalidateRelationalDatabaseLock();
            }
            boolean wasAutoCommit = connection.getAutoCommit();
            boolean restoreAutoCommit = false;
            boolean committed = false;
            Throwable primaryFailure = null;
            try {
                if (wasAutoCommit) {
                    connection.setAutoCommit(false);
                    restoreAutoCommit = true;
                }
                int result = executePatchScripts(statement, databaseType, lastVersion, version, scripts, false, false);
                if (result < 0 || !continuePatch()) {
                    if (wasAutoCommit) {
                        rollbackQuietly(connection, null);
                    }
                    return -1;
                }
                Database.recordDatabaseVersion(statement, version.display());
                if (wasAutoCommit) {
                    connection.commit();
                    committed = true;
                }
                if (hasDuckDbLock) {
                    Database.revalidateRelationalDatabaseLock();
                }
                return result;
            }
            catch (Throwable failure) {
                primaryFailure = failure;
                if (wasAutoCommit && !committed) {
                    rollbackQuietly(connection, failure);
                }
                if (failure instanceof SQLException) {
                    throw (SQLException) failure;
                }
                if (failure instanceof RuntimeException) {
                    throw (RuntimeException) failure;
                }
                if (failure instanceof Error) {
                    throw (Error) failure;
                }
                throw new SQLException("Database patch failed", failure);
            }
            finally {
                if (restoreAutoCommit) {
                    restoreAutoCommit(connection, primaryFailure);
                }
            }
        }

        int result = executePatchScripts(statement, databaseType, lastVersion, version, scripts, true, databaseType.isMySQL());
        if (result < 0 || !continuePatch()) {
            return -1;
        }
        Database.revalidateRelationalDatabaseLock();
        Database.recordDatabaseVersion(statement, version.display());
        Database.revalidateRelationalDatabaseLock();
        return result;
    }

    private static int executePatchScripts(Statement statement, DatabaseType databaseType, BuildVersion lastVersion, BuildVersion version,
            List<PatchScript> scripts, boolean revalidationPerStep, boolean recordIntermediateOnFailure) throws SQLException {
        boolean patched = false;
        BuildVersion newVersion = lastVersion;

        for (PatchScript script : scripts) {
            BuildVersion scriptVersion = BuildVersion.parse(script.version());
            if ((databaseType.isDuckDB() || databaseType.isClickHouse())
                    && scriptVersion.compareTo(V2_24_0) < 0) {
                continue;
            }
            if (!isPatchEligible(script, newVersion, version)) {
                continue;
            }
            if (!continuePatch()) {
                return -1;
            }

            boolean success = false;
            try {
                Chat.console("-----");
                Chat.console(Phrase.build(Phrase.PATCH_STARTED, formatPatchVersionLabel(scriptVersion)));
                Chat.console("-----");
                if (revalidationPerStep) {
                    Database.revalidateRelationalDatabaseLock();
                }
                success = script.apply(statement, databaseType);
            }
            catch (Exception e) {
                if (Database.isLockOwnershipFailure(e)) {
                    throw e;
                }
                ErrorReporter.report(e);
            }
            if (revalidationPerStep) {
                Database.revalidateRelationalDatabaseLock();
            }

            if (!continuePatch()) {
                return -1;
            }
            if (!success) {
                if (recordIntermediateOnFailure && patched) {
                    Database.revalidateRelationalDatabaseLock();
                    Database.recordDatabaseVersion(statement, newVersion.display());
                    Database.revalidateRelationalDatabaseLock();
                }
                return -1;
            }
            patched = true;
            newVersion = scriptVersion;
        }

        return patched ? 1 : 0;
    }

    private static DatabaseType resolveDatabaseType() {
        if (ConfigHandler.databaseType != null) {
            return ConfigHandler.databaseType;
        }
        return Config.getGlobal().MYSQL ? DatabaseType.MYSQL : DatabaseType.SQLITE;
    }

    private static String formatPatchVersionLabel(BuildVersion scriptVersion) {
        List<Integer> components = scriptVersion.components();
        int minor = components.size() > 1 ? components.get(1) : 0;
        int revision = components.size() > 2 ? components.get(2) : 0;
        StringBuilder label = new StringBuilder("v").append(minor).append('.').append(revision);
        for (int i = 3; i < components.size(); i++) {
            label.append('.').append(components.get(i));
        }
        return label.toString();
    }

    private static void insertDatabaseVersion(Connection connection, String version) throws SQLException {
        int timestamp = (int) (System.currentTimeMillis() / 1000L);
        try (PreparedStatement insert = connection.prepareStatement(
                "INSERT INTO " + ConfigHandler.prefix + "version (time,version) VALUES (?,?)")) {
            insert.setInt(1, timestamp);
            insert.setString(2, version);
            insert.executeUpdate();
        }
    }

    private static void rollbackQuietly(Connection connection, Throwable primaryFailure) {
        try {
            connection.rollback();
        }
        catch (Throwable rollbackFailure) {
            if (primaryFailure != null) {
                primaryFailure.addSuppressed(rollbackFailure);
            }
            else if (rollbackFailure instanceof Exception) {
                ErrorReporter.report((Exception) rollbackFailure);
            }
        }
    }

    private static void restoreAutoCommit(Connection connection, Throwable primaryFailure) throws SQLException {
        try {
            connection.setAutoCommit(true);
        }
        catch (Throwable restoreFailure) {
            if (primaryFailure != null) {
                primaryFailure.addSuppressed(restoreFailure);
            }
            else if (restoreFailure instanceof SQLException) {
                throw (SQLException) restoreFailure;
            }
            else if (restoreFailure instanceof RuntimeException) {
                throw (RuntimeException) restoreFailure;
            }
            else if (restoreFailure instanceof Error) {
                throw (Error) restoreFailure;
            }
            else {
                throw new SQLException("Unable to restore auto-commit after database patch", restoreFailure);
            }
        }
    }

    public static BuildVersion currentPluginBuildVersion() {
        Integer[] internalVersion = VersionUtils.getInternalPluginVersion();
        String baseNumeric = VersionUtils.formatInternalVersion(internalVersion);
        String strippedVersion = VersionUtils.getPluginVersion();
        String rawVersion = VersionUtils.getRawPluginVersion();

        String preRelease = "";
        if (rawVersion != null) {
            String rawStripped = stripPreReleaseAndBuild(rawVersion);
            if (strippedVersion != null
                    && strippedVersion.trim().equals(rawStripped)
                    && matchesEditionNumeric(rawStripped, internalVersion)) {
                preRelease = extractPreRelease(rawVersion);
            }
        }

        String branch = VersionUtils.getBranch();
        if (branch == null) {
            branch = ConfigHandler.EDITION_BRANCH;
        }
        if (preRelease.isEmpty() && branch != null && branch.contains("-dev")) {
            preRelease = "-dev";
        }
        return BuildVersion.parse(baseNumeric + preRelease);
    }

    private static String stripPreReleaseAndBuild(String version) {
        if (version == null) {
            return "";
        }
        String trimmed = version.trim();
        int dashIndex = trimmed.indexOf('-');
        int plusIndex = trimmed.indexOf('+');
        int cutIndex = -1;
        if (dashIndex >= 0 && plusIndex >= 0) {
            cutIndex = Math.min(dashIndex, plusIndex);
        }
        else if (dashIndex >= 0) {
            cutIndex = dashIndex;
        }
        else if (plusIndex >= 0) {
            cutIndex = plusIndex;
        }
        return (cutIndex >= 0 ? trimmed.substring(0, cutIndex) : trimmed).trim();
    }

    private static String extractPreRelease(String version) {
        if (version == null) {
            return "";
        }
        String trimmed = version.trim();
        int plusIndex = trimmed.indexOf('+');
        String beforeMetadata = plusIndex >= 0 ? trimmed.substring(0, plusIndex) : trimmed;
        int dashIndex = beforeMetadata.indexOf('-');
        return dashIndex >= 0 ? beforeMetadata.substring(dashIndex) : "";
    }

    private static boolean matchesEditionNumeric(String strippedVersion, Integer[] internalVersion) {
        if (strippedVersion == null || strippedVersion.isEmpty()
                || internalVersion == null || internalVersion.length < 3
                || internalVersion[0] == null || internalVersion[0] != ConfigHandler.EDITION_VERSION) {
            return false;
        }
        String[] parts = strippedVersion.split("\\.");
        int expectedLength = Math.max(3, parts.length + 1);
        if (internalVersion.length != expectedLength) {
            return false;
        }
        for (int i = 1; i < expectedLength; i++) {
            int expectedSegment = 0;
            if (i - 1 < parts.length) {
                String part = parts[i - 1];
                if (part.isEmpty()) {
                    return false;
                }
                for (int c = 0; c < part.length(); c++) {
                    if (part.charAt(c) < '0' || part.charAt(c) > '9') {
                        return false;
                    }
                }
                try {
                    expectedSegment = Integer.parseInt(part);
                }
                catch (NumberFormatException exception) {
                    return false;
                }
            }
            if (internalVersion[i] == null || internalVersion[i] != expectedSegment) {
                return false;
            }
        }
        return true;
    }

    public static synchronized boolean versionCheck(boolean startup) {
        if (ConfigHandler.converterRunning) {
            return false;
        }
        try {
            BuildVersion currentVersion = currentPluginBuildVersion();
            return versionCheckInternal(currentVersion, startup);
        }
        catch (Exception e) {
            ErrorReporter.report(e);
            return false;
        }
    }

    static synchronized boolean versionCheckFor(BuildVersion currentVersion, boolean startup) {
        if (ConfigHandler.converterRunning) {
            return false;
        }
        try {
            return versionCheckInternal(currentVersion, startup);
        }
        catch (Exception e) {
            ErrorReporter.report(e);
            return false;
        }
    }

    private static boolean versionCheckInternal(BuildVersion currentVersion, boolean startup) throws SQLException {
        Database.revalidateRelationalDatabaseLock();
        BuildVersion lastVersion;
        try (Connection connection = Database.getConnection(true, 0);
                Database.LockBinding boundLock = Database.bindLockConnection(connection)) {
            if (connection == null) {
                return false;
            }
            BuildVersion oldestVersion = getDatabaseBuildVersion(connection, ConfigHandler.prefix, false);
            lastVersion = getDatabaseBuildVersion(connection, ConfigHandler.prefix, true);
            firstVersion = oldestVersion != null ? oldestVersion.toIntegerArray() : new Integer[] { 0, 0, 0 };
            if (lastVersion == null) {
                Database.revalidateRelationalDatabaseLock();
                try (Statement statement = connection.createStatement()) {
                    Database.recordDatabaseVersion(statement, currentVersion.display());
                }
                Database.revalidateRelationalDatabaseLock();
                return true;
            }
        }

        if (lastVersion.compareTo(currentVersion) < 0) {
            if (lastVersion.compareTo(MINIMUM_SUPPORTED_VERSION) < 0) {
                Chat.sendConsoleMessage("§c[CoreProtect] " + Phrase.build(Phrase.PATCH_OUTDATED_1, "v" + MINIMUM_SUPPORTED_VERSION.display()));
                Chat.sendConsoleMessage("§c[CoreProtect] " + Phrase.build(Phrase.PATCH_OUTDATED_2));
                return false;
            }

            return startPatch(lastVersion, currentVersion, startup);
        }
        else if (lastVersion.compareTo(currentVersion) > 0) {
            Chat.sendConsoleMessage(Color.RED + "[CoreProtect] " + Phrase.build(Phrase.VERSION_REQUIRED, "CoreProtect", "v" + formatDisplayVersion(lastVersion)));
            return false;
        }
        Database.revalidateRelationalDatabaseLock();
        return true;
    }

    private static boolean startPatch(BuildVersion lastVersion, BuildVersion currentVersion, boolean startup) {
        ConfigHandler.converterRunning = true;
        boolean handedOff = false;
        try {
            Consumer.setMaintenancePaused(true);
            handedOff = true;
            return completePatch(lastVersion, currentVersion, startup);
        }
        finally {
            if (!handedOff) {
                finishPatch(false);
            }
        }
    }

    private static boolean completePatch(BuildVersion lastVersion, BuildVersion currentVersion, boolean startup) {
        int completed = -1;
        Thread statusThread = null;
        try {
            statusThread = new Thread(Patch::reportProgress, "CoreProtect-PatchStatus");
            statusThread.setDaemon(true);
            statusThread.start();
            completed = runPatcher(lastVersion, currentVersion);
            if (completed < 0) {
                Chat.console(Phrase.build(Phrase.PATCH_INTERRUPTED));
                return false;
            }
            if (completed > 0) {
                if (startup) {
                    processConsumer();
                }
                Chat.console("-----");
                Chat.console(Phrase.build(Phrase.PATCH_SUCCESS, "v" + VersionUtils.getPluginVersion()));
                Chat.console("-----");
            }
            return true;
        }
        finally {
            try {
                if (statusThread != null) {
                    statusThread.interrupt();
                }
            }
            finally {
                finishPatch(completed >= 0);
            }
        }
    }

    private static void finishPatch(boolean succeeded) {
        try {
            if (!succeeded) {
                Consumer.requireDatabaseReload();
            }
            Consumer.setMaintenancePaused(false);
        }
        finally {
            ConfigHandler.converterRunning = false;
        }
    }

    private static void reportProgress() {
        try {
            long nextAlert = System.nanoTime() + TimeUnit.SECONDS.toNanos(patchNotification ? 30L : 10L);
            while (!Thread.currentThread().isInterrupted()) {
                if (System.nanoTime() >= nextAlert) {
                    Chat.console(Phrase.build(Phrase.PATCH_UPGRADING));
                    patchNotification = true;
                    nextAlert = System.nanoTime() + TimeUnit.SECONDS.toNanos(30L);
                }
                Thread.sleep(1000L);
            }
        }
        catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static final class PatchStepFailedException extends RuntimeException {

        private static final long serialVersionUID = 1L;
    }
}
