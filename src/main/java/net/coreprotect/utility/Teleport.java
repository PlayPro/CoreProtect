package net.coreprotect.utility;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.Player;

import net.coreprotect.CoreProtect;
import net.coreprotect.bukkit.BukkitAdapter;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.language.Phrase;
import net.coreprotect.model.BlockGroup;
import net.coreprotect.paper.PaperAdapter;
import net.coreprotect.thread.Scheduler;

public class Teleport {

    private Teleport() {
        throw new IllegalStateException("Utility class");
    }

    public static final class PlayerTeleportState {
        private final boolean vulnerable;
        private final boolean spectator;

        public PlayerTeleportState(boolean vulnerable, boolean spectator) {
            this.vulnerable = vulnerable;
            this.spectator = spectator;
        }

        public boolean isVulnerable() {
            return vulnerable;
        }

        public boolean isSpectator() {
            return spectator;
        }
    }

    public static ConcurrentHashMap<Location, BlockData> revertBlocks = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Location, Long> REVERT_TOKENS = new ConcurrentHashMap<>();
    private static final AtomicLong REVERT_SEQUENCE = new AtomicLong(0L);
    private static final Set<Material> UNSAFE_BLOCKS = createUnsafeBlocks();

    private static Set<Material> createUnsafeBlocks() {
        Set<Material> unsafe = new HashSet<>(Arrays.asList(
                Material.LAVA,
                Material.CAMPFIRE,
                Material.SOUL_CAMPFIRE,
                Material.MAGMA_BLOCK,
                Material.CACTUS,
                Material.SWEET_BERRY_BUSH,
                Material.WITHER_ROSE,
                Material.END_PORTAL,
                Material.END_GATEWAY,
                Material.NETHER_PORTAL));
        unsafe.addAll(BlockGroup.FIRE);
        addMaterialIfPresent(unsafe, "POWDER_SNOW");
        addMaterialIfPresent(unsafe, "POINTED_DRIPSTONE");
        addMaterialIfPresent(unsafe, "SULFUR_SPIKE");
        addMaterialIfPresent(unsafe, "ICICLE");
        return Collections.unmodifiableSet(unsafe);
    }

    private static void addMaterialIfPresent(Set<Material> target, String materialName) {
        Material material = Material.getMaterial(materialName);
        if (material != null) {
            target.add(material);
        }
    }

    private static boolean isUnsafeBlock(Material type) {
        return type != null && UNSAFE_BLOCKS.contains(type);
    }

    private static boolean isSafeLiquid(Material type) {
        return type == Material.WATER || type == Material.BUBBLE_COLUMN;
    }

    public static PlayerTeleportState capturePlayerState(Player player) {
        if (player == null) {
            return new PlayerTeleportState(true, false);
        }
        GameMode gameMode = player.getGameMode();
        boolean spectator = gameMode == GameMode.SPECTATOR;
        boolean vulnerable = gameMode != GameMode.CREATIVE && !spectator && !player.isFlying();
        return new PlayerTeleportState(vulnerable, spectator);
    }

    public static void performSafeTeleport(Player player, Location location, boolean enforceTeleport) {
        performSafeTeleport(player, location, enforceTeleport, ConfigHandler.isFolia, null);
    }

    public static void performSafeTeleport(Player player, Location location, boolean enforceTeleport, PlayerTeleportState playerState) {
        performSafeTeleport(player, location, enforceTeleport, ConfigHandler.isFolia, playerState);
    }

    static void performSafeTeleport(Player player, Location location, boolean enforceTeleport, boolean folia) {
        performSafeTeleport(player, location, enforceTeleport, folia, null);
    }

