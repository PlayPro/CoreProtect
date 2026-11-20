package net.coreprotect.services;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

public final class ServerVersionConstraint {

    private ServerVersionConstraint() {
    }

    public static boolean satisfies(String constraintRaw, String implementationVersionRaw) {
        String constraint = trimToNull(constraintRaw);
        if (constraint == null) {
            return true;
        }
        Semver server = Semver.parse(implementationVersionRaw);
        if (server == null) {
            return false;
        }
        Bounds bounds = parseBounds(constraint);
        return bounds != null && bounds.satisfies(server);
    }

    public static boolean isWellFormedConstraint(String constraintRaw) {
        String constraint = trimToNull(constraintRaw);
        if (constraint == null) {
            return true;
        }
        return parseBounds(constraint) != null;
    }

    public static boolean isParsableImplementationVersion(String implementationVersionRaw) {
        return Semver.parse(implementationVersionRaw) != null;
    }

    private static Semver caretUpperExclusive(Semver base) {
        if (base.major > 0) {
            if (base.major == Integer.MAX_VALUE) {
                return null;
            }
            return new Semver(base.major + 1, 0, 0, null);
        }
        if (base.minor > 0) {
            if (base.minor == Integer.MAX_VALUE) {
                return new Semver(1, 0, 0, null);
            }
            return new Semver(0, base.minor + 1, 0, null);
        }
        if (base.patch == Integer.MAX_VALUE) {
            return new Semver(0, 1, 0, null);
        }
        return new Semver(0, 0, base.patch + 1, null);
    }

    private static Bounds parseBounds(String constraint) {
        String[] rawTokens = constraint.trim().split("\\s+");
        if (rawTokens.length == 0) {
            return null;
        }

        List<Bound> bounds = new ArrayList<>();
        int index = 0;
        while (index < rawTokens.length) {
            String token = rawTokens[index];
            if (token.isEmpty()) {
                index++;
                continue;
            }
            if (isStandaloneOperator(token)) {
                if (index + 1 >= rawTokens.length) {
                    return null;
                }
                token = token + rawTokens[index + 1];
                index += 2;
            }
            else {
                index++;
            }

            if (!appendTokenBounds(token, bounds)) {
                return null;
            }
        }

        return bounds.isEmpty() ? null : new Bounds(bounds);
    }

    private static boolean isStandaloneOperator(String token) {
        return "^".equals(token) || ">=".equals(token) || "<=".equals(token)
                || ">".equals(token) || "<".equals(token) || "=".equals(token);
    }

    private static boolean appendTokenBounds(String token, List<Bound> bounds) {
        if (token.startsWith("^")) {
            Semver base = Semver.parse(token.substring(1).trim());
            if (base == null) {
                return false;
            }
            bounds.add(new Bound(Operator.GREATER_OR_EQUAL, base));
            Semver upperExclusive = caretUpperExclusive(base);
            if (upperExclusive != null) {
                bounds.add(new Bound(Operator.LESS_THAN, upperExclusive));
            }
            return true;
        }
        if (token.startsWith(">=")) {
            Semver parsed = Semver.parse(token.substring(2).trim());
            if (parsed == null) {
                return false;
            }
            bounds.add(new Bound(Operator.GREATER_OR_EQUAL, parsed));
            return true;
        }
        if (token.startsWith("<=")) {
            Semver parsed = Semver.parse(token.substring(2).trim());
            if (parsed == null) {
                return false;
            }
            bounds.add(new Bound(Operator.LESS_OR_EQUAL, parsed));
            return true;
        }
        if (token.startsWith(">")) {
            Semver parsed = Semver.parse(token.substring(1).trim());
            if (parsed == null) {
                return false;
            }
            bounds.add(new Bound(Operator.GREATER_THAN, parsed));
            return true;
        }
        if (token.startsWith("<")) {
            Semver parsed = Semver.parse(token.substring(1).trim());
            if (parsed == null) {
                return false;
            }
            bounds.add(new Bound(Operator.LESS_THAN, parsed));
            return true;
        }
        if (token.startsWith("=")) {
            Semver parsed = Semver.parse(token.substring(1).trim());
            if (parsed == null) {
                return false;
            }
            bounds.add(new Bound(Operator.EQUAL, parsed));
            return true;
        }

        Semver exact = Semver.parse(token);
        if (exact == null) {
            return false;
        }
        bounds.add(new Bound(Operator.EQUAL, exact));
        return true;
    }

