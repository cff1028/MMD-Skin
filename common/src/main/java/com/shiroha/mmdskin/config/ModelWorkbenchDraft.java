package com.shiroha.mmdskin.config;

import java.util.*;

/**
 * Explicit-save transaction for the spatial editors; the wheel editors retain their existing semantics.
 */
public final class ModelWorkbenchDraft {
    private final ModelProfileStore store;
    public final String model;
    private VrCalibrationData calibration;
    private HeldItemProfiles items;
    private String scope="DEFAULT", target="minecraft:diamond_sword";
    private List<String> targetTags=List.of();
    private HeldItemTransform transform;
    private int priority;
    private boolean preview;
    private VrCalibrationData baselineCalibration;
    private HeldItemProfiles baselineItems;

    public ModelWorkbenchDraft(ModelProfileStore store,String model){
        this.store=store;this.model=model;calibration=store.calibration(model);items=store.savedItems(model);baselineCalibration=calibration;baselineItems=items.copy();select(scope,target,List.of());
    }
    public VrCalibrationData calibration(){return calibration;}
    public boolean calibrationDirty(){return !calibration.equals(baselineCalibration);}
    public void calibration(VrCalibrationData value){calibration=value;}
    public void resetCalibration(){calibration=store.calibration(model);baselineCalibration=calibration;}
    public void loadGlobalCalibration(){calibration=store.globalCalibration();}
    public void saveCalibration(boolean global){if(global)store.defaultCalibration(calibration);else store.saveCalibration(model,calibration);baselineCalibration=store.calibration(model);}
    public void deleteCalibration(boolean global){if(global)store.defaultCalibration(null);else store.saveCalibration(model,null);resetCalibration();}
    public String scope(){return scope;}
    public String target(){return target;}
    public HeldItemTransform transform(){return transform;}
    public int priority(){return priority;}
    public HeldItemProfiles items(){return items.copy();}
    public boolean exists(){return scope.equals("DEFAULT")||scope.equals("ITEM")&&items.items.containsKey(target)||scope.equals("TAG")&&items.tags.containsKey(target);}
    public void select(String next,String id,Collection<String> tags){
        if(!Set.of("DEFAULT","ITEM","TAG").contains(next))throw new IllegalArgumentException("未知配置层级");
        scope=next;target=HeldItemProfiles.id(id);targetTags=List.copyOf(tags);load();
    }
    private void load(){
        var tag=items.tags.get(target);priority=tag==null?0:tag.priority();
        transform=switch(scope){case "ITEM"->items.resolve(target,targetTags).transform();case "TAG"->tag==null?items.defaultTransform:tag.transform();default->items.defaultTransform;};
    }
    public String inheritedSource(){
        if(scope.equals("DEFAULT"))return "所有没有匹配规则的物品";
        if(exists())return scope.equals("ITEM")?"独立物品规则 · 优先级最高":"标签规则 · 低于独立物品规则";
        if(scope.equals("TAG"))return "尚未建立规则 · 当前继承默认参数";
        var resolution=items.resolve(target,targetTags);
        return resolution.scope().equals("标签")?"继承标签 #"+resolution.key():"尚未建立规则 · 当前继承默认参数";
    }
    public void value(int index,float value){transform=transform.with(index,value);put();}
    public void priority(int value){priority=Math.clamp(value,-1000,1000);if(scope.equals("TAG"))put();}
    public void copy(HeldItemTransform value){transform=value;put();}
    private void put(){
        switch(scope){case "ITEM"->items.items.put(target,transform);case "TAG"->items.tags.put(target,new HeldItemProfiles.TagRule(priority,transform));default->items.defaultTransform=transform;}
        publish();
    }
    public void preview(boolean enabled){preview=enabled;store.previewItems(model,enabled?items:null);}
    private void publish(){if(preview)store.previewItems(model,items);}
    public int changes(){
        var saved=baselineItems;int count=items.defaultTransform.equals(saved.defaultTransform)?0:1;
        var ids=new HashSet<>(items.items.keySet());ids.addAll(saved.items.keySet());
        for(String id:ids)if(!Objects.equals(items.items.get(id),saved.items.get(id)))count++;
        ids=new HashSet<>(items.tags.keySet());ids.addAll(saved.tags.keySet());
        for(String id:ids)if(!Objects.equals(items.tags.get(id),saved.tags.get(id)))count++;
        return count;
    }
    public void saveItems(boolean global){
        put();if(global)store.defaultItems(items);else store.saveItems(model,items);
        baselineItems=store.savedItems(model);publish();
    }
    public void undoItem(){
        var saved=store.savedItems(model);
        switch(scope){case "ITEM"->{items.items.remove(target);if(saved.items.containsKey(target))items.items.put(target,saved.items.get(target));}
            case "TAG"->{items.tags.remove(target);if(saved.tags.containsKey(target))items.tags.put(target,saved.tags.get(target));}
            default->items.defaultTransform=saved.defaultTransform;}
        load();publish();
    }
    /** Delete only the selected saved rule. Other unsaved drafts remain drafts. */
    public void deleteItem(){
        var saved=store.savedItems(model);
        switch(scope){case "ITEM"->{saved.items.remove(target);items.items.remove(target);}
            case "TAG"->{saved.tags.remove(target);items.tags.remove(target);}
            default->{saved.defaultTransform=HeldItemTransform.defaults();items.defaultTransform=saved.defaultTransform;}}
        store.saveItems(model,saved);baselineItems=saved.copy();load();publish();
    }
    public void deleteItems(boolean global){
        if(global)store.defaultItems(null);else store.saveItems(model,null);
        items=store.savedItems(model);baselineItems=items.copy();load();publish();
    }
    public void rebase(){if(!calibrationDirty())resetCalibration();if(changes()==0){items=store.savedItems(model);baselineItems=items.copy();load();}}
    public void discard(){resetCalibration();items=store.savedItems(model);baselineItems=items.copy();load();publish();}
}