    static void performSafeTeleport(Player player, Location location, boolean enforceTeleport, boolean folia, PlayerTeleportState preCapturedState) {
        try {
            if (player == null || location == null || location.getWorld() == null) {
                return;
            }

            Location targetLocation = location.clone();
            if (enforceTeleport) {
                if (Double.compare(targetLocation.getX(), Math.floor(targetLocation.getX())) == 0) {
                    targetLocation.setX(targetLocation.getX() + 0.5D);
                }
                if (Double.compare(targetLocation.getZ(), Math.floor(targetLocation.getZ())) == 0) {
                    targetLocation.setZ(targetLocation.getZ() + 0.5D);
                }
            }
            World world = targetLocation.getWorld();
            int minHeight = BukkitAdapter.ADAPTER != null ? BukkitAdapter.ADAPTER.getMinHeight(world) : 0;
            int maxFeetY = world.getMaxHeight() - 2;
            int playerX = targetLocation.getBlockX();
            int playerY = targetLocation.getBlockY();
            int playerZ = targetLocation.getBlockZ();
            if (!enforceTeleport && playerY > maxFeetY) {
                return;
            }

            PlayerTeleportState playerState = preCapturedState;
            if (playerState == null) {
                if (folia && PaperAdapter.ADAPTER != null && !PaperAdapter.ADAPTER.isOwnedByCurrentRegion(player)) {
                    playerState = new PlayerTeleportState(true, false);
                }
                else {
                    playerState = capturePlayerState(player);
                }
            }

            int targetY = Math.min(playerY, maxFeetY);
            int checkY = targetY > minHeight ? targetY - 1 : minHeight;
            boolean safeBlock = false;
            boolean alert = false;

            while (!safeBlock && checkY <= maxFeetY) {
                Block block1 = world.getBlockAt(playerX, checkY, playerZ);
                Block block2 = world.getBlockAt(playerX, checkY + 1, playerZ);
                Material type1 = block1.getType();
                Material type2 = block2.getType();

                if (BlockUtils.passableBlock(block1) && BlockUtils.passableBlock(block2) && !isUnsafeBlock(type1) && !isUnsafeBlock(type2)) {
                    Block blockBelow = checkY > minHeight ? world.getBlockAt(playerX, checkY - 1, playerZ) : null;
                    boolean needsSupport = enforceTeleport || (folia && checkY >= playerY);
                    boolean belowHazardous = blockBelow == null
                            || isUnsafeBlock(blockBelow.getType())
                            || (needsSupport && BlockUtils.passableBlock(blockBelow) && !isSafeLiquid(blockBelow.getType()));

                    if (belowHazardous && playerState.isVulnerable()) {
                        // Folia stops region ticks before plugins can restore temporary blocks.
                        if (!folia && checkY < maxFeetY) {
                            Block blockAboveHead = world.getBlockAt(playerX, checkY + 2, playerZ);
                            if (BlockUtils.passableBlock(blockAboveHead) && !isUnsafeBlock(blockAboveHead.getType())) {
                                Location revertLocation = block1.getLocation();
                                BlockData originalBlockData = block1.getBlockData().clone();
                                long token = REVERT_SEQUENCE.incrementAndGet();
                                REVERT_TOKENS.put(revertLocation, token);
                                if (type1 != Material.BARRIER) {
                                    revertBlocks.put(revertLocation, originalBlockData);
                                    block1.setType(Material.BARRIER);
                                }
                                alert = true;
                                checkY++;
                                safeBlock = true;

                                Scheduler.scheduleSyncDelayedTask(CoreProtect.getInstance(), () -> revertBlockIfUnchanged(revertLocation, token), revertLocation, 1200);
                            }
                        }
                    }
                    else {
                        safeBlock = true;
                    }
                }

                if (!safeBlock && playerState.isSpectator()) {
                    checkY = Math.min(checkY + 1, maxFeetY);
                    safeBlock = true;
                }

                if (safeBlock && (checkY > playerY || enforceTeleport || alert)) {
                    if (checkY != playerY || enforceTeleport) {
                        double oldY = targetLocation.getY();
                        targetLocation.setY(checkY);
                        if (folia) {
                            PaperAdapter.ADAPTER.teleportAsync(player, targetLocation).whenComplete((teleported, failure) -> {
                                if (failure != null) {
                                    ErrorReporter.report(failure);
                                }
                                else if (Boolean.TRUE.equals(teleported)) {
                                    sendTeleportSuccess(player, targetLocation, oldY, enforceTeleport);
                                }
                            });
                        }
                        else if (player.teleport(targetLocation)) {
                            sendTeleportSuccess(player, targetLocation, oldY, enforceTeleport);
                        }
                    }
                    if (alert) {
                        Chat.sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + Color.ITALIC + "- " + Phrase.build(Phrase.DIRT_BLOCK));
                    }
                }

                checkY++;
            }
            if (!safeBlock && enforceTeleport) {
                Chat.sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.TELEPORT_UNSAFE));
            }
        }
        catch (Exception e) {
            ErrorReporter.report(e);
        }
    }

    private static void sendTeleportSuccess(Player player, Location destination, double oldY, boolean enforceTeleport) {
        if (enforceTeleport) {
            String coordinates = "x" + destination.getBlockX() + "/y" + destination.getBlockY() + "/z" + destination.getBlockZ() + "/" + destination.getWorld().getName();
            Chat.sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.TELEPORTED, coordinates));
        }
        else if (destination.getY() >= oldY + 1.0D) {
            Chat.sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.TELEPORTED_SAFETY));
        }
    }

    private static void revertBlockIfUnchanged(Location revertLocation, long expectedToken) {
        if (revertLocation == null || revertLocation.getWorld() == null) {
            return;
        }
        Long currentToken = REVERT_TOKENS.get(revertLocation);
        if (currentToken == null || currentToken.longValue() != expectedToken) {
            return;
        }
        if (!REVERT_TOKENS.remove(revertLocation, currentToken)) {
            return;
        }
        BlockData revertData = revertBlocks.remove(revertLocation);
        if (revertData == null) {
            return;
        }
        Block block = revertLocation.getBlock();
        if (block.getType() == Material.BARRIER) {
            block.setBlockData(revertData);
        }
    }

    public static void revertAllBlocks() {
        for (Location revertLocation : new ArrayList<>(revertBlocks.keySet())) {
            BlockData revertData = revertBlocks.remove(revertLocation);
            REVERT_TOKENS.remove(revertLocation);
            if (revertData == null || revertLocation.getWorld() == null) {
                continue;
            }
            Block block = revertLocation.getBlock();
            if (block.getType() == Material.BARRIER) {
                block.setBlockData(revertData);
            }
        }
    }

}
