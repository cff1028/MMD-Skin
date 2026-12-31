package com.shiroha.mmdskin.config;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.ItemStack;
import java.util.List;

public final class HeldItemRuntime {
    private HeldItemRuntime() {}
    public static String id(ItemStack stack){return BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();}
    public static List<String> tags(ItemStack stack){return stack.getTags().map(tag->tag.location().toString()).sorted().toList();}
    public static HeldItemProfiles.Resolution resolve(String model,ItemStack stack){
        // Migrate legacy settings before the first profile lookup.
        ModelConfigManager.getLiveConfig(model);
        try{return ModelConfigManager.profiles().resolve(model,id(stack),tags(stack));}
        catch(RuntimeException unavailable){return new HeldItemProfiles.Resolution("默认","",HeldItemTransform.from(ModelConfigManager.getLiveConfig(model)));}
    }
}
