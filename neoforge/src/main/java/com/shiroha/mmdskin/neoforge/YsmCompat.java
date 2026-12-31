package com.shiroha.mmdskin.neoforge;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.LivingEntity;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.attachment.AttachmentType;

/** Access YSM through reflection so first-person rendering also works when the mod is absent. */
public class YsmCompat {
   private static final Logger logger = LogManager.getLogger();
   private static boolean ysmChecked = false;
   private static boolean ysmPresent = false;
   private static AttachmentType<?> ysmAttachmentType = null;
   private static Method isModelActiveMethod = null;
   private static Object disableSelfModelValue = null;
   private static Object disableOtherModelValue = null;
   private static Object disableSelfHandsValue = null;
   private static Method booleanValueGetMethod = null;

   public static boolean isYsmActive(LivingEntity entity) {
      if (!isYsmModelActive(entity)) {
         return false;
      }
      
      Minecraft mc = Minecraft.getInstance();
      boolean isLocalPlayer = mc.player != null && mc.player.getUUID().equals(entity.getUUID());
      if (isLocalPlayer) {
         return !isDisableSelfModel();
      } else {
         return !isDisableOtherModel();
      }
   }

   /** Check for a configured model even when YSM currently hides it. */
   public static boolean isYsmModelActive(LivingEntity entity) {
      if (!ysmChecked) {
         ysmPresent = ModList.get().isLoaded("yes_steve_model");
         if (ysmPresent) {
            try {
               Class<?> ysmDataClass = Class.forName("com.elfmcys.yesstevemodel.oOooO0OoOoOO0OoOo0o00OoO");
               Field typeField = ysmDataClass.getDeclaredField("ooO0000oO0o0o0o000Oooo0O");
               ysmAttachmentType = (AttachmentType<?>)typeField.get(null);
               isModelActiveMethod = ysmDataClass.getMethod("OO0o0OOoOOO00OoOoOo0oOOO");
               
               Class<?> ysmConfigClass = Class.forName("com.elfmcys.yesstevemodel.oO0oo0oooOo0O0ooooOOooOo");
               disableSelfModelValue = ysmConfigClass.getDeclaredField("O0OOoooOOOO0oo0o0OoO0oO0").get(null);
               disableOtherModelValue = ysmConfigClass.getDeclaredField("oOO0ooO00OOooOO0oOo0oO0O").get(null);
               disableSelfHandsValue = ysmConfigClass.getDeclaredField("Oo0OoOO000OooOoooOoo0ooO").get(null);

               if (disableSelfModelValue != null) {
                  booleanValueGetMethod = disableSelfModelValue.getClass().getMethod("get");
               }
            } catch (Exception e) {
               logger.error("YSM NeoForge 兼容初始化失败: {}", e.getMessage());
               ysmPresent = false;
            }
         }

         ysmChecked = true;
      }

      if (ysmPresent && ysmAttachmentType != null && isModelActiveMethod != null) {
         try {
            Object data = entity.getData(ysmAttachmentType);
            if (data != null) {
               return (Boolean) isModelActiveMethod.invoke(data);
            }
         } catch (Exception e) {
         }
      }

      return false;
   }

   public static boolean isDisableSelfModel() {
      return getBooleanValue(disableSelfModelValue);
   }

   public static boolean isDisableOtherModel() {
      return getBooleanValue(disableOtherModelValue);
   }

   public static boolean isDisableSelfHands() {
      return getBooleanValue(disableSelfHandsValue);
   }

   private static boolean getBooleanValue(Object valueObj) {
      if (ysmPresent && valueObj != null && booleanValueGetMethod != null) {
         try {
            return (Boolean) booleanValueGetMethod.invoke(valueObj);
         } catch (Exception e) {
            return false;
         }
      } else {
         return false;
      }
   }
}
