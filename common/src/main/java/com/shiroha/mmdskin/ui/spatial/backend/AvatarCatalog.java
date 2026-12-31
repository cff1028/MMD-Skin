package com.shiroha.mmdskin.ui.spatial.backend;

import com.shiroha.mmdskin.asset.catalog.ModelInfo;
import com.shiroha.mmdskin.ui.selector.application.ModelSelectionApplicationService.ModelCard;
import com.shiroha.mmdskin.ui.spatial.lumen.model.AvatarEntry;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

final class AvatarCatalog {
    private AvatarCatalog() {}

    static List<AvatarEntry> entries(List<ModelCard> cards, List<ModelInfo> models) {
        Map<String, ModelInfo> byName = new HashMap<>();
        for (ModelInfo model : models) byName.put(model.getFolderName(), model);
        List<AvatarEntry> entries = new ArrayList<>(cards.size());
        for (ModelCard card : cards) {
            ModelInfo model = byName.get(card.displayName());
            // A removed or temporarily unavailable asset must not be mislabeled as MMD.
            String kind = !card.configurable() ? "原版" : model == null ? "模型" : model.getFormatDescription();
            String subtitle = !card.configurable() ? "Minecraft 玩家模型"
                    : model == null ? "本地模型 · 文件暂不可用" : "本地 " + kind + " 模型";
            entries.add(new AvatarEntry(card.displayName(), card.displayName(), subtitle, kind, entries.size() % 6, false));
        }
        return List.copyOf(entries);
    }
}
