package net.coreprotect.command.lookup;

import java.sql.Connection;
import java.sql.Statement;

import org.bukkit.command.CommandSender;

import net.coreprotect.database.Database;
import net.coreprotect.language.Phrase;
import net.coreprotect.services.CoreProtectRuntime;
import net.coreprotect.utility.Chat;
import net.coreprotect.utility.Color;
import net.coreprotect.utility.ErrorReporter;
import net.coreprotect.utility.LookupThrottle;
import net.coreprotect.utility.Util;

public abstract class LookupWorker implements Runnable {
    protected final CommandSender player;
    private final LookupThrottle.Claim claim;
    private final Util.SenderConnection senderConnection;

    protected LookupWorker(CommandSender player) {
        this.player = player;
        this.claim = LookupThrottle.acquire(player, 50);
        this.senderConnection = Util.captureSenderConnection(player);
    }

    public final void start() {
        try {
            new Thread(this).start();
        }
        catch (RuntimeException | Error e) {
            if (claim != null) {
                claim.close();
            }
            throw e;
        }
    }

    @Override
    public final void run() {
        if (claim == null) {
            sendThrottled();
            return;
        }

        claim.runLookup(this::execute);
    }

    private void execute() {
        if (!senderConnection.isConnected()) {
            return;
        }
        if (!CoreProtectRuntime.canAcquireActiveUnscopedRead()) {
            sendBusy();
            return;
        }
        try (Connection connection = CoreProtectRuntime.acquirePostOpenReadConnection(Database.getConnection(true))) {
            if (connection == null) {
                sendBusy();
                return;
            }
            if (!senderConnection.isConnected()) {
                return;
            }

            try (Statement statement = connection.createStatement()) {
                query(statement);
            }
        }
        catch (Exception e) {
            ErrorReporter.report(e);
        }
    }

    protected final boolean isSenderConnected() {
        return senderConnection.isConnected();
    }

    private void sendBusy() {
        if (senderConnection.isConnected()) {
            Chat.sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.DATABASE_BUSY));
        }
    }

    private void sendThrottled() {
        if (senderConnection.isConnected()) {
            Chat.sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.COMMAND_THROTTLED));
        }
    }

    protected abstract void query(Statement statement);
}
