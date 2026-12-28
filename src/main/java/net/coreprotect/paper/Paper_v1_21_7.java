package net.coreprotect.paper;

import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import io.papermc.paper.dialog.Dialog;
import io.papermc.paper.dialog.DialogResponseView;
import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.DialogBase;
import io.papermc.paper.registry.data.dialog.action.DialogAction;
import io.papermc.paper.registry.data.dialog.body.DialogBody;
import io.papermc.paper.registry.data.dialog.input.BooleanDialogInput;
import io.papermc.paper.registry.data.dialog.input.DialogInput;
import io.papermc.paper.registry.data.dialog.input.SingleOptionDialogInput;
import io.papermc.paper.registry.data.dialog.input.TextDialogInput;
import io.papermc.paper.registry.data.dialog.type.DialogType;
import net.coreprotect.CoreProtect;
import net.coreprotect.command.ui.UiAction;
import net.coreprotect.command.ui.UiBodyLine;
import net.coreprotect.command.ui.UiButton;
import net.coreprotect.command.ui.UiCallback;
import net.coreprotect.command.ui.UiContext;
import net.coreprotect.command.ui.UiFlag;
import net.coreprotect.command.ui.UiForm;
import net.coreprotect.command.ui.UiFormHandler;
import net.coreprotect.command.ui.UiInput;
import net.coreprotect.command.ui.UiResponse;
import net.coreprotect.command.ui.UiScreen;
import net.coreprotect.command.ui.UiTokenStore;
import net.coreprotect.language.Phrase;
import net.coreprotect.thread.Scheduler;
import net.coreprotect.utility.ChatComponentParser;
import net.coreprotect.utility.Util;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickCallback;
import net.kyori.adventure.text.event.ClickEvent;

public class Paper_v1_21_7 extends Paper_v1_20 {

    private static final int DIALOG_PROTOCOL_VERSION = 771;
    private static final int MIN_WIDTH = 1;
    private static final int MAX_WIDTH = 1024;
    private static final int DEFAULT_INPUT_WIDTH = 200;

    private volatile boolean supportsDialogApi = hasClass("io.papermc.paper.dialog.Dialog");

    private static boolean hasClass(String name) {
        try {
            Class.forName(name, false, Paper_v1_21_7.class.getClassLoader());
            return true;
        }
        catch (ClassNotFoundException | LinkageError e) {
            return false;
        }
    }

    @Override
    public boolean supportsCommandUi(CommandSender sender) {
        if (!supportsDialogApi || !(sender instanceof Player)) {
            return false;
        }
        Player player = (Player) sender;
        try {
            if (!player.isOnline()) {
                return false;
            }
            return player.getProtocolVersion() >= DIALOG_PROTOCOL_VERSION;
        }
        catch (LinkageError | UnsupportedOperationException ignored) {
            return false;
        }
    }

    @Override
    public boolean showUiScreen(Player player, UiScreen screen) {
        if (player == null || screen == null || !supportsCommandUi(player)) {
            return false;
        }
        Util.SenderConnection connection = Util.captureSenderConnection(player);
        if (!connection.isConnected()) {
            return false;
        }
        UiFlag capturedFlag = UiContext.current();
        try {
            List<DialogBody> bodies = PaperDialogLayout.toDialogBodies(screen.body(), player, connection, capturedFlag, MIN_WIDTH, MAX_WIDTH);
            List<UiInput> screenInputs = screen.inputs();
            List<DialogInput> dialogInputs = toDialogInputs(screenInputs);
            int columns = Math.max(1, Math.min(4, screen.columns()));
            List<ActionButton> actions = new ArrayList<>(screen.buttons().size());
            for (UiButton button : screen.buttons()) {
                ActionButton mapped = toActionButton(button, player, connection, capturedFlag, screenInputs, resolveActionButtonWidth(button, columns));
                if (mapped != null) {
                    actions.add(mapped);
                }
            }

            boolean closeOnAction = screen.closeOnAction();
            DialogBase.DialogAfterAction afterAction = closeOnAction
                    ? DialogBase.DialogAfterAction.CLOSE
                    : DialogBase.DialogAfterAction.NONE;

            UiButton exit = screen.exitButton();
            if (exit == null) {
                exit = UiButton.of(Phrase.build(Phrase.UI_ACTION_CLOSE), null, UiButton.DEFAULT_EXIT_WIDTH, null);
            }
            ActionButton exitButton = (exit.action() == null && !closeOnAction)
                    ? toCloseActionButton(exit, player, connection, UiButton.DEFAULT_EXIT_WIDTH)
                    : toActionButton(exit, player, connection, capturedFlag, screenInputs, clampWidth(exit.width(), UiButton.DEFAULT_EXIT_WIDTH));

            DialogBase.Builder baseBuilder = DialogBase.builder(PaperComponentChat.toLegacyComponent(screen.title()))
                    .canCloseWithEscape(true)
                    .pause(false)
                    .afterAction(afterAction)
                    .body(bodies);
            if (!dialogInputs.isEmpty()) {
                baseBuilder.inputs(dialogInputs);
            }
            DialogBase base = baseBuilder.build();

            DialogType type = actions.isEmpty()
                    ? DialogType.notice(exitButton)
                    : DialogType.multiAction(actions, exitButton, columns);

            Dialog dialog = Dialog.create(factory -> factory.empty().base(base).type(type));
            player.showDialog(dialog);
            return true;
        }
        catch (LinkageError | UnsupportedOperationException ignored) {
            return false;
        }
    }

