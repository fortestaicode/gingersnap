package io.frankheat.gingersnap;

import java.util.*;

/** Global tool navigation preferences. Identity is independent of the displayed tab position. */
public record ToolLayout(List<Tool> order, Set<Tool> visible) {
    public enum Tool {
        HISTORY(R.string.ui_history, true),
        INTERCEPT(R.string.ui_intercept, true),
        REPEATER(R.string.ui_repeater, false),
        INTRUDER(R.string.ui_intruder, false),
        SITEMAP(R.string.sitemap_title, false),
        RULES(R.string.rules_title, false),
        NOTES(R.string.notes_title, false);
        public final int label;
        public final boolean required;

        Tool(int label, boolean required) {
            this.label = label;
            this.required = required;
        }
    }

    public ToolLayout {
        LinkedHashSet<Tool> ordered = new LinkedHashSet<>();
        if (order != null) for (Tool tool : order) if (tool != null) ordered.add(tool);
        ordered.addAll(List.of(Tool.values()));
        order = List.copyOf(ordered);
        EnumSet<Tool> selected =
                visible == null ? EnumSet.allOf(Tool.class) : EnumSet.noneOf(Tool.class);
        if (visible != null) selected.addAll(visible);
        for (Tool tool : Tool.values()) if (tool.required) selected.add(tool);
        visible = Set.copyOf(selected);
    }

    static ToolLayout defaults() {
        return new ToolLayout(List.of(Tool.values()), EnumSet.allOf(Tool.class));
    }

    List<Tool> shown() {
        return order.stream().filter(visible::contains).toList();
    }

    ToolLayout visibility(Tool tool, boolean shown) {
        EnumSet<Tool> selected = EnumSet.noneOf(Tool.class);
        selected.addAll(visible);
        if (shown) selected.add(tool);
        else selected.remove(tool);
        return new ToolLayout(order, selected);
    }

    ToolLayout move(Tool tool, int position) {
        if (position < 0 || position >= order.size()) return this;
        List<Tool> moved = new ArrayList<>(order);
        moved.remove(tool);
        moved.add(position, tool);
        return new ToolLayout(moved, visible);
    }
}
