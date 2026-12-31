package com.shiroha.mmdskin.config;

import java.util.*;

public final class HeldItemProfiles {
    public HeldItemTransform defaultTransform=HeldItemTransform.defaults();
    public Map<String,HeldItemTransform> items=new LinkedHashMap<>();
    public Map<String,TagRule> tags=new LinkedHashMap<>();
    public record TagRule(int priority,HeldItemTransform transform) {}
    public record Resolution(String scope,String key,HeldItemTransform transform) {}
    public HeldItemProfiles copy(){
        HeldItemProfiles copy=new HeldItemProfiles();copy.defaultTransform=defaultTransform==null?HeldItemTransform.defaults():defaultTransform;
        if(items!=null)items.forEach((id,value)->{if(validId(id)&&value!=null)copy.items.put(id,value);});
        if(tags!=null)tags.forEach((id,value)->{if(validId(id)&&value!=null&&value.transform()!=null)copy.tags.put(id,new TagRule(Math.clamp(value.priority(),-1000,1000),value.transform()));});
        return copy;
    }
    public Resolution resolve(String item,Collection<String> itemTags){
        HeldItemTransform single=items.get(item);
        if(single!=null)return new Resolution("物品",item,single);
        Map.Entry<String,TagRule> best=null;
        for(String tag:itemTags){var value=tags.get(tag);if(value!=null&&(best==null||value.priority()>best.getValue().priority()||value.priority()==best.getValue().priority()&&tag.compareTo(best.getKey())<0))best=Map.entry(tag,value);}
        if(best!=null)return new Resolution("标签",best.getKey(),best.getValue().transform());
        return new Resolution("默认","",defaultTransform);
    }
    public static boolean validId(String value){return value!=null&&value.matches("[a-z0-9_.-]+:[a-z0-9/._-]+");}
    public static String id(String value){
        value=value==null?"":value.trim();if(value.startsWith("#"))value=value.substring(1);
        if(!value.contains(":"))value="minecraft:"+value;
        if(!validId(value))throw new IllegalArgumentException("请输入物品或标签 ID，例如 minecraft:diamond_sword 或 minecraft:swords");
        return value;
    }
}
