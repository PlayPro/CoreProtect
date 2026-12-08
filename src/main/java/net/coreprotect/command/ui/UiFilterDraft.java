package net.coreprotect.command.ui;

public final class UiFilterDraft {

    public static final UiFilterDraft EMPTY = builder().build();

    private final String users;
    private final String time;
    private final String radius;
    private final String coordinates;
    private final String rollbackState;
    private final String action;
    private final String include;
    private final String exclude;
    private final String filter;
    private final String viewMode;
    private final int rows;
    private final boolean preview;
    private final boolean verbose;
    private final boolean nearMode;

    private UiFilterDraft(Builder builder) {
        this.users = nonNull(builder.users);
        this.time = nonNull(builder.time);
        this.radius = nonNull(builder.radius);
        this.coordinates = nonNull(builder.coordinates);
        this.rollbackState = nonNull(builder.rollbackState);
        this.action = nonNull(builder.action);
        this.include = nonNull(builder.include);
        this.exclude = nonNull(builder.exclude);
        this.filter = nonNull(builder.filter);
        this.viewMode = nonNull(builder.viewMode);
        this.rows = Math.max(0, builder.rows);
        this.preview = builder.preview;
        this.verbose = builder.verbose;
        this.nearMode = builder.nearMode;
    }

    private static String nonNull(String value) {
        return value == null ? "" : value;
    }

    public static Builder builder() {
        return new Builder();
    }

    public Builder toBuilder() {
        return new Builder()
                .users(users)
                .time(time)
                .radius(radius)
                .coordinates(coordinates)
                .rollbackState(rollbackState)
                .action(action)
                .include(include)
                .exclude(exclude)
                .filter(filter)
                .viewMode(viewMode)
                .rows(rows)
                .preview(preview)
                .verbose(verbose)
                .nearMode(nearMode);
    }

    public String users() {
        return users;
    }

    public String time() {
        return time;
    }

    public String radius() {
        return radius;
    }

    public String coordinates() {
        return coordinates;
    }

    public String rollbackState() {
        return rollbackState;
    }

    public String action() {
        return action;
    }

    public String include() {
        return include;
    }

    public String exclude() {
        return exclude;
    }

    public String filter() {
        return filter;
    }

    public String viewMode() {
        return viewMode;
    }

    public int rows() {
        return rows;
    }

    public boolean preview() {
        return preview;
    }

    public boolean verbose() {
        return verbose;
    }

    public boolean nearMode() {
        return nearMode;
    }

    public static final class Builder {

        private String users = "";
        private String time = "";
        private String radius = "";
        private String coordinates = "";
        private String rollbackState = "";
        private String action = "";
        private String include = "";
        private String exclude = "";
        private String filter = "";
        private String viewMode = "";
        private int rows;
        private boolean preview = true;
        private boolean verbose;
        private boolean nearMode;

        private Builder() {
        }

        public Builder users(String users) {
            this.users = nonNull(users);
            return this;
        }

        public Builder time(String time) {
            this.time = nonNull(time);
            return this;
        }

        public Builder radius(String radius) {
            this.radius = nonNull(radius);
            return this;
        }

        public Builder coordinates(String coordinates) {
            this.coordinates = nonNull(coordinates);
            return this;
        }

        public Builder rollbackState(String rollbackState) {
            this.rollbackState = nonNull(rollbackState);
            return this;
        }

        public Builder action(String action) {
            this.action = nonNull(action);
            return this;
        }

        public Builder include(String include) {
            this.include = nonNull(include);
            return this;
        }

        public Builder exclude(String exclude) {
            this.exclude = nonNull(exclude);
            return this;
        }

        public Builder filter(String filter) {
            this.filter = nonNull(filter);
            return this;
        }

        public Builder viewMode(String viewMode) {
            this.viewMode = nonNull(viewMode);
            return this;
        }

        public Builder rows(int rows) {
            this.rows = Math.max(0, rows);
            return this;
        }

        public Builder preview(boolean preview) {
            this.preview = preview;
            return this;
        }

        public Builder verbose(boolean verbose) {
            this.verbose = verbose;
            return this;
        }

        public Builder nearMode(boolean nearMode) {
            this.nearMode = nearMode;
            return this;
        }

        public UiFilterDraft build() {
            return new UiFilterDraft(this);
        }
    }
}
