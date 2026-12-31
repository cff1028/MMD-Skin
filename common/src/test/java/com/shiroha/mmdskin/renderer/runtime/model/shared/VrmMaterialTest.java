package com.shiroha.mmdskin.renderer.runtime.model.shared;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class VrmMaterialTest {
    @Test void pmxAndMalformedNativeMetadataDoNotBecomeVrm() {
        assertNull(VrmMaterial.parse(""));
        assertNull(VrmMaterial.parse(null));
        assertNull(VrmMaterial.parse("[1,2]"));
        assertNull(VrmMaterial.parse("{"));
        assertNull(VrmMaterial.parse("{\"version\":2}"));
    }

    @Test void mtoonDefaultsMatchVrmOneAndNoTextureIsAccidentallyEnabled() {
        VrmMaterial material = VrmMaterial.parse("{\"kind\":\"mtoon\"}");
        assertNotNull(material);
        assertArrayEquals(new float[]{0,0,0}, material.shadeColor);
        assertEquals(.9f, material.toony);
        assertEquals(0, material.outlineMode);
        assertEquals(0, material.outlineWidth);
        assertEquals(0, material.textureMask());
        assertEquals(2, material.cullMode);
        assertEquals(2, material.uvAnimationMaskChannel);
        assertEquals(1, material.outlineWidthTextureChannel);
        assertTrue(material.depthWrite());
    }

    @Test void alphaModeAndTransparentZWritePreserveDifferentPasses() {
        VrmMaterial blend = VrmMaterial.parse("{\"alphaMode\":\"BLEND\",\"baseColor\":[1,1,1,0.3]}");
        assertTrue(blend.blended());
        assertFalse(blend.depthWrite());
        assertEquals(3000, blend.renderQueue);
        assertEquals(.3f, blend.baseColor[3]);
        assertTrue(VrmMaterial.parse("{\"alphaMode\":\"BLEND\",\"transparentWithZWrite\":true}").depthWrite());
        VrmMaterial mask = VrmMaterial.parse("{\"alphaMode\":\"MASK\",\"alphaCutoff\":0.23}");
        assertEquals(1, mask.alphaMode);
        assertEquals(.23f, mask.alphaCutoff);
        assertTrue(mask.depthWrite());
        assertEquals(2450, mask.renderQueue);
    }

    @Test void textureSlotsKeepIndependentTransformsSamplersAndCoordinates() {
        VrmMaterial material = VrmMaterial.parse("""
                {"textures":{"baseColor":{"image":2,"path":"a.png","texCoord":1,"offset":[0.2,0.3],"scale":[2,3],"rotation":0.4,"wrapS":33071,"wrapT":33648,"minFilter":9984,"magFilter":9728},
                  "emissive":{"image":2,"path":"a.png","offset":[0.5,0.6]}}}
                """);
        assertEquals(3, material.textureMask());
        VrmMaterial.TextureInfo base = material.textures[0], emission = material.textures[1];
        assertEquals(1, base.texCoord);
        assertArrayEquals(new float[]{.2f,0.3f}, base.offset);
        assertArrayEquals(new float[]{2,3}, base.scale);
        assertEquals(.4f, base.rotation);
        assertEquals(33071, base.wrapS);
        assertEquals(33648, base.wrapT);
        assertEquals(9984, base.minFilter);
        assertEquals(9728, base.magFilter);
        assertEquals(0, emission.texCoord);
        assertArrayEquals(new float[]{1,1}, emission.scale);
        assertArrayEquals(new float[]{.5f,0.6f}, emission.offset);
    }

    @Test void invalidOptionalFieldsHaveFiniteSafeDefaultsAndDoNotDropMaterial() {
        VrmMaterial material = VrmMaterial.parse("""
                {"toony":100,"roughness":-1,"emissiveStrength":-2,"normalScale":1e100,
                 "baseColor":[0.4,null,"bad",1e100],"textures":{"normal":{"wrapS":0,"minFilter":-5}}}
                """);
        assertNotNull(material);
        assertEquals(1, material.toony);
        assertEquals(0, material.roughness);
        assertEquals(0, material.emissiveStrength);
        assertEquals(1, material.normalScale);
        assertArrayEquals(new float[]{.4f,1,1,1}, material.baseColor);
        assertEquals(10497, material.textures[2].wrapS);
        assertEquals(9987, material.textures[2].minFilter);
    }

    @Test void legacyMtoonChannelAndCullingMetadataArePreserved() {
        VrmMaterial material = VrmMaterial.parse("""
                {"kind":"mtoon","cullMode":1,"outlineMode":2,"outlineWidth":0.005,
                 "uvAnimationMaskChannel":0,"outlineWidthTextureChannel":0,
                 "shadingShiftMode":1,"shadingGradeRate":0.4,"hasExpressions":true}
                """);
        assertEquals(1, material.cullMode);
        assertEquals(2, material.outlineMode);
        assertEquals(.005f, material.outlineWidth);
        assertEquals(0, material.uvAnimationMaskChannel);
        assertEquals(0, material.outlineWidthTextureChannel);
        assertEquals(1, material.shadingShiftMode);
        assertEquals(.4f, material.shadingGradeRate);
        assertTrue(material.hasExpressions);
    }
}
