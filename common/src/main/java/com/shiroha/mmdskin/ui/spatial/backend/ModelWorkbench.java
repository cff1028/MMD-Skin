package com.shiroha.mmdskin.ui.spatial.backend;

import com.shiroha.mmdskin.config.*;
import com.shiroha.mmdskin.compat.vr.*;
import com.shiroha.mmdskin.renderer.integration.player.HandItemPreview;
import com.shiroha.mmdskin.ui.selector.ModelSelectorServices;
import com.shiroha.mmdskin.ui.config.ModelSelectorConfig;
import com.shiroha.mmdskin.ui.spatial.SpatialMenuHost;
import com.shiroha.mmdskin.ui.spatial.SpatialMenuVrBridge;
import com.shiroha.mmdskin.ui.spatial.lumen.model.*;
import net.minecraft.client.Minecraft;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.item.ItemStack;
import java.util.*;
import java.util.function.Consumer;

/** Game adapter for explicit-save workbenches. No state is written by menu flush(). */
final class ModelWorkbench implements AutoCloseable {
    private final Minecraft mc=Minecraft.getInstance();
    private final ModelProfileStore store=ModelConfigManager.profiles();
    private final Consumer<String> status;
    private final LinkedHashMap<String,ModelWorkbenchDraft> drafts=new LinkedHashMap<>();
    private final HeldItemPreview preview=new HeldItemPreview();
    private ModelWorkbenchDraft draft;
    private String active="",sample="minecraft:diamond_sword";
    private boolean left;
    private List<WorkbenchState.Choice> library;
    ModelWorkbench(Consumer<String> status){this.status=status;}
    void context(String model){
        if(draft!=null&&draft.model.equals(model))return;
        active("");draft=null;
        if(!store.available(model))return;
        ModelConfigManager.getConfig(model); // legacy migration precedes the transaction
        draft=drafts.computeIfAbsent(model,n->new ModelWorkbenchDraft(store,n));
    }
    void active(String page){
        if(active.equals(page))return;
        if(draft!=null){draft.preview(false);applyCalibration(store.calibration(draft.model));}
        if(draft!=null&&!page.isEmpty())draft.rebase();
        active=page;
        if(draft!=null){if(page.equals("items") && !SpatialMenuHost.isOpen())draft.preview(true);if(page.equals("calibration"))applyCalibration(draft.calibration());}
    }
    private void applyCalibration(VrCalibrationData data){
        var config=ModelConfigManager.getConfig(draft.model);data.apply(config);
        ModelSelectorServices.modelSettings().preview(draft.model,config);
    }
    void refresh(){library=null;preview.close();}
    void releasePreview(){preview.close();}
    WorkbenchState state(String equipped){
        if(draft==null)return null;
        var v=draft.calibration();
        var calibration=new WorkbenchState.Calibration(List.of(
            knob("c.scale","模型身高比例",v.modelScale(),.5,2,.01,"×"),
            knob("c.arm","手臂触达比例",v.armLengthScale(),.25,4,.01,"×"),
            knob("c.x","眼位 · 左右",v.eyeOffsetX(),-.5,.5,.005,"m"),
            knob("c.y","眼位 · 上下",v.eyeOffsetY(),-.5,.5,.005,"m"),
            knob("c.z","眼位 · 前后",v.eyeOffsetZ(),-.5,.5,.005,"m"),
            knob("c.ik","手臂追踪强度",v.armIkStrength(),0,1,.01,"")),
            store.hasCalibration(draft.model),store.hasDefaultCalibration(),draft.calibrationDirty(),store.calibration(draft.model).modelScale(),v.modelScale(),
            store.hasCalibration(draft.model)?"本模型独立校准":store.hasDefaultCalibration()?"继承全局默认":"使用初始参数");
        String[] names={"缩放","左右偏移 X","上下偏移 Y","前后偏移 Z","俯仰 X","水平 Y","翻滚 Z"};
        var knobs=new ArrayList<WorkbenchState.Knob>();
        for(int i=0;i<7;i++)knobs.add(knob("i."+i,names[i],draft.transform().value(i),i==0?.25:i<4?-1:-180,i==0?2:i<4?1:180,i==0?.01:i<4?.005:1,i==0?"×":i<4?"m":"°"));
        String sampleName = sample.equals("minecraft:air") ? "没有可预览的物品"
                : BuiltInRegistries.ITEM.containsKey(location(sample)) ? name(sample) : "物品不可用 · " + sample;
        var items=new WorkbenchState.Items(draft.scope(),draft.target(),draft.scope().equals("DEFAULT")?"默认物品参数":draft.scope().equals("TAG")?"#"+draft.target():name(draft.target()),draft.exists(),store.hasItems(draft.model),store.hasDefaultItems(),draft.changes(),draft.inheritedSource(),sample,sampleName,left,knobs,draft.priority());
        var panel=VrCalibrationController.spatialCapture()?VrCalibrationController.panelState():null;
        var capture=panel==null?WorkbenchState.Capture.idle():new WorkbenchState.Capture(true,panel.status().getString(),panel.progress(),panel.ready(),panel.triggerDown(),panel.completed(),panel.secondsRemaining());
        return new WorkbenchState(draft.model,draft.model.equals(equipped),mc.level!=null,calibration,items,capture);
    }
    private static WorkbenchState.Knob knob(String id,String name,double value,double min,double max,double step,String unit){return new WorkbenchState.Knob(id,name,value,min,max,step,unit);}
    private static ResourceLocation location(String id){return ResourceLocation.parse(id);}
    private static ItemStack stack(String id){return new ItemStack(BuiltInRegistries.ITEM.getValue(location(id)));}
    private static String name(String id){return BuiltInRegistries.ITEM.containsKey(location(id))?stack(id).getHoverName().getString():id;}
    private static List<String> tags(String id){return stack(id).getTags().map(t->t.location().toString()).toList();}
    private void select(String scope,String id){
        draft.select(scope,id,scope.equals("ITEM")?tags(id):List.of());
        if(scope.equals("ITEM"))sample=id;
        if(scope.equals("TAG"))sample=BuiltInRegistries.ITEM.getTags().filter(t->t.key().location().toString().equals(id)).findFirst().flatMap(t->t.stream().findFirst()).map(h->BuiltInRegistries.ITEM.getKey(h.value()).toString()).orElse("minecraft:air");
    }
    WorkbenchState.Choices choices(String kind,String query,int page,boolean configured){
        return choices(kind,query,page,configured,5);
    }
    private static String tagIcon(String id){
        return BuiltInRegistries.ITEM.getTags().filter(t->t.key().location().toString().equals(id)).findFirst().flatMap(t->t.stream().findFirst()).map(h->BuiltInRegistries.ITEM.getKey(h.value()).toString()).orElse("");
    }
    WorkbenchState.Choices choices(String kind,String query,int page,boolean configured,int pageSize){
        if(draft==null)return WorkbenchState.Choices.empty();
        HeldItemProfiles profiles=draft.items();List<WorkbenchState.Choice> result=new ArrayList<>();
        if(kind.startsWith("copy:")){
            String source=kind.substring(5);var sourceProfile=sourceProfiles(source);
            result.add(new WorkbenchState.Choice("DEFAULT","默认物品配置","复制参数，不改变编辑目标","",true));
            sourceProfile.items.keySet().forEach(id->result.add(new WorkbenchState.Choice(id,name(id),id,id,true)));
            sourceProfile.tags.keySet().forEach(id->result.add(new WorkbenchState.Choice("#"+id,"#"+id,"标签配置",tagIcon(id),true)));
        }else if(kind.equals("TAG")){
            var counts=new TreeMap<String,Integer>();var icons=new HashMap<String,String>();
            BuiltInRegistries.ITEM.getTags().forEach(t->{String id=t.key().location().toString();counts.put(id,t.size());t.stream().findFirst().ifPresent(h->icons.put(id,BuiltInRegistries.ITEM.getKey(h.value()).toString()));});
            profiles.tags.keySet().forEach(id->counts.putIfAbsent(id,0));
            counts.forEach((id,count)->result.add(new WorkbenchState.Choice(id,"#"+id,count+" 件物品"+(count==0?" · 当前世界未加载此标签":""),icons.getOrDefault(id,""),profiles.tags.containsKey(id))));
        }else{
            if(library==null){var entries=new ArrayList<WorkbenchState.Choice>();BuiltInRegistries.ITEM.keySet().stream().filter(id->!id.toString().equals("minecraft:air")).sorted().forEach(id->entries.add(new WorkbenchState.Choice(id.toString(),name(id.toString()),id.toString(),id.toString(),false)));library=List.copyOf(entries);}
            for(var entry:library)result.add(new WorkbenchState.Choice(entry.id(),entry.name(),entry.detail(),entry.icon(),profiles.items.containsKey(entry.id())));
            profiles.items.keySet().stream().filter(id->!BuiltInRegistries.ITEM.containsKey(location(id))).forEach(id->result.add(new WorkbenchState.Choice(id,id,"未安装或不可用的物品","",true)));
            if(kind.equals("samples")&&draft.scope().equals("TAG"))result.removeIf(e->!tags(e.id()).contains(draft.target()));
        }
        String needle=query.strip().toLowerCase(Locale.ROOT);
        result.removeIf(e->configured&&!e.configured()||!(e.name()+" "+e.detail()).toLowerCase(Locale.ROOT).contains(needle));
        int size=Math.clamp(pageSize,1,60),pages=Math.max(1,(result.size()+size-1)/size),current=Math.clamp(page,0,pages-1);
        return new WorkbenchState.Choices(List.copyOf(result.subList(current*size,Math.min(result.size(),current*size+size))),result.size(),current,pages);
    }
    void renderPreview(WorkbenchCamera camera){
        if(draft!=null)preview.render(draft.model,handPreview(),camera);
    }
    MenuBackend.PreviewTexture image(){
        return draft==null?null:preview.image(draft.model);
    }
    HandItemPreview handPreview() {
        if (draft == null || mc.player == null) return null;
        ItemStack example = stack(sample);
        if (example.isEmpty()) return null;
        var held = left != mainControllerOnLeft() ? mc.player.getOffhandItem() : mc.player.getMainHandItem();
        if (held.is(example.getItem())) example = held.copyWithCount(1);
        return new HandItemPreview(left ? HumanoidArm.LEFT : HumanoidArm.RIGHT, example, draft.transform());
    }
    private boolean mainControllerOnLeft() {
        return SpatialMenuHost.isOpen() && mc.options.getCameraType().isFirstPerson() && !VRArmHider.shouldHideVRArms()
                && SpatialMenuVrBridge.physicalLeft(0);
    }
    String previewStatus(){return preview.status();}
    void command(MenuCommand command){
        if(draft==null)throw new IllegalArgumentException("请选择 MMD / VRM 模型");
        String op=command.type().substring("workbench.".length()),target=command.target();
        switch(op){
            case "value"->{double value=((Number)command.arguments().get("value")).doubleValue();if(!Double.isFinite(value))throw new IllegalArgumentException("请输入有限数值");
                if(target.startsWith("i."))draft.value(Integer.parseInt(target.substring(2)),(float)value);
                else if(target.equals("priority"))draft.priority((int)value);
                else{var v=draft.calibration();float f=(float)value;draft.calibration(new VrCalibrationData(target.equals("c.scale")?f:v.modelScale(),target.equals("c.x")?f:v.eyeOffsetX(),target.equals("c.y")?f:v.eyeOffsetY(),target.equals("c.z")?f:v.eyeOffsetZ(),target.equals("c.ik")?f:v.armIkStrength(),target.equals("c.arm")?f:v.armLengthScale()));applyCalibration(draft.calibration());}}
            case "select"->select(String.valueOf(command.arguments().get("scope")),target);
            case "sample"->sample=HeldItemProfiles.id(target);
            case "hand"->left=target.equals("left");
            case "held"->{if(mc.player==null)throw new IllegalArgumentException("请先进入世界");boolean offhand=target.equals("left");var held=offhand?mc.player.getOffhandItem():mc.player.getMainHandItem();if(held.isEmpty())throw new IllegalArgumentException("这只手没有持有物品");select("ITEM",BuiltInRegistries.ITEM.getKey(held.getItem()).toString());left=offhand!=mainControllerOnLeft();}
            case "save-calibration"->{draft.saveCalibration(target.equals("global"));saved(target);}
            case "save-items"->{draft.saveItems(target.equals("global"));saved(target);}
            case "undo-calibration"->{draft.resetCalibration();applyCalibration(draft.calibration());}
            case "load-global"->{draft.loadGlobalCalibration();applyCalibration(draft.calibration());}
            case "reset-calibration"->{draft.calibration(VrCalibrationData.defaults());applyCalibration(draft.calibration());}
            case "delete-calibration"->{confirmed(command);draft.deleteCalibration(target.equals("global"));applyCalibration(draft.calibration());saved(target);}
            case "undo-item"->draft.undoItem();
            case "reset-item"->draft.copy(HeldItemTransform.defaults());
            case "delete-item"->{confirmed(command);draft.deleteItem();status.accept("已删除当前规则，恢复下级继承");}
            case "delete-items"->{confirmed(command);draft.deleteItems(target.equals("global"));saved(target);}
            case "copy"->{String source=String.valueOf(command.arguments().get("source"));var data=sourceProfiles(source);
                var value=target.equals("DEFAULT")?data.defaultTransform:target.startsWith("#")?Optional.ofNullable(data.tags.get(target.substring(1))).map(HeldItemProfiles.TagRule::transform).orElse(null):data.items.get(target);
                if(value==null)throw new IllegalArgumentException("来源规则已不存在");draft.copy(value);status.accept("已复制到编辑草稿，尚未保存");}
            case "capture"->{if(!draft.model.equals(ModelSelectorConfig.getInstance().getSelectedModel()))throw new IllegalArgumentException("请先使用正在编辑的模型");
                boolean started=VrCalibrationController.start(draft.model,new VrCalibrationController.Listener(){
                    public boolean spatial(){return true;}
                    public void showCalibrationError(net.minecraft.network.chat.Component error){status.accept(error.getString());}
                    public void finishCalibration(VrCalibrationMath.Result result,boolean back){if(result!=null&&result.usable()){var v=draft.calibration();draft.calibration(new VrCalibrationData(result.modelScale(),v.eyeOffsetX(),v.eyeOffsetY(),v.eyeOffsetZ(),v.armIkStrength(),result.armLengthScale()));applyCalibration(draft.calibration());status.accept("校准结果已放入草稿，请预览并选择保存位置");}SpatialMenuHost.finishCalibration(back);}
                });if(started)SpatialMenuHost.beginCalibration();}
            default->throw new IllegalArgumentException("未知工作台操作："+op);
        }
    }
    private HeldItemProfiles sourceProfiles(String source){
        if(source.equals("global"))return store.globalItems();
        if(source.equals("current"))return draft.items();
        if(!store.available(source))throw new IllegalArgumentException("来源模型已不存在");
        ModelConfigManager.getConfig(source);return store.savedItems(source);
    }
    private void saved(String target){ModelConfigManager.invalidateAll();if(active.equals("calibration"))applyCalibration(draft.calibration());status.accept(target.equals("global")?"已保存全局默认 · 未单独配置的模型会继承":"已保存到此模型目录");}
    private static void confirmed(MenuCommand c){if(!Boolean.TRUE.equals(c.arguments().get("confirmed")))throw new IllegalArgumentException("请确认删除");}
    @Override public void close(){active("");preview.close();drafts.clear();}
}
