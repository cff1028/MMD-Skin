package com.shiroha.mmdskin.ui.spatial.lumen.ui;

import com.shiroha.mmdskin.ui.spatial.lumen.model.SettingsTree;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

public final class SettingsNavigation {
    public record Location(List<String> path, String query, float scroll, String focus, List<String> expandedGroups) {
        public Location(List<String> path, String query, float scroll, String focus) {
            this(path, query, scroll, focus, path.size() == 3 ? List.of(path.getLast()) : List.of());
        }
        public Location {
            path = List.copyOf(path);
            expandedGroups = List.copyOf(expandedGroups);
            query = Objects.requireNonNull(query);
            scroll = Float.isFinite(scroll) ? Math.max(0, scroll) : 0;
            focus = Objects.requireNonNull(focus);
        }
    }

    private final Map<List<String>, Location> positions = new HashMap<>();
    private final Map<List<String>, Location> topics = new HashMap<>();
    private Location current = fresh(List.of());
    private Location searchOrigin;
    private Location resultReturn;

    public Location current() { return current; }
    public boolean returnsToResults() { return resultReturn != null; }

    /** A topic remembers every disclosure together with the scroll position for that layout. */
    public Location openTopic(SettingsTree.Node topic) {
        List<String> first = topic.children().isEmpty() ? topic.path() : topic.children().getFirst().path();
        remember();
        searchOrigin = resultReturn = null;
        current = topics.getOrDefault(topic.path(), fresh(first));
        return current;
    }

    public void toggleGroup(SettingsTree.Node group, float offset, String focus) {
        List<String> expanded = new ArrayList<>(current.expandedGroups());
        if (!expanded.remove(group.title())) expanded.add(group.title());
        current = new Location(groupPath(group.path(), expanded), "", offset, focus, expanded);
        remember();
    }

    private static List<String> groupPath(List<String> path, List<String> expanded) {
        return expanded.isEmpty() ? path.subList(0, 2) : List.of(path.get(0), path.get(1), expanded.getLast());
    }

    public void capture(float scroll, String focus) {
        if (current.scroll() == scroll && current.focus().equals(focus)) return;
        current = new Location(current.path(), current.query(), scroll, focus, current.expandedGroups());
        remember();
    }

    /** A deliberate group choice leaves search and restores that group's last position. */
    public Location open(List<String> path) {
        remember();
        searchOrigin = resultReturn = null;
        current = remembered(path);
        return current;
    }

    public Location search(String query) {
        Objects.requireNonNull(query);
        if (query.isBlank()) {
            if (!current.query().isBlank()) {
                current = searchOrigin == null ? remembered(current.path()) : searchOrigin;
                searchOrigin = resultReturn = null;
            }
            return current;
        }
        if (current.query().isBlank()) {
            remember();
            searchOrigin = current;
            resultReturn = null;
        } else if (current.query().equals(query)) {
            return current;
        }
        current = new Location(current.path(), query, 0, "", current.expandedGroups());
        return current;
    }

    /** Keep the result list as the immediate return destination of its selected setting. */
    public Location openResult(List<String> path, String focus, float offset) {
        remember();
        resultReturn = current.query().isBlank() ? null : current;
        if (resultReturn == null) searchOrigin = null;
        if (path.size() == 3) {
            Location topic = topics.get(path.subList(0, 2));
            List<String> expanded = topic == null ? new ArrayList<>() : new ArrayList<>(topic.expandedGroups());
            expanded.remove(path.getLast());
            expanded.add(path.getLast());
            current = new Location(path, "", offset, focus, expanded);
        } else current = new Location(path, "", offset, focus);
        remember();
        return current;
    }

    public boolean back() {
        if (!current.query().isBlank()) {
            search("");
            return true;
        }
        if (resultReturn != null) {
            remember();
            current = resultReturn;
            resultReturn = null;
            return true;
        }
        if (current.path().isEmpty()) return false;
        remember();
        current = remembered(current.path().subList(0, current.path().size() - 1));
        return true;
    }

    /** Breadcrumbs choose a browsing destination rather than returning to an old search. */
    public Location jump(List<String> path) { return open(path); }

