package com.shiroha.mmdskin.ui.spatial.lumen.ui;

import com.shiroha.mmdskin.ui.spatial.lumen.input.InputState;
import com.shiroha.mmdskin.ui.spatial.lumen.input.ScrollGesture;
import com.shiroha.mmdskin.ui.spatial.lumen.model.*;
import com.shiroha.mmdskin.ui.spatial.lumen.render.Canvas;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.function.Consumer;
import static org.lwjgl.glfw.GLFW.*;

public final class MenuApp implements AutoCloseable {
    private static final int INK=0xFFF3F5FA, BLUE=0xFFA9C9F6,
        PALE=0x203F6B9C, LINE=0x1CFFFFFF, WHITE=0xFFF3F5FA, GREEN=0xFFA3D8BB,
        CARD=0x09FFFFFF, CONTROL=0x14FFFFFF, ON_ACCENT=0xFF17263C;
    private int MUTED=0xFFADB5C4;
    private enum MenuPage {
        HOME("home", "概览", "home", null),
        WORLDS("worlds", "世界", "world", "world.filter.", "全部", "单人存档", "多人联机", "收藏", "存档位置"),
        AVATARS("avatars", "虚拟形象", "avatar", "avatar.tab.", "形象库", "形象调整", "材质", "VR 校准", "手持物品"),
        MOTIONS("motions", "动作舞台", "stage", "motion.tab.", "快捷动作", "表情控制", "舞台"),
        ACCOUNT("account", "账户", "account", null),
        SETTINGS("settings", "设置", "settings", null);

        final String id, label, icon, sidebarPrefix;
        final String[] sidebarOptions;
        MenuPage(String id, String label, String icon, String sidebarPrefix, String... sidebarOptions) {
            this.id = id;
            this.label = label;
            this.icon = icon;
            this.sidebarPrefix = sidebarPrefix;
            this.sidebarOptions = sidebarOptions;
        }
        boolean hasSidebar() { return this == SETTINGS || sidebarOptions.length > 0; }
        boolean hasSidebarStatus() { return this == WORLDS || this == AVATARS; }
        boolean directoryAction(int i) { return this == WORLDS && i == sidebarOptions.length - 1; }
        String sidebarOptionId(int i) { return directoryAction(i) ? "world.source" : sidebarPrefix + i; }
    }
    private static final MenuPage[] DOCK_PAGES = MenuPage.values();
    private static final int SIDEBAR_BODY_SNAPSHOT = DOCK_PAGES.length;
    private static final MenuPage[] WRIST_PAGES = {MenuPage.WORLDS, MenuPage.AVATARS, MenuPage.MOTIONS, MenuPage.SETTINGS};
    private static final SurfaceSpec DETAIL = SurfaceSpec.detail();
    private static final float HEADER_BOTTOM = DETAIL.y() + SurfaceSpec.DETAIL_HEADER_HEIGHT;
    private static final float DOCK_HEIGHT = 76, DOCK_TOP = DETAIL.y() + DETAIL.height() - DOCK_HEIGHT;
    private static final float DOCK_WIDTH = 680, TAB_GAP = 4, DOCK_PADDING = 12;
    private static final float TAB_WIDTH = (DOCK_WIDTH - 2 * DOCK_PADDING - (DOCK_PAGES.length - 1) * TAB_GAP) / DOCK_PAGES.length;
    private static final float DOCK_LEFT = DETAIL.x() + (DETAIL.width() - DOCK_WIDTH) / 2;
    private static final float SIDEBAR_WIDTH = 224;
    private static final float SIDEBAR_TITLE_HEIGHT = 108, SIDEBAR_ROW_HEIGHT = 43.2f, SIDEBAR_ROW_GAP = 6, SIDEBAR_ROW_RADIUS = 9;
    private static final float SIDEBAR_ROW_X = DETAIL.x() + 8, SIDEBAR_ROW_WIDTH = SIDEBAR_WIDTH - 16;
    private static final float SIDEBAR_ROWS_TOP = HEADER_BOTTOM + SIDEBAR_TITLE_HEIGHT + 4;
    private static final float SIDEBAR_DIVIDER_GAP = 24, SIDEBAR_LABEL_SIZE = 17;
    private static final float SIDEBAR_HOVER_SECONDS = .15f;
    private static final float SIDEBAR_SELECTION_SECONDS = .18f;
    static final float CONTENT_LEFT = 216, CONTENT_RIGHT = 1224;
    private static final float OPEN_CONTENT_LEFT = DETAIL.x() + SIDEBAR_WIDTH + 24;
    private static final float SIDEBAR_SECONDS = .22f, FOLD_SECONDS = .20f;
    private static final float BROWSE_TOP = 232, BROWSE_BOTTOM = 684;
    private static final DateTimeFormatter CLOCK_FORMAT = DateTimeFormatter.ofPattern("h:mm", Locale.ROOT);
    private long clockMinute = Long.MIN_VALUE;
    private String clockDigits = "", clockPeriod = "";
    final MenuBackend backend;
    private final AvatarWorkbenchView workbenchView=new AvatarWorkbenchView(this);
    private final ScrollGesture scrolling = new ScrollGesture();
    private final PageTransition transition = new PageTransition(MenuPage.HOME.ordinal());
    private final InputState bodyPointer = new InputState();
    private record BodyLocation(String query, float scroll) {}
    private final BodyLocation[] departingLocations = new BodyLocation[DOCK_PAGES.length];
    private Runnable afterBody;
    private final Map<String,Float> animations=new HashMap<>();
    private final Map<String,Float> sidebarHovers = new HashMap<>();
    private final Map<String, DisclosureMotion> sidebarSelections = new HashMap<>();
    private final DisclosureMotion sidebarBody = new DisclosureMotion(true);
    private final EnumSet<MenuPage> interruptedSidebarBodies = EnumSet.noneOf(MenuPage.class);
    private boolean resumeSidebarBody;
    private final List<HitTarget> targets=new ArrayList<>();
    Canvas c; InputState in;
    private float dt,time,navPosition=0,scroll=0,playhead=0;
    private float bodyOffset, sidebarProgress;
    private float bodyHitTop = HEADER_BOTTOM, bodyHitBottom = DOCK_TOP;
    private boolean bodyPointerObscured, avatarImageHasPicker;
    private boolean pressedMovingDisclosure;
    private float disclosurePressX, disclosurePressY;
    String page="home",lastPage="home",pressedId="",dragId="",keyActivation="",focusId="";
    boolean quick=false,hidden=false,allowInput=true,reducedMotion=false,help=false,searchFocused=false;
    private boolean surfaceOnly=false, scrollUpdated;
    private final DisclosureMotion sidebar = new DisclosureMotion(false);
    private final Map<SettingsTree.Node, DisclosureMotion> folds = new HashMap<>();
    private SettingsTree.Node revealingProvider;
    private float avatarYaw = -16, orbitPointerX;
    private boolean highContrast=false;
    private int keyboardMove=0,worldFilter=0,avatarTab=0,motionTab=0,selectedAction=-1,selectedPack=0;
    private boolean playing=false,mirror=false,hud=true,favoriteOnly=false,cinematic=false,ready=false;
    String query="",selectedAvatar="",equippedAvatar="",activeWorld="",activeWorldId="";
    private Modal modal; private String toast="",serverName="",serverAddress=""; private float toastTime=0;
    private String editField="", textValue="", lastStatus="";
    private final SettingsNavigation settingsNavigation = new SettingsNavigation();
    private final ScrollGesture settingsSidebarScroll = new ScrollGesture();
    private final Set<String> expandedProviders = new HashSet<>();
    private boolean sidebarPreferenceSet;
    private List<Setting> settingsSource;
    private SettingsTree settingsTree;
    private String lastSettingsQuery = "";
    private List<Setting> settingsMatches = List.of();
    private String highlightedSetting="";
    private static final float SETTINGS_TOP = 230, SETTINGS_BOTTOM = 686, SETTINGS_ROW = 60, SEARCH_ROW = 76;
    private static final float GROUP_HEADER = 48, GROUP_GAP = 8, PROVIDER_HEADER = 42;
    private static final float PROVIDERS_TOP = HEADER_BOTTOM + SIDEBAR_TITLE_HEIGHT, PROVIDERS_BOTTOM = DOCK_TOP - 12;
    // Distance is a transaction: the live panel remains usable until the trigger is released.
    private Double panelDistancePreview;

    public MenuApp(MenuBackend backend) {
        this.backend=Objects.requireNonNull(backend);
        if(!backend.avatars().isEmpty()){String saved=backend.modelContext();selectedAvatar=backend.avatars().stream().anyMatch(a->a.id().equals(saved))?saved:backend.avatars().get(0).id();equippedAvatar=selectedAvatar;backend.selectModelContext(selectedAvatar);}
    }
    public String screenName(){return hidden?"closed":quick?"quick":page;}
    public String libraryPreviewModel() { return !hidden && !quick && page.equals("avatars") && avatarTab == 0 ? selectedAvatar : ""; }
    public float libraryPreviewYaw() { return avatarYaw; }
    public boolean editingHeldItems(){return screenName().equals("avatars") && avatarTab == 4;}
    public WorkbenchCamera desktopPreviewCamera(InputState input) {
        return workbenchView.camera(input, modal == null && !help && liveBodyOpacity() > 0, pageOffset());
    }
    public boolean beginPreviewPan(float x, float y) {
        return editingHeldItems() && modal == null && !help && liveBodyOpacity() > 0
                && backend.workbenchPreview() != null && workbenchView.beginPan(x, y, pageOffset());
    }
    public boolean previewPanning() { return dragId.equals("wb.pan"); }
    public boolean panPreviewTo(float x, float y, boolean release) { return workbenchView.panTo(x, y, release); }
    public double panelDistance(){return backend.number("ui.panelDistance");}
    public Double panelDistancePreview(){return panelDistancePreview;}
    public double panelScale(){return backend.number("ui.panelScale");}
    public SurfaceSpec surfaceSpec(){return quick?SurfaceSpec.wrist():SurfaceSpec.detail();}
    public void navigateForTest(String name){
        if(name.equals("quick")){quick=true;hidden=false;modal=null;return;}
        if(name.equals("closed")){hidden=true;quick=false;return;}
        switch(name){
            case "settings-minecraft" -> {navigate("settings");openSettings(List.of("Minecraft"));}
            case "settings-mmdskin" -> {navigate("settings");openSettings(List.of("MMD Skin"));}
            case "settings-vivecraft" -> {navigate("settings");openSettings(List.of("Vivecraft"));}
            case "settings-ui" -> {navigate("settings");revealSetting("ui.panelDistance");}
            case "avatar-materials" -> {navigate("avatars");avatarTab=2;}
            case "avatar-calibration" -> {navigate("avatars");avatarTab=3;}
            case "avatar-items" -> {navigate("avatars");avatarTab=4;}
            case "stage" -> {navigate("motions");motionTab=2;}
            case "expressions" -> {navigate("motions");motionTab=1;}
            default -> navigate(name);
        }
        snapToPage(pageForId(page));
        settleLayout();
    }
    void workbenchGestures(){
        navigate("settings", () -> revealSetting("model.vrFingerTrackingEnabled"));
    }
    void workbenchNavigate(int tab){selectTab(MenuPage.AVATARS, tab);}
    void workbenchSelect(String id){selectAvatar(id);query="";searchFocused=false;}
    void workbenchConfirm(String title,String body,Runnable action){modal=new Modal(title,"请确认保存范围或删除操作",body,"确认",action,"delete");searchFocused=false;}
    void workbenchNumber(WorkbenchState.Knob knob,java.util.function.DoubleConsumer changed){
        textValue=String.format(java.util.Locale.ROOT,"%.3f",knob.value());editField="setting";searchFocused=false;
        modal=new Modal(knob.label(),"范围 "+knob.min()+" ~ "+knob.max()+" "+knob.unit(),null,"应用到草稿",()->{
            try{double value=Double.parseDouble(textValue.strip());if(!Double.isFinite(value))throw new NumberFormatException();changed.accept(value);}
            catch(NumberFormatException error){notifyUser("请输入有效数字");}
        },"text");
    }
    public void render(Canvas canvas,InputState input,float delta) {renderInternal(canvas,input,delta,false);}
    /** Draw just transparent UI, without the desktop studio environment. Call once per logical frame. */
    public void renderSurface(Canvas canvas,InputState input,float delta) {renderInternal(canvas,input,delta,true);}
    private void renderInternal(Canvas canvas,InputState input,float delta,boolean surfaceOnly) {
        this.surfaceOnly=surfaceOnly;
        delta = Float.isFinite(delta) ? Math.max(0, delta) : 0;
        c=canvas;in=input;dt=Math.min(delta,.05f);time+=dt;targets.clear();scrollUpdated=false;
        equippedAvatar=backend.equippedAvatar();activeWorld=backend.currentWorld();activeWorldId=backend.currentWorldId();mirror=!backend.mirrorMode().equals("OFF");
        if(!Objects.equals(lastStatus,backend.status())){lastStatus=backend.status();if(!lastStatus.isBlank())notifyUser(lastStatus);}
        reducedMotion=backend.bool("ui.reducedMotion");
        highContrast=backend.bool("ui.highContrast");MUTED=highContrast?0xFFE4E8F0:0xFFADB5C4;
        advanceTransitions(delta);
        toastTime=Math.max(0,toastTime-dt);

        backend.workbenchActive(!hidden&&!quick&&page.equals("avatars")?(avatarTab==3?"calibration":avatarTab==4?"items":""):"");
        allowInput=modal==null&&!help;
        if (quick || hidden) sidebarHovers.clear();
        if(!allowInput || quick || hidden){if(panelDistancePreview!=null)cancelPointer();scrolling.cancel();settingsSidebarScroll.cancel();}
        if(!surfaceOnly){Art.background(c,reducedMotion?0:time);chrome();}
        if(hidden) closedView(); else if(quick) quickView(); else detailView(delta);
        if(!scrollUpdated)scrolling.cancel();
        if(modal!=null) renderModal();
        if(help) helpOverlay();
        if(toastTime>0) {
            c.save();c.alpha(Math.min(1,toastTime*3));
            float tx=surfaceOnly&&quick?234:380,ty=surfaceOnly?(quick?265:DOCK_TOP-54):28,tw=surfaceOnly&&quick?420:680;
            c.fill(tx,ty,tw,44,12,0xF2202732);c.stroke(tx,ty,tw,44,12,LINE,1);Art.icon(c,"info",tx+14,ty+12,20,BLUE);
            c.clip(tx+43,ty+4,tw-55,36);c.text(toast,tx+43,ty+13,14,INK);c.restore();
        } else if(!surfaceOnly) {
            c.textCenter("TAB  腕部菜单     ·     ESC  返回     ·     F6  空间预览     ·     F1  操作说明",720,877,12,0x90D8DEEB);
        }
        if(keyboardMove!=0&&!targets.isEmpty()) {
            int i=-1;for(int j=0;j<targets.size();j++)if(targets.get(j).id.equals(focusId))i=j;
            focusId=targets.get(Math.floorMod(i+keyboardMove,targets.size())).id;keyboardMove=0;
        }
        if (!focusId.isEmpty()) {
            for (HitTarget hit : targets) {
                if (!hit.id.equals(focusId)) continue;
                float pad = hit.y >= DETAIL.y() && hit.y + hit.h <= HEADER_BOTTOM ? 1 : 3;
                c.save();
                if (!quick && !hidden && modal == null && !help && hit.y >= HEADER_BOTTOM && hit.y + hit.h <= DOCK_TOP) {
                    clipBody();
                    float opacity = liveBodyOpacity();
                    if (hit.id.equals("sidebar.toggle")) opacity = sidebarOpacity();
                    else if (isSidebarOption(hit.id)) opacity = sidebarContentAlpha(transition.selected(), sidebarWeight());
                    c.alpha(opacity);
                }
                if (isSidebarOption(hit.id)) {
                    c.fill(hit.x, hit.y, hit.w, hit.h, SIDEBAR_ROW_RADIUS, 0x24A9C9F6);
                    c.circle(hit.x + 16, hit.y + hit.h / 2, 2.5f, BLUE);
                } else if (!hit.id.startsWith("setting.value.") && !hit.id.startsWith("wb.number.")) {
                    c.stroke(hit.x - pad, hit.y - pad, hit.w + 2 * pad, hit.h + 2 * pad, 12, BLUE, 2);
                }
                c.restore();
                break;
            }
        }
        if(in.released){
            if(panelDistancePreview!=null){backend.set("ui.panelDistance",panelDistancePreview);panelDistancePreview=null;}
            pressedId="";dragId="";backend.flush();
        }
        keyActivation="";
    }
    private void chrome() {
        c.text("L U M E N",64,42,16,INK);c.text("SPATIAL MENU",193,44,11,0xFF8D98AA);
        c.fill(594,29,252,44,14,0x45131823);c.stroke(594,29,252,44,14,LINE,1);
        if(pill("mode.quick","腕部菜单",600,34,118,34,quick)){quick=true;hidden=false;modal=null;searchFocused=false;}
        if(pill("mode.detail","详细菜单",722,34,118,34,!quick&&!hidden))navigate(lastPage);
        c.text("桌面预览",1192,43,13,MUTED);
        if(iconButton("help","info",1296,27,44,CONTROL,INK))help=true;
    }
    private int glassOpacity() { return highContrast ? 0xEF : surfaceOnly ? 0xB8 : 0xDE; }
    private int barColor() { return highContrast ? 0xFA151B24 : 0xEB19212C; }
    private int glassEdge() { return highContrast ? 0x80E0E6EF : 0x38DFE7F5; }
    /** Only the material is translucent; glyph opacity is never reduced with the surface. */
    private void glass(float x,float y,float w,float h,float radius) {
        c.shadow(x,y,w,h,radius,28,7,0x40000000);
        int opacity=glassOpacity();
        c.gradient(x,y,w,h,radius,(opacity<<24)|0x202631,(opacity<<24)|0x181E27);
        c.stroke(x+.5f,y+.5f,w-1,h-1,radius,glassEdge(),1);
        c.line(x+radius,y+1,x+w-radius,y+1,0x2FE5EDFF,1);
    }
    void card(float x,float y,float w,float h,boolean selected,float hover) {
        c.fill(x,y,w,h,12,selected?0x244F719E:mix(CARD,0x18FFFFFF,hover));
        c.stroke(x+.5f,y+.5f,w-1,h-1,12,selected?0xB0A9C9F6:highContrast?0x60C9D3E3:mix(0x14FFFFFF,0x50B0C8E6,hover),1);
    }
    private void detailView(float elapsedSeconds) {
        if (page.equals("avatars") && avatarTab == 3) {
            var state = backend.workbench();
            if (state != null && state.capture().active()) {
                sidebarHovers.clear();
                snapToPage(MenuPage.AVATARS);
                glass(DETAIL.x(), DETAIL.y(), DETAIL.width(), DOCK_TOP - DETAIL.y(), 24);
                workbenchView.draw(false);
                return;
            }
        }
        detailFrame();
        MenuPage live = pageForId(page);
        if (live == MenuPage.SETTINGS) {
            settingsTree();
            if (!folds.isEmpty()) measureProviderScroll(false);
        }
        if (resumeSidebarBody) {
            beginSidebarBody(live);
            resumeSidebarBody = false;
        }
        handleSidebarInput(live);
        advanceSidebarHover(elapsedSeconds);
        // Scroll masks need an isolated foreground, even on the first frame. An open sidebar
        // also needs the last displayed body (including workbench previews) ready for a selection.
        boolean scrollablePage = live.hasSidebar() && (live != MenuPage.AVATARS || avatarTab < 3);
        boolean canSwitchTab = live.hasSidebar() && sidebar.open();
        boolean usePageImage = scrollablePage || !reducedMotion && (canSwitchTab || transition.moving()
                || sidebarBody.moving() || in.released || !keyActivation.isEmpty());
        if (usePageImage) {
            boolean hadPicker = workbenchPickerVisible(live);
            float progress = sidebarBody.value();
            c.pageImages.capture(live.ordinal(), DETAIL.x(), HEADER_BOTTOM, DETAIL.width(), DOCK_TOP - HEADER_BOTTOM, () -> {
                drawLivePage(live);
                if (progress < 1) c.pageImages.crossfadeFrom(SIDEBAR_BODY_SNAPSHOT, DETAIL.x(), HEADER_BOTTOM,
                        DETAIL.width(), DOCK_TOP - HEADER_BOTTOM, progress);
            });
            if (live == MenuPage.AVATARS) avatarImageHasPicker = hadPicker || workbenchPickerVisible(live);
        }
        boolean sidebarImageReady = prepareSidebarImage();
        c.save();
        clipBody();
        if (usePageImage) {
            boolean sidebarDrawn = false;
            for (var layer : transition.layers()) {
                // A workbench picker covers the sidebar and stays with its page when it fades out.
                boolean picker = layer.index == MenuPage.AVATARS.ordinal() && avatarImageHasPicker;
                if (picker) {
                    drawSidebar(sidebarImageReady);
                    sidebarDrawn = true;
                }
                drawBodyLayer(layer, picker);
            }
            if (!sidebarDrawn) drawSidebar(sidebarImageReady);
        } else {
            drawSidebar(sidebarImageReady);
            drawLivePage(live);
        }
        c.restore();
        topBar();
        bottomNavigation();
    }

