package net.coreprotect.consumer.process;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Set;

import net.coreprotect.consumer.Consumer;
import net.coreprotect.consumer.QueuePayload;
import net.coreprotect.database.ConsumerWriteBatch;
import net.coreprotect.database.clickhouse.ClickHouseConsumerWriteBatch;
import net.coreprotect.model.rollback.RollbackUpdateTargets;
import net.coreprotect.utility.MaterialUtils;

class RollbackUpdateProcess {

    static int prefetch(ClickHouseConsumerWriteBatch batch, List<Object[]> records, Map<Integer, Object> objects, int first) throws SQLException {
        Map<Integer, Set<Long>> targets = new HashMap<>();
        int remaining = ClickHouseConsumerWriteBatch.ROLLBACK_PREFETCH_ROWS;
        int index = first;
        for (; index < records.size() && remaining > 0; index++) {
            Object[] record = records.get(index);
            if (record == null || record.length <= 6 || !(record[0] instanceof Integer) || !(record[1] instanceof Integer)
                    || !Process.isRollbackUpdate((int) record[1]) || !(record[6] instanceof Integer)) {
                continue;
            }
            Object detail = QueuePayload.detail(objects.get(record[0]));
            if (!(detail instanceof List)) {
                continue;
            }
            List<?> rows = (List<?>) detail;
            if (rows.size() > remaining) {
                break;
            }
            remaining -= rows.size();
            int target = Consumer.resolveRollbackTarget((int) record[1]);
            boolean inventory = target == RollbackUpdateTargets.ENTITY_CONTAINER
                    ? Integer.valueOf(1).equals(record[3]) : RollbackUpdateTargets.usesInventoryRollbackState(target);
            Set<Long> ids = targets.computeIfAbsent(target, ignored -> new LinkedHashSet<>());
            for (Object value : rows) {
                if (value instanceof Object[]) {
                    Object[] row = (Object[]) value;
                    if (row.length > 9 && row[0] instanceof Long && row[9] instanceof Integer
                            && MaterialUtils.rolledBack((int) row[9], inventory) == (int) record[6]) {
                        ids.add((Long) row[0]);
                    }
                }
            }
        }
        batch.prefetchRollbackTargets(targets);
        return Math.max(first + 1, index);
    }

    static void process(ConsumerWriteBatch batch, int processId, int id, int action, int table) throws Exception {
        process(batch, processId, id, action, table, RollbackUpdateTargets.usesInventoryRollbackState(table));
    }

    static void process(ConsumerWriteBatch batch, int processId, int id, int action, int table, boolean inventoryRollback) throws Exception {
        List<Object[]> list = QueuePayload.detail(Consumer.consumerObjects.get(processId).get(id));
        if (list != null) {
            process(batch, list, action, table, inventoryRollback);
        }
    }

    static void process(ConsumerWriteBatch batch, List<Object[]> list, int action, int table, boolean inventoryRollback) throws Exception {
        Map<Integer, List<Object[]>> rowsByValue = groupRowsByValue(list, action, inventoryRollback);
        for (Entry<Integer, List<Object[]>> entry : rowsByValue.entrySet()) {
            batch.updateRolledBackRows(table, entry.getKey(), entry.getValue());
        }
    }

    static void processChecked(ConsumerWriteBatch batch, List<Object[]> list, int action, int table, boolean inventoryRollback) throws Exception {
        process(batch, list, action, table, inventoryRollback);
    }

    private static Map<Integer, List<Object[]>> groupRowsByValue(List<Object[]> list, int action, boolean inventoryRollback) {
        Map<Integer, List<Object[]>> rowsByValue = new HashMap<>();
        for (Object[] listRow : list) {
            int rolledBack = (Integer) listRow[9];
            if (MaterialUtils.rolledBack(rolledBack, inventoryRollback) == action) { // 1 = restore, 0 = rollback
                int toggledValue = MaterialUtils.toggleRolledBack(rolledBack, inventoryRollback);
                rowsByValue.computeIfAbsent(toggledValue, key -> new ArrayList<>()).add(listRow);
            }
        }
        return rowsByValue;
    }
}
