package net.coreprotect.command.lookup;

import java.sql.Connection;
import java.sql.Statement;

import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import net.coreprotect.command.ui.LookupResultUi;
import net.coreprotect.command.ui.UiContext;
import net.coreprotect.command.ui.UiDeliveryMode;
import net.coreprotect.command.ui.UiFlag;
import net.coreprotect.command.ui.UiTokenStore;
import net.coreprotect.database.Database;
import net.coreprotect.language.Phrase;
import net.coreprotect.listener.player.inspector.InspectorUiSupport;
import net.coreprotect.services.CoreProtectRuntime;
import net.coreprotect.utility.Chat;
import net.coreprotect.utility.Color;
import net.coreprotect.utility.ErrorReporter;
import net.coreprotect.utility.LookupThrottle;
import net.coreprotect.utility.Util;

public abstract class LookupWorker implements Runnable {
    protected final CommandSender player;
    protected final UiFlag uiFlag;
    protected final boolean dialogMode;
    protected final long requestSeq;
    private final LookupThrottle.Claim claim;
    private final Util.SenderConnection senderConnection;

    protected LookupWorker(CommandSender player) {
        this(player, UiContext.current());
    }

    protected LookupWorker(CommandSender player, UiFlag uiFlag) {
        this.player = player;
        this.claim = LookupThrottle.acquire(player, 50);
        this.senderConnection = Util.captureSenderConnection(player);
        this.uiFlag = uiFlag == null ? UiFlag.DEFAULT : uiFlag;
        this.dialogMode = player instanceof Player && UiDeliveryMode.resolve(player, this.uiFlag, true) == UiDeliveryMode.DIALOG;
        this.requestSeq = this.dialogMode ? UiTokenStore.nextRequestSeq((Player) player) : 0L;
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
        try (UiContext.Scope ignored = UiContext.push(uiFlag)) {
            if (claim == null) {
                sendThrottled();
                return;
            }

            claim.runLookup(this::execute);
        }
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
            if (dialogMode) {
                sendBusy();
            }
        }
    }

    protected final boolean isSenderConnected() {
        return senderConnection.isConnected();
    }

    protected final void deliverError(String message) {
        if (!senderConnection.isConnected()) {
            return;
        }
        if (dialogMode) {
            Player targetPlayer = (Player) player;
            String label = InspectorUiSupport.resolveLabel(targetPlayer);
            LookupResultUi.deliverToEntityThread(targetPlayer, requestSeq, uiFlag, () ->
                    LookupResultUi.showErrorCard(targetPlayer, label, message, null), null);
        }
        else {
            Chat.sendMessage(player, message);
        }
    }

    private void sendBusy() {
        deliverError(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.DATABASE_BUSY));
    }

    private void sendThrottled() {
        deliverError(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.COMMAND_THROTTLED));
    }

    protected abstract void query(Statement statement);
}
