package net.coreprotect.consumer;

import java.util.Objects;
import java.util.UUID;

public final class ConsumerRecord implements BatchEntry {

    private final UUID storageToken;
    private final int id;
    private final Object[] data;
    private final String[] user;
    private final Object object;

    public ConsumerRecord(int id, Object[] data, String[] user, Object object) {
        this(UUID.randomUUID(), id, data, user, object);
    }

    public ConsumerRecord(UUID storageToken, int id, Object[] data, String[] user, Object object) {
        this.storageToken = Objects.requireNonNull(storageToken, "storageToken");
        this.id = id;
        this.data = data;
        this.user = user;
        this.object = object;
    }

    @Override
    public UUID storageToken() {
        return storageToken;
    }

    public int id() {
        return id;
    }

    public Object[] data() {
        return data;
    }

    public String[] user() {
        return user;
    }

    public Object object() {
        return object;
    }

    public int action() {
        if (data != null && data.length > 1 && data[1] instanceof Integer) {
            return ((Integer) data[1]).intValue();
        }
        return -1;
    }

    public ConsumerRecord withObject(Object nextObject) {
        if (Objects.equals(object, nextObject)) {
            return this;
        }
        return new ConsumerRecord(storageToken, id, data, user, nextObject);
    }
}
