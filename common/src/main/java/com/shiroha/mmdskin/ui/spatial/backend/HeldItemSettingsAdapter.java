package com.shiroha.mmdskin.ui.spatial.backend;

import com.shiroha.mmdskin.config.*;
import com.shiroha.mmdskin.asset.catalog.ModelInfo;
import com.shiroha.mmdskin.ui.spatial.lumen.model.Setting;
import net.minecraft.client.Minecraft;
import java.util.*;
import java.util.function.*;

final class HeldItemSettingsAdapter {
    final HeldItemEditor editor;
    private String copyModel="当前模型",copyRule="默认物品配置";
    boolean structureChanged;
    HeldItemSettingsAdapter(String model){editor=new HeldItemEditor(ModelConfigManager.profiles(),model);}
    private String sourceModel(){return copyModel.equals("当前模型")?editor.model():copyModel;}
    List<SettingBinding> bindings(){
        List<SettingBinding> out=new ArrayList<>();
        choice(out,"scope","编辑层级",List.of("默认物品配置","单个物品","物品标签"),()->switch(editor.scope()){case DEFAULT->"默认物品配置";case ITEM->"单个物品";case TAG->"物品标签";},v->{editor.scope(v.equals("单个物品")?HeldItemEditor.Scope.ITEM:v.equals("物品标签")?HeldItemEditor.Scope.TAG:HeldItemEditor.Scope.DEFAULT);});
        row(out,"target","物品 / 标签 ID","例如 minecraft:diamond_sword 或 minecraft:swords；也可使用下面的手持快捷选项。",Setting.Kind.TEXT,"",List.of(),0,1,1,editor::target,v->{editor.target((String)v);structureChanged=true;},()->editor.scope()!=HeldItemEditor.Scope.DEFAULT);
        choice(out,"rule","打开已有配置",editor.rules(),()->editor.scope()==HeldItemEditor.Scope.DEFAULT?"默认物品配置":(editor.scope()==HeldItemEditor.Scope.TAG?"#":"")+editor.target(),editor::selectRule);
        action(out,"mainHand","编辑当前主手物品",()->held(false,false));
        action(out,"offHand","编辑当前副手物品",()->held(true,false));
        action(out,"heldTag","编辑主手物品的标签（再次点击切换）",()->held(false,true));
        String[] labels={"缩放","左右偏移 X","上下偏移 Y","前后偏移 Z","俯仰 X","偏航 Y","翻滚 Z"};
        for(int i=0;i<7;i++){final int index=i;row(out,"value"+i,labels[i],"整条配置按 物品 → 标签 → 默认 继承。修改即时预览，关闭菜单时保存。",Setting.Kind.SLIDER,i==0?1.0:0.0,List.of(),i==0?.25:i<4?-1:-180,i==0?2:i<4?1:180,i<4?.01:1,()->editor.value().value(index),v->editor.value(index,((Number)v).floatValue()),()->true);}
        row(out,"priority","标签优先级","同时匹配多个标签时，较大的优先级优先；相同优先级按标签 ID 排序。",Setting.Kind.SLIDER,0,List.of(),-1000,1000,1,editor::priority,v->editor.priority(((Number)v).intValue()),()->editor.scope()==HeldItemEditor.Scope.TAG);
        action(out,"save","保存当前规则",editor::saveRule);
        action(out,"delete",editor.scope()==HeldItemEditor.Scope.DEFAULT?"重置默认物品参数":"删除当前规则（恢复继承）",editor::deleteRule);
        action(out,"cancel","取消本次未保存的调整",editor::cancel);
        var sources=new ArrayList<String>(List.of("当前模型","全局默认"));ModelInfo.scanModels().stream().map(ModelInfo::getFolderName).filter(n->!sources.contains(n)).forEach(sources::add);
        choice(out,"copyModel","便捷复制：来源模型",sources,()->copyModel,v->{copyModel=v;copyRule="默认物品配置";if(!v.equals("当前模型")&&!v.equals("全局默认"))ModelConfigManager.getConfig(v);});
        choice(out,"copyRule","便捷复制：已有规则",editor.sourceRules(sourceModel()),()->copyRule,v->copyRule=v);
        action(out,"copy","将来源参数载入当前编辑规则",()->editor.copyFrom(sourceModel(),copyRule));
        action(out,"makeDefault","将本模型整套物品配置设为全局默认",editor::useAsGlobalDefault);
        action(out,"deleteModel","删除本模型整套物品配置（继承全局）",editor::deleteModelProfile);
        action(out,"deleteDefault","删除全局物品默认配置",editor::deleteGlobalDefault);
        return out;
    }
    private void held(boolean off,boolean tag){var player=Minecraft.getInstance().player;if(player==null)throw new IllegalArgumentException("请先进入世界并手持物品");var stack=off?player.getOffhandItem():player.getMainHandItem();if(stack.isEmpty())throw new IllegalArgumentException("该手没有物品");editor.held(HeldItemRuntime.id(stack),HeldItemRuntime.tags(stack),tag);}
    private void choice(List<SettingBinding> out,String id,String title,List<String> choices,Supplier<String> read,Consumer<String> write){
        // A one-entry list remains useful and needs no invalid CHOICE schema.
        if(choices.size()==1){row(out,id,title,"只有默认物品配置，可先新建物品或标签规则。",Setting.Kind.ACTION,"",List.of(),0,1,1,read::get,v->{write.accept(choices.getFirst());structureChanged=true;},()->true);return;}
        row(out,id,title,""+editor.source()+"；选择只载入参数，不会新建规则。",Setting.Kind.CHOICE,choices.getFirst(),choices,0,1,1,()->choices.contains(read.get())?read.get():choices.getFirst(),v->{write.accept((String)v);structureChanged=true;},()->true);
    }
    private void action(List<SettingBinding> out,String id,String title,Runnable run){row(out,id,title,"配置保存到模型目录的 mmdskin-profiles.json；全局副本在 Mod 配置目录。",Setting.Kind.ACTION,"",List.of(),0,1,1,()->"",v->{run.run();structureChanged=true;},()->true);}
    private void row(List<SettingBinding> out,String id,String title,String description,Setting.Kind kind,Object initial,List<String> choices,double min,double max,double step,Supplier<Object> read,Consumer<Object> write,BooleanSupplier enabled){
        Setting schema=new Setting("items."+id,"MMD Skin",section(id),title,description,kind,min,max,step,initial,choices,"模型目录/mmdskin-profiles.json#heldItems");
        out.add(new SettingBinding(schema,read,write,()->kind==Setting.Kind.ACTION?"执行":String.valueOf(read.get()),enabled,()->{}));
    }
    static String section(String id) {
        return com.shiroha.mmdskin.ui.spatial.lumen.model.SettingsSections.heldItem(id);
    }
}
