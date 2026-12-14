package net.coreprotect.paper;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import org.bukkit.entity.Player;

import io.papermc.paper.registry.data.dialog.body.DialogBody;
import net.coreprotect.command.ui.UiBodyLine;
import net.coreprotect.command.ui.UiFlag;
import net.coreprotect.utility.Util;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.JoinConfiguration;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.format.Style;
import net.kyori.adventure.text.format.TextDecoration;

final class PaperDialogLayout {

    static final int SIDE_PADDING = 4;
    static final int SPACE_ADVANCE = 4;
    static final int BOLD_SPACE_ADVANCE = 5;
    private static final int COLUMN_GAP = 10;
    private static final int BULLET_INDENT = 10;
    private static final Key DEFAULT_FONT = Key.key("minecraft", "default");

    // Vanilla stock font glyph advances for ASCII 0x20 (' ') through 0x7E ('~').
    private static final int[] ASCII_ADVANCES = {
            SPACE_ADVANCE, 2, 4, 6, 6, 6, 6, 2, 4, 4, 4, 6, 2, 6, 2, 6,
            6, 6, 6, 6, 6, 6, 6, 6, 6, 6, 2, 2, 5, 6, 5, 6,
            7, 6, 6, 6, 6, 6, 6, 6, 6, 4, 6, 6, 6, 6, 6, 6,
            6, 6, 6, 6, 6, 6, 6, 6, 6, 6, 6, 4, 6, 4, 6, 6,
            3, 6, 6, 6, 6, 6, 5, 6, 6, 2, 6, 5, 3, 6, 6, 6,
            6, 6, 6, 6, 4, 6, 6, 6, 6, 6, 6, 4, 2, 4, 7
    };

    private PaperDialogLayout() {
    }

    static int lineWidthFor(int bodyWidth) {
        return Math.max(40, bodyWidth - 2 * SIDE_PADDING - 1);
    }

    static final class BlockLine {
        final Component component;
        final boolean alignLeft;

        BlockLine(Component component, boolean alignLeft) {
            this.component = component;
            this.alignLeft = alignLeft;
        }
    }

    private static final class BodySegment {
        final int width;
        final int lineWidth;
        final List<BlockLine> lines;
        final int leftNaturalMax;
        final int overallNaturalMax;

        BodySegment(int width, int lineWidth, List<BlockLine> lines, int leftNaturalMax, int overallNaturalMax) {
            this.width = width;
            this.lineWidth = lineWidth;
            this.lines = lines;
            this.leftNaturalMax = leftNaturalMax;
            this.overallNaturalMax = overallNaturalMax;
        }
    }

    static List<DialogBody> toDialogBodies(List<UiBodyLine> lines, Player player, Util.SenderConnection connection, UiFlag capturedFlag, int minWidth, int maxWidth) {
        if (lines == null || lines.isEmpty()) {
            return Collections.emptyList();
        }
        List<BodySegment> segments = new ArrayList<>();
        int sharedLeftNaturalMax = 0;
        int index = 0;
        while (index < lines.size()) {
            UiBodyLine current = lines.get(index);
            if (current == null || isBlankSpacer(current)) {
                index++;
                continue;
            }
            int width = clampWidth(current.width(), UiBodyLine.DEFAULT_WIDTH, minWidth, maxWidth);
            int lineWidth = lineWidthFor(width);

            List<UiBodyLine> block = new ArrayList<>();
            while (index < lines.size()) {
                UiBodyLine next = lines.get(index);
                if (next == null || isBlankSpacer(next)) {
                    break;
                }
                int nextWidth = clampWidth(next.width(), UiBodyLine.DEFAULT_WIDTH, minWidth, maxWidth);
                if (nextWidth != width) {
                    break;
                }
                block.add(next);
                index++;
            }

            List<BlockLine> renderedLines = buildBlockLines(block, player, connection, capturedFlag, lineWidth);
            if (!renderedLines.isEmpty()) {
                int leftNaturalMax = maxMeasurableBlockWidth(renderedLines, lineWidth, true);
                int overallNaturalMax = maxMeasurableBlockWidth(renderedLines, lineWidth, false);
                if (leftNaturalMax > sharedLeftNaturalMax) {
                    sharedLeftNaturalMax = leftNaturalMax;
                }
                segments.add(new BodySegment(width, lineWidth, renderedLines, leftNaturalMax, overallNaturalMax));
            }
        }

        List<DialogBody> bodies = new ArrayList<>(segments.size());
        for (BodySegment segment : segments) {
            int targetWidth = segment.leftNaturalMax > 0 ? Math.min(segment.lineWidth, sharedLeftNaturalMax) : 0;
            Component compactBlock = renderSegmentLines(segment.lines, targetWidth);
            int maxRenderedWidth = Math.max(targetWidth, segment.overallNaturalMax);
            int bodyWidth = maxRenderedWidth > 0
                    ? Math.min(maxWidth, Math.max(segment.width, maxRenderedWidth + 2 * SIDE_PADDING + 4))
                    : segment.width;
            bodies.add(DialogBody.plainMessage(compactBlock, bodyWidth));
        }
        return bodies;
    }

