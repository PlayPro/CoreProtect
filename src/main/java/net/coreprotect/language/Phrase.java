package net.coreprotect.language;

import net.coreprotect.utility.ChatMessage;
import net.coreprotect.utility.Color;
import net.coreprotect.utility.StringUtils;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public enum Phrase {

    ACTION_NOT_SUPPORTED,
    AMOUNT_BLOCK,
    AMOUNT_CHUNK,
    AMOUNT_ENTITY,
    AMOUNT_ITEM,
    API_TEST,
    CACHE_ERROR,
    CACHE_RELOAD,
    CHECK_CONFIG,
    COMMAND_CONSOLE,
    COMMAND_NOT_FOUND,
    COMMAND_PLAYERS,
    COMMAND_THROTTLED,
    CONSUMER_ERROR,
    CONSUMER_TOGGLED,
    CONTAINER_HEADER,
    CORE_NOT_READY,
    CPU_CORES,
    DATABASE_BUSY,
    DATABASE_FALLBACK,
    DATABASE_INDEX_ERROR,
    DATABASE_LOCKED_1,
    DATABASE_LOCKED_2,
    DATABASE_LOCKED_3,
    DATABASE_LOCKED_4,
    DATABASE_LOCK_LOST,
    DATABASE_PERSISTENCE_HALTED,
    DATABASE_QUEUE_LOSS,
    DATABASE_RECOVERY_FAILED,
    DATABASE_RECOVERY_STARTED,
    DATABASE_RECOVERY_SUCCESS,
    DATABASE_TYPE_OVERRIDE,
    DATABASE_UNREACHABLE,
    DEVELOPMENT_BRANCH,
    DIRT_BLOCK,
    DISABLE_SUCCESS,
    DONATION_KEY_REQUIRED,
    ENABLE_FAILED,
    ENABLE_SUCCESS,
    ENJOY_COREPROTECT,
    FINISHING_CONVERSION,
    FINISHING_LOGGING,
    FIRST_VERSION,
    GLOBAL_LOOKUP,
    GLOBAL_ROLLBACK,
    HELP_ACTION_1,
    HELP_ACTION_2,
    HELP_AVAILABLE_COMMANDS,
    HELP_COMMAND,
    HELP_CONSUMER_COMMAND,
    HELP_COORDINATES,
    HELP_EXCLUDE_1,
    HELP_EXCLUDE_2,
    HELP_FILTER_1,
    HELP_FILTER_2,
    HELP_HEADER,
    HELP_INCLUDE_1,
    HELP_INCLUDE_2,
    HELP_INSPECT_1,
    HELP_INSPECT_2,
    HELP_INSPECT_3,
    HELP_INSPECT_4,
    HELP_INSPECT_5,
    HELP_INSPECT_6,
    HELP_INSPECT_7,
    HELP_INSPECT_COMMAND,
    HELP_LIST,
    HELP_LOOKUP_1,
    HELP_LOOKUP_2,
    HELP_LOOKUP_COMMAND,
    HELP_NEAR_COMMAND,
    HELP_NO_INFO,
    HELP_PARAMETER,
    HELP_PARAMS_1,
    HELP_PARAMS_2,
    HELP_PARAMS_3,
    HELP_PARAMS_4,
    HELP_PARAMS_5,
    HELP_PARAMS_6,
    HELP_PARAMS_7,
    HELP_PURGE_1,
    HELP_PURGE_2,
    HELP_PURGE_3,
    HELP_PURGE_4,
    HELP_PURGE_5,
    HELP_PURGE_6,
    HELP_PURGE_7,
    HELP_PURGE_COMMAND,
    HELP_RADIUS_1,
    HELP_RADIUS_2,
    HELP_RELOAD_COMMAND,
    HELP_RESTORE_COMMAND,
    HELP_ROLLBACK_COMMAND,
    HELP_STATUS,
    HELP_STATUS_COMMAND,
    HELP_TELEPORT,
    HELP_TIME_1,
    HELP_TIME_2,
    HELP_TIP,
    HELP_UNDO_COMMAND,
    HELP_USER_1,
    HELP_USER_2,
    INCOMPATIBLE_ACTION,
    INSPECTOR_ERROR,
    INSPECTOR_TOGGLED,
    INTEGRATION_ERROR,
    INTEGRATION_SUCCESS,
    INTEGRATION_VERSION,
    INTERACTIONS_HEADER,
    INVALID_ACTION,
    INVALID_BRANCH_1,
    INVALID_BRANCH_2,
    INVALID_BRANCH_3,
    INVALID_CONTAINER,
    INVALID_DONATION_KEY,
    INVALID_INCLUDE,
    INVALID_INCLUDE_COMBO,
    INVALID_PARAMETER,
    INVALID_ITEM_ID,
    INVALID_RADIUS,
    INVALID_SELECTION,
    INVALID_TIME_RANGE,
    INVALID_USERNAME,
    INVALID_WORLD,
    INVENTORY_FULL,
    LATEST_VERSION,
    LINK_DISCORD,
    LINK_DOWNLOAD,
    LINK_PATREON,
    LINK_WIKI_BLOCK,
    LINK_WIKI_ENTITY,
    LOGGING_ITEMS,
    LOGGING_TIME_LIMIT,
    LOOKUP_BLOCK,
    LOOKUP_CONTAINER,
    LOOKUP_FAILED,
    LOOKUP_HEADER,
    LOOKUP_INTERACTION,
    LOOKUP_ITEM,
    LOOKUP_LOGIN,
    LOOKUP_PAGE,
    LOOKUP_PREVIOUS_MISSING,
    LOOKUP_PROJECTILE,
    LOOKUP_ROWS_FOUND,
    LOOKUP_SEARCHING,
    LOOKUP_STORAGE,
    LOOKUP_TIME,
    LOOKUP_TOOLTIP_DATA,
    LOOKUP_TOOLTIP_ROLLED_BACK,
    LOOKUP_TOOLTIP_SLOT,
    LOOKUP_TOOLTIP_TYPE,
    LOOKUP_USERNAME,
    MAXIMUM_PURGE_RADIUS,
    MAXIMUM_RADIUS,
    MESSAGE_FILTER_TOO_SHORT,
    MISSING_ACTION_USER,
    MISSING_LOOKUP_TIME,
    MISSING_LOOKUP_USER,
    MISSING_PARAMETERS,
    MISSING_ROLLBACK_RADIUS,
    MISSING_ROLLBACK_USER,
    MYSQL_UNAVAILABLE,
    NETWORK_CONNECTION,
    NETWORK_DEBUG_UNAVAILABLE,
    NETWORK_TEST,
    NO_DATA,
    NO_DATA_LOCATION,
    NO_PERMISSION,
    NO_RESULTS,
    NO_RESULTS_PAGE,
    NO_ROLLBACK,
    PATCH_INTERRUPTED,
    PATCH_OUTDATED_1,
    PATCH_OUTDATED_2,
    PATCH_PROCESSING,
    PATCH_SKIP_UPDATE,
    PATCH_STARTED,
    PATCH_SUCCESS,
    PATCH_TABLE_COMPLETED,
    PATCH_TABLE_STARTED,
    PATCH_UPGRADING,
    PLEASE_SELECT,
    PREVIEW_CANCELLED,
    PREVIEW_CANCELLING,
    PREVIEW_IN_GAME,
    PREVIEW_TRANSACTION,
    PRIMARY_THREAD_ERROR,
    PURGE_ABORTED,
    PURGE_COMMIT_UNKNOWN,
    PURGE_ERROR,
    PURGE_FAILED,
    PURGE_INCOMPLETE,
    PURGE_IN_PROGRESS,
    PURGE_MAINTENANCE_FAILED,
    PURGE_MINIMUM_TIME,
    PURGE_NOTICE_1,
    PURGE_NOTICE_2,
    PURGE_OPTIMIZING,
    PURGE_PROCESSING,
    PURGE_REOPEN_REQUIRED,
    PURGE_REPAIRING,
    PURGE_ROWS,
    PURGE_STARTED,
    PURGE_SUCCESS,
    RAM_STATS,
    RELOAD_FAILED,
    RELOAD_IN_PROGRESS,
    RELOAD_STARTED,
    RELOAD_SUCCESS,
    ROLLBACK_ABORTED,
    ROLLBACK_CHUNKS_FOUND,
    ROLLBACK_CHUNKS_MODIFIED,
    ROLLBACK_COMPLETED,
    ROLLBACK_EXCLUDED_USERS,
    ROLLBACK_FAILED,
    ROLLBACK_FINALIZE_FAILED,
    ROLLBACK_INCLUDE,
    ROLLBACK_IN_PROGRESS,
    ROLLBACK_LENGTH,
    ROLLBACK_MARKERS_PENDING,
    ROLLBACK_MODIFIED,
    ROLLBACK_PROCESSED_CHUNKS,
    ROLLBACK_RADIUS,
    ROLLBACK_SELECTION,
    ROLLBACK_SKIPPED_CHUNKS,
    ROLLBACK_SKIPPED_SUFFIX,
    ROLLBACK_SKIPPED_WORLDS,
    ROLLBACK_STARTED,
    ROLLBACK_STARTED_SIMPLE,
    ROLLBACK_SUMMARY,
    ROLLBACK_TIME,
    ROLLBACK_WORLD_ACTION,
    SERVER_NOT_READY,
    SIGN_HEADER,
    STATUS_AUTO_PURGE,
    STATUS_CONSUMER,
    STATUS_DATABASE,
    STATUS_DATABASE_STATE,
    STATUS_INITIALIZED,
    STATUS_INTEGRATION,
    STATUS_LICENSE,
    STATUS_NOT_INITIALIZED,
    STATUS_NOT_RUNNING,
    STATUS_QUEUE_AGO,
    STATUS_QUEUE_COUNTS,
    STATUS_QUEUE_HALTED,
    STATUS_QUEUE_IDLE,
    STATUS_QUEUE_MAINTENANCE,
    STATUS_QUEUE_OFFLINE,
    STATUS_QUEUE_PAUSED,
    STATUS_QUEUE_READING,
    STATUS_QUEUE_TIMING,
    STATUS_QUEUE_WAITING,
    STATUS_QUEUE_WRITING,
    STATUS_SYSTEM,
    STATUS_VERSION,
    TELEPORTED,
    TELEPORTED_SAFETY,
    TELEPORT_PLAYERS,
    TELEPORT_UNSAFE,
    TIME_DAYS,
    TIME_HOURS,
    TIME_MINUTES,
    TIME_MONTHS,
    TIME_SECONDS,
    TIME_UNITS,
    TIME_WEEKS,
    TIME_YEARS,
    UI_ACTION_ADJUST_FILTERS,
    UI_ACTION_ANY_TIME,
    UI_ACTION_APPLY,
    UI_ACTION_APPLY_PREVIEW,
    UI_ACTION_BACK,
    UI_ACTION_BLOCK_TAGS,
    UI_ACTION_CANCEL,
    UI_ACTION_CANCEL_PREVIEW,
    UI_ACTION_CENTER,
    UI_ACTION_CLEAR,
    UI_ACTION_CLEAR_ALL,
    UI_ACTION_CLOSE,
    UI_ACTION_COMMON_CAUSES,
    UI_ACTION_CONFIRM,
    UI_ACTION_COPY_COMMAND,
    UI_ACTION_DONE,
    UI_ACTION_EDIT_FILTERS,
    UI_ACTION_ENTITIES,
    UI_ACTION_GIVEN,
    UI_ACTION_HELD_ITEM,
    UI_ACTION_LAST_INSPECT,
    UI_ACTION_LOOKUP_AREA,
    UI_ACTION_LOOKUP_CONTAINER,
    UI_ACTION_LOOKUP_NEAR,
    UI_ACTION_MATERIALS,
    UI_ACTION_MENU,
    UI_ACTION_MIGRATE_DB,
    UI_ACTION_MULTI_ACTION,
    UI_ACTION_NETWORK_DEBUG,
    UI_ACTION_ONLINE_PLAYERS,
    UI_ACTION_OPEN_TOOL,
    UI_ACTION_OTHER,
    UI_ACTION_PAGE_ROWS,
    UI_ACTION_PREVIEW_RESTORE,
    UI_ACTION_PREVIEW_ROLLBACK,
    UI_ACTION_PREVIOUS,
    UI_ACTION_PRINT_CHAT,
    UI_ACTION_PURGE_DATA,
    UI_ACTION_RECOVERY,
    UI_ACTION_REFRESH,
    UI_ACTION_RELOAD_CONFIG,
    UI_ACTION_REOPEN_LOOKUP,
    UI_ACTION_REVIEW,
    UI_ACTION_REVIEW_CHANGES,
    UI_ACTION_SEARCH,
    UI_ACTION_SUBMIT,
    UI_ACTION_TELEPORT,
    UI_ACTION_TOGGLE_INSPECTOR,
    UI_ACTION_UNDO,
    UI_ACTION_USE_CURRENT_POS,
    UI_ACTION_VIEW_ROWS,
    UI_ACTION_WIKI_BLOCKS,
    UI_ACTION_WIKI_ENTITIES,
    UI_ACTION_WORLD_SPAWN,
    UI_FIELD_ACTION,
    UI_FIELD_COORDINATES,
    UI_FIELD_CUSTOM_WORLD,
    UI_FIELD_EXCLUDE,
    UI_FIELD_FILTER,
    UI_FIELD_INCLUDE,
    UI_FIELD_OPTIMIZE,
    UI_FIELD_PAGE,
    UI_FIELD_PLAYERS_OR_CAUSES,
    UI_FIELD_PREVIEW,
    UI_FIELD_RADIUS,
    UI_FIELD_RADIUS_NUMERIC,
    UI_FIELD_RADIUS_Y,
    UI_FIELD_ROLLBACK_STATE,
    UI_FIELD_ROWS,
    UI_FIELD_TIME,
    UI_FIELD_TIME_SINCE,
    UI_FIELD_TIME_UNTIL,
    UI_FIELD_USERS,
    UI_FIELD_VERBOSE,
    UI_FIELD_VIEW_MODE,
    UI_FIELD_WORLD,
    UI_FILTER_ACTION,
    UI_FILTER_COORDINATES,
    UI_FILTER_EXCLUDE,
    UI_FILTER_INCLUDE,
    UI_FILTER_OUTPUT,
    UI_FILTER_PREVIEW,
    UI_FILTER_RADIUS,
    UI_FILTER_TEXT,
    UI_FILTER_TIME,
    UI_FILTER_USERS,
    UI_FILTER_VERBOSE,
    UI_INSPECTOR_STATUS,
    UI_LABEL_CURRENT,
    UI_LABEL_LOOKUP,
    UI_LABEL_ROLLBACK,
    UI_LABEL_TELEPORT,
    UI_MODE_ALL,
    UI_MODE_COUNT,
    UI_MODE_DETAIL,
    UI_MODE_NOT_ROLLED_BACK,
    UI_MODE_ROLLED_BACK,
    UI_MODE_SUMMARY,
    UI_NOTE_COORDS_FORMAT,
    UI_NOTE_DEFAULT_RADIUS,
    UI_NOTE_FILTER_ACTIONS,
    UI_NOTE_ITEMS,
    UI_NOTE_LIVE_ITEMS,
    UI_NOTE_LOOKUP_READY,
    UI_NOTE_MIGRATE_CONSOLE,
    UI_NOTE_NARROW,
    UI_NOTE_NO_OTHER_PLAYERS,
    UI_NOTE_NO_PREVIEW,
    UI_NOTE_PURGE_CLICKHOUSE,
    UI_NOTE_PURGE_DUCKDB,
    UI_NOTE_PURGE_MYSQL,
    UI_NOTE_PURGE_SQLITE,
    UI_NOTE_RELOAD_PAUSE,
    UI_NOTE_SCOPE_CHANGED,
    UI_NOTE_SUGGESTED_TIME,
    UI_NOTE_TELEPORT_COORDS,
    UI_NOTE_TIME_FORMAT,
    UI_PENDING_PREVIEW,
    UI_RESULTS_FOUND_TITLE,
    UI_STATE_TOGGLE,
    UI_TITLE_ADMIN,
    UI_TITLE_CONFIRM_PURGE,
    UI_TITLE_CONFIRM_RELOAD,
    UI_TITLE_CONFIRM_ROLLBACK,
    UI_TITLE_CONFIRM_UNDO,
    UI_TITLE_MENU,
    UI_TITLE_MIGRATE_DB,
    UI_TITLE_PERFORM_LOOKUP,
    UI_TITLE_PERFORM_RESTORE,
    UI_TITLE_PERFORM_ROLLBACK,
    UI_TITLE_PURGE_BUILDER,
    UI_TITLE_PURGE_COMPLETE,
    UI_TITLE_REFERENCE,
    UI_TITLE_RELOAD_COMPLETE,
    UI_TITLE_STATUS,
    UI_TITLE_TELEPORT,
    UI_TOOLTIP_BLOCK,
    UI_TOOLTIP_CONTAINER,
    UI_TOOLTIP_INVENTORY,
    UI_TOOLTIP_ITEM,
    UPDATE_ERROR,
    UPDATE_HEADER,
    UPDATE_NOTICE,
    UPGRADE_IN_PROGRESS,
    USER_NOT_FOUND,
    USER_OFFLINE,
    USING_DATABASE,
    USING_MYSQL,
    USING_SQLITE,
    VALID_DONATION_KEY,
    VERSION_NOTICE,
    VERSION_INCOMPATIBLE,
    VERSION_REQUIRED,
    WORLD_NOT_FOUND,
    LOOKUP_ENTITY_SPAWN,
    LOOKUP_ENTITY_ORIGIN,
    LOOKUP_ENTITY_INTERACTION,
    LOOKUP_ENTITY_INTERACTION_ORIGIN;

    final private static Set<Phrase> HEADERS = new HashSet<>(Arrays.asList(Phrase.CONTAINER_HEADER, Phrase.HELP_HEADER, Phrase.INTERACTIONS_HEADER, Phrase.LOOKUP_HEADER, Phrase.SIGN_HEADER, Phrase.UPDATE_HEADER));
    final private static Set<String> COLORS = new HashSet<>(Arrays.asList(Color.WHITE, Color.DARK_AQUA));
    final private static String SPLIT = ":";
    final private static String FULL_WIDTH_SPLIT = "：";
    private static final Pattern PHRASE_SELECTOR_PATTERN = Pattern.compile("(\\{[^{}]*\\|[^{}]*\\})");

    public String getPhrase() {
        return Language.getPhrase(this);
    }

    public String getUserPhrase() {
        return Language.getUserPhrase(this);
    }

    public String getTranslatedPhrase() {
        return Language.getTranslatedPhrase(this);
    }

    public static String build(Phrase phrase, String... params) {
        String template = phrase.getTranslatedPhrase();
        if (template == null) {
            template = phrase.getPhrase();
        }

        String color = "";
        List<String> selectors = new ArrayList<>();
        List<String> args = new ArrayList<>();
        if (params != null) {
            for (int i = 0; i < params.length; i++) {
                String param = params[i];
                if (i == 0 && COLORS.contains(param)) {
                    color = param;
                    continue;
                }
                if (Selector.SELECTORS.contains(param)) {
                    selectors.add(param);
                    continue;
                }
                args.add(param == null ? "" : param);
            }
        }

        boolean capitalizeHeader = HEADERS.contains(phrase);
        String output = formatTemplate(template, args, selectors, color, capitalizeHeader, true);
        if (output == null) {
            output = formatTemplate(phrase.getPhrase(), args, selectors, color, capitalizeHeader, false);
        }

        if (!color.isEmpty()) {
            output = replaceFirstLiteral(output, SPLIT, SPLIT + color);
            output = replaceFirstLiteral(output, FULL_WIDTH_SPLIT, FULL_WIDTH_SPLIT + color);
            output = ChatMessage.parseQuotes(output, color);
        }

        return output;
    }

    private static String formatTemplate(String template, List<String> args, List<String> selectors, String color, boolean capitalizeHeader, boolean requireAllArgs) {
        if (template == null) {
            return "";
        }

        String output = capitalizeHeader ? StringUtils.capitalize(template, true) : template;
        for (String selector : selectors) {
            output = Selector.processSelection(output, selector, color);
        }

        if (args.isEmpty()) {
            return output;
        }

        boolean[] usedArgs = new boolean[args.size()];
        StringBuilder result = new StringBuilder(output.length());
        int i = 0;
        while (i < output.length()) {
            char c = output.charAt(i);
            if (c == '{') {
                int close = output.indexOf('}', i + 1);
                if (close > i + 1) {
                    int argIndex = parseNonNegativeInt(output, i + 1, close);
                    if (argIndex >= 0 && argIndex < args.size()) {
                        result.append(args.get(argIndex));
                        usedArgs[argIndex] = true;
                        i = close + 1;
                        continue;
                    }
                }
            }
            result.append(c);
            i++;
        }

        if (requireAllArgs) {
            for (boolean used : usedArgs) {
                if (!used) {
                    return null;
                }
            }
        }

        return result.toString();
    }

    private static int parseNonNegativeInt(String value, int start, int end) {
        int result = 0;
        for (int i = start; i < end; i++) {
            char c = value.charAt(i);
            if (c < '0' || c > '9') {
                return -1;
            }
            int digit = c - '0';
            if (result > (Integer.MAX_VALUE - digit) / 10) {
                return -1;
            }
            result = result * 10 + digit;
        }
        return result;
    }

    private static String replaceFirstLiteral(String text, String target, String replacement) {
        int index = text.indexOf(target);
        if (index < 0) {
            return text;
        }
        return new StringBuilder(text.length() - target.length() + replacement.length())
                .append(text, 0, index)
                .append(replacement)
                .append(text, index + target.length(), text.length())
                .toString();
    }

    public static String getPhraseSelector(Phrase phrase, String selector) {
        if (phrase == null || selector == null) {
            return "";
        }
        String translatedPhrase = phrase.getTranslatedPhrase();
        if (translatedPhrase == null) {
            translatedPhrase = phrase.getPhrase();
        }
        if (translatedPhrase == null) {
            return "";
        }

        Matcher patternMatch = PHRASE_SELECTOR_PATTERN.matcher(translatedPhrase);
        String match = "";
        if (patternMatch.find()) {
            String rawMatch = patternMatch.group(1);
            String selected = Selector.processSelection(rawMatch, selector, "");
            if (!rawMatch.equals(selected)) {
                match = selected;
            }
        }

        return match;
    }
}
