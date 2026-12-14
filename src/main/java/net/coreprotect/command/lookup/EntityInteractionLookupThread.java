package net.coreprotect.command.lookup;

import java.sql.Statement;
import java.util.List;

import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import net.coreprotect.command.ui.UiContext;
import net.coreprotect.command.ui.UiFlag;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.database.lookup.EntityInteractionLookup;
import net.coreprotect.listener.player.inspector.InspectorUiSupport;
import net.coreprotect.model.lookup.InspectSessionStore;

public final class EntityInteractionLookupThread extends LookupWorker {
    private final Command command;
    private final int page;
    private final int limit;
    private final Integer entitySpawnRowId;
    private final long inspectGeneration;

    public EntityInteractionLookupThread(CommandSender player, Command command, int page, int limit) {
        this(player, command, page, limit, ConfigHandler.inspectSessionStore().generation(), UiContext.current());
    }

    public EntityInteractionLookupThread(CommandSender player, Command command, int page, int limit, long inspectGeneration) {
        this(player, command, page, limit, inspectGeneration, UiContext.current());
    }

    public EntityInteractionLookupThread(CommandSender player, Command command, int page, int limit, long inspectGeneration, UiFlag uiFlag) {
        super(player, uiFlag);
        this.command = command;
        this.page = page;
        this.limit = limit;
        this.inspectGeneration = inspectGeneration;
        String identity = ConfigHandler.sessionIdentity(player);
        InspectSessionStore.InspectSession inspectSession = ConfigHandler.resolveInspectSession(identity);
        Integer storeEntityId = inspectSession != null && inspectSession.type() == 9 ? inspectSession.entitySpawnRowId() : null;
        this.entitySpawnRowId = storeEntityId != null ? storeEntityId : ConfigHandler.lookupEntityInteraction.get(identity);
    }

    @Override
    protected void query(Statement statement) {
        String cmdName = command != null ? command.getName() : null;
        try (UiContext.Scope ignored = UiContext.push(uiFlag)) {
            List<String> results = EntityInteractionLookup.performLookup(cmdName, statement, player, page, limit, entitySpawnRowId, null, inspectGeneration);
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