    @Override
    public boolean showUiForm(Player player, UiForm form) {
        if (player == null || form == null || !supportsCommandUi(player)) {
            return false;
        }
        Util.SenderConnection connection = Util.captureSenderConnection(player);
        if (!connection.isConnected()) {
            return false;
        }
        UiFlag capturedFlag = UiContext.current();
        try {
            List<DialogBody> bodies = PaperDialogLayout.toDialogBodies(form.intro(), player, connection, capturedFlag, MIN_WIDTH, MAX_WIDTH);
            List<DialogInput> dialogInputs = toDialogInputs(form.inputs());

            String submitLabel = (form.submitLabel() == null || form.submitLabel().isEmpty())
                    ? Phrase.build(Phrase.UI_ACTION_SUBMIT)
                    : form.submitLabel();
            Component submitTooltip = (form.submitTooltip() == null || form.submitTooltip().isEmpty())
                    ? null
                    : PaperComponentChat.toLegacyComponent(form.submitTooltip());

            long formSeq = UiTokenStore.currentRequestSeq(player);
            UiFormHandler submitHandler = form.submitHandler();
            List<UiInput> formInputs = form.inputs();
            ClickCallback.Options options = ClickCallback.Options.builder()
                    .uses(1)
                    .lifetime(Duration.ofMinutes(5))
                    .build();
            DialogAction submitAction = DialogAction.customClick((view, audience) -> {
                if (audience != player || !connection.isConnected()) {
                    return;
                }
                UiResponse response = extractResponse(view, formInputs);
                Scheduler.executeEntityTask(CoreProtect.getInstance(), player, () -> {
                    if (!connection.isConnected() || UiTokenStore.currentRequestSeq(player) != formSeq) {
                        return;
                    }
                    try (UiContext.Scope ignored = UiContext.push(capturedFlag)) {
                        submitHandler.onSubmit(player, response);
                    }
                }, null);
            }, options);

            ActionButton submitButton = ActionButton.create(
                    PaperComponentChat.toLegacyComponent(submitLabel),
                    submitTooltip,
                    UiButton.DEFAULT_WIDTH,
                    submitAction);

            UiButton cancel = form.cancelButton();
            if (cancel == null) {
                cancel = UiButton.of(Phrase.build(Phrase.UI_ACTION_CANCEL), null, UiButton.DEFAULT_EXIT_WIDTH, null);
            }
            ActionButton cancelButton = toActionButton(cancel, player, connection, capturedFlag, formInputs, clampWidth(cancel.width(), UiButton.DEFAULT_EXIT_WIDTH));

            DialogBase base = DialogBase.builder(PaperComponentChat.toLegacyComponent(form.title()))
                    .canCloseWithEscape(true)
                    .pause(false)
                    .afterAction(DialogBase.DialogAfterAction.CLOSE)
                    .body(bodies)
                    .inputs(dialogInputs)
                    .build();

            DialogType type = DialogType.confirmation(submitButton, cancelButton);
            Dialog dialog = Dialog.create(factory -> factory.empty().base(base).type(type));
            player.showDialog(dialog);
            return true;
        }
        catch (LinkageError | UnsupportedOperationException ignored) {
            return false;
        }
    }