    static List<Component> buildUnpaddedBlockLines(List<UiBodyLine> block, Player player, Util.SenderConnection connection, UiFlag capturedFlag, int lineWidth) {
        List<BlockLine> blockLines = buildBlockLines(block, player, connection, capturedFlag, lineWidth);
        List<Component> out = new ArrayList<>(blockLines.size());
        for (BlockLine blockLine : blockLines) {
            out.add(blockLine.component);
        }
        return out;
    }

    static List<BlockLine> buildBlockLines(List<UiBodyLine> block, Player player, Util.SenderConnection connection, UiFlag capturedFlag, int lineWidth) {
        List<BlockLine> out = new ArrayList<>(block.size());
        int idx = 0;
        while (idx < block.size()) {
            UiBodyLine current = block.get(idx);
            if (isGroupableKeyValueRow(current)) {
                List<UiBodyLine> group = new ArrayList<>();
                while (idx < block.size() && isGroupableKeyValueRow(block.get(idx))) {
                    group.add(block.get(idx));
                    idx++;
                }
                List<Component> kvLines = new ArrayList<>(group.size());
                appendKeyValueLinesUnpadded(group, player, connection, capturedFlag, lineWidth, kvLines);
                for (Component kvLine : kvLines) {
                    out.add(new BlockLine(kvLine, true));
                }
                continue;
            }
            if (isGroupableBulletLine(current)) {
                while (idx < block.size() && isGroupableBulletLine(block.get(idx))) {
                    Component comp = renderSingleLineComponent(block.get(idx), player, connection, capturedFlag);
                    List<Component> wrapped = new ArrayList<>(1);
                    appendWrappedUnpadded(comp, lineWidth, BULLET_INDENT, wrapped);
                    for (Component line : wrapped) {
                        out.add(new BlockLine(line, true));
                    }
                    idx++;
                }
                continue;
            }
            UiBodyLine cursor = current;
            while (cursor != null) {
                boolean alignLeft = cursor.alignLeft();
                int continuationIndent = alignLeft ? 8 : 0;
                Component comp = renderSingleLineComponent(cursor, player, connection, capturedFlag);
                List<Component> split = new ArrayList<>(1);
                splitExplicitNewlines(comp, split);
                for (Component part : split) {
                    List<Component> wrapped = new ArrayList<>(1);
                    appendWrappedUnpadded(part, lineWidth, continuationIndent, wrapped);
                    for (Component line : wrapped) {
                        out.add(new BlockLine(line, alignLeft));
                    }
                }
                cursor = cursor.subline();
            }
            idx++;
        }
        return out;
    }

    static int maxMeasurableBlockWidth(List<BlockLine> lines, int lineWidth, boolean leftAlignedOnly) {
        int max = 0;
        for (BlockLine line : lines) {
            if (leftAlignedOnly && !line.alignLeft) {
                continue;
            }
            int w = measure(line.component);
            if (w > max && w <= lineWidth) {
                max = w;
            }
        }
        return max;
    }

