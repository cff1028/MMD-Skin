package com.shiroha.mmdskin.ui.spatial.lumen.ui;

import com.shiroha.mmdskin.ui.spatial.lumen.model.*;
import com.shiroha.mmdskin.ui.spatial.lumen.input.InputState;
import com.shiroha.mmdskin.ui.spatial.lumen.render.Canvas;
import java.util.*;

final class AvatarWorkbenchView {
    private static final int INK=0xFFF3F5FA,MUTED=0xFFADB5C4,BLUE=0xFFA9C9F6,GREEN=0xFFA3D8BB,CONTROL=0x16FFFFFF,DARK=0xFF17263C;
    private final MenuApp ui;
    private int listPage,pickerPage,transformTab;
    private boolean configured;
    private String picker="",source="current",previousQuery="",previousModel="";
    private static final int PREVIEW_X = 488, PREVIEW_Y = 331;
    private float columnScale = 1;
    private double yaw=-28,pitch=14,zoom=1;
    private float lastX,lastY,panX,panY;
    AvatarWorkbenchView(MenuApp ui){this.ui=ui;}
    private Canvas c(){return ui.c;}
    boolean pickerOpen(){return !picker.isEmpty();}
    private float availableScale(){return (MenuApp.CONTENT_RIGHT-ui.contentLeft())/(MenuApp.CONTENT_RIGHT-MenuApp.CONTENT_LEFT);}
    private static float columnX(float x,float scale){return MenuApp.CONTENT_RIGHT+(x-MenuApp.CONTENT_RIGHT)*scale;}
    private float columnX(float x){return columnX(x,columnScale);}
    private float columnWidth(float width){return width*columnScale;}
    private void command(String op,String target){ui.backend.dispatch(new MenuCommand("workbench."+op,target));}
    private void select(String scope,String id){ui.backend.dispatch(new MenuCommand("workbench.select",id,Map.of("scope",scope)));}
    private void confirm(String title,String explanation,String op,String target){ui.workbenchConfirm(title,explanation,()->ui.backend.dispatch(new MenuCommand("workbench."+op,target,Map.of("confirmed",true))));}
    private boolean button(String id,String label,float x,float y,float w,boolean accent){return ui.button("wb."+id,ui.fitText(label,16,columnWidth(w)-10),null,columnX(x),y,columnWidth(w),44,accent?BLUE:CONTROL,accent?DARK:INK);}
    private boolean pill(String id,String label,float x,float y,float w,boolean on){return ui.pill("wb."+id,ui.fitText(label,16,columnWidth(w)-10),columnX(x),y,columnWidth(w),44,on);}
    private void text(String value,float x,float y,int size,int color){c().text(value,columnX(x),y,size,color);}
    private void clipped(String value,float x,float y,float w,int size,int color){c().save();c().clip(columnX(x),y,columnWidth(w),26);text(value,x,y,size,color);c().restore();}
    private void card(float x,float y,float w,float h){ui.card(columnX(x),y,columnWidth(w),h,false,0);}
    private void pick(String kind){picker=kind;pickerPage=0;ui.query="";ui.searchFocused=false;}
    void draw(boolean items){
        var state=ui.backend.workbench();
        if(state!=null&&state.capture().active()){capture(state.capture());return;}
        if(state!=null&&!previousModel.equals(state.model())){previousModel=state.model();listPage=0;picker="";ui.query="";resetView();}
        boolean input=ui.allowInput;ui.allowInput=input&&picker.isEmpty();
        // Fit the editor columns to the remaining width; type and control heights stay at their native size.
        columnScale=availableScale();
        try {
            c().text(items?"手持物品工作台":"VR 校准工作台",ui.toolbarLeft(),158,26,INK);
            c().text(items?"选择规则，预览握持，再决定保存到哪里。":"调整眼位、身高与触达映射；保持模型骨骼比例。",ui.toolbarLeft(),193,14,MUTED);
            if(button("back","返回形象库",1052,157,172,false))ui.workbenchNavigate(0);
            if(button("model",state==null?"选择模型":"编辑："+state.model(),850,216,374,false))pick("models");
            if(state==null){text("先选择一个 MMD / VRM 模型",500,399,24,INK);text("原版皮肤不使用模型校准和握持参数。",500,444,16,MUTED);}
            else if(items)items(state);else calibration(state);
        } finally {
            columnScale=1;
            ui.allowInput=input;
        }
        if(!picker.isEmpty())picker(state,input);
    }
    private void calibration(WorkbenchState state){
        var data=state.calibration();
        if(button("gestures","手指 / 手势设置",216,216,280,false))ui.workbenchGestures();
        card(216,278,300,332);
        text("01   测量与对齐",236,298,17,BLUE);
        c().save();c().clip(columnX(230),326,columnWidth(270),175);
        float h=columnWidth(160)*(float)data.draftScale();
        ui.avatarPortrait(state.model(),columnX(367)-h/2,493-h,h,h);
        c().line(columnX(244),493,columnX(488),493,0x5089BCEB,1);c().restore();
        text("身高比例 "+String.format(Locale.ROOT,"%.2f ×",data.draftScale()),237,508,15,INK);
        boolean capture=state.inWorld()&&ui.backend.commandEnabled("workbench.capture");
        boolean input=ui.allowInput;ui.allowInput&=capture;
        c().save();if(!capture)c().alpha(.45f);
        if(button("capture",!ui.backend.vrAvailable()?"自动测量仅限 VR 模式":!state.inWorld()?"进入世界后可自动校准":state.equipped()?"开始 T-Pose 校准":"使用此形象并准备校准",236,550,260,capture)){
            if(state.equipped())command("capture","");else ui.backend.dispatch(new MenuCommand("avatar.select",state.model()));
        }
        c().restore();ui.allowInput=input;
        clipped(!ui.backend.vrAvailable()?"可在右侧手动调整并保存参数":state.equipped()?"双臂平伸 → 稳定 → 攻击扳机确认":"请先使用此形象再自动测量",236,526,264,12,MUTED);
        text("02   精细调整",540,287,17,BLUE);
        for(int i=0;i<6;i++){var knob=data.knobs().get(i);knob(knob,540+(i%2)*348,312+(i/2)*98,324);}
        if(button("cal.undo","撤销草稿",540,612,148,false))command("undo-calibration","");
        if(button("cal.manage","管理 / 恢复",704,612,156,false))pick("cal-manage");
        ui.allowInput&=ui.backend.commandEnabled("mirror.mode");c().save();if(!ui.backend.commandEnabled("mirror.mode"))c().alpha(.45f);
        if(button("mirror",ui.backend.mirrorMode().equals("OFF")?"打开随身镜":"关闭随身镜",216,626,300,false))ui.backend.dispatch(new MenuCommand("mirror.mode",ui.backend.mirrorMode().equals("OFF")?"LOW":"OFF"));
        c().restore();ui.allowInput=input;
        text(data.source()+(data.dirty()?"  ·  有未保存调整":"  ·  已与保存值一致"),540,670,13,data.dirty()?BLUE:GREEN);
        if(button("cal.save","保存到此模型",876,612,168,true))command("save-calibration","model");
        if(button("cal.global","另存全局默认",1056,612,168,false))confirm("另存为全局默认","覆盖全局校准；尚未独立校准的模型将继承这组参数。本模型已有的独立配置不受影响。","save-calibration","global");
    }
    private void knob(WorkbenchState.Knob knob,float x,float y,float w){
        float numberWidth=(w<250?88:130)/columnScale;
        clipped(knob.label(),x,y+13,w-numberWidth-4,w<250?12:14,INK);
        String formatted=String.format(Locale.ROOT,knob.step()>=1?"%.0f %s":"%.3f %s",knob.value(),knob.unit());
        if(ui.sliderValue("wb.number."+knob.id(),formatted,columnX(x+w-numberWidth),y,columnWidth(numberWidth),32))ui.workbenchNumber(knob,value->value(knob,value));
        if(button("minus."+knob.id(),"−",x,y+44,44,false))value(knob,knob.value()-knob.step());
        ui.localSlider("wb.slider."+knob.id(),(float)((knob.value()-knob.min())/(knob.max()-knob.min())),columnX(x+61),y+66,columnWidth(w-122),v->value(knob,knob.min()+v*(knob.max()-knob.min())));
        if(button("plus."+knob.id(),"+",x+w-44,y+44,44,false))value(knob,knob.value()+knob.step());
    }
    private void value(WorkbenchState.Knob knob,double value){
        double normalized=Math.clamp(Math.round(value/knob.step())*knob.step(),knob.min(),knob.max());
        ui.backend.dispatch(new MenuCommand("workbench.value",knob.id(),Map.of("value",normalized)));
    }
    private void items(WorkbenchState state){
        var item=state.items();
        text("编辑规则 · "+(item.scope().equals("TAG")?"物品标签":item.scope().equals("ITEM")?"独立物品":"默认兜底"),216,218,12,MUTED);
        clipped(item.name(),216,241,580,14,BLUE);
        boolean inHand = ui.backend.previewItemsInHand();
        card(208,277,254,329);
        card(474,277,inHand?758:326,329);
        if (!inHand) card(812,277,420,329);
        String[] scopes={"DEFAULT","ITEM","TAG"},names={"默认","物品","标签"};
        for(int i=0;i<3;i++)if(pill("scope."+scopes[i],names[i],216+i*81,286,75,item.scope().equals(scopes[i]))){if(scopes[i].equals("TAG")){pick("TAG");}else select(scopes[i],item.sample());listPage=0;ui.query="";}
        ui.searchBox(columnX(218),343,columnWidth(234),item.scope().equals("TAG")?"搜索标签 ID":"名称 / 物品 ID");
        if(!previousQuery.equals(ui.query)){listPage=0;previousQuery=ui.query;}
        if(item.scope().equals("DEFAULT")){
            text("所有物品的兜底规则",229,417,18,INK);
            text("物品规则 → 标签规则 → 默认",229,454,13,BLUE);
            clipped("上级没有配置时，使用此参数。",229,486,225,13,MUTED);
            if(!inHand && button("sample","选择预览物品",228,530,214,false))pick("samples");
        }else{
            var choices=ui.backend.workbenchChoices(item.scope(),ui.query,listPage,configured,3);listPage=choices.page();
            // Compact library pages keep every row fully reachable by a VR pointer.
            for(int i=0;i<Math.min(3,choices.entries().size());i++)choiceRow(choices.entries().get(i),item.target(),218,400+i*49,234);
            if(button("browse","显示全部 · "+choices.total()+" 项",218,552,234,false))pick(item.scope());
        }
        String previewStatus;
        if (inHand) {
            if (button("preview.sample","更换预览物品",488,284,188,false)) pick("samples");
            clipped(item.sampleName(),694,299,270,16,INK);
            if (pill("right","右手预览",976,284,112,!item.left())) command("hand","right");
            if (pill("left","左手预览",1100,284,112,item.left())) command("hand","left");
            previewStatus = state.inWorld() ? "" : "   |   进入世界后可在手中预览";
        } else {
            previewStatus = "   |   " + flatPreview(item);
        }
        int x=inHand?488:824, y=inHand?339:286, col=inHand?365:202, width=inHand?344:188;
        if(pill("transform.0","缩放 / 偏移",x,y,width,transformTab==0))transformTab=0;
        if(pill("transform.1","旋转 / 标签优先级",x+col,y,width,transformTab==1))transformTab=1;
        int controlsY=inHand?393:345, row=inHand?95:117;
        if(transformTab==0){
            for(int i=0;i<4;i++)knob(item.knobs().get(i),x+2+(i%2)*col,controlsY+(i/2)*row,width);
        }else{
            for(int i=4;i<7;i++)knob(item.knobs().get(i),x+2+(i-4)%2*col,controlsY+(i-4)/2*row,width);
            if(item.scope().equals("TAG"))knob(new WorkbenchState.Knob("priority","标签优先级",item.priority(),-1000,1000,1,""),x+2+col,controlsY+row,width);
            else if(!inHand)text("旋转轴位于模型握持点",1030,476,13,MUTED);
        }
        clipped(item.source(),x,inHand?582:575,390,12,MUTED);
        if(button("held.right","取主手物品",216,618,120,false))command("held","right");
        if(button("held.left","取副手物品",346,618,120,false))command("held","left");
        if(button("copy","复制参数…",478,618,134,false))pick("copy-source");
        if(button("item.undo","撤销此项",624,618,118,false))command("undo-item","");
        if(button("item.manage","管理规则",754,618,112,false))pick("item-manage");
        if(button("item.save","保存到此模型",878,618,166,true))command("save-items","model");
        if(button("item.global","另存全局默认",1056,618,168,false))confirm("另存全局物品配置","复制当前工作台的整套物品、标签和默认规则到全局。未设置独立物品配置的模型将继承它。","save-items","global");
        clipped((item.local()?"本模型独立配置":"继承全局默认")+"  ·  "+item.changes()+" 项未保存"+previewStatus,216,673,1005,13,item.changes()>0?BLUE:MUTED);
    }
    private String flatPreview(WorkbenchState.Items item) {
        text("预览 · 换物品",490,291,17,BLUE);
        if(ui.hit("wb.preview.sample",columnX(488),283,columnWidth(136),43))pick("samples");
        if(pill("right","右手",640,282,70,!item.left()))command("hand","right");
        if(pill("left","左手",718,282,70,item.left()))command("hand","left");
        var bounds=previewBounds(0);
        boolean ready=c().preview(ui.backend.workbenchPreview(),bounds.x(),bounds.y(),bounds.width(),bounds.height());
        if(!ready)Art.placeholder(c(),bounds.x(),bounds.y(),bounds.width(),bounds.height(),"hand");
        clipped(item.sampleName(),490,538,290,13,INK);
        if(button("view.front","正面",488,556,86,false)){yaw=0;pitch=0;}
        if(button("view.side","侧面",584,556,86,false)){yaw=90;pitch=0;}
        if(button("view.reset","重置视角",680,556,106,false))resetView();
        String status=ui.backend.workbenchPreviewStatus();
        return ready&&status.isEmpty()?"左键旋转 · 右键平移 · 滚轮缩放":status;
    }

