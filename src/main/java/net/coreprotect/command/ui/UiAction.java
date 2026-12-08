package net.coreprotect.command.ui;

import java.util.Objects;

public final class UiAction {

    public enum Type {
        RUN_COMMAND,
        SUGGEST_OR_COPY,
        OPEN_URL,
        BOUND_CALLBACK
    }

    private final Type type;
    private final String value;
    private final UiCallback callback;

    private UiAction(Type type, String value, UiCallback callback) {
        this.type = Objects.requireNonNull(type, "type");
        this.value = value;
        this.callback = callback;
    }

    public static UiAction runCommand(String command) {
        return new UiAction(Type.RUN_COMMAND, Objects.requireNonNull(command, "command"), null);
    }

    public static UiAction suggestOrCopy(String text) {
        return new UiAction(Type.SUGGEST_OR_COPY, Objects.requireNonNull(text, "text"), null);
    }

    public static UiAction openUrl(String url) {
        return new UiAction(Type.OPEN_URL, Objects.requireNonNull(url, "url"), null);
    }

    public static UiAction callback(UiCallback callback) {
        return new UiAction(Type.BOUND_CALLBACK, null, Objects.requireNonNull(callback, "callback"));
    }

    public Type type() {
        return type;
    }

    public String value() {
        return value;
    }

    public UiCallback callback() {
        return callback;
    }
}