    static Component renderSegmentLines(List<BlockLine> lines, int targetWidth) {
        List<Component> rendered = new ArrayList<>(lines.size());
        for (BlockLine line : lines) {
            if (line.alignLeft && targetWidth > 0) {
                int w = measure(line.component);
                if (w >= 0 && w < targetWidth) {
                    rendered.add(padToWidth(line.component, w, targetWidth));
                    continue;
                }
            }
            rendered.add(line.component);
        }
        return rendered.size() == 1 ? rendered.get(0) : Component.join(JoinConfiguration.newlines(), rendered);
    }

    private static void appendKeyValueLinesUnpadded(List<UiBodyLine> rows, Player player, Util.SenderConnection connection, UiFlag capturedFlag, int lineWidth, List<Component> out) {
        List<Component> labels = new ArrayList<>(rows.size());
        List<Component> values = new ArrayList<>(rows.size());
        int[] labelWidths = new int[rows.size()];
        int widestLabel = 0;
        boolean canAlignTable = true;
        for (int i = 0; i < rows.size(); i++) {
            UiBodyLine row = rows.get(i);
            Component label = PaperComponentChat.toComponent(row.keyLabelMarkup(), null, false);
            Component baseVal = PaperComponentChat.toComponent(row.markup(), row.literalBypass(), true);
            Component fullVal = PaperComponentChat.appendInlineActions(baseVal, row.inlineActions(), player, connection, capturedFlag);
            if (row.suffixMarkup() != null && !row.suffixMarkup().isEmpty()) {
                fullVal = Component.text().append(fullVal).append(PaperComponentChat.toComponent(row.suffixMarkup(), null, true)).asComponent();
            }
            labels.add(label);
            values.add(fullVal);
            int w = measure(label);
            if (w < 0) {
                canAlignTable = false;
            }
            else {
                labelWidths[i] = w;
                if (w > widestLabel) {
                    widestLabel = w;
                }
            }
        }
        int valueColumn = widestLabel + COLUMN_GAP;
        if (canAlignTable && valueColumn < lineWidth - 30) {
            List<Component> formatted = new ArrayList<>(rows.size());
            boolean allFit = true;
            for (int i = 0; i < rows.size(); i++) {
                int valWidth = measure(values.get(i));
                if (valWidth < 0 || valueColumn + valWidth > lineWidth) {
                    allFit = false;
                    break;
                }
                Component midGap = spacing(valueColumn - labelWidths[i]);
                formatted.add(Component.text().append(labels.get(i)).append(midGap).append(values.get(i)).asComponent());
            }
            if (allFit) {
                out.addAll(formatted);
                return;
            }
        }
        for (int i = 0; i < rows.size(); i++) {
            Component inline = Component.text().append(labels.get(i)).append(Component.space()).append(values.get(i)).asComponent();
            appendWrappedUnpadded(inline, lineWidth, COLUMN_GAP, out);
        }
    }

    private static void appendWrappedUnpadded(Component line, int lineWidth, int continuationIndent, List<Component> out) {
        int w = measure(line);
        if (w < 0 || w <= lineWidth) {
            out.add(line);
            return;
        }
        List<Component> wrapped = new ArrayList<>();
        if (wrapMeasuredLineUnpadded(line, lineWidth, continuationIndent, wrapped)) {
            out.addAll(wrapped);
        }
        else {
            out.add(line);
        }
    }

    static int maxMeasurableWidth(List<Component> lines, int lineWidth) {
        int max = 0;
        for (Component line : lines) {
            int w = measure(line);
            if (w > max && w <= lineWidth) {
                max = w;
            }
        }
        return max;
    }

    static Component padLinesToTarget(List<Component> lines, int targetWidth) {
        List<Component> padded = new ArrayList<>(lines.size());
        for (Component line : lines) {
            int w = measure(line);
            if (w >= 0 && w < targetWidth) {
                padded.add(padToWidth(line, w, targetWidth));
            }
            else {
                padded.add(line);
            }
        }
        return padded.size() == 1 ? padded.get(0) : Component.join(JoinConfiguration.newlines(), padded);
    }

