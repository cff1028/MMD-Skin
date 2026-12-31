package com.shiroha.mmdskin.ui.spatial.backend;

import com.shiroha.mmdskin.renderer.runtime.model.shared.VrmMaterial;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class VrmPortraitMaterialTest {
    private static VrmPortraitMaterial material(String json, AvatarPortraitRenderer.Texture... slots) {
        var textures = new AvatarPortraitRenderer.Texture[11];
        System.arraycopy(slots, 0, textures, 0, slots.length);
        return new VrmPortraitMaterial(VrmMaterial.fromJson(json), textures);
    }
    private static float[] sample(VrmPortraitMaterial material, float light) {
        float[] rgba = new float[4];
        material.sample(0,0,1,0,1,1,1,1,light,rgba);
        return rgba;
    }

    @Test void disabledEffectsPreserveMtoonBaseAndMaskWithoutVertexAlphaOrEmission() {
        var textures=new AvatarPortraitRenderer.Texture[11];
        textures[0]=new AvatarPortraitRenderer.Texture(1,1,new int[]{0xff804020});
        var source=VrmMaterial.parse("""
                {"kind":"mtoon","shadingShiftMode":1,"alphaMode":"MASK",
                 "emissive":[4,3,2],"shadeColor":[1,1,1]}
                """);
        var disabled=new VrmPortraitMaterial(source,textures,false);
        float[] actual=new float[4];
        disabled.sample(0,0,1,0,0,0,0,0,1,actual);
        assertArrayEquals(new float[]{128/255f,64/255f,32/255f,1},actual,.00001f);
        disabled.sample(0,0,1,0,0,0,0,0,0,actual);
        assertArrayEquals(new float[]{0,0,0,1},actual,.00001f);
        assertTrue(sample(new VrmPortraitMaterial(source,textures,true),0)[0]>1.3f);
        textures[0]=new AvatarPortraitRenderer.Texture(1,1,new int[]{0x40804020});
        assertEquals(0,sample(disabled,1)[3]);
    }

    @Test void disabledEffectsGiveUnlitAndPbrBasicLightButRetainVertexColor() {
        for(String kind:new String[]{"unlit","pbr"}){
            var source=VrmMaterial.parse("{\"kind\":\""+kind+"\",\"alphaMode\":\"BLEND\",\"emissive\":[2,2,2]}");
            var disabled=new VrmPortraitMaterial(source,new AvatarPortraitRenderer.Texture[11],false);
            float[] actual=new float[4];
            disabled.sample(0,0,0,0,0,1,0,.5f,1,actual);
            assertArrayEquals(new float[]{0,1,0,.5f},actual,.00001f);
            disabled.sample(0,0,0,0,0,1,0,.5f,0,actual);
            assertArrayEquals(new float[]{0,0,0,.5f},actual,.00001f);
        }
    }

    @Test void emissionRemainsVisibleWithoutLightAndUsesLinearColor() {
        var m = material("{\"baseColor\":[0,0,0,1],\"emissive\":[0.5,0,0]}");
        float[] pixel = sample(m,0);
        assertEquals(.735357f,pixel[0],.0001f);
        assertEquals(0,pixel[1]);
        assertEquals(1,pixel[3]);
        assertArrayEquals(pixel,sample(m,1),.00001f);
    }
    @Test void unlitAndOpaqueIgnoreLightingAndTextureAlpha() {
        var m = material("{\"kind\":\"unlit\",\"baseColor\":[0.25,0.5,1,0]}",
                new AvatarPortraitRenderer.Texture(1,1,new int[]{0x00ffffff}));
        assertArrayEquals(sample(m,0),sample(m,1),.00001f);
        assertEquals(1,sample(m,0)[3]);
    }
    @Test void legacyMtoonMissingShadeTextureCannotBrightenDarkBase() {
        var dark = new AvatarPortraitRenderer.Texture(1,1,new int[]{0xff202020});
        var m = material("""
                {"kind":"mtoon","shadingShiftMode":1,"shadeColor":[0.93,0.62,0.71]}
                """,dark);
        assertArrayEquals(new float[]{32/255f,32/255f,32/255f,1},sample(m,.5f),.00001f);
    }
    @Test void legacyMtoonExplicitBrightShadeTextureIsLimitedPerChannel() {
        var dark = new AvatarPortraitRenderer.Texture(1,1,new int[]{0xff203040});
        var bright = new AvatarPortraitRenderer.Texture(1,1,new int[]{0xffdddddd});
        var m = material("""
                {"kind":"mtoon","shadingShiftMode":1,"shadeColor":[0.93,0.62,0.71]}
                """,dark,null,null,bright);
        assertArrayEquals(new float[]{32/255f,48/255f,64/255f,1},sample(m,.5f),.00001f);
    }
    @Test void legacyMtoonClampPrecedesHdrEmission() {
        var m = material("""
                {"kind":"mtoon","shadingShiftMode":1,"baseColor":[0,0,0,1],
                 "shadeColor":[0.93,0.62,0.71],"emissive":[2,0.5,0]}
                """);
        float[] pixel = sample(m,.5f);
        assertEquals(1.353256f,pixel[0],.00001f);
        assertEquals(.735357f,pixel[1],.00001f);
        assertEquals(0,pixel[2]);
        assertArrayEquals(sample(m,0),pixel,.00001f);
    }
    @Test void mtoonOneKeepsShadeColorsBrighterThanBase() {
        var m = material("""
                {"kind":"mtoon","baseColor":[0,0,0,1],"shadeColor":[0.93,0.62,0.71]}
                """);
        float[] pixel = sample(m,.5f);
        assertTrue(pixel[0]>.6f);
        assertTrue(pixel[1]>.5f);
        assertTrue(pixel[2]>.5f);
    }
    @Test void maskUsesFactorTimesTextureAndBlendPreservesPartialAlpha() {
        var texture=new AvatarPortraitRenderer.Texture(1,1,new int[]{0x80ffffff});
        assertEquals(0,sample(material("{\"alphaMode\":\"MASK\",\"alphaCutoff\":0.4,\"baseColor\":[1,1,1,0.5]}",texture),1)[3]);
        assertEquals(1,sample(material("{\"alphaMode\":\"MASK\",\"alphaCutoff\":0.2,\"baseColor\":[1,1,1,0.5]}",texture),1)[3]);
        assertEquals(128/510f,sample(material("{\"alphaMode\":\"BLEND\",\"baseColor\":[1,1,1,0.5]}",texture),1)[3],.00001f);
    }
    @Test void bothMtoonVersionsIgnoreZeroAlphaAndNonwhiteVertexRgb() {
        var texture = new AvatarPortraitRenderer.Texture(1,1,new int[]{0xff80c040});
        for (int legacy : new int[]{0,1}) {
            var m = material("{\"kind\":\"mtoon\",\"alphaMode\":\"MASK\",\"shadingShiftMode\":" + legacy
                    + ",\"shadeColor\":[0.3,0.5,0.7]}",texture);
            for (float light : new float[]{.5f,1}) {
                float[] actual = new float[4];
                m.sample(0,0,1,0,.2f,.08f,0,0,light,actual);
                assertArrayEquals(sample(m,light),actual,.00001f);
                assertEquals(1,actual[3]);
            }
        }
    }
    @Test void bothMtoonVersionsKeepAuthoredMaskWithZeroVertexAlpha() {
        var texture = new AvatarPortraitRenderer.Texture(1,1,new int[]{0x80ffffff});
        for (int legacy : new int[]{0,1}) {
            String json = "{\"kind\":\"mtoon\",\"alphaMode\":\"MASK\",\"shadingShiftMode\":" + legacy
                    + ",\"baseColor\":[1,1,1,0.8],\"alphaCutoff\":0.4}";
            float[] actual = new float[4];
            material(json,texture).sample(0,0,1,0,0,0,0,0,1,actual);
            assertEquals(1,actual[3]);
            material(json.replace(":0.4",":0.5"),texture).sample(0,0,1,0,0,0,0,0,1,actual);
            assertEquals(0,actual[3]);
        }
    }
    @Test void bothMtoonVersionsKeepAuthoredBlendWithZeroVertexAlpha() {
        var texture = new AvatarPortraitRenderer.Texture(1,1,new int[]{0x80ffffff});
        for (int legacy : new int[]{0,1}) {
            var m = material("{\"kind\":\"mtoon\",\"alphaMode\":\"BLEND\",\"shadingShiftMode\":" + legacy
                    + ",\"baseColor\":[1,1,1,0.8]}",texture);
            float[] actual = new float[4];
            m.sample(0,0,1,0,0,0,0,0,1,actual);
            assertEquals(128/255f*.8f,actual[3],.00001f);
        }
    }
    @Test void pbrAndUnlitStillUseVertexRgbAndAlpha() {
        for (String kind : new String[]{"pbr","unlit"}) {
            String json = "{\"kind\":\"" + kind + "\",\"alphaMode\":\"BLEND\",\"baseColor\":[1,1,1,1]}";
            float[] expected = sample(material(json.replace("[1,1,1,1]","[0,1,0,0.5]")),1);
            float[] actual = new float[4];
            material(json).sample(0,0,1,0,0,1,0,.5f,1,actual);
            assertArrayEquals(expected,actual,.00001f);
            material(json.replace("BLEND","MASK")).sample(0,0,1,0,1,1,1,0,1,actual);
            assertEquals(0,actual[3]);
        }
    }
    @Test void uv1ClampAndTransformUseTheImportedSampler() {
        var texture=new AvatarPortraitRenderer.Texture(2,1,new int[]{0xffff0000,0xff0000ff});
        var m=material("{\"kind\":\"unlit\",\"textures\":{\"baseColor\":{\"texCoord\":1,\"wrapS\":33071}}}",texture);
        float[] pixel=sample(m,1);
        assertEquals(0,pixel[0]);assertEquals(1,pixel[2],.00001f);
        m=material("{\"kind\":\"unlit\",\"textures\":{\"baseColor\":{\"texCoord\":1,\"offset\":[-1,0]}}}",texture);
        pixel=sample(m,1);
        assertEquals(1,pixel[0],.00001f);assertEquals(0,pixel[2]);
    }
    @Test void softwareRasterizerIncludesEmissiveVrmData() {
        var vrm=material("{\"baseColor\":[0,0,0,1],\"emissive\":[1,0,0]}");
        var m=new AvatarPortraitRenderer.Material(null,0,0,0,1,vrm);
        var mesh=new AvatarPortraitRenderer.Mesh(new float[]{-1,-1,0,1,-1,0,0,1,0},
                new float[]{0,0,1,0,0,1,0,0,1},new float[6],new int[]{0,1,2},
                java.util.List.of(new AvatarPortraitRenderer.Part(0,3,m)));
        byte[] rgba=AvatarPortraitRenderer.render(mesh, AvatarPortraitRenderer.Framing.FULL_BODY).rgba();
        int red=0;
        for(int i=0;i<rgba.length;i+=4)if((rgba[i+3]&255)>200){assertEquals(255,rgba[i]&255);assertEquals(0,rgba[i+1]&255);red++;}
        assertTrue(red>100);
    }
}