    private void resetView() { yaw=-28; pitch=14; zoom=1; panX=panY=0; }

    private record PreviewBounds(float x,float y,float width,float height) {
        boolean contains(float px,float py){return px>=x && px<x+width && py>=y && py<y+height;}
    }
    private PreviewBounds previewBounds(float pageOffset) {
        float scale=availableScale(), height=WorkbenchCamera.HEIGHT*scale;
        return new PreviewBounds(columnX(PREVIEW_X,scale)+pageOffset, PREVIEW_Y+(WorkbenchCamera.HEIGHT-height)/2,
                WorkbenchCamera.WIDTH*scale,height);
    }

    WorkbenchCamera camera(InputState input, boolean enabled, float pageOffset) {
        if (enabled && picker.isEmpty()) {
            boolean inside = previewBounds(pageOffset).contains(input.x,input.y);
            if (inside && input.pressed && ui.dragId.isEmpty()) {
                ui.dragId="wb.orbit"; lastX=input.x; lastY=input.y;
            }
            if (ui.dragId.equals("wb.orbit") && (input.down || input.released)) {
                yaw += (input.x-lastX)*.55;
                pitch = Math.clamp(pitch+(input.y-lastY)*.4,-80,80);
                lastX=input.x; lastY=input.y;
            }
            if (inside && input.scroll!=0) zoom=Math.clamp(zoom*Math.pow(1.17,input.scroll),.4,8);
        }
        return new WorkbenchCamera((float)yaw,(float)pitch,(float)zoom,panX,panY);
    }

