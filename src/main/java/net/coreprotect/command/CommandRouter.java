package net.coreprotect.command;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import net.coreprotect.command.parser.LocationParser;
import net.coreprotect.command.ui.MenuUi;
import net.coreprotect.command.ui.UiContext;
import net.coreprotect.command.ui.UiDeliveryMode;
import net.coreprotect.command.ui.UiFlag;
import net.coreprotect.command.ui.UiNavigation;
import net.coreprotect.language.Phrase;
import net.coreprotect.model.lookup.PageRequest;
import net.coreprotect.paper.PaperAdapter;
import net.coreprotect.utility.Chat;
import net.coreprotect.utility.ChatUtils;
import net.coreprotect.utility.Color;
import net.coreprotect.utility.Extensions;
import net.coreprotect.utility.VersionUtils;

public final class CommandRouter {
    private final Map<String, Subcommand> byName = new HashMap<>();

    public static CommandRouter createDefault() {
        UiNavigation.ensureRegistered();
        CommandRouter router = new CommandRouter();
        router.register(new SimpleSubcommand("help", Collections.emptySet(), "coreprotect.help",
                (sender, command, label, fullArgs) -> HelpCommand.runCommand(sender, sender.hasPermission("coreprotect.help"), label, fullArgs)));
        router.register(router.new MenuSubcommand());
        router.register(new SimpleSubcommand("rollback", Set.of("rb", "ro"), "coreprotect.rollback",
                (sender, command, label, fullArgs) -> RollbackRestoreCommand.runCommand(sender, command, sender.hasPermission("coreprotect.rollback"), fullArgs, null, 0, 0)));
        router.register(new SimpleSubcommand("restore", Set.of("rs", "re"), "coreprotect.restore",
                (sender, command, label, fullArgs) -> RollbackRestoreCommand.runCommand(sender, command, sender.hasPermission("coreprotect.restore"), fullArgs, null, 0, 0)));
        router.register(new RollbackOrRestoreSubcommand("apply",
                (sender, command, label, fullArgs) -> ApplyCommand.runCommand(sender, command, sender.hasPermission("coreprotect.rollback") || sender.hasPermission("coreprotect.restore"), fullArgs)));
        router.register(new RollbackOrRestoreSubcommand("cancel",
                (sender, command, label, fullArgs) -> CancelCommand.runCommand(sender, command, sender.hasPermission("coreprotect.rollback") || sender.hasPermission("coreprotect.restore"), fullArgs)));
        router.register(new RollbackOrRestoreSubcommand("undo",
                (sender, command, label, fullArgs) -> UndoCommand.runCommand(sender, command, sender.hasPermission("coreprotect.rollback") || sender.hasPermission("coreprotect.restore"), fullArgs)));
        router.register(new SimpleSubcommand("purge", Collections.emptySet(), "coreprotect.purge",
                (sender, command, label, fullArgs) -> PurgeCommand.runCommand(sender, label, sender.hasPermission("coreprotect.purge"), fullArgs)));
        router.register(new SimpleSubcommand("inspect", Set.of("i", "inspector"), "coreprotect.inspect",
                (sender, command, label, fullArgs) -> InspectCommand.runCommand(sender, command, label, sender.hasPermission("coreprotect.inspect"), fullArgs)));
        router.register(new SimpleSubcommand("lookup", Set.of("l"), "coreprotect.lookup",
                (sender, command, label, fullArgs) -> LookupCommand.runCommand(sender, command, label, sender.hasPermission("coreprotect.lookup"), fullArgs)));
        router.register(new SimpleSubcommand("sfmachine", Collections.emptySet(), "coreprotect.lookup",
                (sender, command, label, fullArgs) -> SlimefunMachineCommand.run(sender, label, fullArgs)));
        router.register(new PageSubcommand());
        router.register(new NearSubcommand());
        router.register(new SimpleSubcommand("teleport", Set.of("tp"), "coreprotect.teleport",
                (sender, command, label, fullArgs) -> TeleportCommand.runCommand(sender, label, sender.hasPermission("coreprotect.teleport"), fullArgs)));
        router.register(new SimpleSubcommand("status", Set.of("stats", "version"), "coreprotect.status",
                (sender, command, label, fullArgs) -> StatusCommand.runCommand(sender, sender.hasPermission("coreprotect.status"), fullArgs)));
        router.register(new SimpleSubcommand("reload", Collections.emptySet(), "coreprotect.reload",
                (sender, command, label, fullArgs) -> ReloadCommand.runCommand(sender, sender.hasPermission("coreprotect.reload"), fullArgs)));
        router.register(new SimpleSubcommand("consumer", Collections.emptySet(), "coreprotect.consumer",
                (sender, command, label, fullArgs) -> ConsumerCommand.runCommand(sender, label, sender.hasPermission("coreprotect.consumer"), fullArgs)));
        router.register(new SimpleSubcommand("network-debug", Collections.emptySet(), "coreprotect.networking",
                (sender, command, label, fullArgs) -> NetworkDebugCommand.runCommand(sender, sender.hasPermission("coreprotect.networking"), fullArgs)));
        router.register(new SimpleSubcommand("give", Collections.emptySet(), "coreprotect.give",
                (sender, command, label, fullArgs) -> GiveCommand.runCommand(sender, command, label, sender.hasPermission("coreprotect.give"), fullArgs)));
        router.register(new SimpleSubcommand("migrate-db", Collections.emptySet(), "coreprotect.migrate",
                (sender, command, label, fullArgs) -> {
                    if (!sender.hasPermission("coreprotect.migrate")) {
                        Chat.sendMessage(sender, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.NO_PERMISSION));
                    }
                    else if (!VersionUtils.validDonationKey()) {
                        Chat.sendMessage(sender, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.DONATION_KEY_REQUIRED));
                    }
                    else {
                        Extensions.runDatabaseMigrationWithLabel(label, "migrate-db", sender, fullArgs);
                    }
                }));
        return router;
    }

    public void register(Subcommand command) {
        Objects.requireNonNull(command, "command");
        addKey(command.name(), command);
        for (String alias : command.aliases()) {
            addKey(alias, command);
        }
    }

    public Set<String> registeredKeys() {
        return Collections.unmodifiableSet(byName.keySet());
    }

    public Subcommand find(String key) {
        return key == null ? null : byName.get(key.toLowerCase(Locale.ROOT));
    }

    public List<String> subcommandNames() {
        List<String> names = new ArrayList<>();
        for (Map.Entry<String, Subcommand> entry : byName.entrySet()) {
            if (entry.getValue() != null && entry.getKey().equals(entry.getValue().name())) {
                names.add(entry.getKey());
            }
        }
        names.sort(Comparator.naturalOrder());
        return names;
    }

    public boolean execute(CommandSender sender, Command command, String label, String[] fullArgs) {
        Objects.requireNonNull(sender, "sender");
        String safeLabel = resolveLabel(label, command);
        if (fullArgs == null || fullArgs.length == 0) {
            return executeDefault(sender, command, safeLabel, UiFlag.DEFAULT);
        }

        String[] safeArgs = sanitizeArgs(fullArgs);
        CommandArguments.UiFlagResult flagResult = CommandArguments.extractUiFlags(safeArgs);
        String[] effectiveArgs = flagResult.args;
        UiFlag flag = flagResult.flag;
        if (effectiveArgs.length == 0) {
            return executeDefault(sender, command, safeLabel, flag);
        }

        String rawKey = effectiveArgs[0];
        String key = rawKey.toLowerCase(Locale.ROOT);
        Subcommand subcommand = byName.get(key);
        if (subcommand == null) {
            String stripped = ChatUtils.stripFormatting(rawKey);
            Chat.sendMessage(sender, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.COMMAND_NOT_FOUND, Color.WHITE, "/" + safeLabel + " " + stripped));
            return true;
        }

        try (UiContext.Scope ignored = UiContext.push(flag)) {
            subcommand.execute(sender, command, safeLabel, effectiveArgs);
        }
        return true;
    }

    private static String[] sanitizeArgs(String[] args) {
        for (String arg : args) {
            if (arg == null) {
                String[] copy = new String[args.length];
                for (int i = 0; i < args.length; i++) {
                    copy[i] = args[i] == null ? "" : args[i];
                }
                return copy;
            }
        }
        return args;
    }

    private boolean executeDefault(CommandSender sender, Command command, String label, UiFlag flag) {
        try (UiContext.Scope ignored = UiContext.push(flag)) {
            Subcommand help = byName.get("help");
            if (help != null && help.canUse(sender)) {
                help.execute(sender, command, label, new String[0]);
                return true;
            }
            if (sender instanceof Player && UiDeliveryMode.resolve(sender, flag, false) == UiDeliveryMode.DIALOG) {
                boolean hasAnyPermitted = false;
                for (String name : subcommandNames()) {
                    Subcommand cmd = byName.get(name);
                    if (cmd != null && cmd.canUse(sender)) {
                        hasAnyPermitted = true;
                        break;
                    }
                }
                if (!hasAnyPermitted) {
                    Chat.sendMessage(sender, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.NO_PERMISSION));
                    return true;
                }
                if (UiNavigation.openMenu((Player) sender, label)) {
                    return true;
                }
            }
            return executeGenericHelp(sender, label);
        }
    }

    private boolean executeGenericHelp(CommandSender sender, String label) {
        List<String> permitted = new ArrayList<>();
        for (String name : subcommandNames()) {
            Subcommand cmd = byName.get(name);
            if (cmd != null && cmd.canUse(sender)) {
                permitted.add(name);
            }
        }
        if (permitted.isEmpty()) {
            Chat.sendMessage(sender, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.NO_PERMISSION));
            return true;
        }
        Chat.sendMessage(sender, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.HELP_AVAILABLE_COMMANDS));
        for (String name : permitted) {
            Chat.sendMessage(sender, Color.DARK_AQUA + "/" + label + " " + name);
        }
        Chat.sendMessage(sender, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.HELP_TIP, Color.DARK_AQUA + "/" + label + " help" + Color.WHITE));
        return true;
    }

    private void addKey(String key, Subcommand command) {
        String normalized = key == null ? "" : key.trim();
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException("Command name/alias cannot be blank");
        }
        byName.put(normalized.toLowerCase(Locale.ROOT), command);
    }

    private static String resolveLabel(String label, Command command) {
        if (label != null && !label.trim().isEmpty()) {
            return label.trim();
        }
        if (command != null && command.getName() != null && !command.getName().trim().isEmpty()) {
            return command.getName().trim();
        }
        return "co";
    }

    @FunctionalInterface
    private interface Executor {
        void execute(CommandSender sender, Command command, String label, String[] fullArgs);
    }

    private final class MenuSubcommand implements Subcommand {
        @Override
        public String name() {
            return "menu";
        }

        @Override
        public boolean canUse(CommandSender sender) {
            return sender instanceof Player
                    && PaperAdapter.ADAPTER != null
                    && PaperAdapter.ADAPTER.supportsCommandUi(sender)
                    && MenuUi.hasAnyLauncherPermission(sender);
        }

        @Override
        public void execute(CommandSender sender, Command command, String label, String[] fullArgs) {
            if (!MenuUi.hasAnyLauncherPermission(sender)) {
                Chat.sendMessage(sender, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.NO_PERMISSION));
                return;
            }
            if (fullArgs != null && fullArgs.length > 1) {
                Chat.sendMessage(sender, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.INVALID_PARAMETER, fullArgs[1]));
                return;
            }
            if (!(sender instanceof Player)) {
                Chat.sendMessage(sender, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.COMMAND_PLAYERS));
                return;
            }
            UiFlag currentFlag = UiContext.current();
            if (currentFlag == UiFlag.FORCE_CHAT) {
                executeDefault(sender, command, label, UiFlag.FORCE_CHAT);
                return;
            }
            Player player = (Player) sender;
            if (PaperAdapter.ADAPTER != null && PaperAdapter.ADAPTER.supportsCommandUi(player)) {
                UiFlag openFlag = currentFlag == UiFlag.DEFAULT ? UiFlag.FORCE_UI : currentFlag;
                try (UiContext.Scope ignored = UiContext.push(openFlag)) {
                    if (UiNavigation.openMenu(player, label)) {
                        return;
                    }
                }
            }
            executeDefault(sender, command, label, UiFlag.FORCE_CHAT);
        }
    }

    private static final class SimpleSubcommand implements Subcommand {
        private final String name;
        private final Set<String> aliases;
        private final String permission;
        private final Executor executor;

        private SimpleSubcommand(String name, Set<String> aliases, String permission, Executor executor) {
            this.name = name;
            this.aliases = aliases;
            this.permission = permission;
            this.executor = executor;
        }

        @Override
        public String name() {
            return name;
        }

        @Override
        public Set<String> aliases() {
            return aliases;
        }

        @Override
        public String permission() {
            return permission;
        }

        @Override
        public void execute(CommandSender sender, Command command, String label, String[] fullArgs) {
            executor.execute(sender, command, label, fullArgs);
        }
    }

    private static final class RollbackOrRestoreSubcommand implements Subcommand {
        private final String name;
        private final Executor executor;

        private RollbackOrRestoreSubcommand(String name, Executor executor) {
            this.name = name;
            this.executor = executor;
        }

        @Override
        public String name() {
            return name;
        }

        @Override
        public boolean canUse(CommandSender sender) {
            return sender.hasPermission("coreprotect.rollback") || sender.hasPermission("coreprotect.restore");
        }

        @Override
        public void execute(CommandSender sender, Command command, String label, String[] fullArgs) {
            executor.execute(sender, command, label, fullArgs);
        }
    }

    private static final class PageSubcommand implements Subcommand {
        @Override
        public String name() {
            return "page";
        }

        @Override
        public Set<String> aliases() {
            return Set.of("pg");
        }

        @Override
        public boolean canUse(CommandSender sender) {
            return sender.hasPermission("coreprotect.lookup")
                    || sender.hasPermission("coreprotect.inspect")
                    || sender.hasPermission("coreprotect.lookup.near");
        }

        @Override
        public void execute(CommandSender sender, Command command, String label, String[] fullArgs) {
            LookupCommand.runCommand(sender, command, label, sender.hasPermission("coreprotect.lookup"), fullArgs);
        }
    }

    private static final class NearSubcommand implements Subcommand {
        @Override
        public String name() {
            return "near";
        }

        @Override
        public String permission() {
            return "coreprotect.lookup.near";
        }

        @Override
        public void execute(CommandSender sender, Command command, String label, String[] fullArgs) {
            if (!canUse(sender)) {
                Chat.sendMessage(sender, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.NO_PERMISSION));
                return;
            }
            List<String> remaining = fullArgs.length > 1
                    ? Arrays.asList(fullArgs).subList(1, fullArgs.length)
                    : Collections.emptyList();
            if (PageRequest.fromArgs(remaining).pageOnly) {
                LookupCommand.runCommand(sender, command, label, true, fullArgs);
                return;
            }
            List<String> merged = CommandArguments.mergeSeparatedValues(remaining);
            boolean hasRadius = containsRadiusFlag(remaining) || containsRadiusFlag(merged);
            boolean hasCoordinate = containsCoordinateFlag(remaining) || containsCoordinateFlag(merged);
            boolean hasContainer = containsContainerFlag(remaining) || containsContainerFlag(merged);
            if ((hasRadius || hasCoordinate || hasContainer) && !sender.hasPermission("coreprotect.lookup")) {
                Chat.sendMessage(sender, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.NO_PERMISSION));
                return;
            }
            String[] routedArgs = new String[merged.size() + (hasRadius ? 1 : 2)];
            routedArgs[0] = fullArgs[0];
            int dest = 1;
            if (!hasRadius) {
                routedArgs[dest++] = "r:5x5";
            }
            for (String token : merged) {
                routedArgs[dest++] = token;
            }
            LookupCommand.runCommand(sender, command, label, true, routedArgs);
        }

        private static boolean containsRadiusFlag(List<String> tokens) {
            for (String token : tokens) {
                String normalized = CommandArguments.normalize(token);
                if (normalized.startsWith("r:") || normalized.startsWith("radius:")) {
                    return true;
                }
            }
            return false;
        }

        private static boolean containsCoordinateFlag(List<String> tokens) {
            for (String token : tokens) {
                if (LocationParser.stripCoordinatePrefix(CommandArguments.normalize(token)) != null) {
                    return true;
                }
            }
            return false;
        }

        private static boolean containsContainerFlag(List<String> tokens) {
            for (String token : tokens) {
                String normalized = CommandArguments.normalize(token);
                if (normalized.equals("#container")) {
                    return true;
                }
                String userSpec = stripUserPrefix(normalized);
                if (userSpec != null) {
                    for (String part : userSpec.split(",")) {
                        if (part.trim().equals("#container")) {
                            return true;
                        }
                    }
                }
            }
            return false;
        }

        private static String stripUserPrefix(String normalized) {
            for (String prefix : new String[] { "u:", "user:", "users:", "p:" }) {
                if (normalized.startsWith(prefix)) {
                    return normalized.substring(prefix.length());
                }
            }
            return null;
        }
    }
}