    private static String trimToNull(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    static int compareCore(Semver a, Semver b) {
        Objects.requireNonNull(a, "a");
        Objects.requireNonNull(b, "b");
        if (a.major != b.major) {
            return Integer.compare(a.major, b.major);
        }
        if (a.minor != b.minor) {
            return Integer.compare(a.minor, b.minor);
        }
        return Integer.compare(a.patch, b.patch);
    }

    static int compare(Semver a, Semver b) {
        int coreComparison = compareCore(a, b);
        if (coreComparison != 0) {
            return coreComparison;
        }
        return comparePrerelease(a.prerelease, b.prerelease);
    }

    private static int comparePrerelease(String left, String right) {
        boolean l = left != null;
        boolean r = right != null;
        if (!l && !r) {
            return 0;
        }
        if (!l) {
            return 1;
        }
        if (!r) {
            return -1;
        }
        List<String> la = splitPrerelease(left);
        List<String> ra = splitPrerelease(right);
        int n = Math.min(la.size(), ra.size());
        for (int i = 0; i < n; i++) {
            int cmp = compareIdentifier(la.get(i), ra.get(i));
            if (cmp != 0) {
                return cmp;
            }
        }
        return Integer.compare(la.size(), ra.size());
    }

    private static List<String> splitPrerelease(String pre) {
        List<String> out = new ArrayList<>();
        for (String part : pre.split("\\.")) {
            if (!part.isEmpty()) {
                out.add(part);
            }
        }
        return out;
    }

    private static int compareIdentifier(String left, String right) {
        boolean leftNumeric = isNumericPrereleaseId(left);
        boolean rightNumeric = isNumericPrereleaseId(right);
        if (leftNumeric && rightNumeric) {
            int lenCmp = Integer.compare(left.length(), right.length());
            return lenCmp != 0 ? lenCmp : left.compareTo(right);
        }
        if (leftNumeric) {
            return -1;
        }
        if (rightNumeric) {
            return 1;
        }
        return left.compareTo(right);
    }

    private static boolean isNumericPrereleaseId(String s) {
        if (s.isEmpty()) {
            return false;
        }
        if (s.length() > 1 && s.charAt(0) == '0') {
            return false;
        }
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '9') {
                return false;
            }
        }
        return true;
    }

    private enum Operator {
        EQUAL,
        GREATER_THAN,
        GREATER_OR_EQUAL,
        LESS_THAN,
        LESS_OR_EQUAL
    }

    private static final class Bound {

        private final Operator operator;
        private final Semver version;

        Bound(Operator operator, Semver version) {
            this.operator = operator;
            this.version = version;
        }

        boolean satisfies(Semver server) {
            switch (operator) {
                case EQUAL:
                    return compare(server, version) == 0;
                case GREATER_THAN:
                    return compare(server, version) > 0;
                case GREATER_OR_EQUAL:
                    return compare(server, version) >= 0;
                case LESS_OR_EQUAL:
                    return compare(server, version) <= 0;
                case LESS_THAN:
                    if (version.prerelease == null) {
                        return compareCore(server, version) < 0;
                    }
                    return compare(server, version) < 0;
                default:
                    return false;
            }
        }
    }

    private static final class Bounds {

        private final List<Bound> bounds;

        Bounds(List<Bound> bounds) {
            this.bounds = bounds;
        }

        boolean satisfies(Semver server) {
            for (Bound bound : bounds) {
                if (!bound.satisfies(server)) {
                    return false;
                }
            }
            return true;
        }
    }

    static final class Semver {

        final int major;
        final int minor;
        final int patch;
        final String prerelease;

        Semver(int major, int minor, int patch, String prerelease) {
            this.major = major;
            this.minor = minor;
            this.patch = patch;
            this.prerelease = prerelease;
        }

        static Semver parse(String raw) {
            String trimmed = trimToNull(raw);
            if (trimmed == null) {
                return null;
            }
            String lower = trimmed.toLowerCase(Locale.ROOT);
            int plus = lower.indexOf('+');
            if (plus >= 0) {
                String build = lower.substring(plus + 1);
                if (!isValidDotSeparatedTokens(build, false)) {
                    return null;
                }
                lower = lower.substring(0, plus);
            }
            int dash = lower.indexOf('-');
            String corePart = dash >= 0 ? lower.substring(0, dash) : lower;
            String pre = null;
            if (dash >= 0) {
                pre = lower.substring(dash + 1);
                if (!isValidDotSeparatedTokens(pre, true)) {
                    return null;
                }
            }
            String[] nums = corePart.split("\\.", -1);
            if (nums.length < 2 || nums.length > 3) {
                return null;
            }
            Integer major = parseStrictNonNegativeInt(nums[0]);
            Integer minor = parseStrictNonNegativeInt(nums[1]);
            Integer patch = nums.length == 3 ? parseStrictNonNegativeInt(nums[2]) : Integer.valueOf(0);
            if (major == null || minor == null || patch == null) {
                return null;
            }
            return new Semver(major, minor, patch, pre);
        }

        private static Integer parseStrictNonNegativeInt(String segment) {
            if (segment.isEmpty()) {
                return null;
            }
            if (segment.length() > 1 && segment.charAt(0) == '0') {
                return null;
            }
            for (int i = 0; i < segment.length(); i++) {
                char c = segment.charAt(i);
                if (c < '0' || c > '9') {
                    return null;
                }
            }
            try {
                return Integer.parseInt(segment);
            }
            catch (NumberFormatException e) {
                return null;
            }
        }

        private static boolean isValidDotSeparatedTokens(String value, boolean rejectNumericLeadingZero) {
            if (value.isEmpty()) {
                return false;
            }
            String[] parts = value.split("\\.", -1);
            for (String part : parts) {
                if (part.isEmpty()) {
                    return false;
                }
                boolean allDigits = true;
                for (int i = 0; i < part.length(); i++) {
                    char c = part.charAt(i);
                    boolean isDigit = c >= '0' && c <= '9';
                    if (!isDigit) {
                        allDigits = false;
                    }
                    boolean validChar = isDigit || (c >= 'a' && c <= 'z') || c == '-';
                    if (!validChar) {
                        return false;
                    }
                }
                if (rejectNumericLeadingZero && allDigits && part.length() > 1 && part.charAt(0) == '0') {
                    return false;
                }
            }
            return true;
        }
    }
}
