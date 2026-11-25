package net.coreprotect.command.lookup;

import java.sql.Statement;
import java.util.List;

import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;

import net.coreprotect.config.ConfigHandler;
import net.coreprotect.database.lookup.BlockLookup;
import net.coreprotect.database.lookup.InteractionLookup;
import net.coreprotect.database.lookup.SignMessageLookup;
import net.coreprotect.utility.Chat;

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
        this(player, command, block, blockState, page, limit, type, entitySpawnRowId, ConfigHandler.inspectSessionStore().generation());
    }

    public BlockLookupThread(CommandSender player, Command command, Block block, BlockState blockState, int page, int limit, int type, Integer entitySpawnRowId, long inspectGeneration) {
        super(player);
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
        if (type == 8) {
            List<String> results = SignMessageLookup.performLookup(command.getName(), statement, blockState.getLocation(), player, page, limit, inspectGeneration);
            if (isSenderConnected()) {
                Chat.sendSignLookupComponents(player, results);
            }
        }
        else {
            String result = type == 7
                    ? InteractionLookup.performLookup(command.getName(), statement, block, player, 0, page, limit, inspectGeneration)
                    : BlockLookup.performLookup(command.getName(), statement, blockState, player, 0, page, limit, entitySpawnRowId, inspectGeneration);
            if (isSenderConnected()) {
                Chat.sendLookupComponents(player, result);
            }
        }
    }
}
