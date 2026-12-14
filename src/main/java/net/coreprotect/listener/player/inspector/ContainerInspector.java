package net.coreprotect.listener.player.inspector;

import java.util.List;
import java.util.UUID;

import org.bukkit.Location;
import org.bukkit.entity.Player;

import net.coreprotect.config.ConfigHandler;
import net.coreprotect.database.lookup.ChestTransactionLookup;
import net.coreprotect.database.statement.EntitySpawnStatement;
import net.coreprotect.language.Phrase;
import net.coreprotect.language.Selector;
import net.coreprotect.model.lookup.LookupSession;
import net.coreprotect.utility.Chat;
import net.coreprotect.utility.Color;
import net.coreprotect.utility.LookupThrottle;

public class ContainerInspector extends BaseInspector {

    public void performContainerLookup(Player player, Location location) {
        performLocationLookup(player, location, false);
    }

    public void performHangingLookup(Player player, Location location) {
        performLocationLookup(player, location, true);
    }

    private void performLocationLookup(Player player, Location location, boolean hanging) {
        int rows = InspectorUiSupport.inspectorRows(player, location);
        long inspectGeneration = ConfigHandler.inspectSessionStore().generation();
        long requestSeq = InspectorUiSupport.acquireInspectRequestSeq(player);
        startInspection(player, () -> {
            String name = ConfigHandler.sessionIdentity(player);
            LookupThrottle.publish(name, () -> {
                if (ConfigHandler.inspectSessionStore().isCurrentGeneration(inspectGeneration)) {
                    ConfigHandler.lookupEntityContainer.remove(name);
                }
            });
            withStatement(player, (connection, statement) -> {
                List<String> results = ChestTransactionLookup.performLookup(null, statement, location, player, 1, rows, hanging, null, inspectGeneration);
                InspectorUiSupport.deliverListResult(player, results, false, inspectGeneration, requestSeq);
            });
        });
    }

    public void performEntityContainerLookup(Player player, UUID entityUuid, Location location) {
        int rows = InspectorUiSupport.inspectorRows(player, location);
        long inspectGeneration = ConfigHandler.inspectSessionStore().generation();
        long requestSeq = InspectorUiSupport.acquireInspectRequestSeq(player);
        startInspection(player, () -> {
            String name = ConfigHandler.sessionIdentity(player);
            LookupThrottle.publish(name, () -> {
                if (!ConfigHandler.inspectSessionStore().removeIfCurrent(inspectGeneration, name)) {
                    return;
                }
                ConfigHandler.lookupEntityContainer.remove(name);
                if (!Integer.valueOf(LookupSession.STANDARD_LOOKUP).equals(ConfigHandler.lookupType.get(name))) {
                    ConfigHandler.lookupType.remove(name);
                }
            });
            withStatement(player, (connection, statement) -> {
                Integer entitySpawnRowId = EntitySpawnStatement.findRowIdByUuid(connection, entityUuid);
                if (entitySpawnRowId == null) {
                    LookupThrottle.publish(name, () -> {
                        if (!ConfigHandler.inspectSessionStore().removeIfCurrent(inspectGeneration, name)) {
                            return;
                        }
                        ConfigHandler.lookupEntityContainer.remove(name);
                        if (!Integer.valueOf(LookupSession.STANDARD_LOOKUP).equals(ConfigHandler.lookupType.get(name))) {
                            ConfigHandler.lookupType.remove(name);
                        }
                        ConfigHandler.lookupCommand.remove(name);
                    });
                    Chat.sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.NO_DATA_LOCATION, Selector.SECOND));
                    return;
                }

                List<String> results = ChestTransactionLookup.performLookup(null, statement, location, player, 1, rows, false, entitySpawnRowId, inspectGeneration);
                InspectorUiSupport.deliverListResult(player, results, false, inspectGeneration, requestSeq);
            });
        });
    }
}
