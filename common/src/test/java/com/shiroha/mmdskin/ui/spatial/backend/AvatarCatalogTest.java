package com.shiroha.mmdskin.ui.spatial.backend;

import com.shiroha.mmdskin.asset.catalog.ModelInfo;
import com.shiroha.mmdskin.ui.selector.application.ModelSelectionApplicationService.ModelCard;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class AvatarCatalogTest {
    @Test
    void usesSelectedAssetFormatRatherThanFolderNameOrConfigurability() {
        var cards = List.of(new ModelCard("默认", false), new ModelCard("mmd-example", true),
                new ModelCard("vrm-example", true), new ModelCard("legacy", true));
        var models = List.of(model("mmd-example", false, true), model("vrm-example", false, false),
                model("legacy", true, false));

        var entries = AvatarCatalog.entries(cards, models);

        assertEquals(List.of("原版", "VRM", "PMX", "PMD"), entries.stream().map(entry -> entry.kind()).toList());
        assertEquals("本地 VRM 模型", entries.get(1).subtitle());
        assertEquals(List.of("默认", "mmd-example", "vrm-example", "legacy"), entries.stream().map(entry -> entry.id()).toList());
    }

    @Test
    void missingAssetHasNeutralLabelAndDoesNotHideRemainingCards() {
        var entries = AvatarCatalog.entries(List.of(new ModelCard("missing", true), new ModelCard("available", true)),
                List.of(model("available", false, true)));

        assertEquals("模型", entries.get(0).kind());
        assertEquals("本地模型 · 文件暂不可用", entries.get(0).subtitle());
        assertEquals("VRM", entries.get(1).kind());
    }

    private static ModelInfo model(String name, boolean pmd, boolean vrm) {
        String file = "model." + (vrm ? "vrm" : pmd ? "pmd" : "pmx");
        return new ModelInfo(name, "models/" + name, "models/" + name + "/" + file, file, pmd, vrm, 1);
    }
}
