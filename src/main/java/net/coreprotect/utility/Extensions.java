package net.coreprotect.utility;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

import org.bukkit.command.CommandSender;

import net.coreprotect.language.Phrase;

public class Extensions {

    private static final String DATABASE_MIGRATION_CLASS = "net.coreprotect.utility.extensions.DatabaseMigration";

    private Extensions() {
        throw new IllegalStateException("Utility class");
    }

    public static void startBackgroundService() {
        invokeBackgroundService("start");
    }

    public static void stopBackgroundService() {
        invokeBackgroundService("stop");
    }

    public static boolean hasDatabaseMigration() {
        try {
            Class<?> patchClass = Class.forName(DATABASE_MIGRATION_CLASS, false, Extensions.class.getClassLoader());
            patchClass.getDeclaredMethod("runCommand", CommandSender.class, String[].class);
            return true;
        }
        catch (ClassNotFoundException | NoSuchMethodException | LinkageError e) {
            return false;
        }
    }

    public static void runDatabaseMigration(String command, CommandSender user, String[] argumentArray) {
        runDatabaseMigrationWithLabel(DATABASE_MIGRATION_CLASS, "co", command, user, argumentArray);
    }

    public static void runDatabaseMigrationWithLabel(String label, String command, CommandSender user, String[] argumentArray) {
        runDatabaseMigrationWithLabel(DATABASE_MIGRATION_CLASS, label, command, user, argumentArray);
    }

    static void runDatabaseMigration(String className, String command, CommandSender user, String[] argumentArray) {
        runDatabaseMigrationWithLabel(className, "co", command, user, argumentArray);
    }

    static void runDatabaseMigrationWithLabel(String className, String label, String command, CommandSender user, String[] argumentArray) {
        String safeLabel = (label == null || label.trim().isEmpty()) ? "co" : label.trim();
        try {
            Class<?> patchClass = Class.forName(className);
            Method patchMethod = patchClass.getDeclaredMethod("runCommand", CommandSender.class, String[].class);
            patchMethod.invoke(null, user, argumentArray);
        }
        catch (ClassNotFoundException | NoSuchMethodException e) {
            // plugin not compiled with extension
            Chat.sendMessage(user, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.COMMAND_NOT_FOUND, Color.WHITE, "/" + safeLabel + " " + command));
        }
        catch (InvocationTargetException e) {
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            ErrorReporter.report(cause);
        }
        catch (Exception e) {
            ErrorReporter.report(e);
        }
    }

    private static void invokeBackgroundService(String methodName) {
        try {
            Class<?> serviceClass = Class.forName("net.coreprotect.utility.extensions.BackgroundService");
            Method serviceMethod = serviceClass.getDeclaredMethod(methodName);
            serviceMethod.invoke(null);
        }
        catch (ClassNotFoundException e) {
            // plugin not compiled with extension
        }
        catch (Exception e) {
            ErrorReporter.report(e);
        }
    }

}