    /** Reconcile all return destinations, since selecting a model can rebuild the live catalog. */
    public Location reconcile(SettingsTree tree) {
        Objects.requireNonNull(tree);
        topics.keySet().removeIf(path -> !tree.node(path).path().equals(path));
        topics.replaceAll((path, location) -> reconcile(location, tree));
        positions.entrySet().removeIf(entry -> !tree.node(entry.getKey()).path().equals(entry.getKey()));
        positions.replaceAll((path, location) -> reconcile(location, tree));
        current = reconcile(current, tree);
        if (searchOrigin != null) searchOrigin = reconcile(searchOrigin, tree);
        if (resultReturn != null) resultReturn = reconcile(resultReturn, tree);
        remember();
        return current;
    }

    private Location reconcile(Location location, SettingsTree tree) {
        List<String> path = tree.browseNode(location.path()).path();
        if (location.expandedGroups().size() > 1 && path.size() >= 2
                && path.subList(0, 2).equals(location.path().subList(0, 2))) {
            var children = tree.node(path.subList(0, 2)).children();
            var surviving = location.expandedGroups().stream()
                    .filter(title -> children.stream().anyMatch(node -> node.title().equals(title))).toList();
            location = new Location(groupPath(path, surviving), location.query(), location.scroll(), location.focus(), surviving);
        } else if (!path.equals(location.path())) {
            Location ancestor = remembered(path);
            // Search is global even when the source that opened it disappears.
            location = location.query().isBlank() ? ancestor : new Location(path, location.query(), 0, "");
        }
        return validFocus(location, tree) ? location
                : new Location(location.path(), location.query(), location.scroll(), "", location.expandedGroups());
    }

    private static boolean validFocus(Location location, SettingsTree tree) {
        String focus = location.focus();
        if (focus.isEmpty() || focus.equals("search")) return true;
        if (focus.equals("search.clear")) return !location.query().isBlank();
        if (focus.startsWith("settings.reset.")) {
            List<String> path = List.of(focus.substring("settings.reset.".length()).split("/", -1));
            return location.query().isBlank() && showsGroup(location, path);
        }
        if (focus.equals("sidebar.toggle")) return true;
        for (String prefix : List.of("sidebar.provider.", "sidebar.topic.")) {
            if (focus.startsWith(prefix)) {
                List<String> path = List.of(focus.substring(prefix.length()).split("/", -1));
                return tree.node(path).path().equals(path);
            }
        }
        if (focus.startsWith("settings.group.")) {
            List<String> path = List.of(focus.substring("settings.group.".length()).split("/", -1));
            return location.query().isBlank() && path.size() == 3 && location.path().size() >= 2
                    && location.path().subList(0, 2).equals(path.subList(0, 2))
                    && tree.node(path).path().equals(path);
        }
        if (focus.equals("settings.options")) return location.query().isBlank()
                && !tree.node(location.path()).children().isEmpty() && !tree.node(location.path()).settings().isEmpty();
        if (focus.startsWith("settings.crumb.")) {
            try {
                int depth = Integer.parseInt(focus.substring("settings.crumb.".length()));
                return depth >= 0 && depth <= location.path().size();
            } catch (NumberFormatException ignored) { return false; }
        }
        if (focus.startsWith("settings.open.")) {
            List<String> path = List.of(focus.substring("settings.open.".length()).split("/", -1));
            return location.query().isBlank() && path.size() == location.path().size() + 1
                    && path.subList(0, path.size() - 1).equals(location.path())
                    && tree.node(path).path().equals(path);
        }
        String id = focus;
        for (String prefix : List.of("settings.result.", "setting.info.", "setting.value.", "setting.")) {
            if (focus.startsWith(prefix)) { id = focus.substring(prefix.length()); break; }
        }
        List<String> owner = tree.pathFor(id);
        if (owner.isEmpty()) return false;
        if (location.query().isBlank()) return owner.equals(location.path()) || showsGroup(location, owner);
        String settingId = id;
        return tree.search(location.query()).stream().anyMatch(setting -> setting.id().equals(settingId));
    }

    private static boolean showsGroup(Location location, List<String> path) {
        return path.size() == 3 && location.path().size() >= 2
                && path.subList(0, 2).equals(location.path().subList(0, 2)) && location.expandedGroups().contains(path.getLast());
    }

    private void remember() {
        if (current.query().isBlank()) {
            positions.put(current.path(), current);
            if (current.path().size() >= 2) topics.put(current.path().subList(0, 2), current);
        }
    }

    private Location remembered(List<String> path) { return positions.getOrDefault(path, fresh(path)); }
    private static Location fresh(List<String> path) { return new Location(path, "", 0, ""); }
}
