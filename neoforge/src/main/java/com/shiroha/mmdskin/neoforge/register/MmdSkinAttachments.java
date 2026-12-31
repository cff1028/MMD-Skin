package com.shiroha.mmdskin.neoforge.register;

import com.mojang.serialization.Codec;
import java.util.function.Supplier;
import net.neoforged.neoforge.attachment.AttachmentType;
import net.neoforged.neoforge.registries.DeferredRegister;
import net.neoforged.neoforge.registries.NeoForgeRegistries;

/** Store model choices on the entity so NeoForge can persist and synchronize them. */
public class MmdSkinAttachments {
    public static final DeferredRegister<AttachmentType<?>> ATTACHMENT_TYPES = DeferredRegister.create(NeoForgeRegistries.ATTACHMENT_TYPES, "mmdskin");

    public static final Supplier<AttachmentType<String>> PLAYER_MMD_MODEL = ATTACHMENT_TYPES.register(
            "player_mmd_model", () -> AttachmentType.builder(() -> "").serialize(Codec.STRING).build()
    );
}
