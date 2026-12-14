package net.coreprotect.database.clickhouse;

import java.util.Objects;
import java.util.UUID;

public final class ClickHouseBatchIdentity {

    private static final String TOKEN_VERSION = "coreprotect-v3";

    private final UUID datasetId;
    private final UUID producerId;
    private final long batchSequence;
    private final UUID batchId;

    public ClickHouseBatchIdentity(UUID datasetId, UUID producerId, long batchSequence, UUID batchId) {
        this.datasetId = Objects.requireNonNull(datasetId, "datasetId");
        this.producerId = Objects.requireNonNull(producerId, "producerId");
        if (batchSequence < 1) {
            throw new IllegalArgumentException("Batch sequence must be positive");
        }
        this.batchSequence = batchSequence;
        this.batchId = Objects.requireNonNull(batchId, "batchId");
    }

    public ClickHouseBatchIdentity(UUID datasetId, long batchSequence, UUID batchId) {
        this(datasetId, ClickHouseStorageIdentity.producerIdFor(Objects.requireNonNull(datasetId, "datasetId")), batchSequence, batchId);
    }

    public static ClickHouseBatchIdentity create(UUID datasetId, UUID producerId, long batchSequence) {
        return new ClickHouseBatchIdentity(datasetId, producerId, batchSequence, UUID.randomUUID());
    }

    public static ClickHouseBatchIdentity create(UUID datasetId, long batchSequence) {
        return create(datasetId, ClickHouseStorageIdentity.producerIdFor(Objects.requireNonNull(datasetId, "datasetId")), batchSequence);
    }

    public UUID getDatasetId() {
        return datasetId;
    }

    public UUID getProducerId() {
        return producerId;
    }

    public long getBatchSequence() {
        return batchSequence;
    }

    public UUID getBatchId() {
        return batchId;
    }

    public String getDeduplicationToken() {
        return TOKEN_VERSION + ":" + datasetId + ":" + producerId + ":" + batchSequence + ":" + batchId;
    }

    @Override
    public boolean equals(Object object) {
        if (this == object) {
            return true;
        }
        if (!(object instanceof ClickHouseBatchIdentity)) {
            return false;
        }
        ClickHouseBatchIdentity identity = (ClickHouseBatchIdentity) object;
        return batchSequence == identity.batchSequence
                && datasetId.equals(identity.datasetId)
                && producerId.equals(identity.producerId)
                && batchId.equals(identity.batchId);
    }

    @Override
    public int hashCode() {
        return Objects.hash(datasetId, producerId, batchSequence, batchId);
    }

    @Override
    public String toString() {
        return getDeduplicationToken();
    }
}
