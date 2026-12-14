package net.coreprotect.listener.player.inspector;

import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;

import net.coreprotect.config.ConfigHandler;
import net.coreprotect.database.lookup.InteractionLookup;

public class InteractionInspector extends BaseInspector {

    public void performInteractionLookup(Player player, Block block) {
        World world = block != null ? block.getWorld() : null;
        if (world == null && player != null) {
            world = player.getWorld();
        }
        int rows = InspectorUiSupport.inspectorRows(world);
        long inspectGeneration = ConfigHandler.inspectSessionStore().generation();
        long requestSeq = InspectorUiSupport.acquireInspectRequestSeq(player);
        startInspection(player, () -> withStatement(player, (connection, statement) -> {
            String results = InteractionLookup.performLookup(null, statement, block, player, 0, 1, rows, inspectGeneration);
            InspectorUiSupport.deliverBlockResult(player, results, inspectGeneration, requestSeq);
        }));
    }
}