    boolean beginPan(float x, float y, float pageOffset) {
        if (!picker.isEmpty() || !ui.dragId.isEmpty() || !previewBounds(pageOffset).contains(x,y)) return false;
        ui.dragId="wb.pan"; lastX=x; lastY=y;
        return true;
    }

    boolean panTo(float x, float y, boolean release) {
        if (!ui.dragId.equals("wb.pan")) return false;
        float scale=availableScale();
        panX+=(x-lastX)/scale; panY+=(y-lastY)/scale;
        lastX=x; lastY=y;
        if (release) ui.dragId="";
        return true;
    }
    private void choiceRow(WorkbenchState.Choice choice,String current,float x,float y,float w){
        float left=columnX(x), width=columnWidth(w);
        boolean selected=choice.id().equals(current),clicked=ui.hit("wb.entry."+choice.id(),left,y,width,45);
        ui.card(left,y,width,45,selected,ui.hover(left,y,width,45)?1:0);
        itemIcon(choice,columnX(x+5),y+4,columnWidth(36));
        clipped((choice.configured()?"● ":"")+choice.name(),x+49,y+6,w-58,14,selected?BLUE:INK);
        clipped(choice.detail(),x+49,y+27,w-58,10,MUTED);
        if(clicked)choose(choice);
    }
    private void itemIcon(WorkbenchState.Choice choice,float x,float y,float size){
        var image=ui.backend.itemIcon(choice.icon());
        if(image!=null)c().image(image,x,y,size,size,0,true);
        else{c().fill(x,y,size,size,6,0x12FFFFFF);c().textCenter(choice.id().equals("DEFAULT")?"◆":"…",x+size/2,y+(size-18)/2,16,MUTED);}
    }
    private void choiceTile(WorkbenchState.Choice choice,String current,float x,float y){
        boolean selected=choice.id().equals(current),clicked=ui.hit("wb.entry."+choice.id(),x,y,115,88);
        ui.card(x,y,115,88,selected,ui.hover(x,y,115,88)?1:0);
        itemIcon(choice,x+37.5f,y+6,40);
        if(choice.configured())c().circle(x+104,y+11,3,GREEN);
        if(choice.name().startsWith("#"))text("#",x+8,y+8,13,BLUE);
        clipped(choice.name(),x+7,y+49,101,12,selected?BLUE:INK);
        clipped(choice.detail(),x+7,y+69,101,9,MUTED);
        if(clicked)choose(choice);
    }
    private void choose(WorkbenchState.Choice choice){
        var s=ui.backend.workbench();if(picker.equals("samples"))command("sample",choice.id());
            else if(picker.startsWith("copy:"))ui.backend.dispatch(new MenuCommand("workbench.copy",choice.id(),Map.of("source",source)));
            else select(picker.isEmpty()?s.items().scope():picker,choice.id());
        if(!picker.isEmpty()){picker="";ui.searchFocused=false;ui.query="";}
    }
    private void picker(WorkbenchState state,boolean input){
        ui.fillDetailPanel(0xDA121720);c().fill(322,152,796,548,22,0xFF252C38);c().stroke(322,152,796,548,22,0x40CADAF1,1);
        ui.allowInput=input;
        String title=switch(picker){case "models"->"选择编辑模型";case "cal-manage"->"校准草稿与存储管理";case "item-manage"->"规则与配置管理";case "copy-source"->"选择参数来源";case "samples"->"选择预览物品";default->picker.startsWith("copy:")?"复制哪一条规则？":picker.equals("TAG")?"选择物品标签":"选择物品";};
        text(title,350,177,23,INK);
        if(button("picker.close","完成",966,169,124,false)){picker="";ui.query="";ui.searchFocused=false;return;}
        if(picker.equals("cal-manage")||picker.equals("item-manage")){
            boolean cal=picker.equals("cal-manage");
            String[] labels=cal?new String[]{"载入全局参数到草稿","恢复初始参数到草稿","删除本模型校准，恢复继承","删除全局默认校准"}:new String[]{"恢复当前规则的初始参数","删除当前规则，恢复下级继承","删除本模型整套规则，恢复继承","删除全局默认物品配置"};
            if(!cal&&state.items().scope().equals("DEFAULT"))labels[1]="将默认物品规则恢复初始并保存";
            for(int i=0;i<labels.length;i++)if(button("manage."+i,labels[i],350,249+i*82,740,false)){
                picker="";
                if(cal&&i<2)command(i==0?"load-global":"reset-calibration","");
                else if(!cal&&i==0)command("reset-item","");
                else confirm(labels[i],"这会修改已经保存的配置。其余模型的独立配置保留；删除后使用下级或全局参数。",cal?"delete-calibration":i==1?"delete-item":"delete-items",i==3?"global":"model");
            }
            text("模型目录：mmdskin-profiles.json",350,593,13,MUTED);
            text("全局配置：config/mmdskin/model_defaults.json",350,621,13,MUTED);return;
        }
        if(picker.equals("models")||picker.equals("copy-source")){
            boolean models=picker.equals("models");
            var entries=new ArrayList<MenuBackend.Entry>();
            if(!models){entries.add(new MenuBackend.Entry("current","当前工作台草稿","",false));entries.add(new MenuBackend.Entry("global","全局默认配置","",false));}
            ui.backend.avatars().stream().filter(a->!a.kind().equals("原版")).forEach(a->entries.add(new MenuBackend.Entry(a.id(),a.name(),a.kind(),false)));
            int pages=Math.max(1,(entries.size()+4)/5);pickerPage=Math.clamp(pickerPage,0,pages-1);
            for(int i=pickerPage*5;i<Math.min(entries.size(),pickerPage*5+5);i++){var entry=entries.get(i);if(button("source."+entry.id(),entry.name(),350,240+(i%5)*64,740,false)){
                if(models){ui.workbenchSelect(entry.id());picker="";}else{source=entry.id();pick("copy:"+source);}ui.query="";return;
            }}
            pagination(pages);return;
        }
        ui.searchBox(350,235,535,"搜索名称 / ID");
        if(pill("filter","仅已配置",907,235,183,configured)){configured=!configured;pickerPage=0;}
        if(!previousQuery.equals(ui.query)){pickerPage=0;previousQuery=ui.query;}
        var choices=ui.backend.workbenchChoices(picker,ui.query,pickerPage,configured,18);pickerPage=choices.page();
        String selected=state==null?"":picker.equals("samples")?state.items().sample():state.items().target();
        WorkbenchState.Choice hovered=null;
        for(int i=0;i<choices.entries().size();i++){
            var choice=choices.entries().get(i);float x=350+(i%6)*125,y=295+(i/6)*98;
            choiceTile(choice,selected,x,y);
            if(ui.hover(x,y,115,88)||ui.focusId.equals("wb.entry."+choice.id()))hovered=choice;
        }
        if(choices.entries().isEmpty())text("没有匹配结果，试试 ID 或关闭“仅已配置”。",365,384,17,MUTED);
        text(choices.total()+" 个结果",350,622,14,MUTED);pagination(choices.pages());
        if(hovered!=null){
            clipped(hovered.name()+(hovered.configured()?" · 已配置":""),350,658,740,13,BLUE);
            clipped(hovered.id()+(hovered.detail().equals(hovered.id())?"":"  ·  "+hovered.detail()),350,679,740,10,MUTED);
        }else text("指向物品查看完整名称和 ID · 点击选择",350,668,13,MUTED);
    }
    private void pagination(int pages){if(button("prev","上一页",660,610,122,false))pickerPage=Math.floorMod(pickerPage-1,pages);text((pickerPage+1)+" / "+pages,812,625,16,INK);if(button("next","下一页",950,610,140,false))pickerPage=(pickerPage+1)%pages;}
    private void capture(WorkbenchState.Capture capture){
        text("T-Pose · 站姿校准",260,170,32,INK);text("保持站立，双臂向两侧平伸；先松开攻击扳机。",260,219,18,MUTED);
        com.shiroha.mmdskin.ui.spatial.lumen.render.TPoseArt.draw(c(),400,307,640,278,capture.ready()?GREEN:0xFF529FFB);
        text(capture.trigger()?"● 已检测到扳机按下":"等待攻击扳机",936,253,15,capture.trigger()?GREEN:MUTED);
        c().fill(280,594,880,10,5,CONTROL);c().fill(280,594,880*capture.progress(),10,5,capture.ready()?GREEN:BLUE);
        // The capture panel has a full-width status area, unlike ordinary two-column pages.
        StringBuilder row=new StringBuilder();float y=623;
        for(int cp:capture.status().codePoints().toArray()){
            String glyph=new String(Character.toChars(cp));
            if(!row.isEmpty()&&c().width(row+glyph,17)>880){text(row.toString(),280,y,17,INK);row.setLength(0);y+=27;}
            row.append(glyph);
        }
        if(!row.isEmpty())text(row.toString(),280,y,17,INK);
        text("菜单键取消 · "+capture.seconds()+" 秒后超时 · 结果将返回工作台草稿",280,280,15,MUTED);
    }
}