    private void clipBody() { c.clip(DETAIL.x(), HEADER_BOTTOM, DETAIL.width(), DOCK_TOP - HEADER_BOTTOM); }
    private float pageOffset() { return transition.selected().offset * DETAIL.width() / 2; }
    private float liveBodyOpacity() { return transition.selected().opacity * sidebarBody.value(); }

    private void snapToPage(MenuPage destination) {
        transition.snapTo(destination.ordinal());
        sidebarProgress = destination.hasSidebar() ? 1 : 0;
        sidebarBody.set(true, true);
        sidebarSelections.clear();
        interruptedSidebarBodies.clear();
        resumeSidebarBody = false;
    }

    private void advanceTransitions(float delta) {
        MenuPage destination = pageForId(page);
        if ((quick || hidden) && (!folds.isEmpty() || sidebar.moving())) settleLayout();
        sidebar.advance(delta, SIDEBAR_SECONDS, reducedMotion);
        folds.values().removeIf(motion -> !motion.moving());
        for (var motion : folds.values()) motion.advance(delta, FOLD_SECONDS, reducedMotion);
        if (reducedMotion || quick || hidden) {
            snapToPage(destination);
            return;
        }
        transition.advance(delta);
        sidebarBody.advance(delta, SIDEBAR_SELECTION_SECONDS, false);
        sidebarSelections.values().removeIf(motion -> {
            motion.advance(delta, SIDEBAR_SELECTION_SECONDS, false);
            return !motion.moving();
        });
        if (delta > 0 && Float.isFinite(delta)) {
            float change = destination.hasSidebar() ? delta / PageTransition.ENTER_SECONDS : -delta / PageTransition.EXIT_SECONDS;
            sidebarProgress = Math.clamp(sidebarProgress + change, 0, 1);
        }
    }

    private float sidebarOpacity() { return sidebarProgress * sidebarProgress * (3 - 2 * sidebarProgress); }

    private void drawBodyLayer(PageTransition.Layer layer, boolean picker) {
        boolean besideSidebar = DOCK_PAGES[layer.index].hasSidebar() && !picker;
        c.save();
        float inset = besideSidebar ? sidebarWidth() : 0;
        if (besideSidebar && layer.offset < 0 && sidebar.value() < 1) {
            float handle = sidebarInset(true, SidebarHandle.SIZE);
            c.save();
            c.clip(DETAIL.x() + handle, HEADER_BOTTOM, DETAIL.width() - handle, SidebarHandle.SIZE);
            drawBodyImage(layer);
            c.restore();
            c.clip(DETAIL.x() + inset, HEADER_BOTTOM + SidebarHandle.SIZE, DETAIL.width() - inset, DOCK_TOP - HEADER_BOTTOM - SidebarHandle.SIZE);
        } else if (inset > 0) {
            c.clip(DETAIL.x() + inset, HEADER_BOTTOM, DETAIL.width() - inset, DOCK_TOP - HEADER_BOTTOM);
        }
        drawBodyImage(layer);
        c.restore();
    }

    private void drawBodyImage(PageTransition.Layer layer) {
        c.pageImages.draw(layer.index, DETAIL.x() + layer.offset * DETAIL.width() / 2, HEADER_BOTTOM,
                DETAIL.width(), DOCK_TOP - HEADER_BOTTOM, layer.opacity);
    }

    private boolean workbenchPickerVisible(MenuPage owner) {
        return owner == MenuPage.AVATARS && (avatarTab == 3 || avatarTab == 4) && workbenchView.pickerOpen();
    }

    private void mapBodyPointer(InputState pointer, float offset, MenuPage live) {
        bodyPointerObscured = sidebarProgress > 0 && !workbenchPickerVisible(live) && pointer.inside(DETAIL.x(), HEADER_BOTTOM,
                sidebarInset(pointer.y < HEADER_BOTTOM + SidebarHandle.HIT_SIZE, SidebarHandle.HIT_SIZE), DOCK_TOP - HEADER_BOTTOM);
        boolean inside = !bodyPointerObscured && pointer.inside(DETAIL.x(), HEADER_BOTTOM, DETAIL.width(), DOCK_TOP - HEADER_BOTTOM);
        bodyPointer.x = pointer.x - offset;
        bodyPointer.y = pointer.y;
        bodyPointer.pressed = inside && pointer.pressed;
        bodyPointer.scroll = inside ? pointer.scroll : 0;
        bodyPointer.down = pointer.down;
        bodyPointer.released = pointer.released;
    }

    private void drawLivePage(MenuPage live) {
        InputState pointer = in;
        boolean enabled = allowInput;
        bodyOffset = pageOffset();
        mapBodyPointer(pointer, bodyOffset, live);
        in = bodyPointer;
        allowInput &= liveBodyOpacity() > 0;
        Runnable action;
        try {
            switch (live) {
                case HOME -> home();
                case WORLDS -> worlds();
                case AVATARS -> avatars();
                case MOTIONS -> motions();
                case ACCOUNT -> account();
                case SETTINGS -> settings();
            }
            action = afterBody;
        } finally {
            afterBody = null;
            bodyOffset = 0;
            bodyPointerObscured = false;
            in = pointer;
            allowInput = enabled;
        }
        if (action != null) action.run();
    }

    private void detailFrame() {
        float x = DETAIL.x(), y = DETAIL.y(), w = DETAIL.width(), h = DOCK_TOP - y;
        int material = barColor();
        // Clip the two materials at their shared edge so their alphas never accumulate.
        c.save();
        c.clip(x, y, w, SurfaceSpec.DETAIL_HEADER_HEIGHT);
        fillDetailPanel(material);
        c.restore();
        c.save();
        c.clip(x, HEADER_BOTTOM, w, DOCK_TOP - HEADER_BOTTOM);
        int bodyAlpha = glassOpacity() << 24;
        c.gradient(x, HEADER_BOTTOM - 24, w, DOCK_TOP - HEADER_BOTTOM + 24, 24,
                bodyAlpha | 0x202631, bodyAlpha | 0x181E27);
        c.restore();
        c.stroke(x + .5f, y + .5f, w - 1, h - 1, 24, glassEdge(), 1);
        c.line(x + 1, HEADER_BOTTOM, x + w - 1, HEADER_BOTTOM, LINE, 1);
        drawDock(material, glassEdge());
    }

    void fillDetailPanel(int color) {
        c.fill(DETAIL.x(), DETAIL.y(), DETAIL.width(), DOCK_TOP - DETAIL.y(), 24, color);
    }

    private void drawDock(int color, int edge) {
        // The navigation joins the panel along a straight top, with only its lower corners rounded.
        c.save();
        c.clip(DOCK_LEFT, DOCK_TOP, DOCK_WIDTH, DOCK_HEIGHT);
        c.fill(DOCK_LEFT, DOCK_TOP - 20, DOCK_WIDTH, DOCK_HEIGHT + 20, 20, color);
        if (edge != 0) c.stroke(DOCK_LEFT + .5f, DOCK_TOP - 20, DOCK_WIDTH - 1, DOCK_HEIGHT + 19.5f, 20, edge, 1);
        c.restore();
    }

    private void dimForOverlay() {
        int shade = 0x60060B12;
        if (!surfaceOnly || quick || hidden) {
            c.fill(0, 0, Canvas.WIDTH, Canvas.HEIGHT, 0, shade);
            return;
        }
        fillDetailPanel(shade);
        drawDock(shade, 0);
    }

    private void topBar() {
        float centerY = DETAIL.y() + SurfaceSpec.DETAIL_HEADER_HEIGHT / 2f;
        float baseline = centerY + 7;
        float x = DETAIL.x() + 30, y = centerY - 24;
        float faceSize = 36, faceRadius = 3;
        float faceX = x + 6, faceY = centerY - faceSize / 2, nameX = faceX + faceSize + 12;
        String name = backend.accountName();
        name = fitText(name.isBlank() ? "账户" : name, 17.5f, 260);
        float profileWidth = nameX - x + c.width(name, 17.5f) + 10;
        boolean account = page.equals("account");
        boolean clicked = hit("detail.profile", x, y, profileWidth, 48);
        float highlight = animate("profile.hover", hover(x, y, profileWidth, 48) ? 1 : 0);
        c.fill(x, centerY - 21, profileWidth, 42, 9, alpha(0x1EFFFFFF, highlight));
        if (!c.image(backend.accountFace(), faceX, faceY, faceSize, faceSize, faceRadius, true)) {
            c.fill(faceX, faceY, faceSize, faceSize, faceRadius, 0xFF344253);
            Art.icon(c, "account", faceX + (faceSize - 20) / 2, centerY - 10, 20, INK);
        }
        c.stroke(faceX, faceY, faceSize, faceSize, faceRadius, account ? BLUE : glassEdge(), account ? 1.5f : 1);
        c.textOnBaseline(name, nameX, baseline, 17.5f, account ? BLUE : INK, false);
        if (clicked && !account) navigate("account");
        drawClock(baseline);

        // Adjust glyphs within a fixed 48 by 48 hit target.
        float last = DETAIL.x() + DETAIL.width() - 46;
        if (headerShortcut("detail.wrist", "hand", last - 162, centerY, 20.5f, .5f, .5f)) openQuick();
        if (headerShortcut("detail.help", "info", last - 108, centerY, 22, 0, 0)) help = true;
        if (headerShortcut("detail.refresh", "reset", last - 54, centerY, 24, 0, 1)) command("resources.refresh", "");
        if (headerShortcut("hide", "toolbar-close", last, centerY, 24, 0, 0)) { hidden = true; quick = false; }
    }