    private static boolean isBlankSpacer(UiBodyLine line) {
        return line != null
                && (line.keyLabelMarkup() == null || line.keyLabelMarkup().isEmpty())
                && line.markup().isEmpty()
                && (line.literalBypass() == null || line.literalBypass().isEmpty())
                && line.inlineActions().isEmpty()
                && (line.suffixMarkup() == null || line.suffixMarkup().isEmpty())
                && line.subline() == null;
    }

    static Component renderBodyLineWithSublines(UiBodyLine line, Player player, Util.SenderConnection connection, UiFlag capturedFlag, int lineWidth) {
        List<Component> rawLines = new ArrayList<>(2);
        boolean align = line.alignLeft();
        UiBodyLine cursor = line;
        while (cursor != null) {
            Component comp = renderSingleLineComponent(cursor, player, connection, capturedFlag);
            splitExplicitNewlines(comp, rawLines);
            cursor = cursor.subline();
        }
        if (!align) {
            return rawLines.size() == 1 ? rawLines.get(0) : Component.join(JoinConfiguration.newlines(), rawLines);
        }
        return alignLines(rawLines, lineWidth, 8);
    }

    static Component renderSingleLineComponent(UiBodyLine line, Player player, Util.SenderConnection connection, UiFlag capturedFlag) {
        Component prefix = line.isKeyValueRow()
                ? Component.text()
                        .append(PaperComponentChat.toComponent(line.keyLabelMarkup(), null, false))
                        .append(Component.space())
                        .append(PaperComponentChat.toComponent(line.markup(), line.literalBypass(), true))
                        .asComponent()
                : PaperComponentChat.toComponent(line.markup(), line.literalBypass(), true);
        Component withActions = PaperComponentChat.appendInlineActions(prefix, line.inlineActions(), player, connection, capturedFlag);
        if (line.suffixMarkup() != null && !line.suffixMarkup().isEmpty()) {
            Component suffix = PaperComponentChat.toComponent(line.suffixMarkup(), null, true);
            return Component.text().append(withActions).append(suffix).asComponent();
        }
        return withActions;
    }

    static Component renderKeyValueGroup(List<UiBodyLine> rows, Player player, Util.SenderConnection connection, UiFlag capturedFlag, int lineWidth) {
        List<Component> labels = new ArrayList<>(rows.size());
        List<Component> values = new ArrayList<>(rows.size());
        for (UiBodyLine row : rows) {
            Component label = PaperComponentChat.toComponent(row.keyLabelMarkup(), null, false);
            Component baseVal = PaperComponentChat.toComponent(row.markup(), row.literalBypass(), true);
            Component fullVal = PaperComponentChat.appendInlineActions(baseVal, row.inlineActions(), player, connection, capturedFlag);
            if (row.suffixMarkup() != null && !row.suffixMarkup().isEmpty()) {
                fullVal = Component.text().append(fullVal).append(PaperComponentChat.toComponent(row.suffixMarkup(), null, true)).asComponent();
            }
            labels.add(label);
            values.add(fullVal);
        }
        return alignColumns(labels, values, lineWidth);
    }