    @Override
    public void closeUi(Player player) {
        if (!supportsDialogApi || player == null) {
            return;
        }
        try {
            player.closeDialog();
        }
        catch (LinkageError | UnsupportedOperationException ignored) {
        }
    }

    private static List<DialogBody> toDialogBodies(List<UiBodyLine> lines, Player player, Util.SenderConnection connection, UiFlag capturedFlag) {
        return PaperDialogLayout.toDialogBodies(lines, player, connection, capturedFlag, MIN_WIDTH, MAX_WIDTH);
    }

    private static List<DialogInput> toDialogInputs(List<UiInput> inputs) {
        if (inputs == null || inputs.isEmpty()) {
            return Collections.emptyList();
        }
        List<DialogInput> dialogInputs = new ArrayList<>(inputs.size());
        for (UiInput input : inputs) {
            if (input instanceof UiInput.Text) {
                UiInput.Text text = (UiInput.Text) input;
                TextDialogInput.Builder builder = DialogInput.text(text.key(), PaperComponentChat.toLegacyComponent(text.label()))
                        .width(clampWidth(text.width(), DEFAULT_INPUT_WIDTH))
                        .labelVisible(true)
                        .maxLength(Math.max(1, text.maxLength()));
                if (text.initial() != null) {
                    builder.initial(text.initial());
                }
                dialogInputs.add(builder.build());
            }
            else if (input instanceof UiInput.SingleOption) {
                UiInput.SingleOption single = (UiInput.SingleOption) input;
                List<UiInput.Option> options = single.options();
                if (options.isEmpty()) {
                    continue;
                }
                int selectedIndex = 0;
                for (int i = 0; i < options.size(); i++) {
                    if (options.get(i).initial()) {
                        selectedIndex = i;
                        break;
                    }
                }
                List<SingleOptionDialogInput.OptionEntry> entries = new ArrayList<>(options.size());
                for (int i = 0; i < options.size(); i++) {
                    UiInput.Option option = options.get(i);
                    entries.add(SingleOptionDialogInput.OptionEntry.create(
                            option.id(),
                            PaperComponentChat.toLegacyComponent(option.display()),
                            i == selectedIndex));
                }
                SingleOptionDialogInput.Builder builder = DialogInput.singleOption(
                        single.key(),
                        PaperComponentChat.toLegacyComponent(single.label()),
                        entries)
                        .width(clampWidth(single.width(), DEFAULT_INPUT_WIDTH))
                        .labelVisible(true);
                dialogInputs.add(builder.build());
            }
            else if (input instanceof UiInput.BooleanToggle) {
                UiInput.BooleanToggle toggle = (UiInput.BooleanToggle) input;
                BooleanDialogInput.Builder builder = DialogInput.bool(toggle.key(), PaperComponentChat.toLegacyComponent(toggle.label()))
                        .initial(toggle.initial());
                if (toggle.onTrue() != null && !toggle.onTrue().isEmpty()) {
                    builder.onTrue(toggle.onTrue());
                }
                if (toggle.onFalse() != null && !toggle.onFalse().isEmpty()) {
                    builder.onFalse(toggle.onFalse());
                }
                dialogInputs.add(builder.build());
            }
        }
        return dialogInputs;
    }

    private ActionButton toCloseActionButton(UiButton button, Player player, Util.SenderConnection connection, int defaultWidth) {
        Component label = PaperComponentChat.toLegacyComponent(button.label());
        Component tooltip = (button.tooltip() == null || button.tooltip().isEmpty())
                ? null
                : PaperComponentChat.toLegacyComponent(button.tooltip());
        int width = clampWidth(button.width(), defaultWidth);
        ClickCallback.Options options = ClickCallback.Options.builder()
                .uses(ClickCallback.UNLIMITED_USES)
                .lifetime(Duration.ofMinutes(15))
                .build();
        long screenSeq = UiTokenStore.currentRequestSeq(player);
        DialogAction closeAction = DialogAction.customClick((view, audience) -> {
            if (audience != player || !connection.isConnected()) {
                return;
            }
            Scheduler.executeEntityTask(CoreProtect.getInstance(), player, () -> {
                if (connection.isConnected() && UiTokenStore.currentRequestSeq(player) == screenSeq) {
                    UiTokenStore.nextRequestSeq(player);
                    closeUi(player);
                }
            }, null);
        }, options);
        return ActionButton.create(label, tooltip, width, closeAction);
    }

