package net.coreprotect.consumer.process;

import net.coreprotect.database.ConsumerWriteBatch;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.bukkit.Material;
import org.bukkit.block.BlockState;
import org.bukkit.block.CreatureSpawner;
import org.bukkit.block.Skull;

import net.coreprotect.consumer.Consumer;
import net.coreprotect.consumer.QueuePayload;
import net.coreprotect.database.logger.BlockBreakLogger;
import net.coreprotect.database.logger.SkullBreakLogger;
import net.coreprotect.utility.BlockUtils;
import net.coreprotect.utility.EntityUtils;
import net.coreprotect.utility.MaterialUtils;
import net.coreprotect.worldedit.WorldEditBlockState;

class BlockBreakProcess {

    static void process(ConsumerWriteBatch preparedStmt, ConsumerWriteBatch preparedStmtSkulls, int batchCount, int processId, int id, Material blockType, int blockDataId, Material replaceType, int forceData, String user, Object object, String blockData) {
        if (object instanceof BlockState) {
            BlockState block = (BlockState) object;
            if (blockType == Material.SPAWNER && blockDataId < 0 && block instanceof CreatureSpawner) {
                blockDataId = EntityUtils.getSpawnerType(((CreatureSpawner) block).getSpawnedType());
            }
            else if (blockType == Material.PAINTING && blockDataId < 0) {
                Map<Integer, Object> consumerObjects = Consumer.consumerObjects.get(processId);
                Object detail = consumerObjects != null ? QueuePayload.detail(consumerObjects.get(id)) : null;
                if (detail instanceof String && !((String) detail).isEmpty()) {
                    int resolvedArtId = MaterialUtils.getArtId((String) detail, true);
                    blockDataId = resolvedArtId > 0 ? resolvedArtId : 0;
                }
                else {
                    blockDataId = 0;
                }
            }
            boolean matchingMaterial = blockType == null || blockType == block.getType();
            List<Object> meta = matchingMaterial ? BlockUtils.processMeta(block) : null;
            Map<Integer, Object> consumerObjects = Consumer.consumerObjects.get(processId);
            Object detail = consumerObjects != null ? QueuePayload.detail(consumerObjects.get(id)) : null;
            if (detail instanceof net.coreprotect.slimefun.MachineBreakSnapshot) {
                if (!matchingMaterial) {
                    throw new IllegalStateException("Cannot persist a Slimefun snapshot with a mismatching block type");
                }
                meta = meta == null ? new ArrayList<>() : new ArrayList<>(meta);
                meta.add(((net.coreprotect.slimefun.MachineBreakSnapshot) detail).metadataEntry());
                // Legacy metadata serialization can return null on error. Never
                // write the break as an ordinary block if its marker is lost.
                byte[] encoded = net.coreprotect.database.statement.BlockStatement.serializeMetadata(meta);
                List<Object> decoded = net.coreprotect.database.statement.BlockStatement.deserializeMetadata(encoded);
                if (decoded == null || decoded.stream().filter(net.coreprotect.slimefun.MachineBreakSnapshot::isMetadataEntry).count() != 1) {
                    throw new IllegalStateException("Cannot persist the Slimefun machine marker");
                }
                Object restoredEntry = decoded.stream().filter(net.coreprotect.slimefun.MachineBreakSnapshot::isMetadataEntry).findFirst().get();
                byte[] expected = net.coreprotect.utility.serialize.BlockMetaCodec.encode(List.of(((net.coreprotect.slimefun.MachineBreakSnapshot) detail).metadataEntry()));
                byte[] actual = net.coreprotect.utility.serialize.BlockMetaCodec.encode(List.of(restoredEntry));
                if (!java.util.Arrays.equals(expected, actual)) {
                    throw new IllegalStateException("Slimefun machine metadata changed while preparing the database record");
                }
            }
            if (blockType != null && matchingMaterial
                    && (block instanceof Skull || (block instanceof WorldEditBlockState && BlockUtils.isSkull(blockType)))) {
                SkullBreakLogger.log(preparedStmt, preparedStmtSkulls, batchCount, user, block, meta, blockData);
            }
            else {
                BlockBreakLogger.log(preparedStmt, batchCount, user, block.getLocation(), blockType, blockDataId, meta, blockData, blockData);
            }
        }
    }
}
