package net.coreprotect.command.ui;

import java.util.Collections;
import java.util.List;
import java.util.Objects;

public abstract class UiInput {

    private final String key;
    private final String label;

    UiInput(String key, String label) {
        Objects.requireNonNull(key, "key");
        if (!isValidInputKey(key)) {
            throw new IllegalArgumentException("key must be a valid input name: " + key);
        }
        this.key = key;
        this.label = label == null ? "" : label;
    }

    private static boolean isValidInputKey(String key) {
        if (key.isEmpty()) {
            return false;
        }
        for (int i = 0; i < key.length(); i++) {
            char c = key.charAt(i);
            boolean valid = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '_';
            if (!valid) {
                return false;
            }
        }
        return true;
    }

    public String key() {
        return key;
    }

    public String label() {
        return label;
    }

    public static Text text(String key, String label, String initial) {
        return new Text(key, label, initial, Text.DEFAULT_WIDTH, Text.DEFAULT_MAX_LENGTH);
    }

    public static Text text(String key, String label, String initial, int width, int maxLength) {
        return new Text(key, label, initial, width, maxLength);
    }

    public static SingleOption singleOption(String key, String label, List<Option> options) {
        return new SingleOption(key, label, options, SingleOption.DEFAULT_WIDTH);
    }

    public static SingleOption singleOption(String key, String label, List<Option> options, int width) {
        return new SingleOption(key, label, options, width);
    }

    public static Option option(String id, String display, boolean initial) {
        return Option.of(id, display, initial);
    }

    public static BooleanToggle bool(String key, String label, boolean initial) {
        return new BooleanToggle(key, label, initial, null, null);
    }

    public static BooleanToggle bool(String key, String label, boolean initial, String onTrue, String onFalse) {
        return new BooleanToggle(key, label, initial, onTrue, onFalse);
    }

    public static final class Text extends UiInput {

        public static final int DEFAULT_WIDTH = 200;
        public static final int DEFAULT_MAX_LENGTH = 256;

        private final String initial;
        private final int width;
        private final int maxLength;

        private Text(String key, String label, String initial, int width, int maxLength) {
            super(key, label);
            this.initial = initial == null ? "" : initial;
            this.width = width > 0 ? width : DEFAULT_WIDTH;
            this.maxLength = maxLength > 0 ? maxLength : DEFAULT_MAX_LENGTH;
        }

        public String initial() {
            return initial;
        }

        public int width() {
            return width;
        }

        public int maxLength() {
            return maxLength;
        }
    }

    public static final class Option {

        private final String id;
        private final String display;
        private final boolean initial;

        private Option(String id, String display, boolean initial) {
            this.id = Objects.requireNonNull(id, "id");
            this.display = display == null ? id : display;
            this.initial = initial;
        }

        public static Option of(String id, String display, boolean initial) {
            return new Option(id, display, initial);
        }

        public String id() {
            return id;
        }

        public String display() {
            return display;
        }

        public boolean initial() {
            return initial;
        }
    }

    public static final class SingleOption extends UiInput {

        public static final int DEFAULT_WIDTH = 200;

        private final List<Option> options;
        private final int width;

        private SingleOption(String key, String label, List<Option> options, int width) {
            super(key, label);
            this.options = options == null || options.isEmpty() ? Collections.emptyList() : List.copyOf(options);
            this.width = width > 0 ? width : DEFAULT_WIDTH;
        }

        public List<Option> options() {
            return options;
        }

        public int width() {
            return width;
        }
    }

    public static final class BooleanToggle extends UiInput {

        private final boolean initial;
        private final String onTrue;
        private final String onFalse;

        private BooleanToggle(String key, String label, boolean initial, String onTrue, String onFalse) {
            super(key, label);
            this.initial = initial;
            this.onTrue = onTrue;
            this.onFalse = onFalse;
        }

        public boolean initial() {
            return initial;
        }

        public String onTrue() {
            return onTrue;
        }

        public String onFalse() {
            return onFalse;
        }
    }
}
