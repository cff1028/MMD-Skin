package com.shiroha.mmdskin.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class ModelProfileStoreTest {
    @TempDir Path root;
    ModelProfileStore store() throws Exception {
        for(String name:List.of("模型A","模型B"))Files.createDirectories(root.resolve("models").resolve(name));
        return new ModelProfileStore(()->root.resolve("models"),()->root.resolve("config"));
    }
    static VrCalibrationData calibration(float height){return new VrCalibrationData(height,.1f,-.2f,0,.85f,1.2f);}
    static HeldItemTransform transform(float size){return new HeldItemTransform(size,.1f,.2f,.3f,15,-30,45);}

    @Test void calibrationIsPortableWithCopiedDefaultsAndDeletionSurvivesRestart() throws Exception {
        var store=store();var a=calibration(1.3f);var b=calibration(.8f);
        store.saveCalibration("模型A",a);store.defaultCalibration(a);
        assertEquals(a,store.calibration("模型B"));assertFalse(store.hasCalibration("模型B"));
        store.saveCalibration("模型A",b);assertEquals(a,store.calibration("模型B"));
        assertTrue(Files.readString(root.resolve("models/模型A/mmdskin-profiles.json")).contains("armLengthScale"));
        store.saveCalibration("模型A",null);store=store();
        assertFalse(store.hasCalibration("模型A"));assertEquals(a,store.calibration("模型A"));
        store.defaultCalibration(null);store=store();
        assertEquals(VrCalibrationData.defaults(),store.calibration("模型A"));
        assertEquals(VrCalibrationData.defaults(),store.calibration("模型B"));
    }

    @Test void itemThenHighestPriorityTagThenDefaultSelectsOneCompleteTransform() {
        var p=new HeldItemProfiles();p.defaultTransform=transform(.7f);
        p.items.put("minecraft:diamond_sword",HeldItemTransform.defaults());
        p.tags.put("minecraft:swords",new HeldItemProfiles.TagRule(1,transform(1.5f)));
        p.tags.put("minecraft:tools",new HeldItemProfiles.TagRule(2,transform(1.2f)));
        var tags=List.of("minecraft:swords","minecraft:tools");
        assertEquals(HeldItemTransform.defaults(),p.resolve("minecraft:diamond_sword",tags).transform());
        p.items.clear();assertEquals("minecraft:tools",p.resolve("minecraft:diamond_sword",tags).key());
        p.tags.put("minecraft:swords",new HeldItemProfiles.TagRule(2,transform(1.5f)));
        assertEquals(p.resolve("minecraft:diamond_sword",tags),p.resolve("minecraft:diamond_sword",tags.reversed()));
        assertEquals("minecraft:swords",p.resolve("minecraft:diamond_sword",tags).key());
        assertEquals(p.defaultTransform,p.resolve("minecraft:stone",List.of()).transform());
    }

    @Test void heldProfilesAreDefensiveAndModelDeletionRestoresGlobal() throws Exception {
        var store=store();var global=new HeldItemProfiles();global.items.put("minecraft:stone",transform(.8f));
        store.defaultItems(global);global.items.clear();assertEquals(.8f,store.resolve("模型A","minecraft:stone",List.of()).transform().scale());
        var local=store.items("模型A");local.items.put("minecraft:stone",transform(1.4f));store.saveItems("模型A",local);local.items.clear();
        assertEquals(1.4f,store.resolve("模型A","minecraft:stone",List.of()).transform().scale());
        assertEquals(.8f,store.resolve("模型B","minecraft:stone",List.of()).transform().scale());
        store.saveItems("模型A",null);store=store();assertEquals(.8f,store.resolve("模型A","minecraft:stone",List.of()).transform().scale());
        store.defaultItems(null);assertEquals(HeldItemTransform.defaults(),store.resolve("模型A","minecraft:stone",List.of()).transform());
    }

    @Test void migrationIsOnceOnlyAndDoesNotResurrectDeletedSections() throws Exception {
        var store=store();var legacy=new ModelConfigData();legacy.modelScale=1.4f;legacy.heldItemRotationY=90;
        store.migrate("模型A",legacy,true);assertEquals(1.4f,store.calibration("模型A").modelScale());assertEquals(90,store.items("模型A").defaultTransform.rotationY());
        store.saveCalibration("模型A",null);store.saveItems("模型A",null);store=store();
        store.migrate("模型A",legacy,true);assertFalse(store.hasCalibration("模型A"));assertFalse(store.hasItems("模型A"));
        assertEquals(1,store.calibration("模型A").modelScale());assertEquals(0,store.items("模型A").defaultTransform.rotationY());
    }

    @Test void corruptFileIsPreservedAndCannotBeOverwrittenByFallbackSave() throws Exception {
        var store=store();var file=store.modelFile("模型A");Files.writeString(file,"{bad json");
        assertThrows(IllegalStateException.class,()->store.calibration("模型A"));
        assertThrows(IllegalStateException.class,()->store.saveCalibration("模型A",calibration(1.1f)));
        assertEquals("{bad json",Files.readString(file));
        assertThrows(IllegalArgumentException.class,()->store.modelFile("../other"));
        assertThrows(IllegalStateException.class,()->store.saveItems("missing",new HeldItemProfiles()));
    }

    @Test void calibrationAndItemSectionsDoNotEraseEachOtherAndWritesLeaveNoTempFiles() throws Exception {
        var store=store();store.saveCalibration("模型A",calibration(1.2f));
        var items=new HeldItemProfiles();items.tags.put("minecraft:swords",new HeldItemProfiles.TagRule(20,transform(1.3f)));store.saveItems("模型A",items);
        store.defaultItems(items);store.defaultCalibration(calibration(.9f));store=store();
        assertEquals(calibration(1.2f),store.calibration("模型A"));
        assertEquals(1.3f,store.resolve("模型A","minecraft:diamond_sword",List.of("minecraft:swords")).transform().scale());
        assertEquals(calibration(.9f),store.calibration("模型B"));assertEquals(1.3f,store.items("模型B").tags.get("minecraft:swords").transform().scale());
        try(var paths=Files.walk(root)){assertFalse(paths.anyMatch(p->p.toString().endsWith(".tmp")));}
    }

    @Test void previewCopyAndRuleDeletionApplyFallbackWithoutWritingUntilSaved() throws Exception {
        var store=store();var items=new HeldItemProfiles();items.tags.put("minecraft:swords",new HeldItemProfiles.TagRule(4,transform(1.2f)));store.saveItems("模型A",items);
        String saved=Files.readString(store.modelFile("模型A"));var editor=new HeldItemEditor(store,"模型A");
        editor.held("minecraft:diamond_sword",List.of("minecraft:swords"),false);
        assertEquals(1.2f,editor.value().scale());assertFalse(editor.exists());
        editor.value(0,1.7f);assertEquals(1.7f,store.resolve("模型A","minecraft:diamond_sword",List.of()).transform().scale());
        assertEquals(saved,Files.readString(store.modelFile("模型A")));editor.cancel();
        assertFalse(editor.exists());assertEquals(1.2f,store.resolve("模型A","minecraft:diamond_sword",List.of("minecraft:swords")).transform().scale());
        editor.copyFrom("模型A","#minecraft:swords");editor.value(0,1.6f);editor.flush();
        assertEquals(1.2f,store.items("模型A").tags.get("minecraft:swords").transform().scale());
        assertEquals(1.6f,store.items("模型A").items.get("minecraft:diamond_sword").scale());
        editor.deleteRule();assertEquals(1.2f,store.resolve("模型A","minecraft:diamond_sword",List.of("minecraft:swords")).transform().scale());
        editor.scope(HeldItemEditor.Scope.TAG);editor.target("minecraft:swords");editor.deleteRule();
        assertEquals(HeldItemTransform.defaults(),store.resolve("模型A","minecraft:diamond_sword",List.of("minecraft:swords")).transform());
    }

    @Test void copyingAnotherModelsRuleKeepsTargetAndDoesNotAliasSource() throws Exception {
        var store=store();var source=new HeldItemProfiles();source.items.put("minecraft:bow",transform(1.1f));store.saveItems("模型A",source);
        var editor=new HeldItemEditor(store,"模型B");editor.scope(HeldItemEditor.Scope.TAG);editor.target("#c:tools/bow");
        editor.copyFrom("模型A","minecraft:bow");assertEquals("c:tools/bow",editor.target());editor.value(4,60);editor.saveRule();editor.useAsGlobalDefault();
        assertEquals(15,store.items("模型A").items.get("minecraft:bow").rotationX());
        assertEquals(60,store.globalItems().tags.get("c:tools/bow").transform().rotationX());
        editor.value(4,-60);editor.cancel();assertEquals(60,editor.value().rotationX());
    }
}
