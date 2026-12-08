package net.coreprotect.command.lookup;

import java.sql.Statement;
import java.util.List;

import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import net.coreprotect.command.ui.UiContext;
import net.coreprotect.command.ui.UiFlag;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.database.lookup.BlockLookup;
import net.coreprotect.database.lookup.InteractionLookup;
import net.coreprotect.database.lookup.SignMessageLookup;
import net.coreprotect.listener.player.inspector.InspectorUiSupport;

public class BlockLookupThread extends LookupWorker {
    private final Command command;
    private final Block block;
    private final BlockState blockState;
    private final int page;
    private final int limit;
    private final int type;
    private final Integer entitySpawnRowId;
    private final long inspectGeneration;

    public BlockLookupThread(CommandSender player, Command command, Block block, BlockState blockState, int page, int limit, int type, Integer entitySpawnRowId) {
        this(player, command, block, blockState, page, limit, type, entitySpawnRowId, ConfigHandler.inspectSessionStore().generation(), UiContext.current());
    }

    public BlockLookupThread(CommandSender player, Command command, Block block, BlockState blockState, int page, int limit, int type, Integer entitySpawnRowId, long inspectGeneration) {
        this(player, command, block, blockState, page, limit, type, entitySpawnRowId, inspectGeneration, UiContext.current());
    }

    public BlockLookupThread(CommandSender player, Command command, Block block, BlockState blockState, int page, int limit, int type, Integer entitySpawnRowId, long inspectGeneration, UiFlag uiFlag) {
        super(player, uiFlag);
        this.command = command;
        this.block = block;
        this.blockState = blockState;
        this.page = page;
        this.limit = limit;
        this.type = type;
        this.entitySpawnRowId = entitySpawnRowId;
        this.inspectGeneration = inspectGeneration;
    }

    @Override
    protected void query(Statement statement) {
        String cmdName = command != null ? command.getName() : null;
        try (UiContext.Scope ignored = UiContext.push(uiFlag)) {
            if (type == 8) {
                List<String> results = SignMessageLookup.performLookup(cmdName, statement, blockState.getLocation(), player, page, limit, inspectGeneration);
                if (isSenderConnected()) {
                    if (dialogMode) {
                        InspectorUiSupport.deliverThreadListResult((Player) player, cmdName, results, true, page, limit, inspectGeneration, requestSeq);
                    }
                    else {
                        InspectorUiSupport.sendChatListResult(player, results, true, cmdName);
                    }
                }
            }
            else {
                String result = type == 7
                        ? InteractionLookup.performLookup(cmdName, statement, block, player, 0, page, limit, inspectGeneration)
                        : BlockLookup.performLookup(cmdName, statement, blockState, player, 0, page, limit, entitySpawnRowId, inspectGeneration);
                if (isSenderConnected()) {
                    if (dialogMode) {
                        InspectorUiSupport.deliverThreadBlockResult((Player) player, cmdName, result, page, limit, inspectGeneration, requestSeq);
                    }
                    else {
                        InspectorUiSupport.sendChatBlockResult(player, result, cmdName);
                    }
                }
            }
        }
    }
}
