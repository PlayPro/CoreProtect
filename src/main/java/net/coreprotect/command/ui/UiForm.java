package net.coreprotect.command.ui;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

public final class UiForm {

    private final String title;
    private final List<UiBodyLine> intro;
    private final List<UiInput> inputs;
    private final String submitLabel;
    private final String submitTooltip;
    private final UiFormHandler submitHandler;
    private final UiButton cancelButton;

    private UiForm(Builder builder) {
        this.title = builder.title == null ? "" : builder.title;
        this.intro = builder.intro.isEmpty() ? Collections.emptyList() : List.copyOf(builder.intro);
        this.inputs = builder.inputs.isEmpty() ? Collections.emptyList() : List.copyOf(builder.inputs);
        this.submitLabel = builder.submitLabel;
        this.submitTooltip = builder.submitTooltip;
        this.submitHandler = Objects.requireNonNull(builder.submitHandler, "submitHandler");
        this.cancelButton = builder.cancelButton;
    }

    public static Builder builder(String title) {
        return new Builder(title);
    }

    public String title() {
        return title;
    }

    public List<UiBodyLine> intro() {
        return intro;
    }

    public List<UiInput> inputs() {
        return inputs;
    }

    public String submitLabel() {
        return submitLabel;
    }

    public String submitTooltip() {
        return submitTooltip;
    }

    public UiFormHandler submitHandler() {
        return submitHandler;
    }

    public UiButton cancelButton() {
        return cancelButton;
    }

    public static final class Builder {

        private final String title;
        private final List<UiBodyLine> intro = new ArrayList<>();
        private final List<UiInput> inputs = new ArrayList<>();
        private String submitLabel;
        private String submitTooltip;
        private UiFormHandler submitHandler;
        private UiButton cancelButton;

        private Builder(String title) {
            this.title = title;
        }

        public Builder intro(List<UiBodyLine> lines) {
            this.intro.clear();
            if (lines != null) {
                for (UiBodyLine line : lines) {
                    if (line != null) {
                        this.intro.add(line);
                    }
                }
            }
            return this;
        }

        public Builder addIntro(UiBodyLine line) {
            if (line != null) {
                this.intro.add(line);
            }
            return this;
        }

        public Builder addIntro(String markup) {
            if (markup != null) {
                this.intro.add(UiBodyLine.of(markup));
            }
            return this;
        }

        public Builder inputs(List<UiInput> inputs) {
            this.inputs.clear();
            if (inputs != null) {
                for (UiInput input : inputs) {
                    if (input != null) {
                        this.inputs.add(input);
                    }
                }
            }
            return this;
        }

        public Builder addInput(UiInput input) {
            if (input != null) {
                this.inputs.add(input);
            }
            return this;
        }

        public Builder submitLabel(String submitLabel) {
            this.submitLabel = submitLabel;
            return this;
        }

        public Builder submitTooltip(String submitTooltip) {
            this.submitTooltip = submitTooltip;
            return this;
        }

        public Builder submitHandler(UiFormHandler submitHandler) {
            this.submitHandler = submitHandler;
            return this;
        }

        public Builder cancelButton(UiButton cancelButton) {
            this.cancelButton = cancelButton;
            return this;
        }

        public UiForm build() {
            return new UiForm(this);
        }
    }
}
