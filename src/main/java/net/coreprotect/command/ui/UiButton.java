package net.coreprotect.command.ui;

public final class UiButton {

    public static final int DEFAULT_WIDTH = 145;
    public static final int COMPACT_WIDTH = 104;
    public static final int DEFAULT_EXIT_WIDTH = 150;

    private final String label;
    private final String tooltip;
    private final int width;
    private final UiAction action;

    private UiButton(String label, String tooltip, int width, UiAction action) {
        this.label = label == null ? "" : label;
        this.tooltip = tooltip;
        this.width = width > 0 ? width : DEFAULT_WIDTH;
        this.action = action;
    }

    public static UiButton of(String label, UiAction action) {
        return new UiButton(label, null, DEFAULT_WIDTH, action);
    }

    public static UiButton of(String label, String tooltip, UiAction action) {
        return new UiButton(label, tooltip, DEFAULT_WIDTH, action);
    }

    public static UiButton of(String label, String tooltip, int width, UiAction action) {
        return new UiButton(label, tooltip, width, action);
    }

    public String label() {
        return label;
    }

    public String tooltip() {
        return tooltip;
    }

    public int width() {
        return width;
    }

    public UiAction action() {
        return action;
    }
}
