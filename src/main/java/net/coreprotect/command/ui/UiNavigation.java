package net.coreprotect.command.ui;

import java.util.ServiceLoader;
import java.util.concurrent.atomic.AtomicBoolean;

import org.bukkit.entity.Player;

import net.coreprotect.paper.PaperAdapter;

public final class UiNavigation {

    public interface Registrar {
        void register();
    }

    @FunctionalInterface
    public interface MenuOpener {
        boolean open(Player player, String label);
    }

    @FunctionalInterface
    public interface LookupBuilderOpener {
        boolean open(Player player, String label, UiFilterDraft draft, String errorMessage);
    }

    @FunctionalInterface
    public interface InspectUiOpener {
        boolean open(Player player, String label);
    }

    @FunctionalInterface
    public interface RollbackBuilderOpener {
        boolean open(Player player, String label, boolean restore, UiFilterDraft draft, String errorMessage);
    }

    @FunctionalInterface
    public interface UndoConfirmationOpener {
        boolean open(Player player, String label);
    }

    @FunctionalInterface
    public interface PurgeBuilderOpener {
        boolean open(Player player, String label, String errorMessage);
    }

    private static final AtomicBoolean BOOTSTRAPPED = new AtomicBoolean(false);
    private static volatile MenuOpener menuOpener;
    private static volatile LookupBuilderOpener lookupBuilderOpener;
    private static volatile InspectUiOpener inspectUiOpener;
    private static volatile RollbackBuilderOpener rollbackBuilderOpener;
    private static volatile UndoConfirmationOpener undoConfirmationOpener;
    private static volatile PurgeBuilderOpener purgeBuilderOpener;

    private UiNavigation() {
    }

    public static boolean show(Player player, UiScreen screen) {
        UiTokenStore.nextRequestSeq(player);
        return PaperAdapter.ADAPTER != null && PaperAdapter.ADAPTER.showUiScreen(player, screen);
    }

    public static boolean show(Player player, UiForm form) {
        UiTokenStore.nextRequestSeq(player);
        return PaperAdapter.ADAPTER != null && PaperAdapter.ADAPTER.showUiForm(player, form);
    }

    public static void close(Player player) {
        UiTokenStore.nextRequestSeq(player);
        if (PaperAdapter.ADAPTER != null) {
            PaperAdapter.ADAPTER.closeUi(player);
        }
    }

    public static void ensureRegistered() {
        if (BOOTSTRAPPED.compareAndSet(false, true)) {
            for (Registrar registrar : ServiceLoader.load(Registrar.class, UiNavigation.class.getClassLoader())) {
                if (registrar != null) {
                    registrar.register();
                }
            }
        }
    }

    public static void registerMenuOpener(MenuOpener opener) {
        menuOpener = opener;
    }

    public static void registerLookupBuilderOpener(LookupBuilderOpener opener) {
        lookupBuilderOpener = opener;
    }

    public static void registerInspectUiOpener(InspectUiOpener opener) {
        inspectUiOpener = opener;
    }

    public static void registerRollbackBuilderOpener(RollbackBuilderOpener opener) {
        rollbackBuilderOpener = opener;
    }

    public static void registerUndoConfirmationOpener(UndoConfirmationOpener opener) {
        undoConfirmationOpener = opener;
    }

    public static void registerPurgeBuilderOpener(PurgeBuilderOpener opener) {
        purgeBuilderOpener = opener;
    }

    public static boolean openMenu(Player player, String label) {
        if (player == null) {
            return false;
        }
        ensureRegistered();
        MenuOpener opener = menuOpener;
        return opener != null && opener.open(player, label);
    }

    public static boolean openLookupBuilder(Player player, String label) {
        return openLookupBuilder(player, label, null, null);
    }

    public static boolean openLookupBuilder(Player player, String label, UiFilterDraft draft) {
        return openLookupBuilder(player, label, draft, null);
    }

    public static boolean openLookupBuilder(Player player, String label, UiFilterDraft draft, String errorMessage) {
        if (player == null) {
            return false;
        }
        ensureRegistered();
        LookupBuilderOpener opener = lookupBuilderOpener;
        return opener != null && opener.open(player, label, draft, errorMessage);
    }

    public static boolean openInspectUi(Player player, String label) {
        if (player == null) {
            return false;
        }
        ensureRegistered();
        InspectUiOpener opener = inspectUiOpener;
        return opener != null && opener.open(player, label);
    }

    public static boolean openRollbackBuilder(Player player, String label, boolean restore, UiFilterDraft draft) {
        return openRollbackBuilder(player, label, restore, draft, null);
    }

    public static boolean openRollbackBuilder(Player player, String label, boolean restore, UiFilterDraft draft, String errorMessage) {
        if (player == null) {
            return false;
        }
        ensureRegistered();
        RollbackBuilderOpener opener = rollbackBuilderOpener;
        return opener != null && opener.open(player, label, restore, draft, errorMessage);
    }

    public static boolean openUndoConfirmation(Player player, String label) {
        if (player == null) {
            return false;
        }
        ensureRegistered();
        UndoConfirmationOpener opener = undoConfirmationOpener;
        return opener != null && opener.open(player, label);
    }

    public static boolean openPurgeBuilder(Player player, String label) {
        return openPurgeBuilder(player, label, null);
    }

    public static boolean openPurgeBuilder(Player player, String label, String errorMessage) {
        if (player == null) {
            return false;
        }
        ensureRegistered();
        PurgeBuilderOpener opener = purgeBuilderOpener;
        return opener != null && opener.open(player, label, errorMessage);
    }
}
