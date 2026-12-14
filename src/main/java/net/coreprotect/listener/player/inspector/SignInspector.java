package net.coreprotect.listener.player.inspector;

import java.util.List;

import org.bukkit.Location;
import org.bukkit.entity.Player;

import net.coreprotect.config.ConfigHandler;
import net.coreprotect.database.lookup.SignMessageLookup;

public class SignInspector extends BaseInspector {

    public void performSignLookup(Player player, Location location) {
        int rows = InspectorUiSupport.inspectorRows(player, location);
        long inspectGeneration = ConfigHandler.inspectSessionStore().generation();
        long requestSeq = InspectorUiSupport.acquireInspectRequestSeq(player);
        startInspection(player, () -> withStatement(player, (connection, statement) -> {
            List<String> results = SignMessageLookup.performLookup(null, statement, location, player, 1, rows, inspectGeneration);
            InspectorUiSupport.deliverListResult(player, results, true, inspectGeneration, requestSeq);
        }));
    }
}