    static Component alignColumns(List<Component> labels, List<Component> values, int lineWidth) {
        int count = Math.min(labels.size(), values.size());
        if (count == 0) {
            return Component.empty();
        }
        int[] labelWidths = new int[count];
        int widestLabel = 0;
        boolean canAlignTable = true;
        for (int i = 0; i < count; i++) {
            int w = measure(labels.get(i));
            if (w < 0) {
                canAlignTable = false;
                break;
            }
            labelWidths[i] = w;
            if (w > widestLabel) {
                widestLabel = w;
            }
        }

        int valueColumn = widestLabel + COLUMN_GAP;
        if (canAlignTable && valueColumn < lineWidth - 30) {
            List<Component> tableLines = new ArrayList<>(count);
            boolean allFit = true;
            for (int i = 0; i < count; i++) {
                int valWidth = measure(values.get(i));
                int gap = valueColumn - labelWidths[i];
                if (valWidth < 0 || valueColumn + valWidth > lineWidth) {
                    allFit = false;
                    break;
                }
                Component midGap = spacing(gap);
                int actualMidWidth = measure(midGap);
                int usedWidth = labelWidths[i] + actualMidWidth + valWidth;
                Component trailing = spacing(Math.max(0, lineWidth - usedWidth));
                tableLines.add(Component.text()
                        .append(labels.get(i))
                        .append(midGap)
                        .append(values.get(i))
                        .append(trailing)
                        .asComponent());
            }
            if (allFit) {
                return tableLines.size() == 1 ? tableLines.get(0) : Component.join(JoinConfiguration.newlines(), tableLines);
            }
        }

        List<Component> inlineRows = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            inlineRows.add(Component.text()
                    .append(labels.get(i))
                    .append(Component.space())
                    .append(values.get(i))
                    .asComponent());
        }
        return alignLines(inlineRows, lineWidth, COLUMN_GAP);
    }

    static Component alignLines(List<Component> lines, int lineWidth, int continuationIndent) {
        if (lines == null || lines.isEmpty()) {
            return Component.empty();
        }
        List<Component> out = new ArrayList<>(lines.size());
        for (Component line : lines) {
            if (line == null) {
                continue;
            }
            int width = measure(line);
            if (width < 0) {
                out.add(line);
                continue;
            }
            if (width <= lineWidth) {
                out.add(padToWidth(line, width, lineWidth));
                continue;
            }
            List<Component> wrapped = new ArrayList<>();
            if (wrapMeasuredLine(line, lineWidth, continuationIndent, wrapped)) {
                out.addAll(wrapped);
            }
            else {
                out.add(line);
            }
        }
        return out.size() == 1 ? out.get(0) : Component.join(JoinConfiguration.newlines(), out);
    }

    static Component padToWidth(Component line, int currentWidth, int targetWidth) {
        int remaining = targetWidth - currentWidth;
        if (remaining < SPACE_ADVANCE) {
            return line;
        }
        Component pad = spacing(remaining);
        if (isEmptyText(pad)) {
            return line;
        }
        return Component.text().append(line).append(pad).asComponent();
    }

    static Component spacing(int targetPixels) {
        if (targetPixels < SPACE_ADVANCE) {
            return Component.empty();
        }
        int boldSpaces = targetPixels % SPACE_ADVANCE;
        int regularWidth = targetPixels - boldSpaces * BOLD_SPACE_ADVANCE;
        if (regularWidth >= 0) {
            int regularSpaces = regularWidth / SPACE_ADVANCE;
            if (boldSpaces == 0) {
                return Component.text(" ".repeat(regularSpaces));
            }
            if (regularSpaces == 0) {
                return Component.text(" ".repeat(boldSpaces), Style.style(TextDecoration.BOLD));
            }
            return Component.text()
                    .append(Component.text(" ".repeat(regularSpaces)))
                    .append(Component.text(" ".repeat(boldSpaces), Style.style(TextDecoration.BOLD)))
                    .asComponent();
        }
        int nearestRegular = targetPixels / SPACE_ADVANCE;
        return nearestRegular > 0 ? Component.text(" ".repeat(nearestRegular)) : Component.empty();
    }

    static int advance(int codePoint, boolean bold) {
        int base = baseAdvance(codePoint);
        if (base < 0) {
            return -1;
        }
        return bold ? base + 1 : base;
    }

    private static int baseAdvance(int codePoint) {
        if (codePoint >= ' ' && codePoint <= '~') {
            return ASCII_ADVANCES[codePoint - ' '];
        }
        switch (codePoint) {
            case '\u00A0':
                return SPACE_ADVANCE;
            case '\u00B7': // ·
                return 3;
            case '\u2022': // •
                return 5;
            case '\u2013': // –
            case '\u2026': // …
            case '\u2193': // ↓
            case '\u21B3': // ↳
            case '\u00AB': // «
            case '\u00BB': // »
                return 6;
            case '\u2014': // —
            case '\u25C0': // ◀
            case '\u25B6': // ▶
                return 7;
            case '\u24D8': // ⓘ
                return 8;
            default:
                if (codePoint >= 0x00C0 && codePoint <= 0x00FF) {
                    if ((codePoint >= 0x00CC && codePoint <= 0x00CF) || (codePoint >= 0x00EC && codePoint <= 0x00EF)) {
                        return 4;
                    }
                    return 6;
                }
                return -1;
        }
    }

    static int measure(Component component) {
        if (component == null) {
            return 0;
        }
        List<Span> spans = new ArrayList<>();
        StringBuilder text = new StringBuilder();
        if (!collect(component, Style.empty(), text, spans)) {
            return -1;
        }
        int total = 0;
        for (Span span : spans) {
            boolean bold = span.style.decoration(TextDecoration.BOLD) == TextDecoration.State.TRUE;
            for (int i = span.start; i < span.end; ) {
                int cp = text.codePointAt(i);
                int adv = advance(cp, bold);
                if (adv < 0) {
                    return -1;
                }
                total += adv;
                i += Character.charCount(cp);
            }
        }
        return total;
    }

    private static boolean wrapMeasuredLine(Component line, int lineWidth, int continuationIndent, List<Component> out) {
        return wrapMeasuredLineInternal(line, lineWidth, continuationIndent, true, out);
    }

    private static boolean wrapMeasuredLineUnpadded(Component line, int lineWidth, int continuationIndent, List<Component> out) {
        return wrapMeasuredLineInternal(line, lineWidth, continuationIndent, false, out);
    }

    private static boolean wrapMeasuredLineInternal(Component line, int lineWidth, int continuationIndent, boolean padEachSlice, List<Component> out) {
        StringBuilder text = new StringBuilder();
        List<Span> spans = new ArrayList<>();
        if (!collect(line, Style.empty(), text, spans)) {
            return false;
        }
        if (text.length() == 0) {
            out.add(padEachSlice ? padToWidth(Component.empty(), 0, lineWidth) : Component.empty());
            return true;
        }

        boolean[] boldAt = new boolean[text.length()];
        for (Span span : spans) {
            boolean isBold = span.style.decoration(TextDecoration.BOLD) == TextDecoration.State.TRUE;
            if (isBold) {
                for (int i = span.start; i < span.end; i++) {
                    boldAt[i] = true;
                }
            }
        }

        int start = 0;
        while (start < text.length()) {
            int indent = start == 0 ? 0 : Math.max(0, continuationIndent);
            int width = indent;
            int end = start;
            int lastBreak = -1;
            int widthBeforeBreak = indent;

            while (end < text.length()) {
                int cp = text.codePointAt(end);
                int charLen = Character.charCount(cp);
                if (cp == ' ' && end > start && !hasInteractiveBoundaryAt(spans, end)) {
                    lastBreak = end;
                    widthBeforeBreak = width;
                }
                int adv = advance(cp, boldAt[end]);
                if (adv < 0) {
                    return false;
                }
                if (width + adv > lineWidth) {
                    break;
                }
                width += adv;
                end += charLen;
            }

            int nextStart = end;
            if (end < text.length()) {
                if (lastBreak < 0) {
                    return false;
                }
                end = lastBreak;
                width = widthBeforeBreak;
                nextStart = lastBreak + 1;
                while (nextStart < text.length() && text.charAt(nextStart) == ' ') {
                    nextStart++;
                }
            }

            Component slice = buildSlice(text, spans, start, end, indent);
            if (padEachSlice) {
                int actualIndent = indent > 0 ? measure(spacing(indent)) : 0;
                int actualWidth = (width - indent) + actualIndent;
                out.add(padToWidth(slice, actualWidth, lineWidth));
            }
            else {
                out.add(slice);
            }
            start = nextStart;
        }
        return true;
    }

    private static boolean hasInteractiveBoundaryAt(List<Span> spans, int index) {
        for (Span span : spans) {
            if (index > span.start && index < span.end) {
                return span.style.clickEvent() != null || span.style.hoverEvent() != null;
            }
        }
        return false;
    }

    private static Component buildSlice(StringBuilder text, List<Span> spans, int start, int end, int indentPixels) {
        TextComponent.Builder builder = Component.text();
        if (indentPixels > 0) {
            Component indentComp = spacing(indentPixels);
            if (!isEmptyText(indentComp)) {
                builder.append(indentComp);
            }
        }
        for (Span span : spans) {
            int from = Math.max(start, span.start);
            int to = Math.min(end, span.end);
            if (from < to) {
                builder.append(Component.text(text.substring(from, to), span.style));
            }
        }
        return builder.asComponent();
    }

    private static boolean collect(Component component, Style inherited, StringBuilder text, List<Span> spans) {
        if (!(component instanceof TextComponent)) {
            return false;
        }
        Style merged = component.style().merge(inherited, Style.Merge.Strategy.IF_ABSENT_ON_TARGET);
        String content = ((TextComponent) component).content();
        if (!content.isEmpty()) {
            if ((merged.font() != null && !DEFAULT_FONT.equals(merged.font()))
                    || merged.decoration(TextDecoration.OBFUSCATED) == TextDecoration.State.TRUE
                    || content.indexOf('\n') >= 0) {
                return false;
            }
            for (int i = 0; i < content.length(); ) {
                int cp = content.codePointAt(i);
                if (baseAdvance(cp) < 0) {
                    return false;
                }
                i += Character.charCount(cp);
            }
            int start = text.length();
            text.append(content);
            spans.add(new Span(start, text.length(), merged));
        }
        for (Component child : component.children()) {
            if (!collect(child, merged, text, spans)) {
                return false;
            }
        }
        return true;
    }

    private static void splitExplicitNewlines(Component component, List<Component> dest) {
        if (!containsNewline(component)) {
            dest.add(component);
            return;
        }
        List<TextComponent.Builder> lines = new ArrayList<>();
        lines.add(Component.text());
        flattenByNewline(component, Style.empty(), lines);
        for (TextComponent.Builder lineBuilder : lines) {
            dest.add(lineBuilder.asComponent());
        }
    }

    private static boolean containsNewline(Component component) {
        if (component instanceof TextComponent && ((TextComponent) component).content().indexOf('\n') >= 0) {
            return true;
        }
        for (Component child : component.children()) {
            if (containsNewline(child)) {
                return true;
            }
        }
        return false;
    }

    private static void flattenByNewline(Component component, Style inherited, List<TextComponent.Builder> lines) {
        Style merged = component.style().merge(inherited, Style.Merge.Strategy.IF_ABSENT_ON_TARGET);
        if (component instanceof TextComponent) {
            String content = ((TextComponent) component).content();
            if (!content.isEmpty()) {
                int start = 0;
                int nl;
                while ((nl = content.indexOf('\n', start)) >= 0) {
                    if (nl > start) {
                        lines.get(lines.size() - 1).append(Component.text(content.substring(start, nl), merged));
                    }
                    lines.add(Component.text());
                    start = nl + 1;
                }
                if (start < content.length()) {
                    lines.get(lines.size() - 1).append(Component.text(content.substring(start), merged));
                }
            }
        }
        else {
            lines.get(lines.size() - 1).append(component.style(merged));
            return;
        }
        for (Component child : component.children()) {
            flattenByNewline(child, merged, lines);
        }
    }

    private static boolean isGroupableKeyValueRow(UiBodyLine line) {
        return line != null && line.alignLeft() && line.isKeyValueRow() && line.subline() == null;
    }

    private static boolean isGroupableBulletLine(UiBodyLine line) {
        if (line == null || !line.alignLeft() || line.isKeyValueRow() || line.subline() != null || !line.inlineActions().isEmpty()) {
            return false;
        }
        String raw = line.markup();
        if (raw == null || raw.isEmpty()) {
            return false;
        }
        return raw.startsWith("* ") || raw.startsWith("- ") || raw.contains("| ");
    }

    private static boolean isEmptyText(Component component) {
        return (component instanceof TextComponent)
                && ((TextComponent) component).content().isEmpty()
                && component.children().isEmpty();
    }

    private static int clampWidth(int requested, int defaultWidth, int minWidth, int maxWidth) {
        int width = requested <= 0 ? defaultWidth : requested;
        return Math.max(minWidth, Math.min(maxWidth, width));
    }

    private static final class Span {
        final int start;
        final int end;
        final Style style;

        Span(int start, int end, Style style) {
            this.start = start;
            this.end = end;
            this.style = style;
        }
    }
}
