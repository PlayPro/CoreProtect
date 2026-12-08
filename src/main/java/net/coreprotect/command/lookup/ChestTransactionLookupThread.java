package net.coreprotect.command.lookup;

import java.sql.Statement;
import java.util.List;

import org.bukkit.Location;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import net.coreprotect.command.ui.UiContext;
import net.coreprotect.command.ui.UiFlag;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.database.lookup.ChestTransactionLookup;
import net.coreprotect.listener.player.inspector.InspectorUiSupport;
import net.coreprotect.model.lookup.InspectSessionStore;

public class ChestTransactionLookupThread extends LookupWorker {
    private final Command command;
    private final Location location;
    private final int page;
    private final int limit;
    private final Integer entitySpawnRowId;
    private final long inspectGeneration;

    public ChestTransactionLookupThread(CommandSender player, Command command, Location location, int page, int limit) {
        this(player, command, location, page, limit, ConfigHandler.inspectSessionStore().generation(), UiContext.current());
    }

    public ChestTransactionLookupThread(CommandSender player, Command command, Location location, int page, int limit, long inspectGeneration) {
        this(player, command, location, page, limit, inspectGeneration, UiContext.current());
    }

    public ChestTransactionLookupThread(CommandSender player, Command command, Location location, int page, int limit, long inspectGeneration, UiFlag uiFlag) {
        super(player, uiFlag);
        this.command = command;
        this.location = location;
        this.page = page;
        this.limit = limit;
        this.inspectGeneration = inspectGeneration;
        String identity = ConfigHandler.sessionIdentity(player);
        InspectSessionStore.InspectSession inspectSession = ConfigHandler.resolveInspectSession(identity);
        Integer storeEntityId = inspectSession != null && inspectSession.type() == 1 ? inspectSession.entitySpawnRowId() : null;
        this.entitySpawnRowId = storeEntityId != null ? storeEntityId : ConfigHandler.lookupEntityContainer.get(identity);
    }

    @Override
    protected void query(Statement statement) {
        String cmdName = command != null ? command.getName() : null;
        try (UiContext.Scope ignored = UiContext.push(uiFlag)) {
            List<String> results = ChestTransactionLookup.performLookup(cmdName, statement, location, player, page, limit, false, entitySpawnRowId, inspectGeneration);
            if (isSenderConnected()) {
                if (dialogMode) {
                    InspectorUiSupport.deliverThreadListResult((Player) player, cmdName, results, false, page, limit, inspectGeneration, requestSeq);
                }
                else {
                    InspectorUiSupport.sendChatListResult(player, results, false, cmdName);
                }
            }
        }
    }
}
