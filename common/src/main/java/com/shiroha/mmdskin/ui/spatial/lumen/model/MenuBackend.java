package com.shiroha.mmdskin.ui.spatial.lumen.model;

import java.util.List;

/** Keep game classes, native bindings and account credentials outside the UI. */
public interface MenuBackend extends AutoCloseable {
    int ITEM_ICON_CACHE_LIMIT = 48;
    record Entry(String id, String name, String description, boolean selected) {}
    record TextSpan(String text, int color, boolean bold) {}
    record ServerDetails(String state, String motd, String population, String version, long ping, List<String> players, List<TextSpan> description) {
        public boolean loading(){return state.equals("INITIAL")||state.equals("PINGING");}
        public boolean reachable(){return state.equals("SUCCESSFUL")||state.equals("INCOMPATIBLE");}
        public String connectionLabel(){return loading()?"检测中…":state.equals("INCOMPATIBLE")?"版本不兼容":reachable()?ping+" ms":"无法连接";}
    }
    /** Read-only RGBA8 rows run top to bottom. The content key changes with the pixels. */
    record ImageData(String key, int width, int height, byte[] rgba) {
        public ImageData {
            if (key == null || width <= 0 || height <= 0 || width > 2048 || height > 2048
                    || rgba == null || rgba.length != width * height * 4) throw new IllegalArgumentException("Invalid menu image");
        }
    }
    List<Setting> settings();
    default boolean enabled(String id) { return true; }
    default boolean vrAvailable() { return true; }
    default boolean commandEnabled(String type) { return true; }
    default String display(String id) { return String.valueOf(get(id)); }
    default void flush() {}
    default void refresh() {}
    default WorkbenchState workbench(){return null;}
    default void workbenchActive(String page){}
    default WorkbenchState.Choices workbenchChoices(String kind,String query,int page,boolean configured){return WorkbenchState.Choices.empty();}
    default WorkbenchState.Choices workbenchChoices(String kind,String query,int page,boolean configured,int pageSize){return workbenchChoices(kind,query,page,configured);}
    default ImageData itemIcon(String itemId){return null;}
    default boolean previewItemsInHand(){return false;}
    /** Render-thread-owned color attachment. Its owner retains the same instance until reallocation. */
    record PreviewTexture(int id, int width, int height) {}
    default PreviewTexture workbenchPreview(){return null;}
    default String workbenchPreviewStatus(){return "预览准备中…";}
    default List<Entry> actions() { return List.of(); }
    default List<Entry> morphs() { return List.of(); }
    default List<Entry> stages() { return List.of(); }
    default List<Entry> materials() { return List.of(); }
    default String accountName() { return ""; }
    default String accountKindDescription() { return "账户会话"; }
    default ImageData accountFace() { return null; }
    default ImageData avatarImage(String avatarId) { return null; }
    default ImageData avatarHeadshot(String avatarId) { return null; }
    default String avatarAuthor(String avatarId) { return ""; }
    default PreviewTexture avatarPreview(String avatarId) { return null; }
    default String avatarPreviewStatus() { return "正在载入模型…"; }
    default ServerDetails serverDetails(String worldId) { return null; }
    default boolean inWorld() { return false; }
    default boolean worldBusy(String id) { return false; }
    default boolean canDeleteWorld(String id) { return !id.equals(currentWorldId()); }
    default String serverValidationError(String name, String address) {
        return name == null || name.isBlank() || address == null || address.isBlank() ? "请填写服务器名称和地址" : "";
    }
    default ImageData worldImage(String worldId) { return null; }
    default boolean worldsLoading() { return false; }
    default String worldsLoadError() { return ""; }
    default String worldsDirectory() { return ""; }
    default String currentWorld() { return ""; }
    default String currentWorldId() { return ""; }
    default String mirrorMode() { return "OFF"; }
    default String equippedAvatar() { return ""; }
    default boolean favorite(String id) { return false; }
    default void toggleFavorite(String id) {}
    Object get(String id);
    void set(String id, Object value);
    default boolean canReset(String id) {
        return settings().stream().anyMatch(setting -> setting.id().equals(id)
                && setting.kind() != Setting.Kind.ACTION && enabled(id));
    }
    /** Reset a navigation/search snapshot without applying actions or unrelated settings. */
    default void resetSettings(List<String> ids) {
        var requested = new java.util.LinkedHashSet<>(List.copyOf(ids));
        List<Setting> snapshot = List.copyOf(settings()).stream()
                .filter(setting -> requested.remove(setting.id()) && canReset(setting.id())).toList();
        try {
            for (Setting setting : snapshot) set(setting.id(), setting.defaultValue());
        } finally { flush(); }
    }
    void resetCategory(String category);
    boolean bool(String id);
    double number(String id);
    String string(String id);
    /** Model preferences follow the selected avatar. Global preferences remain shared. */
    void selectModelContext(String avatarId);
    String modelContext();
    List<WorldEntry> worlds();
    List<AvatarEntry> avatars();
    void dispatch(MenuCommand command);
    List<MenuCommand> history();
    String status();
    @Override void close();
}
