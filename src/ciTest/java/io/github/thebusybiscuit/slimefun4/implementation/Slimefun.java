package io.github.thebusybiscuit.slimefun4.implementation;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;

public final class Slimefun {
    public static final Ticker TICKER = new Ticker();
    public static final BlockDataService DATA = new BlockDataService();

    public static Ticker getTickerTask() {
        return TICKER;
    }

    public static BlockDataService getBlockDataService() {
        return DATA;
    }

    public static final class Ticker {
        public boolean deletedSoon;

        public boolean isDeletedSoon(Location location) {
            return deletedSoon;
        }
    }

    public static final class BlockDataService {
        private String id;

        public boolean isTileEntity(Material material) {
            return true;
        }

        public void setBlockData(Block block, String id) {
            this.id = id;
        }

        public java.util.Optional<String> getBlockData(Block block) {
            return java.util.Optional.ofNullable(id);
        }
    }
}
