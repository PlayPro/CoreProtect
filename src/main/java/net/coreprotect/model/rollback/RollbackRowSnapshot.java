package net.coreprotect.model.rollback;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.StringJoiner;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

public final class RollbackRowSnapshot {

    public static final int DEFAULT_BATCH_SIZE = 500;
    public static final RollbackRowSnapshot EMPTY = new RollbackRowSnapshot(
            new long[0], new long[0], new long[0], new long[0], new long[0], 0L, 0L, false);

    private final long[] blockRowIds;
    private final long[] containerRowIds;
    private final long[] itemRowIds;
    private final long[] entityContainerRowIds;
    private final long[] signRowIds;
    private final long minTime;
    private final long maxTime;
    private final boolean hasTimeBounds;

    private RollbackRowSnapshot(long[] blockRowIds, long[] containerRowIds, long[] itemRowIds,
            long[] entityContainerRowIds, long[] signRowIds, long minTime, long maxTime, boolean hasTimeBounds) {
        this.blockRowIds = blockRowIds;
        this.containerRowIds = containerRowIds;
        this.itemRowIds = itemRowIds;
        this.entityContainerRowIds = entityContainerRowIds;
        this.signRowIds = signRowIds;
        this.minTime = minTime;
        this.maxTime = maxTime;
        this.hasTimeBounds = hasTimeBounds;
    }

    public boolean isEmpty() {
        return blockRowIds.length == 0
                && containerRowIds.length == 0
                && itemRowIds.length == 0
                && entityContainerRowIds.length == 0
                && signRowIds.length == 0;
    }

    public int totalRowCount() {
        return blockRowIds.length
                + containerRowIds.length
                + itemRowIds.length
                + entityContainerRowIds.length
                + signRowIds.length;
    }

    public long[] blockRowIds() {
        return blockRowIds.clone();
    }

    public long[] containerRowIds() {
        return containerRowIds.clone();
    }

    public long[] itemRowIds() {
        return itemRowIds.clone();
    }

    public long[] entityContainerRowIds() {
        return entityContainerRowIds.clone();
    }

    public long[] signRowIds() {
        return signRowIds.clone();
    }

    public boolean hasTimeBounds() {
        return hasTimeBounds;
    }

    public long minTime() {
        return minTime;
    }

    public long maxTime() {
        return maxTime;
    }

    public List<String> batchedBlockIds() {
        return batchIdLists(blockRowIds, DEFAULT_BATCH_SIZE);
    }

    public List<String> batchedContainerIds() {
        return batchIdLists(containerRowIds, DEFAULT_BATCH_SIZE);
    }

    public List<String> batchedItemIds() {
        return batchIdLists(itemRowIds, DEFAULT_BATCH_SIZE);
    }

    public List<String> batchedEntityContainerIds() {
        return batchIdLists(entityContainerRowIds, DEFAULT_BATCH_SIZE);
    }

    public List<String> batchedSignIds() {
        return batchIdLists(signRowIds, DEFAULT_BATCH_SIZE);
    }

    public static List<String> batchIdLists(long[] ids, int batchSize) {
        if (ids == null || ids.length == 0) {
            return Collections.emptyList();
        }
        int effectiveBatchSize = Math.max(1, batchSize);
        List<String> batches = new ArrayList<>((ids.length + effectiveBatchSize - 1) / effectiveBatchSize);
        for (int start = 0; start < ids.length; start += effectiveBatchSize) {
            int end = Math.min(start + effectiveBatchSize, ids.length);
            StringJoiner joiner = new StringJoiner(",");
            for (int index = start; index < end; index++) {
                joiner.add(Long.toString(ids[index]));
            }
            batches.add(joiner.toString());
        }
        return batches;
    }

    public static Builder builder() {
        return new Builder();
    }

    public static final class Builder {
        private final Set<Long> blockRowIds = ConcurrentHashMap.newKeySet();
        private final Set<Long> containerRowIds = ConcurrentHashMap.newKeySet();
        private final Set<Long> itemRowIds = ConcurrentHashMap.newKeySet();
        private final Set<Long> entityContainerRowIds = ConcurrentHashMap.newKeySet();
        private final Set<Long> signRowIds = ConcurrentHashMap.newKeySet();
        private final AtomicLong minTime = new AtomicLong(Long.MAX_VALUE);
        private final AtomicLong maxTime = new AtomicLong(Long.MIN_VALUE);

        public void record(int target, long rowId, long time) {
            if (rowId <= 0L) {
                return;
            }
            switch (target) {
                case RollbackUpdateTargets.BLOCK:
                case RollbackUpdateTargets.BLOCK_INVENTORY:
                    blockRowIds.add(rowId);
                    break;
                case RollbackUpdateTargets.CONTAINER:
                case RollbackUpdateTargets.INVENTORY_CONTAINER:
                    containerRowIds.add(rowId);
                    break;
                case RollbackUpdateTargets.INVENTORY_ITEM:
                    itemRowIds.add(rowId);
                    break;
                case RollbackUpdateTargets.ENTITY_CONTAINER:
                    entityContainerRowIds.add(rowId);
                    break;
                case RollbackUpdateTargets.SIGN:
                    signRowIds.add(rowId);
                    break;
                default:
                    return;
            }
            if (time >= 0L) {
                minTime.accumulateAndGet(time, Math::min);
                maxTime.accumulateAndGet(time, Math::max);
            }
        }

        public void recordRow(int target, Object[] row) {
            if (row == null || row.length == 0 || !(row[0] instanceof Number)) {
                return;
            }
            long rowId = ((Number) row[0]).longValue();
            long time = row.length > 1 && row[1] instanceof Number ? ((Number) row[1]).longValue() : -1L;
            record(target, rowId, time);
        }

        public void recordRows(int target, Collection<Object[]> rows) {
            if (rows == null || rows.isEmpty()) {
                return;
            }
            for (Object[] row : rows) {
                recordRow(target, row);
            }
        }

        public RollbackRowSnapshot build() {
            long[] blocks = toSortedArray(blockRowIds);
            long[] containers = toSortedArray(containerRowIds);
            long[] items = toSortedArray(itemRowIds);
            long[] entityContainers = toSortedArray(entityContainerRowIds);
            long[] signs = toSortedArray(signRowIds);
            if (blocks.length == 0 && containers.length == 0 && items.length == 0
                    && entityContainers.length == 0 && signs.length == 0) {
                return EMPTY;
            }
            long min = minTime.get();
            long max = maxTime.get();
            boolean hasBounds = min != Long.MAX_VALUE && max != Long.MIN_VALUE && min <= max;
            return new RollbackRowSnapshot(blocks, containers, items, entityContainers, signs,
                    hasBounds ? min : 0L, hasBounds ? max : 0L, hasBounds);
        }

        private static long[] toSortedArray(Set<Long> ids) {
            if (ids.isEmpty()) {
                return new long[0];
            }
            long[] result = new long[ids.size()];
            int index = 0;
            for (Long id : ids) {
                if (id != null && index < result.length) {
                    result[index++] = id;
                }
            }
            if (index < result.length) {
                result = Arrays.copyOf(result, index);
            }
            Arrays.sort(result);
            return result;
        }
    }
}
