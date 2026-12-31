package com.shiroha.mmdskin.ui.selector.port;

import com.shiroha.mmdskin.ui.selector.application.MaterialVisibilityApplicationService.MaterialEntryState;
import com.shiroha.mmdskin.ui.selector.application.MaterialVisibilityApplicationService.MaterialScreenContext;

import java.util.List;
import java.util.Optional;
import java.util.Set;

public interface MaterialVisibilityGateway {
    Optional<MaterialScreenContext> createPlayerContext();

    List<MaterialEntryState> loadMaterials(MaterialScreenContext context);

    void setAllVisible(long modelHandle, boolean visible);

    void setMaterialVisible(long modelHandle, int materialIndex, boolean visible);

    void saveHiddenMaterials(String configModelName, Set<Integer> hiddenMaterials);
}
