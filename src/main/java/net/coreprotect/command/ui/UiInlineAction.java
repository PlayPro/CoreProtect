package net.coreprotect.command.ui;

import java.util.Objects;

public final class UiInlineAction {

    private final String displayMarkup;
    private final String tooltip;
    private final UiAction action;

    private UiInlineAction(String displayMarkup, String tooltip, UiAction action) {
        this.displayMarkup = displayMarkup == null ? "" : displayMarkup;
        this.tooltip = tooltip;
        this.action = action;
    }

    public static UiInlineAction of(String displayMarkup, UiAction action) {
        return new UiInlineAction(displayMarkup, null, Objects.requireNonNull(action, "action"));
    }

    public static UiInlineAction of(String displayMarkup, String tooltip, UiAction action) {
        return new UiInlineAction(displayMarkup, tooltip, Objects.requireNonNull(action, "action"));
    }

    public static UiInlineAction text(String displayMarkup) {
        return new UiInlineAction(displayMarkup, null, null);
    }

    public static UiInlineAction text(String displayMarkup, String tooltip) {
        return new UiInlineAction(displayMarkup, tooltip, null);
    }

    public String displayMarkup() {
        return displayMarkup;
    }

    public String tooltip() {
        return tooltip;
    }

    public UiAction action() {
        return action;
    }
}
