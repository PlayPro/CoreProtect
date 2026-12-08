package net.coreprotect.command.ui;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public final class UiBodyLine {

    public static final int DEFAULT_WIDTH = 320;

    private final String keyLabelMarkup;
    private final String markup;
    private final String literalBypass;
    private final List<UiInlineAction> inlineActions;
    private final String suffixMarkup;
    private final UiBodyLine subline;
    private final int width;
    private final boolean alignLeft;

    private UiBodyLine(
            String keyLabelMarkup,
            String markup,
            String literalBypass,
            List<UiInlineAction> inlineActions,
            String suffixMarkup,
            UiBodyLine subline,
            int width,
            boolean alignLeft) {
        this.keyLabelMarkup = keyLabelMarkup;
        this.markup = markup == null ? "" : markup;
        this.literalBypass = literalBypass;
        this.inlineActions = inlineActions == null || inlineActions.isEmpty()
                ? Collections.emptyList()
                : List.copyOf(inlineActions);
        this.suffixMarkup = suffixMarkup;
        this.subline = subline;
        this.width = width > 0 ? width : DEFAULT_WIDTH;
        this.alignLeft = alignLeft;
    }

    public static UiBodyLine of(String markup) {
        return new UiBodyLine(null, markup, null, Collections.emptyList(), null, null, DEFAULT_WIDTH, true);
    }

    public static UiBodyLine of(String markup, int width) {
        return new UiBodyLine(null, markup, null, Collections.emptyList(), null, null, width, true);
    }

    public static UiBodyLine of(String markup, String literalBypass) {
        return new UiBodyLine(null, markup, literalBypass, Collections.emptyList(), null, null, DEFAULT_WIDTH, true);
    }

    public static UiBodyLine of(String markup, String literalBypass, List<UiInlineAction> inlineActions) {
        return new UiBodyLine(null, markup, literalBypass, inlineActions, null, null, DEFAULT_WIDTH, true);
    }

    public static UiBodyLine of(String markup, String literalBypass, List<UiInlineAction> inlineActions, int width) {
        return new UiBodyLine(null, markup, literalBypass, inlineActions, null, null, width, true);
    }

    public static UiBodyLine of(String markup, String literalBypass, List<UiInlineAction> inlineActions, String suffixMarkup) {
        return new UiBodyLine(null, markup, literalBypass, inlineActions, suffixMarkup, null, DEFAULT_WIDTH, true);
    }

    public static UiBodyLine row(String keyLabelMarkup, String valueMarkup) {
        return new UiBodyLine(keyLabelMarkup == null ? "" : keyLabelMarkup, valueMarkup, null, Collections.emptyList(), null, null, DEFAULT_WIDTH, true);
    }

    public static UiBodyLine row(String keyLabelMarkup, String valuePrefixMarkup, String literalBypass) {
        return new UiBodyLine(keyLabelMarkup == null ? "" : keyLabelMarkup, valuePrefixMarkup, literalBypass, Collections.emptyList(), null, null, DEFAULT_WIDTH, true);
    }

    public static UiBodyLine centered(String markup) {
        return new UiBodyLine(null, markup, null, Collections.emptyList(), null, null, DEFAULT_WIDTH, false);
    }

    public static UiBodyLine centered(String markup, List<UiInlineAction> inlineActions) {
        return new UiBodyLine(null, markup, null, inlineActions, null, null, DEFAULT_WIDTH, false);
    }

    public static UiBodyLine literal(String literalText) {
        return new UiBodyLine(null, "", literalText == null ? "" : literalText, Collections.emptyList(), null, null, DEFAULT_WIDTH, true);
    }

    public UiBodyLine withSubline(UiBodyLine subline) {
        return new UiBodyLine(keyLabelMarkup, markup, literalBypass, inlineActions, suffixMarkup, subline, width, alignLeft);
    }

    public UiBodyLine withSuffixMarkup(String suffixMarkup) {
        return new UiBodyLine(keyLabelMarkup, markup, literalBypass, inlineActions, suffixMarkup, subline, width, alignLeft);
    }

    public UiBodyLine withInlineAction(UiInlineAction extraAction) {
        if (extraAction == null) {
            return this;
        }
        List<UiInlineAction> combined = new ArrayList<>(inlineActions.size() + 1);
        combined.addAll(inlineActions);
        combined.add(extraAction);
        return new UiBodyLine(keyLabelMarkup, markup, literalBypass, combined, suffixMarkup, subline, width, alignLeft);
    }

    public boolean isKeyValueRow() {
        return keyLabelMarkup != null && !keyLabelMarkup.isEmpty();
    }

    public String keyLabelMarkup() {
        return keyLabelMarkup;
    }

    public String markup() {
        return markup;
    }

    public String literalBypass() {
        return literalBypass;
    }

    public List<UiInlineAction> inlineActions() {
        return inlineActions;
    }

    public String suffixMarkup() {
        return suffixMarkup;
    }

    public UiBodyLine subline() {
        return subline;
    }

    public int width() {
        return width;
    }

    public boolean alignLeft() {
        return alignLeft;
    }
}
