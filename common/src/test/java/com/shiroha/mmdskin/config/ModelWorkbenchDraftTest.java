package com.shiroha.mmdskin.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class ModelWorkbenchDraftTest {
    @TempDir Path directory;
    private ModelProfileStore store()throws Exception{Files.createDirectories(directory.resolve("models/avatar"));return new ModelProfileStore(()->directory.resolve("models"),()->directory.resolve("config"));}
    @Test void previewChangesRuntimeButDoesNotWriteAndClosingRestoresInheritance()throws Exception{
        var store=store();var draft=new ModelWorkbenchDraft(store,"avatar");draft.preview(true);
        draft.select("ITEM","minecraft:diamond_sword",List.of());draft.value(0,1.5f);
        assertEquals(1.5f,store.resolve("avatar","minecraft:diamond_sword",List.of()).transform().scale());
        assertFalse(Files.exists(store.modelFile("avatar")));assertEquals(1,draft.changes());
        draft.preview(false);assertEquals(1,store.resolve("avatar","minecraft:diamond_sword",List.of()).transform().scale());
        draft.preview(true);assertEquals(1.5f,store.resolve("avatar","minecraft:diamond_sword",List.of()).transform().scale());
    }
    @Test void globalSaveDoesNotCreateLocalOverrideAndDoesNotCopyCalibration()throws Exception{
        var store=store();var draft=new ModelWorkbenchDraft(store,"avatar");draft.value(0,1.3f);draft.calibration(new VrCalibrationData(1.5f,0,0,0,1,1));draft.saveItems(true);
        assertFalse(store.hasItems("avatar"));assertEquals(1.3f,store.globalItems().defaultTransform.scale());assertFalse(store.hasDefaultCalibration());
        draft.saveCalibration(true);assertFalse(store.hasCalibration("avatar"));assertEquals(1.5f,store.globalCalibration().modelScale());assertFalse(draft.calibrationDirty());
    }
    @Test void deleteSelectedRuleNeverSavesOtherUnsavedDrafts()throws Exception{
        var store=store();var rules=new HeldItemProfiles();rules.items.put("minecraft:diamond_sword",new HeldItemTransform(1.2f,0,0,0,0,0,0));store.saveItems("avatar",rules);
        var draft=new ModelWorkbenchDraft(store,"avatar");draft.select("ITEM","minecraft:apple",List.of());draft.value(0,1.7f);
        draft.select("ITEM","minecraft:diamond_sword",List.of());draft.deleteItem();
        assertTrue(store.savedItems("avatar").items.isEmpty());assertEquals(1,draft.changes());
        draft.select("ITEM","minecraft:apple",List.of());assertEquals(1.7f,draft.transform().scale());
        draft.undoItem();assertEquals(0,draft.changes());assertFalse(draft.exists());
    }
    @Test void selectingAnUnconfiguredItemPreviewsItsWinningTagAndMakesNoRule()throws Exception{
        var store=store();var rules=new HeldItemProfiles();rules.tags.put("minecraft:swords",new HeldItemProfiles.TagRule(10,new HeldItemTransform(1.4f,0,0,0,0,0,0)));store.defaultItems(rules);
        var draft=new ModelWorkbenchDraft(store,"avatar");draft.select("ITEM","minecraft:diamond_sword",List.of("minecraft:swords"));
        assertEquals(1.4f,draft.transform().scale());assertFalse(draft.exists());assertEquals(0,draft.changes());
        draft.saveItems(false);assertTrue(store.savedItems("avatar").items.containsKey("minecraft:diamond_sword"));assertEquals(0,draft.changes());
    }
    @Test void cleanDraftRebasesAfterOldEditorChangeWhileDirtyDraftSurvivesNavigation()throws Exception{
        var store=store();var draft=new ModelWorkbenchDraft(store,"avatar");var newer=new VrCalibrationData(1.4f,0,0,0,1,1);
        store.saveCalibration("avatar",newer);draft.rebase();assertEquals(newer,draft.calibration());
        draft.calibration(VrCalibrationData.defaults());draft.rebase();assertEquals(VrCalibrationData.defaults(),draft.calibration());assertTrue(draft.calibrationDirty());
    }
    @Test void globalSaveWithIndependentLocalRulesLeavesLocalDraftDirty()throws Exception{
        var store=store();store.saveItems("avatar",new HeldItemProfiles());var draft=new ModelWorkbenchDraft(store,"avatar");draft.value(0,1.8f);draft.saveItems(true);
        assertEquals(1,store.savedItems("avatar").defaultTransform.scale());assertEquals(1,draft.changes());
        draft.saveItems(false);assertEquals(1.8f,store.savedItems("avatar").defaultTransform.scale());assertEquals(0,draft.changes());
    }
}