    static int resolveActionButtonWidth(UiButton button, int columns) {
        int defaultWidth = columns >= 3 ? UiButton.COMPACT_WIDTH : UiButton.DEFAULT_WIDTH;
        if (button == null || button.width() <= 0) {
            return defaultWidth;
        }
        if (columns >= 3 && button.width() == UiButton.DEFAULT_WIDTH) {
            return UiButton.COMPACT_WIDTH;
        }
        return clampWidth(button.width(), defaultWidth);
    }

    private static ActionButton toActionButton(UiButton button, Player player, Util.SenderConnection connection, UiFlag capturedFlag, List<UiInput> formInputs, int resolvedWidth) {
        if (button == null) {
            return null;
        }
        Component label = PaperComponentChat.toLegacyComponent(button.label());
        Component tooltip = (button.tooltip() == null || button.tooltip().isEmpty())
                ? null
                : PaperComponentChat.toLegacyComponent(button.tooltip());
        int width = clampWidth(resolvedWidth, UiButton.DEFAULT_WIDTH);
        DialogAction dialogAction = toDialogAction(button.action(), player, connection, capturedFlag, formInputs);
        return ActionButton.create(label, tooltip, width, dialogAction);
    }

    private static DialogAction toDialogAction(UiAction action, Player player, Util.SenderConnection connection, UiFlag capturedFlag, List<UiInput> formInputs) {
        if (action == null) {
            return null;
        }
        switch (action.type()) {
            case RUN_COMMAND:
                return action.value() != null ? DialogAction.staticAction(ClickEvent.runCommand(action.value())) : null;
            case SUGGEST_OR_COPY:
                return action.value() != null ? DialogAction.staticAction(ClickEvent.copyToClipboard(action.value())) : null;
            case OPEN_URL: {
                URI uri = ChatComponentParser.parseHttpUri(action.value());
                return uri != null ? DialogAction.staticAction(ClickEvent.openUrl(uri.toString())) : null;
            }
            case BOUND_CALLBACK: {
                long screenSeq = UiTokenStore.currentRequestSeq(player);
                UiCallback callback = action.callback();
                if (callback == null) {
                    return null;
                }
                ClickCallback.Options options = ClickCallback.Options.builder()
                        .uses(1)
                        .lifetime(Duration.ofMinutes(5))
                        .build();
                return DialogAction.customClick((view, audience) -> {
                    if (audience != player || !connection.isConnected()) {
                        return;
                    }
                    UiResponse response = extractResponse(view, formInputs);
                    Scheduler.executeEntityTask(CoreProtect.getInstance(), player, () -> {
                        if (!connection.isConnected() || UiTokenStore.currentRequestSeq(player) != screenSeq) {
                            return;
                        }
                        try (UiContext.Scope ignored = UiContext.push(capturedFlag)) {
                            callback.accept(player, response);
                        }
                    }, null);
                }, options);
            }
            default:
                return null;
        }
    }

    private static UiResponse extractResponse(DialogResponseView view, List<UiInput> inputs) {
        if (view == null || inputs == null || inputs.isEmpty()) {
            return UiResponse.EMPTY;
        }
        Map<String, String> texts = new HashMap<>();
        Map<String, Boolean> booleans = new HashMap<>();
        for (UiInput input : inputs) {
            String key = input.key();
            if (input instanceof UiInput.Text || input instanceof UiInput.SingleOption) {
                String value = view.getText(key);
                if (value != null) {
                    texts.put(key, value);
                }
            }
            else if (input instanceof UiInput.BooleanToggle) {
                Boolean value = view.getBoolean(key);
                if (value != null) {
                    booleans.put(key, value);
                }
            }
        }
        return new UiResponse(texts, booleans, Collections.emptyMap());
    }

    private static int clampWidth(int requested, int defaultWidth) {
        int width = requested <= 0 ? defaultWidth : requested;
        return Math.max(MIN_WIDTH, Math.min(MAX_WIDTH, width));
    }
}
