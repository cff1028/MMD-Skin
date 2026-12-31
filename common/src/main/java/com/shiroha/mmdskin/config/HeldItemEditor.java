package com.shiroha.mmdskin.config;

import java.util.*;

public final class HeldItemEditor {
    public enum Scope { DEFAULT, ITEM, TAG }
    private final ModelProfileStore store;
    private final String model;
    private HeldItemProfiles data;
    private Scope scope=Scope.DEFAULT;
    private String target="minecraft:diamond_sword";
    private HeldItemTransform value;
    private int priority;
    private boolean dirty;
    public HeldItemEditor(ModelProfileStore store,String model){this.store=store;this.model=model;data=store.items(model);load();}
    public String model(){return model;}
    public Scope scope(){return scope;}
    public String target(){return target;}
    public HeldItemTransform value(){return value;}
    public int priority(){return priority;}
    public boolean dirty(){return dirty;}
    public boolean exists(){return scope==Scope.DEFAULT||scope==Scope.ITEM&&data.items.containsKey(target)||scope==Scope.TAG&&data.tags.containsKey(target);}
    public String source(){return dirty?"本次未保存的预览":store.hasItems(model)?"本模型配置":"继承全局默认";}
    public List<String> rules(){List<String> rules=new ArrayList<>();rules.add("默认物品配置");data.items.keySet().stream().sorted().forEach(rules::add);data.tags.keySet().stream().sorted().map(s->"#"+s).forEach(rules::add);return rules;}
    public void selectRule(String rule){
        if(rule.equals("默认物品配置")){scope=Scope.DEFAULT;}else{scope=rule.startsWith("#")?Scope.TAG:Scope.ITEM;target=HeldItemProfiles.id(rule);}load();
    }
    public void scope(Scope next){scope=next;load();}
    public void target(String next){target=HeldItemProfiles.id(next);load();}
    public void held(String item,Collection<String> tags,boolean selectTag){
        if(selectTag&&tags.isEmpty())throw new IllegalArgumentException("当前物品没有标签");
        scope=selectTag?Scope.TAG:Scope.ITEM;
        if(selectTag){List<String> choices=tags.stream().sorted().toList();int old=choices.indexOf(target);target=choices.get((old+1)%choices.size());}
        else target=HeldItemProfiles.id(item);
        load();
        if(!selectTag&&!exists())value=data.resolve(target,tags).transform();
    }
    public void value(int index,float next){value=value.with(index,next);put();}
    public void priority(int next){priority=Math.clamp(next,-1000,1000);if(scope==Scope.TAG)put();}
    private void load(){
        HeldItemProfiles.TagRule tag=data.tags.get(target);
        value=switch(scope){case DEFAULT->data.defaultTransform;case ITEM->data.items.getOrDefault(target,data.defaultTransform);case TAG->tag==null?data.defaultTransform:tag.transform();};
        priority=tag==null?0:tag.priority();
    }
    private void put(){
        switch(scope){case DEFAULT->data.defaultTransform=value;case ITEM->data.items.put(target,value);case TAG->data.tags.put(target,new HeldItemProfiles.TagRule(priority,value));}
        dirty=true;store.previewItems(model,data);
    }
    /** Explicitly creates a rule even when its values happen to equal its fallback. */
    public void saveRule(){put();flush();}
    public void deleteRule(){
        switch(scope){case DEFAULT->data.defaultTransform=HeldItemTransform.defaults();case ITEM->data.items.remove(target);case TAG->data.tags.remove(target);}
        dirty=true;store.previewItems(model,data);flush();load();
    }
    public void reset(){value=HeldItemTransform.defaults();put();}
    public void copyFrom(String sourceModel,String rule){
        HeldItemProfiles source=sourceModel==null||sourceModel.isBlank()||sourceModel.equals(model)?data
                :sourceModel.equals("全局默认")?store.globalItems():store.items(sourceModel);
        HeldItemTransform copied;
        if(rule.equals("默认物品配置"))copied=source.defaultTransform;
        else if(rule.startsWith("#")){var tag=source.tags.get(HeldItemProfiles.id(rule));copied=tag==null?null:tag.transform();}
        else copied=source.items.get(HeldItemProfiles.id(rule));
        if(copied==null)throw new IllegalArgumentException("所选来源没有这条配置");
        value=copied;put();
    }
    public List<String> sourceRules(String sourceModel){
        if(sourceModel==null||sourceModel.isBlank()||sourceModel.equals(model))return rules();
        var source=sourceModel.equals("全局默认")?store.globalItems():store.items(sourceModel);
        var list=new ArrayList<String>();list.add("默认物品配置");source.items.keySet().stream().sorted().forEach(list::add);source.tags.keySet().stream().sorted().map(s->"#"+s).forEach(list::add);return list;
    }
    public void flush(){if(dirty){store.saveItems(model,data);dirty=false;}}
    public void cancel(){store.previewItems(model,null);data=store.items(model);dirty=false;load();}
    public void useAsGlobalDefault(){flush();store.defaultItems(data);}
    public void deleteGlobalDefault(){store.defaultItems(null);if(!store.hasItems(model)){cancel();}}
    public void deleteModelProfile(){store.saveItems(model,null);dirty=false;data=store.items(model);load();}
}
