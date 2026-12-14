package net.coreprotect.paper;

import org.bukkit.block.Sign;

import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;

public class Paper_v1_17 extends PaperHandler {

    @Override
    public String getLine(Sign sign, int line) {
        if (line < 0 || line >= 4) {
            return "";
        }
        if (!isAdventureSupported()) {
            return getLegacySignLine(sign, line);
        }

        try {
            // https://docs.adventure.kyori.net/serializer/
            return LegacyComponentSerializer.legacySection().serialize(sign.line(line));
        }
        catch (LinkageError e) {
            disableAdventure();
            return getLegacySignLine(sign, line);
        }
    }

}
