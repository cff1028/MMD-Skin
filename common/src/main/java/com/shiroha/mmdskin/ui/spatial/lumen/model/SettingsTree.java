package com.shiroha.mmdskin.ui.spatial.lumen.model;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * Immutable navigation snapshot built from the live backend, including dynamically discovered options.
 */
public final class SettingsTree {
    private final Node root;
    private final List<Setting> settings;
    private record IndexEntry(List<String> path, String text) {}
    private final Map<String, IndexEntry> index;
    private final boolean menu;

    public SettingsTree(List<Setting> settings) {
        this(settings, false);
    }

    public static SettingsTree forMenu(List<Setting> settings) {
        return new SettingsTree(settings, true);
    }

    private SettingsTree(List<Setting> settings, boolean menu) {
        this.menu = menu;
        this.settings = List.copyOf(settings);
        Map<String, IndexEntry> index = new LinkedHashMap<>();
        Builder root = new Builder(List.of(), "设置");
        for (Setting setting : this.settings) {
            List<String> path = menu ? SettingsLayout.path(setting) : nativePath(setting);
            String text = String.join(" ", setting.title(), setting.description(), setting.id(), setting.category(),
                    setting.section(), String.join(" / ", path), menu ? SettingsLayout.help(setting) : "");
            if (index.putIfAbsent(setting.id(), new IndexEntry(List.copyOf(path), text.toLowerCase(Locale.ROOT))) != null)
                throw new IllegalArgumentException("Duplicate setting ID: " + setting.id());
            Builder cursor = root;
            cursor.descendants.add(setting);
            for (String part : path) {
                cursor = cursor.child(part);
                cursor.descendants.add(setting);
            }
            cursor.settings.add(setting);
        }
        this.root = root.freeze(menu);
        this.index = Map.copyOf(index);
    }

    private static List<String> nativePath(Setting setting) {
        List<String> path = new ArrayList<>();
        String category = setting.category().strip();
        path.add(category.isEmpty() ? "其他" : category);
        for (String part : setting.section().split("/")) if (!part.isBlank()) path.add(part.strip());
        return path;
    }

    public Node root() { return root; }

    /** Sources are sidebar disclosures. If a bookmarked topic disappears, display a surviving topic. */
    public Node browseNode(List<String> path) {
        Node node = node(path);
        if (menu && node.path().size() < 2) {
            while (!node.children().isEmpty()) node = node.children().getFirst();
        }
        return node;
    }

    /** Returns the longest existing prefix, so removed model/runtime groups fall back to their parent. */
    public Node node(List<String> path) {
        Objects.requireNonNull(path);
        Node cursor = root;
        for (String part : path) {
            Node next = null;
            for (Node child : cursor.children()) {
                if (child.title().equals(part)) { next = child; break; }
            }
            if (next == null) break;
            cursor = next;
        }
        return cursor;
    }

    /** Owning node path; an unknown/removed setting returns the root path. */
    public List<String> pathFor(String settingId) {
        var entry = index.get(settingId);
        return entry == null ? List.of() : entry.path();
    }

    /**
     * Searches every source. Space-separated terms may match different parts of a setting's breadcrumb.
     */
    public List<Setting> search(String query) {
        if (query == null || query.isBlank()) return settings;
        String[] terms = query.strip().toLowerCase(Locale.ROOT).split("\\s+");
        return settings.stream().filter(setting -> {
            String text = index.get(setting.id()).text();
            for (String term : terms) if (!text.contains(term)) return false;
            return true;
        }).toList();
    }

    public record Row(Setting setting, String help, boolean dividerBefore) {}

    public static final class Node {
        private final List<String> path;
        private final String title;
        private final List<Node> children;
        private final List<Setting> settings;
        private final List<Setting> allSettings;
        private final List<Row> rows;

        private Node(List<String> path, String title, List<Node> children,
                     List<Setting> settings, List<Setting> allSettings, List<Row> rows) {
            this.path = List.copyOf(path);
            this.title = title;
            this.children = List.copyOf(children);
            this.settings = List.copyOf(settings);
            this.allSettings = List.copyOf(allSettings);
            this.rows = rows;
        }

        public List<String> path() { return path; }
        public String title() { return title; }
        public List<Node> children() { return children; }
        public List<Setting> settings() { return settings; }
        public List<Row> rows() { return rows; }
        /** Includes direct settings and descendants, preserving the original backend order. */
        public List<Setting> allSettings() { return allSettings; }
        public int settingCount() { return allSettings.size(); }
    }

    private static final class Builder {
        final List<String> path;
        final String title;
        final Map<String, Builder> children = new LinkedHashMap<>();
        final List<Setting> settings = new ArrayList<>();
        final List<Setting> descendants = new ArrayList<>();

        Builder(List<String> path, String title) { this.path = path; this.title = title; }

        Builder child(String title) {
            return children.computeIfAbsent(title, key -> {
                List<String> path = new ArrayList<>(this.path);
                path.add(key);
                return new Builder(List.copyOf(path), key);
            });
        }

        Node freeze(boolean menu) {
            var ordered = children.values().stream();
            if (menu) {
                ordered = ordered.sorted(Comparator.comparingInt(child -> SettingsLayout.order(path, child.title)));
            }
            List<Row> rows = menu ? SettingsLayout.rows(settings) : List.of();
            return new Node(path, title, ordered.map(child -> child.freeze(menu)).toList(),
                    menu ? rows.stream().map(Row::setting).toList() : settings, descendants, rows);
        }
    }
}