    private void drawClock(float baseline) {
        long now = System.currentTimeMillis();
        long minute = Math.floorDiv(now, 60_000L);
        if (minute != clockMinute) {
            clockMinute = minute;
            var localTime = Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault()).toLocalTime();
            clockDigits = CLOCK_FORMAT.format(localTime);
            clockPeriod = localTime.getHour() < 12 ? "am" : "pm";
        }
        float digitsWidth = c.width(clockDigits, 20, true);
        float gap = 5, totalWidth = digitsWidth + gap + c.width(clockPeriod, 14);
        float left = DETAIL.x() + (DETAIL.width() - totalWidth) / 2;
        c.textOnBaseline(clockDigits, left, baseline, 20, INK, true);
        c.textOnBaseline(clockPeriod, left + digitsWidth + gap, baseline, 14, MUTED, false);
    }

    private boolean headerShortcut(String id, String icon, float cx, float cy, float glyphSize, float dx, float dy) {
        boolean clicked = hit(id, cx - 24, cy - 24, 48, 48);
        float highlight = animate(id, hover(cx - 24, cy - 24, 48, 48) ? 1 : 0);
        c.fill(cx - 21, cy - 19, 42, 38, 8, alpha(0x20FFFFFF, highlight));
        Art.icon(c, icon, cx + dx - glyphSize / 2, cy + dy - glyphSize / 2, glyphSize, INK);
        return clicked;
    }

    private void bottomNavigation() {
        float first = DOCK_LEFT + DOCK_PADDING, step = TAB_WIDTH + TAB_GAP, y = DOCK_TOP + 6;
        int index = pageForId(page).ordinal();
        navPosition = reducedMotion ? index : navPosition + (index - navPosition) * Math.min(1, dt * 15);
        c.fill(first + navPosition * step, y, TAB_WIDTH, 62, 12, 0x16FFFFFF);
        for (int i = 0; i < DOCK_PAGES.length; i++) {
            MenuPage item = DOCK_PAGES[i];
            float x = first + i * step, center = x + TAB_WIDTH / 2;
            boolean active = i == index;
            boolean clicked = hit("nav." + item.id, x, y, TAB_WIDTH, 64);
            float hv = animate("nav.hover." + i, hover(x, y, TAB_WIDTH, 64) ? 1 : 0);
            if (!active) c.fill(x, y, TAB_WIDTH, 62, 12, alpha(0x16FFFFFF, hv));
            Art.icon(c, item.icon, center - 11, y + 7, 22, active ? BLUE : MUTED);
            float labelX = center - c.width(item.label, 14, active) / 2;
            c.textOnBaseline(item.label, labelX, y + 49, 14, active ? INK : MUTED, active);
            if (active) c.fill(center - 12, y + 58, 24, 2, 1, BLUE);
            if (clicked) {
                String id = "nav." + item.id;
                boolean keyboard = keyActivation.equals(id);
                navigate(item.id);
                if (keyboard) focusId = id;
            }
        }
    }
    private void pageHeading(String title,String subtitle) {
        c.text(title,216,164,28,INK);c.text(subtitle,216,201,14,MUTED);
    }

    float contentLeft() { return sidebar.between(CONTENT_LEFT, OPEN_CONTENT_LEFT); }
    float toolbarLeft() { return sidebar.between(DETAIL.x() + SidebarHandle.SIZE + 20, OPEN_CONTENT_LEFT); }
    private float sidebarWidth() { return SIDEBAR_WIDTH * sidebar.value(); }
    private float sidebarContentShift() { return sidebarWidth() - SIDEBAR_WIDTH; }

    private float sidebarHandleHitX() {
        return DETAIL.x() + SidebarHandle.offset(sidebarWidth(), SidebarHandle.HIT_SIZE);
    }

    private float sidebarInset(boolean atHandle, float handleSize) {
        return atHandle ? Math.max(sidebarWidth(), handleSize) : sidebarWidth();
    }

    private boolean sidebarHit(String id, float y, float height, float top, float bottom) {
        float x = SIDEBAR_ROW_X + sidebarContentShift();
        float left = Math.max(DETAIL.x() + 1, x);
        float right = Math.min(DETAIL.x() + sidebarWidth() - 1, x + SIDEBAR_ROW_WIDTH);
        return hitClipped(id, left, y, right - left, height, top, bottom);
    }

    private static float sidebarRowY(MenuPage owner, int i) {
        float top = SIDEBAR_ROWS_TOP + (owner.hasSidebarStatus() ? SIDEBAR_ROW_HEIGHT + SIDEBAR_DIVIDER_GAP : 0);
        return top + i * (SIDEBAR_ROW_HEIGHT + SIDEBAR_ROW_GAP)
                + (owner.directoryAction(i) ? SIDEBAR_DIVIDER_GAP - SIDEBAR_ROW_GAP : 0);
    }

    private int sidebarSelection(MenuPage owner) {
        return switch (owner) {
            case WORLDS -> worldFilter;
            case AVATARS -> avatarTab;
            case MOTIONS -> motionTab;
            default -> -1;
        };
    }

    private void beginSidebarBody(MenuPage owner) {
        boolean frozen = !reducedMotion && c.pageImages.freeze(owner.ordinal(), SIDEBAR_BODY_SNAPSHOT);
        sidebarBody.set(!frozen, true);
        sidebarBody.set(true, false);
    }

    private void beginSidebarSelection(MenuPage owner, String previous, String next) {
        beginSidebarBody(owner);
        if (reducedMotion || previous.equals(next)) return;
        if (!previous.isEmpty()) sidebarSelections.computeIfAbsent(previous, id -> new DisclosureMotion(true)).set(false, false);
        sidebarSelections.computeIfAbsent(next, id -> new DisclosureMotion(false)).set(true, false);
    }

    private void selectTab(MenuPage owner, int index) {
        cancelPointer();
        searchFocused = false;
        switch (owner) {
            case WORLDS -> worldFilter = index;
            case AVATARS -> { avatarTab = index; query = ""; }
            case MOTIONS -> motionTab = index;
        }
        resetScroll();
    }

    private void handleSidebarInput(MenuPage owner) {
        if (!allowInput || !owner.hasSidebar() || sidebarProgress == 0 || workbenchPickerVisible(owner)) return;
        if (hit("sidebar.toggle", sidebarHandleHitX(), HEADER_BOTTOM, SidebarHandle.HIT_SIZE, SidebarHandle.HIT_SIZE)) {
            sidebarPreferenceSet = true;
            sidebar.set(!sidebar.open(), reducedMotion);
            cancelPointer();
            scrolling.restore(scroll);
            targets.removeIf(t -> t.id.equals("sidebar.toggle"));
            addTarget("sidebar.toggle", sidebarHandleHitX(), HEADER_BOTTOM, SidebarHandle.HIT_SIZE, SidebarHandle.HIT_SIZE);
        }
        if (!sidebar.open() || sidebarWidth() <= 1 || transition.selected().opacity == 0) return;
        if (owner == MenuPage.SETTINGS) {
            settingsSidebar(true, 1);
            return;
        }
        int selected = sidebarSelection(owner);
        for (int i = 0; i < owner.sidebarOptions.length; i++) {
            boolean directory = owner.directoryAction(i);
            String id = owner.sidebarOptionId(i);
            if (!sidebarHit(id, sidebarRowY(owner, i), SIDEBAR_ROW_HEIGHT, HEADER_BOTTOM, DOCK_TOP)) continue;
            if (directory) {
                searchFocused = false;
                modal = new Modal("当前实例的存档目录", "与 Minecraft 原版存档选择页面使用同一目录。",
                        backend.worldsDirectory(), "知道了", () -> {}, "info");
                allowInput = false;
            } else if (i != selected) {
                beginSidebarSelection(owner, owner.sidebarOptionId(selected), id);
                selectTab(owner, i);
            }
        }
    }

    private float sidebarWeight() {
        float total = 0;
        for (var layer : transition.layers()) if (DOCK_PAGES[layer.index].hasSidebar()) total += layer.opacity;
        return total;
    }

    private float sidebarContentAlpha(PageTransition.Layer layer, float total) {
        return total > 0 ? sidebarOpacity() * sidebar.value() * (layer.opacity / total) : 0;
    }

    private void advanceSidebarHover(float elapsedSeconds) {
        String hovered = null;
        for (HitTarget hit : targets) {
            if ((hit.id.equals("sidebar.toggle") || isSidebarOption(hit.id)) && hover(hit.x, hit.y, hit.w, hit.h)) {
                hovered = hit.id;
                break;
            }
        }
        if (hovered != null) sidebarHovers.putIfAbsent(hovered, 0f);
        float step = reducedMotion ? 1 : Math.min(1, elapsedSeconds / SIDEBAR_HOVER_SECONDS);
        for (var it = sidebarHovers.entrySet().iterator(); it.hasNext();) {
            var entry = it.next();
            float t = entry.getValue();
            t = entry.getKey().equals(hovered) ? Math.min(1, t + step) : Math.max(0, t - step);
            if (t == 0) it.remove();
            else entry.setValue(t);
        }
    }

    private float sidebarHighlight(String id) {
        float t = sidebarHovers.getOrDefault(id, 0f);
        return t * t * (3 - 2 * t);
    }

    private boolean prepareSidebarImage() {
        if (sidebarWidth() <= 1 || sidebarOpacity() == 0) return false;
        for (var layer : transition.layers()) {
            if (layer.index != MenuPage.SETTINGS.ordinal() || layer.opacity <= 0) continue;
            float overflow = settingsSidebarHeight() - (PROVIDERS_BOTTOM - PROVIDERS_TOP);
            if (overflow <= 0) return false;
            c.sidebarImage.capture(0, DETAIL.x(), PROVIDERS_TOP, SIDEBAR_WIDTH, PROVIDERS_BOTTOM - PROVIDERS_TOP, () -> {
                settingsSidebar(false, 1);
                float offset = settingsSidebarScroll.offset();
                c.fadeScrollEdges(DETAIL.x(), PROVIDERS_TOP, SIDEBAR_WIDTH, PROVIDERS_BOTTOM, offset, overflow - offset);
            });
            return true;
        }
        return false;
    }

    private void drawSidebar(boolean imageReady) {
        float opacity = sidebarOpacity();
        if (opacity == 0) return;
        float left = DETAIL.x(), top = HEADER_BOTTOM, right = left + sidebarWidth();
        c.save();
        c.alpha(opacity);
        if (sidebarWidth() > 1) {
            c.save();
            c.clip(left + 1, top, sidebarWidth() - 1, DOCK_TOP - top - 1);
            c.fill(left + 1, DETAIL.y() + 1, DETAIL.width() - 2, DOCK_TOP - DETAIL.y() - 2, 23,
                    highContrast ? 0xE519212C : 0x96151C26);
            c.restore();
            // The handle owns this boundary above its bottom edge, including while the rail passes behind it.
            c.fill(right - 1, top + SidebarHandle.SIZE, 1, DOCK_TOP - top - SidebarHandle.SIZE - 1, 0, LINE);
            float total = sidebarWeight();
            c.save();
            c.clip(left + 1, top, Math.max(0, sidebarWidth() - 2), DOCK_TOP - top - 1);
            c.translate(sidebarContentShift(), 0);
            for (var layer : transition.layers()) {
                MenuPage owner = DOCK_PAGES[layer.index];
                if (owner.hasSidebar() && layer.opacity > 0) {
                    float contentAlpha = sidebarContentAlpha(layer, total);
                    c.alpha(contentAlpha);
                    drawSidebarContents(owner, contentAlpha, imageReady);
                }
            }
            c.restore();
        }
        float highlight = sidebarHighlight("sidebar.toggle");
        SidebarHandle.draw(c, left, top, sidebarWidth(), sidebar.value(),
                mix(0xC826303E, 0xE038485B, highlight), LINE, mix(INK, BLUE, highlight));
        c.restore();
    }

    private void drawSidebarContents(MenuPage owner, float opacity, boolean imageReady) {
        float titleCenterY = HEADER_BOTTOM + SIDEBAR_TITLE_HEIGHT / 2;
        float titleSize = 24, iconSize = 25, iconGap = 8;
        float titleWidth = iconSize + iconGap + c.width(owner.label, titleSize, true);
        // Account for the leading inset of the icon strokes when centering the visible group.
        float titleX = DETAIL.x() + (SIDEBAR_WIDTH - titleWidth) / 2 - 1;
        Art.icon(c, owner.icon, titleX, titleCenterY - iconSize / 2, iconSize, BLUE);
        c.textOnBaseline(owner.label, titleX + iconSize + iconGap, titleCenterY + 9, titleSize, INK, true);
        if (owner == MenuPage.SETTINGS) {
            if (imageReady) {
                c.sidebarImage.draw(0, DETAIL.x(), PROVIDERS_TOP, SIDEBAR_WIDTH, PROVIDERS_BOTTOM - PROVIDERS_TOP, opacity);
            } else settingsSidebar(false, opacity);
            return;
        }
        if (owner.hasSidebarStatus()) {
            String status = owner == MenuPage.WORLDS
                    ? "当前世界 : " + (activeWorld == null || activeWorld.isBlank() ? "主菜单" : activeWorld)
                    : "使用形象 : " + equippedName();
            sidebarRow(fitText(status, SIDEBAR_LABEL_SIZE, SIDEBAR_ROW_WIDTH - 24), SIDEBAR_ROWS_TOP,
                    0, 0, 0xFFFFFFFF, alpha(MUTED, highContrast ? .85f : .55f));
            sidebarDividerBefore(sidebarRowY(owner, 0));
        }
        int selected = sidebarSelection(owner);
        for (int i = 0; i < owner.sidebarOptions.length; i++) {
            float y = sidebarRowY(owner, i);
            if (owner.directoryAction(i)) sidebarDividerBefore(y);
            sidebarOptionRow(owner.sidebarOptionId(i), owner.sidebarOptions[i], y, selected == i);
        }
    }

    private void sidebarDividerBefore(float rowY) {
        sidebarDivider(rowY - SIDEBAR_DIVIDER_GAP / 2);
    }

    private void toggleFold(SettingsTree.Node node, boolean open) {
        if (reducedMotion) folds.remove(node);
        else folds.computeIfAbsent(node, unused -> new DisclosureMotion(!open)).set(open, false);
    }

    private float foldAmount(SettingsTree.Node node, boolean open) {
        var motion = folds.get(node);
        return motion == null ? (open ? 1 : 0) : motion.value();
    }

    private void measureFold(DisclosureMotion.Flow flow, SettingsTree.Node node, boolean open, float fullHeight, boolean bookmark) {
        var motion = folds.get(node);
        if (motion == null) flow.fixed(open ? fullHeight : 0);
        else if (bookmark) flow.resize(motion.value() * fullHeight, open ? fullHeight : 0);
        else flow.resize(motion.previous() * fullHeight, motion.value() * fullHeight);
    }

    private float providerRowsHeight(SettingsTree.Node provider) {
        return provider.children().size() * (SIDEBAR_ROW_HEIGHT + SIDEBAR_ROW_GAP);
    }

    private void measureProviderScroll(boolean bookmark) {
        var flow = new DisclosureMotion.Flow(settingsSidebarScroll.offset());
        float viewport = PROVIDERS_BOTTOM - PROVIDERS_TOP;
        if (!bookmark && (in.down || in.scroll != 0)) revealingProvider = null;
        flow.fixed(1);
        for (var provider : settingsTree.root().children()) {
            flow.fixed(SIDEBAR_DIVIDER_GAP / 2 + PROVIDER_HEADER);
            float start = flow.height;
            measureFold(flow, provider, expandedProviders.contains(provider.title()), providerRowsHeight(provider), bookmark);
            if (provider == revealingProvider) {
                float firstBottom = Math.min(flow.height, start + SIDEBAR_ROW_HEIGHT + SIDEBAR_ROW_GAP);
                flow.offset = Math.max(flow.offset, firstBottom + SIDEBAR_DIVIDER_GAP / 2 - viewport);
                var motion = folds.get(provider);
                if (motion == null || !motion.moving()) revealingProvider = null;
            }
            flow.fixed(SIDEBAR_DIVIDER_GAP / 2);
        }
        if (flow.changed) settingsSidebarScroll.reflow(flow.offset, flow.height - viewport);
    }

    private float settingsSidebarHeight() {
        if (settingsTree == null) return 0;
        var providers = settingsTree.root().children();
        float height = 1 + providers.size() * (PROVIDER_HEADER + SIDEBAR_DIVIDER_GAP);
        for (var provider : providers) {
            height += providerRowsHeight(provider) * foldAmount(provider, expandedProviders.contains(provider.title()));
        }
        return height;
    }

    private void settingsSidebar(boolean inputPass, float opacity) {
        if (settingsTree == null) return;
        var providers = settingsTree.root().children();
        float left = DETAIL.x(), top = PROVIDERS_TOP, bottom = PROVIDERS_BOTTOM;
        float padding = SIDEBAR_DIVIDER_GAP / 2;
        if (inputPass) updateScroll(settingsSidebarScroll, left, top, sidebarWidth(), bottom - top, settingsSidebarHeight(), ScrollGesture.NO_TRACK);
        c.save();
        try {
            c.clip(left, top, SIDEBAR_WIDTH, bottom - top);
            float y = top + .5f - settingsSidebarScroll.offset();
            if (!inputPass) sidebarDivider(y);
            var current = settingsNavigation.current().path();
            for (var provider : providers) {
                y += padding;
                boolean expanded = expandedProviders.contains(provider.title());
                float progress = foldAmount(provider, expanded);
                String id = "sidebar.provider." + provider.title();
                if (inputPass) {
                    if (sidebarHit(id, y, PROVIDER_HEADER, top, bottom)) {
                        toggleFold(provider, !expanded);
                        if (expanded) expandedProviders.remove(provider.title());
                        else expandedProviders.add(provider.title());
                        revealingProvider = expanded ? null : provider;
                        if (reducedMotion) {
                            if (!expanded) expandSettingsProvider(provider.path());
                            else settingsSidebarScroll.reflow(settingsSidebarScroll.offset(), settingsSidebarHeight() - (bottom - top));
                        }
                        return;
                    }
                } else {
                    float highlight = sidebarHighlight(id);
                    c.fill(SIDEBAR_ROW_X, y, SIDEBAR_ROW_WIDTH, PROVIDER_HEADER, SIDEBAR_ROW_RADIUS, alpha(0x24B8CBE3, highlight));
                    int color = !current.isEmpty() && current.getFirst().equals(provider.title()) ? INK : MUTED;
                    Art.disclosure(c, left + 18, y + 11, 20, progress, mix(color, BLUE, progress));
                    String label = fitText(provider.title(), 18, SIDEBAR_ROW_WIDTH - 48);
                    c.textOnBaseline(label, left + 48, y + PROVIDER_HEADER / 2 + 6, 18, mix(color, INK, highlight), true);
                }
                y += PROVIDER_HEADER;
                float end = y + providerRowsHeight(provider) * progress;
                float visibleBottom = Math.min(bottom, end);
                if (y < visibleBottom && end > top) {
                    c.save();
                    c.clip(left, y, SIDEBAR_WIDTH, end - y);
                    if (!inputPass) c.alpha(opacity * progress);
                    try {
                        for (var topic : provider.children()) {
                            y += SIDEBAR_ROW_GAP;
                            if (y >= visibleBottom) break;
                            id = sidebarTopicId(topic.path());
                            boolean active = current.size() >= 2 && current.subList(0, 2).equals(topic.path());
                            if (inputPass) {
                                if (expanded && sidebarHit(id, y, SIDEBAR_ROW_HEIGHT, top, visibleBottom)) {
                                    if (!active || !query.isBlank() || settingsNavigation.returnsToResults()) {
                                        beginSidebarSelection(MenuPage.SETTINGS, sidebarTopicId(current), id);
                                        openSettings(topic.path());
                                    } else searchFocused = false;
                                    return;
                                }
                            } else {
                                sidebarOptionRow(id, fitText(topic.title(), SIDEBAR_LABEL_SIZE, SIDEBAR_ROW_WIDTH - 20), y, active);
                            }
                            y += SIDEBAR_ROW_HEIGHT;
                        }
                    } finally {
                        c.restore();
                    }
                }
                y = end + padding;
                if (!inputPass) sidebarDivider(y);
            }
        } finally {
            c.restore();
        }
    }

    private void expandSettingsProvider(List<String> path) {
        expandedProviders.add(path.getFirst());
        revealingProvider = null;
        var providers = settingsTree.root().children();
        var provider = settingsTree.node(path.subList(0, 1));
        folds.remove(provider);
        float headerTop = 0;
        for (var preceding : providers) {
            if (preceding == provider) break;
            headerTop += PROVIDER_HEADER + SIDEBAR_DIVIDER_GAP;
            headerTop += providerRowsHeight(preceding) * foldAmount(preceding, expandedProviders.contains(preceding.title()));
        }
        int child = path.size() < 2 ? 0 : provider.children().indexOf(settingsTree.node(path.subList(0, 2)));
        float childBottom = headerTop + PROVIDER_HEADER + SIDEBAR_DIVIDER_GAP
                + (child + 1) * (SIDEBAR_ROW_HEIGHT + SIDEBAR_ROW_GAP);
        float offset = Math.max(childBottom - (PROVIDERS_BOTTOM - PROVIDERS_TOP), Math.min(settingsSidebarScroll.offset(), headerTop));
        settingsSidebarScroll.restore(offset);
    }

    private void sidebarDivider(float y) {
        // The outer panel and the sidebar boundary each own their one-pixel strip.
        c.fill(DETAIL.x() + 1, y - .5f, SIDEBAR_WIDTH - 2, 1, 0, highContrast ? 0x68C0CADA : 0x30B8C6D8);
    }

    private static String sidebarTopicId(List<String> path) {
        return path.size() < 2 ? "" : "sidebar.topic." + path.get(0) + "/" + path.get(1);
    }

    private void sidebarOptionRow(String id, String label, float y, boolean selected) {
        float highlight = sidebarHighlight(id);
        var motion = sidebarSelections.get(id);
        float weight = motion == null ? (selected ? 1 : 0) : motion.value();
        int color = mix(mix(MUTED, INK, highlight), BLUE, weight);
        sidebarRow(label, y, weight, highlight, color, alpha(BLUE, weight * (highContrast ? 1 : .78f)));
    }

    private void sidebarRow(String label, float y, float weight, float highlight, int textColor, int border) {
        float x = SIDEBAR_ROW_X, w = SIDEBAR_ROW_WIDTH;
        int background = mix(mix(0xBF0D141D, 0xD01B2838, highlight), mix(0x464F719E, 0x686183AE, highlight), weight);
        c.fill(x, y, w, SIDEBAR_ROW_HEIGHT, SIDEBAR_ROW_RADIUS, background);
        if ((border >>> 24) != 0) c.stroke(x + .5f, y + .5f, w - 1, SIDEBAR_ROW_HEIGHT - 1, SIDEBAR_ROW_RADIUS - .5f, border, 1);
        float baseline = y + SIDEBAR_ROW_HEIGHT / 2 + 6;
        if (weight < 1) c.textOnBaseline(label, x + (w - c.width(label, SIDEBAR_LABEL_SIZE, false)) / 2, baseline,
                SIDEBAR_LABEL_SIZE, alpha(textColor, 1 - weight), false);
        if (weight > 0) c.textOnBaseline(label, x + (w - c.width(label, SIDEBAR_LABEL_SIZE, true)) / 2, baseline,
                SIDEBAR_LABEL_SIZE, alpha(textColor, weight), true);
    }

    private static boolean isSidebarOption(String id) {
        return id.startsWith("world.filter.") || id.equals("world.source")
                || id.startsWith("avatar.tab.") || id.startsWith("motion.tab.")
                || id.startsWith("sidebar.provider.") || id.startsWith("sidebar.topic.");
    }
    private void home() {
        card(216,188,492,250,false,0);
        imageOrPlaceholder(backend.worldImage(activeWorldId),238,237,148,152,"world",false);
        c.text("当前世界",410,215,13,MUTED);c.text(ellipsize(activeWorld,10),410,245,25,INK);
        c.text(activeWorldKind(),410,294,14,MUTED);
        if(button("home.continue","继续","play",410,358,168,48,BLUE,ON_ACCENT)){
            command("menu.resume", ""); hidden=true;
        }
        card(732,188,492,250,false,0);
        avatarPortrait(equippedAvatar,754,214,148,198);
        c.text("当前形象",926,215,13,MUTED);c.text(ellipsize(equippedName(),10),926,245,25,INK);
        c.text(equippedKind()+" · 本地形象",926,294,14,MUTED);
        if(button("home.avatar","管理形象","arrow",926,358,196,48,CONTROL,INK))navigate("avatars");
        featureCard("home.world","world","世界","单人存档与多人联机",216,462,320,218,0,()->navigate("worlds"));
        featureCard("home.stage",MenuPage.MOTIONS.icon,MenuPage.MOTIONS.label,"动作、表情与联机演出",560,462,320,218,0,()->navigate(MenuPage.MOTIONS.id));
        featureCard("home.calibration","hand","VR 校准","眼位、手臂与手指追踪",904,462,320,218,0,()->navigate("avatars", () -> avatarTab=3));
    }
    private void featureCard(String id,String icon,String title,String desc,float x,float y,float w,float h,int ignored,Runnable action) {
        boolean clicked=hit(id,x,y,w,h);float hv=animate(id,hover(x,y,w,h)?1:0);
        card(x,y,w,h,false,hv);Art.icon(c,icon,x+22,y+23,26,BLUE);
        c.text(title,x+22,y+h-94,22,INK);c.text(desc,x+22,y+h-51,14,MUTED);
        Art.icon(c,"arrow",x+w-42,y+h-89,18,MUTED);if(clicked)action.run();
    }
    private record Grid(float left, int columns, float cardWidth, float gap, float rowStep) {
        static Grid worlds(float left, int columns) {
            return new Grid(left, columns, (CONTENT_RIGHT - left - (columns - 1) * 24) / columns, 24, 196);
        }
        static Grid avatars(float left, float right) {
            int columns = Math.max(1, (int)((right - left + 16) / 226));
            float width = (right - left - (columns - 1) * 16) / columns;
            return new Grid(left, columns, width, 16, width * 8 / 15 + 54 + 16);
        }
        float x(int i) { return left + i % columns * (cardWidth + gap); }
        float y(int i) { return (i / columns) * rowStep; }
        float extent(int count) { return Math.ceilDiv(count, columns) * rowStep; }
    }

    private float gridCardOpacity(int i, Grid closed, Grid expanded) {
        float progress = sidebar.value();
        if (progress == 0 || progress == 1 || i % closed.columns == i % expanded.columns
                || i / closed.columns == i / expanded.columns) return 1;
        // A wrapping card crosses another row. Fade it during the crossing so both labels stay legible.
        float visible = Math.max(0, 1 - Math.min(progress, 1 - progress) / .44f);
        return visible * visible * (3 - 2 * visible);
    }

    private float gridHeight(float closed, float expanded, float viewport) {
        float height = sidebar.between(closed, expanded);
        if (sidebar.previous() != sidebar.value()) {
            float previousMaximum = Math.max(0, closed + (expanded - closed) * sidebar.previous() - viewport);
            float maximum = Math.max(0, height - viewport);
            if (previousMaximum > 0) scrolling.reflow(scrolling.offset() / previousMaximum * maximum, maximum);
        }
        return height;
    }

    private void worlds() {
        float left = contentLeft();
        searchBox(670,166,290,"搜索世界");
        if(iconButton("world.refresh","reset",972,166,48,CONTROL,INK))command("resources.refresh","");
        if(button("world.add","添加服务器","plus",1032,166,192,48,CONTROL,INK)){
            serverName="";serverAddress="";editField="name";searchFocused=false;
            modal=new Modal("添加服务器","保存到 Minecraft 服务器列表；连接前仍需确认。",null,"添加",this::addServer,"server");
        }
        List<WorldEntry> entries=new ArrayList<>(backend.worlds());
        entries=entries.stream().filter(w->worldFilter==0||(worldFilter==1&&w.id().startsWith("local:"))||(worldFilter==2&&w.id().startsWith("server:"))||(worldFilter==3&&backend.favorite(w.id())))
            .filter(w->matches(w.name()+w.subtitle(),query)).toList();
        String loadError=backend.worldsLoadError();
        float listTop = BROWSE_TOP;
        if(backend.worldsLoading() && worldFilter!=2) {
            c.text("正在同步本机存档…",left,listTop+3,13,MUTED);
            listTop += 32;
        }
        else if(!loadError.isBlank() && worldFilter!=2){
            if(textButton("world.error","存档读取失败 · 查看原因",left,listTop,240,44))modal=new Modal("存档读取失败","可重试刷新，或在原版存档页面检查。",loadError+"\n\n目录："+backend.worldsDirectory(),"知道了",()->{},"info");
            listTop += 52;
        }
        if(entries.isEmpty()){
            boolean loading=backend.worldsLoading() && worldFilter!=2;
            browserEmpty(loading?"正在读取存档":!loadError.isBlank()&&worldFilter!=2?"存档读取失败":"没有找到世界",loading?"首次读取大型存档列表可能需要片刻。":"查看存档位置，或尝试其他关键词和分类。");return;
        }
        if(worldFilter==2){serverList(entries);return;}
        Grid closed = Grid.worlds(CONTENT_LEFT, 3), expanded = Grid.worlds(OPEN_CONTENT_LEFT, 2);
        float cardWidth = sidebar.between(closed.cardWidth, expanded.cardWidth);
        float contentH = gridHeight(closed.extent(entries.size()), expanded.extent(entries.size()), BROWSE_BOTTOM - listTop);
        scrollArea(left,listTop,BROWSE_BOTTOM,contentH);
        c.save();c.clip(left,listTop,CONTENT_RIGHT-left,BROWSE_BOTTOM-listTop);
        boolean input = allowInput;
        for(int i=0;i<entries.size();i++){
            WorldEntry w=entries.get(i);
            float x=sidebar.between(closed.x(i), expanded.x(i)), y=listTop+sidebar.between(closed.y(i), expanded.y(i))-scroll;
            if(y>BROWSE_BOTTOM||y+176<listTop)continue;
            float opacity = gridCardOpacity(i, closed, expanded);
            if (opacity == 0) continue;
            c.alpha(opacity);
            allowInput = input && opacity >= .5f;
            boolean clicked=hitClipped("world.open."+w.id(),x,y,cardWidth,176,listTop,BROWSE_BOTTOM);
            card(x,y,cardWidth,176,false,animate("world.card."+w.id(),hover(x,y,cardWidth,176)?1:0));
            imageOrPlaceholder(backend.worldImage(w.id()),x+16,y+17,64,64,"world",false);
            c.text(fitText(w.name(),20,cardWidth-112),x+96,y+24,20,INK);c.text(w.kind(),x+96,y+56,13,MUTED);
            MenuBackend.ServerDetails server=backend.serverDetails(w.id());
            c.text(fitText(server==null?w.subtitle():server.motd(),13,cardWidth-36),x+18,y+101,13,MUTED);
            if(server!=null)c.text(ellipsize(server.connectionLabel(),9),x+122,y+141,12,server.reachable()?GREEN:MUTED);
            c.text(backend.worldBusy(w.id())?"正在删除…":w.id().equals(activeWorldId)?"回到游戏":"进入世界",x+18,y+140,14,BLUE);Art.icon(c,"arrow",x+89,y+140,17,BLUE);
            if(iconButtonClipped("world.favorite."+w.id(),"heart",x+cardWidth-63,y+120,44,0,backend.favorite(w.id())?BLUE:MUTED,listTop,BROWSE_BOTTOM)){
                backend.toggleFavorite(w.id());clickedFavorite=true;
            }
            if(iconButtonClipped("world.manage."+w.id(),"settings",x+cardWidth-113,y+120,44,0,BLUE,listTop,BROWSE_BOTTOM)){manageWorld(w);clicked=false;}
            if(clicked&&!clickedFavorite&&!backend.worldBusy(w.id()))openWorld(w);clickedFavorite=false;
        }
        allowInput = input;
        c.restore();finishList(left, listTop, BROWSE_BOTTOM, contentH);
    }
    private boolean clickedFavorite=false;

    private void serverList(List<WorldEntry> entries){
        float left=contentLeft(), width=CONTENT_RIGHT-left, textX=left+116;
        float contentH=entries.size()*154;scrollArea(left,BROWSE_TOP,BROWSE_BOTTOM,contentH);
        c.save();c.clip(left,BROWSE_TOP,width,BROWSE_BOTTOM-BROWSE_TOP);
        for(int i=0;i<entries.size();i++){
            WorldEntry world=entries.get(i);float y=BROWSE_TOP+i*154-scroll;if(y+140<BROWSE_TOP||y>BROWSE_BOTTOM)continue;
            var details=backend.serverDetails(world.id());
            boolean selected=hitClipped("world.open."+world.id(),left,y,width,140,BROWSE_TOP,BROWSE_BOTTOM);
            card(left,y,width,140,false,animate("world.card."+world.id(),hover(left,y,width,140)?1:0));
            imageOrPlaceholder(backend.worldImage(world.id()),left+18,y+18,80,80,"world",false);
            c.text(fitText(world.name(),21,866-textX),textX,y+17,21,INK);
            if(details!=null){
                int color=details.state().equals("SUCCESSFUL")?GREEN:details.loading()?MUTED:0xFFE2B598;
                c.text(ellipsize(details.population(),16),884,y+22,13,MUTED);
                c.text(details.connectionLabel(),1078,y+22,13,color);
                serverMotd(details,textX,y+50,CONTENT_RIGHT-textX-28);
                c.text(fitText(details.version(),12,185),804,y+111,12,MUTED);
            }
            c.text(fitText(world.subtitle(),12,784-textX),textX,y+111,12,MUTED);
            c.text(world.id().equals(activeWorldId)?"回到游戏":"进入服务器",1080,y+109,14,BLUE);
            if(iconButtonClipped("world.favorite."+world.id(),"heart",1170,y+91,40,0,backend.favorite(world.id())?BLUE:MUTED,BROWSE_TOP,BROWSE_BOTTOM)){backend.toggleFavorite(world.id());selected=false;}
            if(iconButtonClipped("world.manage."+world.id(),"settings",1008,y+91,40,0,BLUE,BROWSE_TOP,BROWSE_BOTTOM)){manageWorld(world);selected=false;}
            if(selected)openWorld(world);
        }
        c.restore();finishList(left, BROWSE_TOP, BROWSE_BOTTOM, contentH);
    }
    private void serverMotd(MenuBackend.ServerDetails details,float x,float y,float width){
        var spans=details.description().isEmpty()?List.of(new MenuBackend.TextSpan(details.motd(),MUTED,false)):details.description();
        float dx=0;int row=0;c.save();c.clip(x,y,width,44);
        for(var span:spans){
            StringBuilder run=new StringBuilder();
            for(int offset=0;offset<span.text().length()&&row<2;){
                int cp=span.text().codePointAt(offset);offset+=Character.charCount(cp);if(cp=='\r')continue;
                String character=new String(Character.toChars(cp));
                if(cp=='\n'||dx+c.width(run+character,14)>width){
                    if(span.bold())c.textBold(run.toString(),x+dx,y+row*22,14,span.color());else c.text(run.toString(),x+dx,y+row*22,14,span.color());
                    row++;dx=0;run.setLength(0);if(cp=='\n')continue;
                }
                if(row<2)run.append(character);
            }
            if(row<2){if(span.bold())c.textBold(run.toString(),x+dx,y+row*22,14,span.color());else c.text(run.toString(),x+dx,y+row*22,14,span.color());dx+=c.width(run.toString(),14);}
        }
        c.restore();
    }

    private void openWorld(WorldEntry world) {
        if(world.id().equals(backend.currentWorldId())){command("world.open",world.id());return;}
        String body=backend.inWorld()?"确认后会保存并退出当前世界，再进入所选目的地。":"进入所选世界或服务器。";
        var server=backend.serverDetails(world.id());
        if(server!=null)body+="\n\n"+server.motd()+"\n"+server.connectionLabel()+"  ·  "+server.population()+"  ·  "+server.version()
                +(server.players().isEmpty()?"":"\n在线玩家："+String.join("、",server.players()));
        modal=new Modal(world.name(),world.kind()+"  ·  "+world.subtitle(),body,backend.inWorld()?"保存并进入":"进入",()->command("world.open",world.id()),"world");modal.imageId=world.id();
    }
    private void addServer() {
        String error=backend.serverValidationError(serverName,serverAddress);if(!error.isBlank()){notifyUser(error);return;}
        backend.dispatch(new MenuCommand("server.add",serverAddress.trim(),Map.of("name",serverName.trim())));
        backend.refresh();worldFilter=2;modal=null;editField="";notifyUser(backend.status());
    }
    private void manageWorld(WorldEntry world) {
        searchFocused=false;editField="";
        modal=new Modal(world.name(),world.id().startsWith("server:")?world.subtitle():"单人存档 · "+world.id().substring(6),null,"完成",()->{},"manage");
        modal.world=world;
    }
    private void editServer(WorldEntry world) {
        serverName=world.name();serverAddress=world.subtitle();editField="name";
        modal=new Modal("编辑服务器","修改名称或地址；保存不会自动连接。",null,"保存",()->{
            String error=backend.serverValidationError(serverName,serverAddress);if(!error.isBlank()){notifyUser(error);return;}
            backend.dispatch(new MenuCommand("server.edit",world.id(),Map.of("expectedName",world.name(),"expectedAddress",world.subtitle(),"name",serverName.strip(),"address",serverAddress.strip())));
            modal=null;editField="";
        },"server");
    }
    private void confirmDelete(WorldEntry world) {
        boolean server=world.id().startsWith("server:");
        String body=server?"确认从服务器列表中删除此记录？\n地址："+world.subtitle()+"\n\n不会删除服务器上的世界，也不会断开当前连接。"
                :"确认永久删除这个单人存档？\n存档目录："+world.id().substring(6)+"\n\n该存档中的世界和玩家进度将被删除，无法撤销。";
        modal=new Modal(server?"删除服务器？":"永久删除存档？",world.name(),body,server?"确认删除":"永久删除",()->
                backend.dispatch(new MenuCommand(server?"server.delete":"world.delete",world.id(),Map.of("confirmed",true,"expectedName",world.name(),"expectedAddress",world.subtitle()))),"delete");
    }
    private void avatars() {
        if(avatarTab==3||avatarTab==4){workbenchView.draw(avatarTab==4);return;}
        if(avatarTab==0){avatarLibrary();return;}
        c.text("PMX / PMD / VRM",toolbarLeft(),183,13,MUTED);
        AvatarEntry selected=selectedAvatar();
        float left=contentLeft(), portraitWidth=sidebar.between(276,212), center=left+portraitWidth/2;
        float listLeft=left+portraitWidth+24;
        card(left,BROWSE_TOP,portraitWidth,BROWSE_BOTTOM-BROWSE_TOP,false,0);
        avatarPortrait(selected.id(),left+20,BROWSE_TOP+28,portraitWidth-40,258);
        c.textCenter(fitText(selected.name(),23,portraitWidth-24),center,548,23,INK);
        c.textCenter(selected.kind()+(backend.vrAvailable()?" · 使用随身镜查看":" · 当前形象预览"),center,593,13,MUTED);
        boolean mirrorInput=allowInput;allowInput&=backend.commandEnabled("mirror.mode");
        c.save();if(!backend.commandEnabled("mirror.mode"))c.alpha(.45f);
        if(textButton("avatar.mirror",mirror?"关闭随身镜":"打开随身镜",center-62,628,124,44))toggleMirror();
        c.restore();allowInput=mirrorInput;
        switch (avatarTab) {
            case 1 -> avatarAdjustments(listLeft);
            case 2 -> avatarMaterials(listLeft);
        }
    }
    private void avatarLibrary() {
        List<AvatarEntry> avatars = backend.avatars();
        float closedLeft = Math.max(CONTENT_LEFT, DETAIL.x() + 52), left = sidebar.between(closedLeft, OPEN_CONTENT_LEFT);
        float top = HEADER_BOTTOM + 46;
        if (avatars.isEmpty()) {
            selectedAvatar = "";
            c.text("暂无可用形象", left, top, 20, MUTED);
            return;
        }
        AvatarEntry selected = avatars.stream().filter(a -> a.id().equals(selectedAvatar)).findFirst().orElse(avatars.getFirst());
        if (!selected.id().equals(selectedAvatar)) selectAvatar(selected.id());
        float previewWidth = 252, previewX = CONTENT_RIGHT - previewWidth;
        float right = previewX - 34, gridWidth = right - left, track = right + 12;
        Grid closed = Grid.avatars(closedLeft, right), expanded = Grid.avatars(OPEN_CONTENT_LEFT, right);
        float width = sidebar.between(closed.cardWidth, expanded.cardWidth);
        float photoHeight = width * 8 / 15, height = photoHeight + 54;
        float content = gridHeight(closed.extent(avatars.size()) - closed.gap, expanded.extent(avatars.size()) - expanded.gap, BROWSE_BOTTOM - top);
        updateScroll(scrolling, left, top, gridWidth, BROWSE_BOTTOM-top, content, track);
        scroll = scrolling.offset();
        c.save();
        c.clip(left, top, gridWidth, BROWSE_BOTTOM - top);
        boolean input = allowInput;
        for (int i = 0; i < avatars.size(); i++) {
            float x = sidebar.between(closed.x(i), expanded.x(i)), y = top + sidebar.between(closed.y(i), expanded.y(i)) - scroll;
            if (y + height <= top || y >= BROWSE_BOTTOM) continue;
            float opacity = gridCardOpacity(i, closed, expanded);
            if (opacity == 0) continue;
            c.alpha(opacity);
            allowInput = input && opacity >= .5f;
            AvatarEntry entry = avatars.get(i);
            if (hitClipped("avatar.select." + entry.id(), x, y, width, height, top, BROWSE_BOTTOM)) {
                selectAvatar(entry.id());
            }
            drawAvatarCard(entry, entry.id().equals(selected.id()), x, y, width, photoHeight, height, hover(x, Math.max(top,y), width,
                    Math.min(BROWSE_BOTTOM,y+height)-Math.max(top,y)));
        }
        c.restore();
        allowInput = input;
        fadeListEdges(left, top, gridWidth, BROWSE_BOTTOM);
        drawScrollbar(track, top, BROWSE_BOTTOM - top, content);
        avatarPreviewPanel(selected, previewX, HEADER_BOTTOM + 24, previewWidth);
    }

    private int previewBackdropColor() {
        int bar = barColor(), base = glassOpacity();
        // These wells sit on body glass. Match the header's final opacity after source-over blending.
        int opacity = Math.round(255f * ((bar >>> 24) - base) / (255 - base));
        return (opacity << 24) | (bar & 0xFFFFFF);
    }

    private void previewBackdrop(float x, float y, float width, float height, float radius) {
        c.save();
        c.clip(x, y, width, height);
        c.fill(x, y, width, height + radius, radius, previewBackdropColor());
        c.restore();
    }

    private void drawAvatarCard(AvatarEntry entry, boolean selected, float x, float y, float width, float photoHeight, float height, boolean over) {
        previewBackdrop(x, y, width, photoHeight, 13);
        if (!c.image(backend.avatarHeadshot(entry.id()), x+1, y+1, width-2, photoHeight-1, 12, false))
            Art.icon(c,"avatar",x+width/2-17,y+photoHeight/2-17,34,MUTED);
        c.line(x+1,y+photoHeight,x+width-1,y+photoHeight,LINE,1);
        float nameSize = 18, metaSize = 13, lineGap = 7;
        float centerX = x + width / 2, captionCenterY = y + (photoHeight + height) / 2;
        c.textAtCenter(fitText(entry.name(), nameSize, width - 20), centerX,
                captionCenterY - (metaSize + lineGap) / 2, nameSize, INK);
        String author = backend.avatarAuthor(entry.id());
        float typeWidth = c.width(entry.kind(), metaSize);
        String credit = author.isBlank() ? "" : fitText(author, metaSize, width - typeWidth - 40);
        String metadata = credit.isEmpty() ? entry.kind() : credit + "  ·  " + entry.kind();
        c.textAtCenter(metadata, centerX, captionCenterY + (nameSize + lineGap) / 2, metaSize, MUTED);
        c.stroke(x+1,y+1,width-2,height-2,12,selected?BLUE:over?0xA3B6CEEB:LINE,selected?2:1);
    }

    private void avatarPreviewPanel(AvatarEntry entry, float x, float top, float width) {
        float center = x + width/2, actions = BROWSE_BOTTOM - 112;
        previewBackdrop(x, top, width, actions-top, 16);
        c.stroke(x+.5f,top+.5f,width-1,BROWSE_BOTTOM-top-1,16,LINE,1);
        var image = backend.avatarPreview(entry.id());
        float viewTop = top+8, viewHeight = actions-38-viewTop;
        if (image != null) {
            float scale = Math.min((width-12)/image.width(),viewHeight/image.height());
            float w = image.width()*scale, h = image.height()*scale;
            c.preview(image,center-w/2,viewTop+(viewHeight-h)/2,w,h);
            orbitAvatar(x, top, width, actions-top);
        } else {
            float mid = viewTop + viewHeight/2;
            Art.icon(c,"avatar",center-17,mid-35,34,MUTED);
            c.textCenter(backend.avatarPreviewStatus(),center,mid+10,14,MUTED);
        }
        String name = fitText(entry.name(),22,width-24);
        float nameY = actions-34;
        c.textCenter(name,center-.9f,nameY,22,0xD8000000);
        c.textCenter(name,center+.9f,nameY,22,0xD8000000);
        c.textCenter(name,center,nameY-.9f,22,0xD8000000);
        c.textCenter(name,center,nameY+.9f,22,0xD8000000);
        c.textCenter(name,center,nameY,22,WHITE);
        c.line(x+1,actions,x+width-1,actions,LINE,1);
        float bx = x+12, by = actions+8, bw = width-24, bh = 44;
        boolean equipped = entry.id().equals(equippedAvatar);
        if (!equipped && hit("avatar.equip",bx,by,bw,bh)) backend.dispatch(new MenuCommand("avatar.select",entry.id()));
        int dark = previewBackdropColor();
        c.fill(bx,by,bw,bh,8,equipped ? dark : hover(bx,by,bw,bh) ? 0xFFC2DAFB : BLUE);
        c.textAtCenter(equipped ? "已使用" : "使用角色", center, by + bh / 2, 17, equipped ? INK : ON_ACCENT);
        float detailsY = by + bh + 8;
        c.fill(bx, detailsY, bw, bh, 8, dark);
        c.textAtCenter("详细信息", center, detailsY + bh / 2, 17, MUTED);
    }

    private void orbitAvatar(float x, float y, float w, float h) {
        String id = "avatar.orbit";
        boolean over = hover(x,y,w,h);
        boolean activated = hit(id,x,y,w,h);
        if (in.pressed && over) {
            dragId = id;
            orbitPointerX = in.x+bodyOffset;
            scrolling.captureControl();
        }
        if (allowInput && dragId.equals(id)) {
            float pointer = in.x+bodyOffset;
            // A lost VR ray is outside the logical canvas. Resume from the next valid sample.
            boolean valid = pointer >= 0 && pointer <= Canvas.WIDTH;
            if (valid && Float.isFinite(orbitPointerX)) avatarYaw += (pointer-orbitPointerX)*.8f;
            orbitPointerX = valid ? pointer : Float.NaN;
        } else if (activated && keyActivation.equals(id)) avatarYaw += 30;
        else if (allowInput && !reducedMotion && !over) avatarYaw += dt * 12;
        avatarYaw %= 360;
    }
    private void avatarAdjustments(float left) {
        List<Setting> rows=backend.settings().stream().filter(s->s.id().startsWith("model.")).toList();
        float content=rows.size()*86;scrollArea(left,BROWSE_TOP,BROWSE_BOTTOM,content);c.save();c.clip(left,BROWSE_TOP,CONTENT_RIGHT-left,BROWSE_BOTTOM-BROWSE_TOP);
        for(int i=0;i<rows.size();i++){float y=BROWSE_TOP+i*86-scroll;if(y+78<BROWSE_TOP||y>BROWSE_BOTTOM)continue;settingRow(rows.get(i),rows.get(i).description(),left,y,CONTENT_RIGHT-left,78,1);}
        c.restore();finishList(left, BROWSE_TOP, BROWSE_BOTTOM, content);
    }
    private void avatarMaterials(float left) {
        var materials=backend.materials();float content=materials.size()*86;scrollArea(left,BROWSE_TOP,BROWSE_BOTTOM,content);
        if(materials.isEmpty()){c.text("先使用并加载所选模型",left+20,BROWSE_TOP+32,19,MUTED);return;}
        c.save();c.clip(left,BROWSE_TOP,CONTENT_RIGHT-left,BROWSE_BOTTOM-BROWSE_TOP);
        for(int i=0;i<materials.size();i++){
            var mat=materials.get(i);float y=BROWSE_TOP+i*86-scroll;if(y+78<BROWSE_TOP||y>BROWSE_BOTTOM)continue;
            card(left,y,CONTENT_RIGHT-left,78,false,0);c.text(fitText(mat.name(),18,CONTENT_RIGHT-left-132),left+20,y+15,18,INK);c.text("当前模型材质",left+20,y+46,13,MUTED);
            boolean previous=allowInput;allowInput&=y>=BROWSE_TOP&&y+78<=BROWSE_BOTTOM;
            if(toggle("material."+mat.id(),mat.selected(),1143,y+24))backend.dispatch(new MenuCommand("avatar.material",selectedAvatar,Map.of("material",mat.id(),"visible",!mat.selected())));
            allowInput=previous;
        }c.restore();finishList(left, BROWSE_TOP, BROWSE_BOTTOM, content);
    }
    private void motions() {
        float left=contentLeft(), top=HEADER_BOTTOM+sidebar.between(SidebarHandle.SIZE+20,24);
        if(motionTab==2){stageWorkbench(left,top);return;}
        var entries=motionTab==0?backend.actions():backend.morphs();
        int columns=3;
        float cardWidth=(CONTENT_RIGHT-left-2*24)/columns;
        float content=(float)Math.ceil((double)entries.size()/columns)*148;
        scrollArea(left,top,624,content);c.save();c.clip(left,top,CONTENT_RIGHT-left,624-top);
        for(int i=0;i<entries.size();i++){
            var entry=entries.get(i);float x=left+i%columns*(cardWidth+24),y=top+i/columns*148-scroll;if(y+130<top||y>624)continue;
            if(hitClipped("motion.play."+entry.id(),x,y,cardWidth,130,top,624))command(motionTab==0?"motion.play":"morph.apply",entry.id());
            card(x,y,cardWidth,130,entry.selected(),animate("motion.hover."+i,hover(x,y,cardWidth,130)?1:0));
            Art.icon(c,motionTab==0?"play":"avatar",x+18,y+18,24,BLUE);c.text(fitText(entry.name(),20,cardWidth-36),x+18,y+56,20,INK);
            c.text(fitText(entry.description(),12,cardWidth-36),x+18,y+96,12,MUTED);
        }c.restore();finishList(left, top, 624, content);
        if(entries.isEmpty())browserEmpty("暂无可用资源","选择模型并将资源加入对应目录。");
        if(button("motion.stop",motionTab==0?"停止动作":"重置表情","stop",1004,640,220,44,CONTROL,INK))command(motionTab==0?"motion.stop":"morph.reset","");
    }
    private void stageWorkbench(float left,float top) {
        var entries=backend.stages();float content=entries.size()*94;scrollArea(left,top,612,content);c.save();c.clip(left,top,CONTENT_RIGHT-left,612-top);
        for(int i=0;i<entries.size();i++){
            var entry=entries.get(i);float y=top+i*94-scroll;if(y+82<top||y>612)continue;
            card(left,y,CONTENT_RIGHT-left,82,entry.selected(),0);
            c.text(fitText(entry.name(),21,970-left),left+20,y+15,21,INK);
            c.text(fitText(entry.description(),13,970-left),left+20,y+49,13,MUTED);
            boolean previous=allowInput;allowInput&=y>=top&&y+82<=612;
            if(button("stage.play."+entry.id(),"播放","play",1018,y+17,186,48,BLUE,ON_ACCENT))command("stage.play",entry.id());allowInput=previous;
        }c.restore();finishList(left, top, 612, content);
        if(entries.isEmpty())browserEmpty("暂无舞台包","在舞台管理中添加动作与音乐。");
        if(button("stage.configure","舞台与联机管理","settings",left,638,250,48,CONTROL,INK))command("stage.configure","");
        if(button("stage.stop","停止演出","stop",1014,638,210,48,CONTROL,INK))command("stage.stop","");
    }
    private void account() {
        pageHeading("账户","当前 Minecraft 会话。");
        card(216,244,1008,181,false,0);imageOrPlaceholder(backend.accountFace(),240,269,128,128,"account",true);
        c.text(backend.accountName(),398,279,30,INK);c.text(backend.accountKindDescription(),399,327,16,MUTED);
        c.text("身份来自游戏会话；登录由启动器管理。",399,363,14,MUTED);
        c.text("当前状态",216,465,18,INK);
        statusCard("Minecraft",ellipsize(backend.currentWorld(),19),"当前世界",216,506,"world",0);
        statusCard("MMD Skin",ellipsize(equippedName(),19),"当前形象",560,506,"avatar",0);
        statusCard("Vivecraft","VR 空间菜单","右手摇杆向前打开",904,506,"headset",0);
    }
    private void statusCard(String title,String status,String desc,float x,float y,String icon,int ignored) {
        card(x,y,320,170,false,0);Art.icon(c,icon,x+22,y+23,24,MUTED);c.text(title,x+62,y+24,21,INK);
        c.text(status,x+22,y+86,17,INK);c.text(desc,x+22,y+126,14,MUTED);
    }
    private void settings() {
        SettingsTree tree = settingsTree;
        var location = settingsNavigation.current();
        var path = location.path();
        var topic = tree.node(path.subList(0, Math.min(2, path.size())));
        float left = contentLeft(), titleX = toolbarLeft(), searchX = CONTENT_RIGHT - 268;
        boolean searching = !query.isBlank();
        if (searching && !lastSettingsQuery.equals(query)) {
            settingsMatches = tree.search(query);
            lastSettingsQuery = query;
        }
        String context = searching ? "全部设置 · " + settingsMatches.size() + " 项结果" : path.isEmpty() ? "" : path.getFirst();
        if (!searching && topic.children().stream().filter(group -> location.expandedGroups().contains(group.title()))
                .flatMap(group -> group.settings().stream()).anyMatch(s ->
                        s.id().startsWith("model.") || s.id().startsWith("items.") || s.id().startsWith("calibration."))) {
            context += "  /  " + selectedAvatar().name();
        }
        c.textOnBaseline(fitText(context, 13, searchX - titleX - 16), titleX, 180, 13, MUTED, false);
        String title = searching ? "搜索结果" : topic.title();
        c.textOnBaseline(fitText(title, 23, searchX - titleX - 16), titleX, 207, 23, INK, true);
        String drawnQuery = query;
        searchBox(searchX, 166, CONTENT_RIGHT - searchX, "搜索全部设置");
        if (!drawnQuery.equals(query)) return;
        if (searching) settingsResults(tree, settingsMatches, left);
        else if (topic.children().isEmpty()) browserEmpty("暂无可用设置", "");
        else settingsGroups(topic, location.expandedGroups(), left);
        captureSettings();
    }

    private static float groupOffset(SettingsTree.Node topic, List<String> expanded, SettingsTree.Node before) {
        float offset = 0;
        for (var group : topic.children()) {
            if (group == before) break;
            offset += GROUP_HEADER + GROUP_GAP;
            if (expanded.contains(group.title())) offset += group.settings().size() * SETTINGS_ROW;
        }
        return offset;
    }

    private void settingsGroups(SettingsTree.Node topic, List<String> expanded, float left) {
        var layout = measureGroups(topic, expanded, scroll, false);
        float width = CONTENT_RIGHT - left, height = layout.height - GROUP_GAP;
        if (layout.changed) scrolling.reflow(layout.offset, height - (SETTINGS_BOTTOM - SETTINGS_TOP));
        scrollArea(left, SETTINGS_TOP, SETTINGS_BOTTOM, height);
        c.save();
        try {
            c.clip(left, SETTINGS_TOP, width, SETTINGS_BOTTOM - SETTINGS_TOP);
            float y = SETTINGS_TOP - scroll;
            for (var group : topic.children()) {
                boolean open = expanded.contains(group.title());
                float progress = foldAmount(group, open);
                float rowsY = y + GROUP_HEADER;
                float end = rowsY + progress * group.settings().size() * SETTINGS_ROW;
                // Keep the open heading reachable while scrolling even the longest native option lists.
                float headerY = Math.min(Math.max(y, SETTINGS_TOP), end - GROUP_HEADER);
                if (end > SETTINGS_TOP && y < SETTINGS_BOTTOM) {
                    String id = "settings.group." + String.join("/", group.path());
                    boolean reset = progress > 0 && group.settings().stream().anyMatch(s -> backend.canReset(s.id()));
                    float headerWidth = width - (reset && open ? 112 : 0);
                    if (hitClipped(id, left, headerY, headerWidth, GROUP_HEADER, SETTINGS_TOP, SETTINGS_BOTTOM)) {
                        boolean keyboard = keyActivation.equals(id);
                        float offset = open && reducedMotion ? scroll + y - headerY : scroll;
                        afterBody = () -> {
                            toggleFold(group, !open);
                            settingsNavigation.toggleGroup(group, offset, keyboard ? id : "");
                            applySettingsLocation();
                        };
                    }
                    float hover = animate(id, hover(left, headerY, headerWidth, GROUP_HEADER) ? 1 : 0);
                    c.fill(left, headerY, headerWidth, GROUP_HEADER, 9, alpha(0x1EDAE6F8, hover));
                    Art.disclosure(c, left + 5, headerY + 14, 20, progress, mix(MUTED, BLUE, progress));
                    c.textOnBaseline(fitText(group.title(), 20, headerWidth - 48), left + 38, headerY + 31, 20, INK, open);
                    if (reset) {
                        if (open && hitClipped("settings.reset." + String.join("/", group.path()), CONTENT_RIGHT - 112, headerY, 112, GROUP_HEADER, SETTINGS_TOP, SETTINGS_BOTTOM)) {
                            confirmGroupReset(group);
                        }
                        c.textAtCenter("恢复本组", CONTENT_RIGHT - 54, headerY + GROUP_HEADER / 2, 14,
                                alpha(hover(CONTENT_RIGHT - 112, headerY, 112, GROUP_HEADER) ? INK : MUTED, progress));
                    }
                    if (progress > 0) drawGroupRows(group, left, width, rowsY, headerY + GROUP_HEADER, end, progress, open);
                    if (headerY < SETTINGS_TOP) {
                        c.save();
                        c.clip(left, headerY, width, GROUP_HEADER);
                        c.fadeScrollEdges(left, SETTINGS_TOP, width, SETTINGS_BOTTOM, SETTINGS_TOP - headerY, 0);
                        c.restore();
                    }
                }
                y = end + GROUP_GAP;
            }
            c.fadeScrollEdges(left, SETTINGS_TOP, width, SETTINGS_BOTTOM, 0, scrolling.maximum() - scroll);
        } finally {
            c.restore();
        }
        drawScrollbar(1237, SETTINGS_TOP, SETTINGS_BOTTOM - SETTINGS_TOP, height);
    }

    private DisclosureMotion.Flow measureGroups(SettingsTree.Node topic, List<String> expanded, float offset, boolean bookmark) {
        var flow = new DisclosureMotion.Flow(offset);
        for (var group : topic.children()) {
            // Anchor the sticky header at its original list position while the rows below change height.
            measureFold(flow, group, expanded.contains(group.title()), group.rows().size() * SETTINGS_ROW, bookmark);
            flow.fixed(GROUP_HEADER + GROUP_GAP);
        }
        return flow;
    }

    private void drawGroupRows(SettingsTree.Node group, float left, float width, float y, float visibleTop,
                               float end, float opacity, boolean open) {
        var rows = group.rows();
        float bottom = Math.min(SETTINGS_BOTTOM, end);
        if (visibleTop >= bottom) return;
        boolean input = allowInput;
        allowInput &= open;
        bodyHitTop = visibleTop;
        bodyHitBottom = bottom;
        c.save();
        try {
            c.clip(left, visibleTop, width, bottom - visibleTop);
            c.alpha(opacity);
            c.fill(left, y, width, end - y, 14, barColor());
            for (int i = 0; i < rows.size(); i++) {
                float rowY = y + i * SETTINGS_ROW;
                if (rowY + SETTINGS_ROW <= visibleTop) continue;
                if (rowY >= bottom) break;
                var row = rows.get(i);
                if (row.dividerBefore()) c.fill(left, rowY - .5f, width, 1, 0, LINE);
                settingRow(row.setting(), row.help(), left, rowY, width, SETTINGS_ROW, opacity);
                if (row.setting().id().equals(highlightedSetting)) c.fill(left + 2, rowY + 12, 3, SETTINGS_ROW - 24, 1.5f, BLUE);
            }
            c.alpha(1);
            c.fadeScrollEdges(left, visibleTop, width, SETTINGS_BOTTOM, visibleTop - y, 0);
        } finally {
            allowInput = input;
            bodyHitTop = HEADER_BOTTOM;
            bodyHitBottom = DOCK_TOP;
            c.restore();
        }
    }

    private void confirmGroupReset(SettingsTree.Node group) {
        List<String> ids = group.settings().stream().filter(s -> backend.canReset(s.id())).map(Setting::id).toList();
        String model = backend.modelContext();
        modal = new Modal("恢复本组默认值？", String.join(" / ", group.path()), "将恢复本组 " + ids.size() + " 项可编辑设置。",
                "恢复本组", () -> {
                    if (!Objects.equals(model, backend.modelContext())) { notifyUser("当前模型已变化，请重新确认恢复范围"); return; }
                    backend.resetSettings(ids);
                }, "info");
    }

    private SettingsTree settingsTree() {
        List<Setting> source = backend.settings();
        if (settingsTree == null || source != settingsSource && !source.equals(settingsSource)) {
            var previous = settingsNavigation.current().path();
            if (settingsTree != null && page.equals("settings")) captureSettings();
            folds.clear();
            revealingProvider = null;
            settingsSource = source;
            settingsTree = SettingsTree.forMenu(source);
            lastSettingsQuery = "";
            settingsMatches = List.of();
            var path = settingsNavigation.reconcile(settingsTree).path();
            expandedProviders.removeIf(name -> settingsTree.node(List.of(name)).path().isEmpty());
            if (!path.isEmpty() && (previous.isEmpty() || !previous.getFirst().equals(path.getFirst()))) {
                expandSettingsProvider(path);
            }
            restoreSettingsLocation();
        }
        return settingsTree;
    }

    private void captureSettings() {
        var location = settingsNavigation.current();
        float offset = Math.max(0, scroll);
        if (!folds.isEmpty() && settingsTree != null && query.isBlank() && location.path().size() >= 2) {
            var topic = settingsTree.node(location.path().subList(0, 2));
            var bookmark = measureGroups(topic, location.expandedGroups(), offset, true);
            if (bookmark.changed) offset = Math.clamp(bookmark.offset, 0, Math.max(0, bookmark.height - GROUP_GAP - (SETTINGS_BOTTOM - SETTINGS_TOP)));
        }
        settingsNavigation.capture(offset, focusId);
    }

    private void settleLayout() {
        if (settingsTree != null && !folds.isEmpty()) measureProviderScroll(true);
        if (page.equals("settings") && !folds.isEmpty()) {
            captureSettings();
            scroll = settingsNavigation.current().scroll();
            scrolling.restore(scroll);
        }
        folds.clear();
        revealingProvider = null;
        sidebar.set(sidebar.open(), true);
    }

    private void restoreSettingsLocation(){
        folds.keySet().removeIf(node -> node.path().size() == 3);
        applySettingsLocation();
    }
    private void applySettingsLocation(){
        cancelPointer();var location=settingsNavigation.current();query=location.query();
        scroll=location.scroll();scrolling.restore(scroll);focusId=location.focus();
        searchFocused=false;editField="";highlightedSetting="";
    }

    private void openSettings(List<String> path) {
        var node = settingsTree().node(path);
        if (node.path().isEmpty() || node.children().isEmpty()) return;
        captureSettings();
        var topic = node.path().size() == 1 ? node.children().getFirst() : node;
        settingsNavigation.openTopic(topic);
        if (path.size() == 1 || !expandedProviders.contains(topic.path().getFirst())) expandSettingsProvider(topic.path());
        restoreSettingsLocation();
    }

    private void revealSetting(String id) {
        var tree = settingsTree();
        var path = tree.pathFor(id);
        if (path.isEmpty()) return;
        var group = tree.node(path);
        var topic = tree.node(path.subList(0, 2));
        int row = 0;
        while (!group.settings().get(row).id().equals(id)) row++;
        captureSettings();
        var location = settingsNavigation.openResult(path, "setting." + id, 0);
        float offset = groupOffset(topic, location.expandedGroups(), group) + row * SETTINGS_ROW;
        settingsNavigation.capture(offset, location.focus());
        expandSettingsProvider(path);
        restoreSettingsLocation();
        highlightedSetting = id;
    }

    private void settingsBack() {
        captureSettings();
        var location = settingsNavigation.current();
        if (!location.query().isEmpty() || settingsNavigation.returnsToResults()) {
            settingsNavigation.back();
            var path = settingsNavigation.current().path();
            if (!path.isEmpty()) expandSettingsProvider(path);
            restoreSettingsLocation();
        } else {
            openQuick();
        }
    }

    private void settingsResults(SettingsTree tree, List<Setting> results, float left) {
        if (results.isEmpty()) { browserEmpty("没有匹配的设置", "试试功能名称，例如“音量”或“描边”。"); return; }
        float height = results.size() * SEARCH_ROW, width = CONTENT_RIGHT - left;
        scrollArea(left, SETTINGS_TOP, SETTINGS_BOTTOM, height);
        c.save();
        try {
            c.clip(left, SETTINGS_TOP, width, SETTINGS_BOTTOM - SETTINGS_TOP);
            for (int i = 0; i < results.size(); i++) {
                Setting setting = results.get(i);
                float y = SETTINGS_TOP + i * SEARCH_ROW - scroll, h = SEARCH_ROW - 5;
                if (y + h <= SETTINGS_TOP) continue;
                if (y >= SETTINGS_BOTTOM) break;
                String id = "settings.result." + setting.id();
                boolean clicked = hitClipped(id, left, y, width, h, SETTINGS_TOP, SETTINGS_BOTTOM);
                card(left, y, width, h, false, animate(id, hover(left, y, width, h) ? 1 : 0));
                c.textOnBaseline(fitText(setting.title(), 18, width - 194), left + 16, y + 27, 18, INK, false);
                c.textOnBaseline(fitText(String.join(" / ", tree.pathFor(setting.id())), 14, width - 60), left + 16, y + 53, 14, MUTED, false);
                c.text(fitText(backend.display(setting.id()), 14, 118), CONTENT_RIGHT - 166, y + 12, 14, BLUE);
                Art.icon(c, "arrow", CONTENT_RIGHT - 36, y + 24, 20, BLUE);
                if (clicked) { revealSetting(setting.id()); return; }
            }
        } finally {
            c.restore();
        }
        finishList(left, SETTINGS_TOP, SETTINGS_BOTTOM, height);
    }
    String fitText(String text,float size,float width){
        String clean=text.indexOf('§')<0?text:text.replaceAll("§[0-9a-fk-orA-FK-OR]", "");
        if(clean.indexOf('\r')>=0||clean.indexOf('\n')>=0||clean.indexOf('\t')>=0)clean=clean.replaceAll("[\\r\\n\\t]+"," ");
        if(c.width(clean,size)<=width)return clean;
        int low=0, high=clean.codePointCount(0,clean.length());
        while(low<high){
            int mid=(low+high+1)>>>1;
            if(c.width(clean.substring(0,clean.offsetByCodePoints(0,mid))+"…",size)<=width)low=mid;
            else high=mid-1;
        }
        return clean.substring(0,clean.offsetByCodePoints(0,low))+"…";
    }
    private void settingRow(Setting s,String helpText,float x,float y,float w,float h,float opacity) {
        boolean inSettings = page.equals("settings");
        if (!inSettings) card(x,y,w,h,false,0);
        Object value=backend.get(s.id());
        if(value==null)value=s.defaultValue();
        boolean wide=w>=1000,enabled=backend.enabled(s.id());
        float textWidth = w - (inSettings ? sidebar.between(450,324) : wide ? 450 : 324);
        float cy = y + h / 2;
        boolean before=allowInput;allowInput=allowInput&&(inSettings?cy>=bodyHitTop&&cy<bodyHitBottom:y>=BROWSE_TOP&&y+h<=BROWSE_BOTTOM);
        boolean showHelp;
        if (inSettings) {
            String title = fitText(s.title(), 18, textWidth - (helpText.isEmpty() ? 20 : 64));
            c.textOnBaseline(title, x + 18, cy + 6, 18, enabled ? INK : MUTED, false);
            showHelp = false;
            if (!helpText.isEmpty()) {
                float iconX = x + 18 + c.width(title, 18) + 9;
                String id = "setting.info." + s.id();
                showHelp = hit(id, iconX - 10, cy - 22, 40, 44);
                int color = hover(iconX - 10, cy - 22, 40, 44) || focusId.equals(id) ? BLUE : MUTED;
                Art.icon(c, "info", iconX, cy - 10, 20, color);
            }
        } else {
            float titleSize = wide ? 18 : 17, descriptionSize = wide ? 14 : 12;
            c.text(fitText(s.title(),titleSize,textWidth-20),x+18,y+14,titleSize,enabled?INK:MUTED);
            c.text(fitText(enabled?helpText:"当前不可修改 · "+helpText,descriptionSize,textWidth-20),x+18,y+48,descriptionSize,MUTED);
            showHelp = hit("setting.info."+s.id(),x+12,y+6,textWidth,h-12);
        }
        if(showHelp){
            searchFocused=false;
            String context = inSettings ? String.join(" / ", settingsTree.pathFor(s.id())) : s.category() + " · " + s.section();
            String body = inSettings ? helpText : helpText + "\n\n默认值：" + s.defaultValue();
            modal=new Modal(s.title(),context,body,"知道了",()->{},"setting-help");
            if (keyActivation.equals("setting.info." + s.id())) {
                modal.returnFocus = keyActivation;
                focusId = "modal.confirm";
            }
        }
        allowInput&=enabled;
        c.save();if(!enabled)c.alpha(.45f * opacity);
        switch(s.kind()){
            case TOGGLE->{boolean on=(Boolean)value;c.textAtCenter(on?"开启":"关闭",x+w-119,cy,14,MUTED);if(toggle("setting."+s.id(),on,x+w-79,cy-14))backend.set(s.id(),!on);}
            case SLIDER->{boolean distance=s.id().equals("ui.panelDistance");
                double v=distance&&panelDistancePreview!=null?panelDistancePreview:((Number)value).doubleValue();
                float tw=inSettings?sidebar.between(264,176):wide?264:w>750?176:145;
                float tx=x+w-tw-(inSettings?sidebar.between(154,130):wide?154:130);
                localSlider("setting."+s.id(),(float)((v-s.min())/(s.max()-s.min())),tx,cy,tw,a->{
                    double next=((Number)s.normalize(s.min()+a*(s.max()-s.min()))).doubleValue();
                    if(distance&&!keyActivation.equals("setting."+s.id())){
                        // A ray turned away from the plane must not reset the preview to the minimum.
                        if(in.x>=0&&in.y>=0)panelDistancePreview=next;
                    }else backend.set(s.id(),next);
                });
                String display=distance?String.format(Locale.ROOT,"%.2f m",panelDistancePreview!=null?panelDistancePreview:backend.number(s.id())):backend.display(s.id());
                if(wide || inSettings){
                    float valueWidth = inSettings ? sidebar.between(120,100) : 120;
                    if(sliderValue("setting.value."+s.id(),display,x+w-valueWidth-18,cy-24,valueWidth,48))openNumber(s);
                }else{c.save();c.clip(x+w-124,y+19,109,42);c.text(display,x+w-121,y+29,13,INK);c.restore();}}
            case CHOICE->{if(button("setting."+s.id(),ellipsize(backend.display(s.id()),13),"chevron-down",x+w-260,cy-24,242,48,CONTROL,INK))openChoices(s);}
            case ACTION->{if(button("setting."+s.id(),backend.display(s.id()),"arrow",x+w-180,cy-24,162,48,CONTROL,INK)){if(s.id().equals("native.vr_calibration"))navigate("avatars", () -> avatarTab=3);else backend.set(s.id(),value);}}
            case TEXT->{if(button("setting."+s.id(),ellipsize(String.valueOf(value),16),"edit",x+w-260,cy-24,242,48,CONTROL,INK)){
                textValue=String.valueOf(value);editField="setting";modal=new Modal(s.title(),s.description(),null,"保存",()->backend.set(s.id(),textValue),"text");modal.setting=s;
            }}
        }
        c.restore();
        allowInput=before;
    }

    private void openNumber(Setting setting){
        cancelPointer();textValue=java.math.BigDecimal.valueOf(backend.number(setting.id())).stripTrailingZeros().toPlainString();editField="setting";searchFocused=false;
        modal=new Modal(setting.title(),"输入数值 · 范围 "+setting.min()+" 至 "+setting.max()+" · 步长 "+setting.step(),
                null,"应用数值",()->{},"number");modal.setting=setting;
    }

    private void openChoices(Setting s){searchFocused=false;modal=new Modal(s.title(),s.description(),null,"完成",()->{},"choice");modal.setting=s;modal.choicePage=0;}
    private void quickView() {
        glass(220,216,448,506,24);
        imageOrPlaceholder(backend.accountFace(),246,244,29,29,"account",true);c.text(backend.accountName(),295,239,22,INK);c.text(activeWorld,295,272,13,MUTED);
        if(iconButton("quick.expand","grid",602,240,44,CONTROL,INK))navigate(lastPage);
        c.line(244,309,644,309,LINE,1);
        for(int i=0;i<WRIST_PAGES.length;i++){
            MenuPage item=WRIST_PAGES[i];float x=244+i%2*206,y=331+i/2*105;
            if(hit("quick.nav."+item.id,x,y,194,91))navigate(item.id);
            card(x,y,194,91,false,animate("quick.nav."+i,hover(x,y,194,91)?1:0));
            Art.icon(c,item.icon,x+17,y+15,24,BLUE);c.text(item.label,x+17,y+55,18,INK);
        }
        String[] icons={"mirror","reset","volume","account"},names={mirror?"镜子已开":"随身镜","归中","声音","账户"};
        for(int i=0;i<4;i++){
            float x=247+i*104;
            boolean input=allowInput,enabled=i>1||backend.commandEnabled(i==0?"mirror.mode":"vr.recenter");
            allowInput&=enabled;c.save();if(!enabled)c.alpha(.45f);
            if(iconButton("quick.action."+i,icons[i],x+18,551,48,i==0&&mirror?PALE:CONTROL,i==0&&mirror?BLUE:INK)){
                if(i==0)toggleMirror();if(i==1){command("vr.recenter","");notifyUser(backend.status());}
                if(i==2){
                    navigate("settings");
                    var sound=backend.settings().stream().filter(s->s.category().equals("Minecraft")
                            &&(s.id().equals("mc.masterVolume")||s.id().equals("mc.soundCategory.master"))).findFirst();
                    if (sound.isPresent()) revealSetting(sound.get().id());
                    else openSettings(List.of("Minecraft", "声音与辅助"));
                }if(i==3)navigate("account");
            }
            c.textCenter(names[i],x+42,613,13,MUTED);
            c.restore();allowInput=input;
        }
        if(button("quick.resume","回到游戏","play",244,656,400,44,CONTROL,INK)){hidden=true;quick=false;}
        c.fill(412,741,64,4,2,0x75D4DEEF);
        if(!surfaceOnly)c.textCenter("右手菜单",444,767,13,MUTED);
    }
    private void closedView() {
        if(button("closed.open","打开菜单","hand",606,694,228,52,0xBA202733,INK)){quick=true;hidden=false;}
    }

    private void renderModal() {
        dimForOverlay();allowInput=true;
        boolean choice=modal.type.equals("choice"),server=modal.type.equals("server"),number=modal.type.equals("number"),text=modal.type.equals("text")||number;
        boolean settingHelp=modal.type.equals("setting-help");
        boolean deleting=modal.type.equals("delete"),manage=modal.type.equals("manage"),info=settingHelp||modal.type.equals("info")||deleting;
        var infoLines = info ? wrapLines(modal.body, 14, 65) : List.<String>of();
        float height=settingHelp?Math.min(548,224+infoLines.size()*25):choice||info||modal.type.equals("world")||manage?548:server?460:432,top=(900-height)/2;
        c.shadow(434,top,572,height,20,30,10,0x65000000);c.fill(434,top,572,height,20,0xF2222935);c.stroke(434,top,572,height,20,0x42D9E3F2,1);
        c.save();c.clip(465,top+20,472,45);c.text(modal.title,465,top+30,25,INK);c.restore();
        if(iconButton("modal.close","close",945,top+20,44,CONTROL,MUTED)){dismissModal();return;}
        String sub=modal.subtitle==null?"":modal.subtitle;
        c.save();c.clip(465,top+75,510,49);textLines(sub,465,top+78,13,MUTED,65,22);c.restore();
        if(info) {
            modalText(infoLines, top + 134, height - 224);
        } else if(text) {
            inputBox("setting",textValue,"输入值",465,top+160,510);
            if(number){
                c.text("按上方范围输入；应用时会按步长对齐。",465,top+227,14,MUTED);
                if(!modal.error.isEmpty())c.text(fitText(modal.error,14,510),465,top+266,14,0xFFF2B8BD);
            }
        } else if(server) {
            c.textBold("服务器名称",465,top+139,14,INK);inputBox("name",serverName,"例如：朋友的小岛",465,top+170,510);
            c.textBold("服务器地址",465,top+235,14,INK);inputBox("address",serverAddress,"例如：play.example.com:25565",465,top+266,510);
            c.text("保存到 Minecraft 服务器列表；不会自动连接。",465,top+339,12,MUTED);
        } else if(manage) {
            WorldEntry world=modal.world;boolean remote=world.id().startsWith("server:");
            if(remote&&button("world.edit","编辑名称与地址","settings",465,top+147,510,54,CONTROL,INK)){editServer(world);return;}
            float deleteY=top+(remote?225:147);
            if(backend.canDeleteWorld(world.id())) {
                if(button("world.delete","删除"+(remote?"服务器":"单人存档"),null,465,deleteY,510,54,0x24E1A7AA,0xFFF2B8BD)){confirmDelete(world);return;}
                textLines(remote?"只删除本机保存的服务器记录。":"删除前会再次确认存档名称。",465,deleteY+79,14,MUTED,45,26);
            } else textLines(backend.worldBusy(world.id())?"正在删除此存档，请等待完成。":"该存档正在使用或不可删除。\n请先退出存档，再刷新列表。",465,deleteY+14,16,MUTED,40,28);
        } else if(choice) {
            List<String> options=modal.setting.options();int pages=(int)Math.ceil(options.size()/8.0);
            int from=modal.choicePage*8,to=Math.min(from+8,options.size());
            for(int i=from;i<to;i++) {
                String opt=options.get(i);float x=465+((i-from)%2)*260,y=top+142+((i-from)/2)*61;
                if(pill("modal.choice."+i,choiceLabel(opt),x,y,250,49,backend.string(modal.setting.id()).equals(opt)))backend.set(modal.setting.id(),opt);
            }
            if(pages>1){if(iconButton("modal.prev","back",465,top+399,38,PALE,BLUE))modal.choicePage=Math.floorMod(modal.choicePage-1,pages);
                c.text((modal.choicePage+1)+" / "+pages,520,top+409,13,MUTED);if(iconButton("modal.next","arrow",590,top+399,38,PALE,BLUE))modal.choicePage=(modal.choicePage+1)%pages;}
        } else if(modal.type.equals("world")) {
            imageOrPlaceholder(backend.worldImage(modal.imageId),465,top+122,510,127,"world",false);
            modalText(wrapLines(modal.body, 14, 65), top + 269, height - 359);
        } else {
            c.fill(465,top+131,58,58,17,PALE);Art.icon(c,modal.type.equals("calibration")?"hand":modal.type.equals("session")?"account":"info",481,top+147,26,BLUE);
            textLines(modal.body,465,top+214,14,MUTED,45,27);
        }
        float buttonY=top+height-69;
        if(!settingHelp && button("modal.cancel",choice?"关闭":"取消",null,465,buttonY,152,48,CONTROL,INK)){dismissModal();return;}
        if(button("modal.confirm",modal.confirm,null,739,buttonY,236,48,deleting?0xFFE1A7AA:BLUE,ON_ACCENT)) {
            Modal chosen=modal;
            if(number){
                try{
                    double value=Double.parseDouble(textValue.strip());
                    if(!Double.isFinite(value)||value<chosen.setting.min()||value>chosen.setting.max())throw new IllegalArgumentException();
                    backend.set(chosen.setting.id(),chosen.setting.normalize(value));modal=null;editField="";
                }catch(IllegalArgumentException invalid){chosen.error="请输入范围内的有效数字。";}
                return;
            }
            if(!server)dismissModal();
            chosen.action.run();if(modal==null)editField="";
        }
    }
    private void dismissModal() {
        if (!modal.returnFocus.isEmpty()) focusId = modal.returnFocus;
        modal = null;
        editField = "";
    }
    private void helpOverlay() {
        dimForOverlay();allowInput=true;
        c.fill(420,194,600,512,22,0xF2222935);c.stroke(420,194,600,512,22,LINE,1);c.text("操作说明",454,229,27,INK);
        c.text("右手快捷入口与头前详细菜单",455,275,14,MUTED);
        String[][] rows={{"右手摇杆向前","打开右手简略菜单"},{"扳机","点击控件，按住页面可拖动滚动"},{"右手摇杆上下","滚动当前列表"},{"设置中的返回","逐级返回，保留浏览位置"},{"搜索输入框","搜索全部设置，选择结果定位"},{"滑块右侧数值","打开键盘，输入精确数值"}};
        for(int i=0;i<rows.length;i++){float y=326+i*46;c.textBold(rows[i][0],455,y,14,INK);c.text(rows[i][1],664,y,14,MUTED);}
        if(button("help.close","开始探索","arrow",454,635,532,48,BLUE,ON_ACCENT))help=false;
    }
    void searchBox(float x,float y,float w,String placeholder) {
        if(hit("search",x,y,w,48)){searchFocused=true;focusId="";}
        c.fill(x,y,w,48,10,0x22000000);c.stroke(x+.5f,y+.5f,w-1,47,10,searchFocused?BLUE:LINE,1);
        Art.icon(c,"search",x+15,y+14,20,MUTED);
        c.save();c.clip(x+45,y+5,w-86,38);c.text(query.isEmpty()?placeholder:query,x+45,y+15,15,query.isEmpty()?MUTED:INK);c.restore();
        if(searchFocused&&(int)(time*2)%2==0){float tx=x+46+Math.min(w-92,c.width(query,15));c.line(tx,y+15,tx,y+34,INK,1);}
        if(!query.isEmpty()&&iconButton("search.clear","close",x+w-42,y+3,40,0x00FFFFFF,MUTED))changeQuery("");
    }
    private void changeQuery(String value){
        if(page.equals("settings")){
            settingsTree();captureSettings();boolean focused=searchFocused;
            settingsNavigation.search(value);restoreSettingsLocation();searchFocused=focused;
        }else{query=value;resetScroll();}
    }
    private void inputBox(String id,String value,String placeholder,float x,float y,float w) {
        if(hit("input."+id,x,y,w,48))editField=id;
        c.fill(x,y,w,48,8,0x30000000);c.stroke(x,y,w,48,8,editField.equals(id)?BLUE:LINE,1);
        c.save();c.clip(x+14,y+6,w-28,36);c.text(value.isEmpty()?placeholder:value,x+15,y+15,16,value.isEmpty()?MUTED:INK);c.restore();
    }

    boolean hit(String id,float x,float y,float w,float h) {
        if(!allowInput||w<=0||h<=0||pointerConsumed())return false;
        if (!addTarget(id,x,y,w,h)) return false;
        boolean over=hover(x,y,w,h);
        if (in.pressed && over) {
            pressedId = id;
            focusId = "";
            pressedMovingDisclosure = (sidebar.moving() || !folds.isEmpty() || transition.moving())
                    && (id.equals("sidebar.toggle") || id.startsWith("sidebar.provider.") || id.startsWith("settings.group."));
            if (pressedMovingDisclosure) {
                disclosurePressX = in.x + bodyOffset;
                disclosurePressY = in.y;
            }
        }
        boolean click = keyActivation.equals(id);
        if (in.released && pressedId.equals(id)) {
            // A steady trigger press still belongs to its heading if the layout moved underneath it.
            click |= over || pressedMovingDisclosure && Math.abs(in.x + bodyOffset - disclosurePressX) < 8
                    && Math.abs(in.y - disclosurePressY) < 8 && !bodyPointerObscured;
        }
        if(click&&id.startsWith("world.favorite."))clickedFavorite=true;
        return click;
    }
    private boolean hitClipped(String id,float x,float y,float w,float h,float top,float bottom) {
        return hit(id,x,Math.max(top,y),w,Math.max(0,Math.min(bottom,y+h)-Math.max(top,y)));
    }
    private boolean controlHit(String id,float x,float y,float w,float h) {
        float px=Math.max(0,(48-w)/2),py=Math.max(0,(48-h)/2);
        return hit(id,x-px,y-py,w+2*px,h+2*py);
    }
    private boolean addTarget(String id, float x, float y, float w, float h) {
        if (in == bodyPointer) {
            MenuPage owner = DOCK_PAGES[transition.selected().index];
            float viewportLeft = DETAIL.x();
            if (sidebarProgress > 0 && !workbenchPickerVisible(owner)) {
                viewportLeft += sidebarInset(y + h <= HEADER_BOTTOM + SidebarHandle.HIT_SIZE, SidebarHandle.HIT_SIZE);
            }
            float left = Math.max(viewportLeft, x + bodyOffset), top = Math.max(bodyHitTop, y);
            w = Math.min(DETAIL.x() + DETAIL.width(), x + bodyOffset + w) - left;
            h = Math.min(bodyHitBottom, y + h) - top;
            if (w <= 0 || h <= 0) return false;
            x = left;
            y = top;
        }
        targets.add(new HitTarget(id, x, y, w, h));
        return true;
    }
    boolean hover(float x,float y,float w,float h){
        return allowInput && !pointerConsumed() && in.inside(x,y,w,h)
                && (in != bodyPointer || !bodyPointerObscured && in.inside(DETAIL.x()-bodyOffset,bodyHitTop,DETAIL.width(),bodyHitBottom-bodyHitTop));
    }
    boolean button(String id,String label,String icon,float x,float y,float w,float h,int bg,int fg) {
        boolean clicked=controlHit(id,x,y,w,h);float hv=animate(id,hover(x,y,w,h)?1:0),press=in.down&&pressedId.equals(id)?1:0;
        boolean primary=bg==BLUE;c.fill(x,y+press,w,h,9,mix(bg,primary?0xFFC5DDFB:0x28FFFFFF,hv*.65f));
        c.stroke(x+.5f,y+.5f+press,w-1,h-1,9,primary?0x70E9F4FF:highContrast?0x80FFFFFF:0x23FFFFFF,1);
        if(icon==null)c.textCenter(label,x+w/2,y+(h-18)/2,16,fg);
        else {float tw=c.width(label,16),sx=x+(w-tw-31)/2;Art.icon(c,icon,sx,y+(h-20)/2,20,fg);c.text(label,sx+31,y+(h-18)/2,16,fg);}
        return clicked;
    }
    boolean sliderValue(String id, String label, float x, float y, float w, float h) {
        boolean clicked = controlHit(id, x, y, w, h);
        boolean focused = allowInput && focusId.equals(id);
        boolean active = focused || hover(x, y, w, h) || allowInput && in.down && pressedId.equals(id);
        animations.putIfAbsent(id, 0f);
        float highlight = animate(id, active ? 1 : 0);
        if (highlight > .002f) c.fill(x, y, w, h, 8, alpha(0x9409111B, highlight));
        c.textAtCenter(fitText(label, 16, w - 12), x + w / 2, y + h / 2, 16, focused ? BLUE : INK);
        return clicked;
    }

    boolean pill(String id,String label,float x,float y,float w,float h,boolean selected) {
        boolean clicked=controlHit(id,x,y,w,h);float hv=animate(id,hover(x,y,w,h)?1:0);
        c.fill(x,y,w,h,8,selected?0x28A9C9F6:alpha(0x12FFFFFF,hv));
        if(selected)c.stroke(x+.5f,y+.5f,w-1,h-1,8,0x36BDD8FA,1);
        c.save();c.clip(x+7,y,w-14,h);c.textCenter(label,x+w/2,y+(h-18)/2,16,selected?INK:MUTED);c.restore();return clicked;
    }
    private boolean textButton(String id,String text,float x,float y,float w,float h) {
        boolean clicked=controlHit(id,x,y,w,h);c.text(text,x,y+(h-17)/2,15,hover(x,y,w,h)?INK:BLUE);return clicked;
    }
    private boolean iconButton(String id,String icon,float x,float y,float size,int bg,int fg) {
        boolean clicked=controlHit(id,x,y,size,size);drawIconButton(id,icon,x,y,size,bg,fg,hover(x,y,size,size));return clicked;
    }
    private boolean iconButtonClipped(String id,String icon,float x,float y,float size,int bg,int fg,float top,float bottom) {
        float pad=Math.max(0,(48-size)/2);
        boolean clicked=hitClipped(id,x-pad,y-pad,size+pad*2,size+pad*2,top,bottom);drawIconButton(id,icon,x,y,size,bg,fg,hover(x,y,size,size)&&in.y>=top&&in.y<bottom);return clicked;
    }
    private void drawIconButton(String id,String icon,float x,float y,float size,int bg,int fg,boolean over) {
        float hv=animate(id,over?1:0);c.fill(x,y,size,size,10,mix(bg,bg==BLUE?0xFFC5DDFB:0x25FFFFFF,hv*.7f));
        if((bg>>>24)>0)c.stroke(x+.5f,y+.5f,size-1,size-1,10,0x20FFFFFF,1);
        Art.icon(c,icon,x+(size-22)/2,y+(size-22)/2,22,fg);
    }
    private boolean toggle(String id,boolean on,float x,float y) {
        boolean clicked=hit(id,x-8,y-10,68,48);float state=animate(id+".state",on?1:0);
        c.fill(x,y,52,28,14,mix(0x30434C5F,BLUE,state));c.stroke(x+.5f,y+.5f,51,27,14,on?0x50FFFFFF:0x85B3C0D4,1);
        c.circle(x+14+24*state,y+14,9,mix(INK,ON_ACCENT,state));return clicked;
    }
    void localSlider(String id,float value,float x,float y,float width,Consumer<Float> changed) {
        float radius = 10, travel = width - 2 * radius;
        boolean clicked=hit(id,x-10,y-24,width+20,48);
        if(allowInput&&in.pressed&&hover(x-10,y-24,width+20,48)){dragId=id;scrolling.captureControl();}
        if(allowInput&&((dragId.equals(id)&&(in.down||in.released))||clicked)
                &&(keyActivation.equals(id)||Float.isFinite(in.x)&&Float.isFinite(in.y)&&in.x>=0&&in.y>=0)){
            float v=keyActivation.equals(id)?Math.min(1,value+.1f):Math.clamp((in.x-x-radius)/travel,0,1);
            changed.accept(v);value=v;
        }
        float thumbX = x + radius + Math.clamp(value, 0, 1) * travel;
        int accent = dragId.equals(id) ? 0xFFC4DFFF : BLUE;
        c.fill(x, y-radius, width, radius*2, radius, 0xFF263344);
        c.fill(x, y-radius, thumbX-x+radius, radius*2, radius, accent);
        c.stroke(x+.75f, y-radius+.75f, width-1.5f, radius*2-1.5f, radius-.75f, accent, 1.5f);
        c.circle(thumbX, y, radius-2.5f, 0xFFFFFFFF);
    }

    private void imageOrPlaceholder(MenuBackend.ImageData image,float x,float y,float w,float h,String icon,boolean pixelated){
        if(!c.image(image,x,y,w,h,Math.min(12,Math.min(w,h)*.14f),pixelated))Art.placeholder(c,x,y,w,h,icon);
    }
    void avatarPortrait(String id,float x,float y,float w,float h){
        var image=backend.avatarImage(id);
        if(image!=null){float scale=Math.min(w/image.width(),h/image.height()),iw=image.width()*scale,ih=image.height()*scale;
            if(c.image(image,x+(w-iw)/2,y+(h-ih)/2,iw,ih,0,false))return;}
        Art.placeholder(c,x,y,w,h,"avatar");
    }
    private void label(String text,float x,float y,int bg,int fg){float w=c.width(text,11)+20;c.fill(x,y,w,24,12,bg);c.text(text,x+10,y+5,11,fg);}
    private void emptyState(String title,String body,float x,float y){Art.icon(c,"search",x+100,y-55,34,MUTED);c.text(title,x,y,23,INK);c.text(body,x,y+44,14,MUTED);}
    private void browserEmpty(String title,String body) {
        float center=(contentLeft()+CONTENT_RIGHT)/2;
        Art.icon(c,"search",center-17,365,34,MUTED);
        c.textCenter(title,center,420,23,INK);
        c.textCenter(body,center,460,14,MUTED);
    }
    private void modalText(List<String> lines, float top, float height) {
        float x = 465, width = 510, lineHeight = 25, contentHeight = lines.size() * lineHeight;
        updateScroll(modal.scrolling, x, top, width, height, contentHeight, 987);
        float offset = modal.scrolling.offset();
        Runnable paint = () -> {
            c.save();
            c.clip(x, top, width, height);
            int first = Math.max(0, (int) Math.floor(offset / lineHeight));
            for (int i = first; i < lines.size() && i * lineHeight < offset + height; i++)
                c.text(lines.get(i), x, top + i * lineHeight - offset, 14, MUTED);
            c.fadeScrollEdges(x, top, width, top + height, offset, modal.scrolling.maximum() - offset);
            c.restore();
        };
        if (modal.scrolling.maximum() > 0) {
            c.dialogImage.capture(0, x, top, width, height, paint);
            c.dialogImage.draw(0, x, top, width, height, 1);
        } else paint.run();
        drawScrollbar(modal.scrolling, 987, top, height, contentHeight);
    }

    private void resetScroll(){scroll=0;scrolling.reset();}
    private boolean pointerConsumed(){return scrolling.consumesPointer() || settingsSidebarScroll.consumesPointer()
            || modal!=null && modal.scrolling.consumesPointer();}
    private void scrollArea(float left,float top,float bottom,float contentHeight){
        updateScroll(scrolling,left,top,1224-left,bottom-top,contentHeight,1237);
        scroll=scrolling.offset();
    }
    private void fadeListEdges(float left, float top, float width, float bottom) {
        c.fadeScrollEdges(left, top, width, bottom, scroll, scrolling.maximum() - scroll);
    }
    private void finishList(float left, float top, float bottom, float contentHeight) {
        fadeListEdges(left, top, CONTENT_RIGHT - left, bottom);
        drawScrollbar(1237, top, bottom - top, contentHeight);
    }
    private void updateScroll(ScrollGesture gesture,float left,float top,float width,float height,float content,float trackX){
        if(gesture==scrolling)scrollUpdated=true;
        gesture.update(in,left,top,width,height,content,trackX,dt,allowInput,!dragId.isEmpty(),reducedMotion);
        if(gesture.consumesPointer()){pressedId="";focusId="";}
        if(allowInput && Float.isFinite(trackX) && content>height)
            addTarget(gesture==scrolling?"scroll.main":"scroll.modal",trackX-14,top,30,height);
    }
    private void drawScrollbar(float x,float y,float height,float contentH){drawScrollbar(scrolling,x,y,height,contentH);}
    private void drawScrollbar(ScrollGesture gesture,float x,float y,float height,float contentH) {
        if(contentH<=height)return;
        float thumb=gesture.thumbSize(),sy=y+gesture.thumbTop();
        float excess=gesture.offset()<0?-gesture.offset():Math.max(0,gesture.offset()-gesture.maximum());
        if(excess>0){thumb=Math.max(18,thumb-excess*.45f);sy=gesture.offset()<0?y:y+height-thumb;}
        boolean over=in.inside(x-14,y,30,height)||gesture.consumesPointer();
        c.fill(x-10,y,24,height,12,over?0x0EFFFFFF:0x00FFFFFF);
        c.fill(x-(over?1:0),sy,over?5:3,thumb,2.5f,over?0xDBBCD4F5:0x809FACC2);
    }
    private void roundedClip(float x,float y,float w,float h,float r){c.clip(x,y,w,h); }
    private float animate(String id,float target){float before=animations.getOrDefault(id,target),result=reducedMotion?target:before+(target-before)*Math.min(1,dt*14);animations.put(id,result);return result;}
    private static MenuPage pageForId(String id) {
        for (MenuPage item : DOCK_PAGES) if (item.id.equals(id)) return item;
        return MenuPage.HOME;
    }
    private void navigate(String next) { navigate(next, null); }
    private void navigate(String next, Runnable onArrival) {
        if (in == bodyPointer) {
            // Finish the outgoing picture with its own query, scroll, subpage and preview.
            afterBody = () -> navigate(next, onArrival);
            allowInput = false;
            return;
        }
        MenuPage destination = pageForId(next);
        if (!quick && !hidden && page.equals(destination.id)) {
            if (onArrival != null) onArrival.run();
            return;
        }
        BodyLocation returning = null;
        if (quick || hidden || reducedMotion) {
            snapToPage(destination);
        } else {
            if (sidebarBody.moving() || resumeSidebarBody) interruptedSidebarBodies.add(pageForId(page));
            departingLocations[transition.selected().index] = new BodyLocation(query, scroll);
            for (var layer : transition.layers()) {
                if (layer.index == destination.ordinal()) returning = departingLocations[layer.index];
            }
            // Re-enter an interrupted page from the exact picture still fading in the dock transition.
            resumeSidebarBody = interruptedSidebarBodies.remove(destination) && returning != null;
            sidebarBody.set(true, true);
            transition.select(destination.ordinal());
        }
        boolean firstSidebar = !pageForId(page).hasSidebar() || quick || hidden;
        if(page.equals("settings"))captureSettings();
        cancelPointer();page=destination.id;lastPage=page;
        quick=false;hidden=false;modal=null;help=false;searchFocused=false;editField="";query="";resetScroll();focusId="";
        targets.removeIf(t -> t.y >= HEADER_BOTTOM && t.y + t.h <= DOCK_TOP
                && !(destination.hasSidebar() && t.id.equals("sidebar.toggle")));
        if(page.equals("settings")){
            if (!sidebarPreferenceSet) { sidebar.set(true, firstSidebar || reducedMotion); sidebarPreferenceSet = true; }
            settingsTree();restoreSettingsLocation();
        }
        else if (returning != null) {
            query = returning.query();
            scroll = returning.scroll();
            scrolling.restore(scroll);
        }
        if (onArrival != null) onArrival.run();
    }
    private void toggleMirror(){command("mirror.mode",backend.mirrorMode().equals("OFF")?"LOW":"OFF");}
    private void command(String type,String target){backend.dispatch(new MenuCommand(type,target));notifyUser(backend.status());}
    private void notifyUser(String message){toast=message;toastTime=3.6f;}
    private AvatarEntry selectedAvatar(){return backend.avatars().stream().filter(a->a.id().equals(selectedAvatar)).findFirst().orElse(new AvatarEntry("","默认形象","","Minecraft",0,false));}
    private void selectAvatar(String id){if(!id.equals(selectedAvatar))avatarYaw=-16;selectedAvatar=id;backend.selectModelContext(id);}
    private String equippedName(){
        if (equippedAvatar == null || equippedAvatar.isBlank()) return "默认形象";
        return backend.avatars().stream().filter(a -> equippedAvatar.equals(a.id())).map(AvatarEntry::name).findFirst().orElse(equippedAvatar);
    }
    private String equippedKind(){return backend.avatars().stream().filter(a->a.id().equals(equippedAvatar)).map(AvatarEntry::kind).findFirst().orElse("Minecraft");}
    private String activeWorldKind(){
        for(WorldEntry w:backend.worlds())if(w.id().equals(activeWorldId))return w.kind();
        return backend.currentWorld();
    }
    private static String formatTime(float seconds){return String.format(Locale.ROOT,"%02d:%02d",(int)seconds/60,(int)seconds%60);}
    private static String formatValue(Setting s,double value){
        if(s.id().equals("pointer.rayWidth"))return String.format(Locale.ROOT,"%.1f mm",value*1000);
        if(s.step()>=1)return String.format(Locale.ROOT,"%.0f",value);
        if(s.step()<.001)return String.format(Locale.ROOT,"%.4f",value);
        return String.format(Locale.ROOT,"%.2f",value);
    }
    private static String choiceLabel(String value){return switch(value){case "NEVER"->"从不隐藏";case "ALL_UI"->"打开 UI 时隐藏";case "MENU_UI"->"打开菜单类 UI 时隐藏";case "FIXED_CLOSE"->"不跟随，超距关闭";case "FIXED_STAY"->"不跟随，不自动关闭";case "FOLLOW_POSITION"->"跟随玩家，保持距离";case "FOLLOW_VIEW"->"跟随玩家和视角";case "ALWAYS"->"始终显示";case "UI_ONLY"->"打开界面时";case "UI_HIT"->"命中界面时";case "OFF"->"关闭";case "TRIGGER"->"扳机键";case "GRIP"->"握持键";case "TRIGGER_OR_GRIP"->"扳机或握持键";default->value;};}
    private static boolean matches(String value,String needle){return value.toLowerCase(Locale.ROOT).contains(needle.toLowerCase(Locale.ROOT).trim());}
    private static String ellipsize(String s,int limit){
        s=s.replaceAll("§[0-9a-fk-orA-FK-OR]", "").replaceAll("[\\r\\n\\t]+", " ");
        return s.codePointCount(0,s.length())>limit?s.substring(0,s.offsetByCodePoints(0,limit-1))+"…":s;
    }
    void textLines(String body,float x,float y,float size,int color,int maxChars,float lineHeight){
        var rows=wrapLines(body,size,maxChars);
        for(int i=0;i<rows.size();i++)c.text(rows.get(i),x,y+i*lineHeight,size,color);
    }
    private List<String> wrapLines(String body,float size,int maxChars){
        if(body==null)return List.of();
        List<String> lines=new ArrayList<>();
        for(String part:body.replaceAll("§[0-9a-fk-orA-FK-OR]", "").split("\n",-1)){
            StringBuilder row=new StringBuilder();
            for(int cp:part.codePoints().toArray()){
                String glyph=new String(Character.toChars(cp));
                if(!row.isEmpty()&&(c.width(row+glyph,size)>510||row.codePointCount(0,row.length())>=maxChars)){
                    lines.add(row.toString());row.setLength(0);
                }
                row.append(glyph);
            }
            lines.add(row.toString());
        }
        return lines;
    }
    private static int alpha(int color,float amount){return ((int)(((color>>>24)&255)*Math.max(0,Math.min(1,amount)))<<24)|(color&0xFFFFFF);}
    private static int mix(int a,int b,float t){t=Math.max(0,Math.min(1,t));int result=0;for(int shift:new int[]{0,8,16,24}){int v=Math.round(((a>>>shift)&255)*(1-t)+((b>>>shift)&255)*t);result|=v<<shift;}return result;}
    public void key(int key,int action,int mods) {
        if(action!=GLFW_PRESS&&action!=GLFW_REPEAT)return;
        if(key==GLFW_KEY_ESCAPE||key==GLFW_KEY_TAB||key==GLFW_KEY_F1)cancelPointer();
        if(key==GLFW_KEY_F1){help=!help;return;}
        if(key==GLFW_KEY_ESCAPE){if(help){help=false;return;}if(modal!=null){dismissModal();return;}if(searchFocused){searchFocused=false;return;}if(hidden){hidden=false;quick=true;}else if(quick){hidden=true;quick=false;}else if(page.equals("settings"))settingsBack();else quick=true;return;}
        if(key==GLFW_KEY_TAB){if(modal!=null)return;hidden=false;quick=!quick;searchFocused=false;focusId="";return;}
        if(key==GLFW_KEY_F&&(mods&GLFW_MOD_CONTROL)!=0){if(modal==null&&!help&&!quick&&!hidden&&(page.equals("worlds")||page.equals("settings")))searchFocused=true;return;}
        if(key==GLFW_KEY_BACKSPACE){if(modal!=null&&(modal.type.equals("text")||modal.type.equals("number"))){textValue=removeLast(textValue);}else if(modal!=null&&modal.type.equals("server")){if(editField.equals("name"))serverName=removeLast(serverName);else serverAddress=removeLast(serverAddress);}else if(modal==null&&!help&&!quick&&!hidden&&searchFocused)changeQuery(removeLast(query));return;}
        if(key==GLFW_KEY_ENTER){if(modal!=null&&modal.type.equals("number")){keyActivation="modal.confirm";return;}if(searchFocused){searchFocused=false;return;}keyActivation=focusId;return;}
        if(!searchFocused&&editField.isEmpty()){
            if(key==GLFW_KEY_RIGHT||key==GLFW_KEY_DOWN)keyboardMove=1;
            if(key==GLFW_KEY_LEFT||key==GLFW_KEY_UP)keyboardMove=-1;
        }
    }
    public void character(int codepoint) {
        if(Character.isISOControl(codepoint))return;String value=new String(Character.toChars(codepoint));
        if(modal!=null&&(modal.type.equals("text")||modal.type.equals("number"))){if(textValue.length()<(modal.type.equals("number")?64:4096))textValue+=value;}
        else if(modal!=null&&modal.type.equals("server")){if(editField.equals("name")&&serverName.length()<128)serverName+=value;else if(editField.equals("address")&&serverAddress.length()<255)serverAddress+=value;}
        else if(modal==null&&!help&&!quick&&!hidden&&searchFocused&&query.length()<64)changeQuery(query+value);
    }
    private static String removeLast(String text){return text.isEmpty()?text:text.substring(0,text.offsetByCodePoints(text.length(),-1));}
    public boolean wantsTextInput(){return !help&&!hidden&&!quick&&(modal==null?searchFocused:!editField.isEmpty());}
    public void openQuick(){cancelPointer();quick=true;hidden=false;modal=null;searchFocused=false;editField="";}
    public void openDetail(){navigate(lastPage);}
    public void back(){key(GLFW_KEY_ESCAPE,GLFW_PRESS,0);}
    public void suspendSurface(){settleLayout();cancelPointer();sidebarHovers.clear();snapToPage(pageForId(page));}
    /** Reverse a host dismissal on the same page and with the same wrist/detail layout. */
    public void resumeSurface(SurfaceSpec shown) { hidden = false; quick = shown.anchor() == SurfaceSpec.Anchor.RIGHT_HAND; }
    public void cancelPointer(){panelDistancePreview=null;pressedId="";dragId="";keyActivation="";scrolling.cancel();settingsSidebarScroll.cancel();if(modal!=null)modal.scrolling.cancel();}
    /** The visible close control can still dismiss a desktop surface while it fades away. */
    public HitTarget dismissTarget() {
        for (HitTarget hit : targets) if (hit.id.equals("hide") || hit.id.equals("quick.resume")) return hit;
        return null;
    }
    public List<HitTarget> hitTargets(){return List.copyOf(targets);}
    public record HitTarget(String id,float x,float y,float w,float h){}
    private static final class Modal {
        String returnFocus = "";
        final String title,subtitle,body,confirm,type;final Runnable action;final ScrollGesture scrolling=new ScrollGesture();int palette,choicePage;Setting setting;String imageId="",error="";WorldEntry world;
        Modal(String title,String subtitle,String body,String confirm,Runnable action,String type){this.title=title;this.subtitle=subtitle;this.body=body;this.confirm=confirm;this.action=action;this.type=type;}
    }
    @Override public void close(){backend.close();}
}
