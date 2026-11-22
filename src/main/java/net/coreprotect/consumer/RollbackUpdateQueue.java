package net.coreprotect.consumer;

import java.util.List;

public interface RollbackUpdateQueue extends BatchQueue<RollbackUpdateEntry> {

    @Override
    void enqueue(RollbackUpdateEntry entry);

    void complete(List<RollbackUpdateEntry> entries);

    void reject(RollbackUpdateEntry entry, Throwable reason);

    void reportPendingPersistence(Throwable reason);

    void failPendingPublications(Throwable reason);

    final class PersistencePendingException extends IllegalStateException {

        private static final long serialVersionUID = 1L;

        public PersistencePendingException(Throwable reason) {
            super("Rollback markers are queued and have not been confirmed", reason);
        }
    }
}
