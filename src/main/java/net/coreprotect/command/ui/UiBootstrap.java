package net.coreprotect.command.ui;

import net.coreprotect.command.UndoCommand;
import net.coreprotect.listener.player.inspector.InspectorUiSupport;

public final class UiBootstrap implements UiNavigation.Registrar {

    @Override
    public void register() {
        registerAll();
    }

    public static void registerAll() {
        UiNavigation.registerMenuOpener(MenuUi::showLauncher);
        UiNavigation.registerLookupBuilderOpener(LookupBuilderUi::open);
        UiNavigation.registerInspectUiOpener(InspectorUiSupport::openInspectUi);
        UiNavigation.registerRollbackBuilderOpener(RollbackBuilderUi::open);
        UiNavigation.registerUndoConfirmationOpener(UndoCommand::openConfirmation);
        UiNavigation.registerPurgeBuilderOpener(PurgeUi::open);
    }
}
