package com.shiroha.mmdskin.ui.spatial.backend;

import com.shiroha.mmdskin.asset.catalog.ModelInfo;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.*;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import static com.shiroha.mmdskin.ui.spatial.backend.AvatarPortraitRenderer.Framing.*;
import static org.junit.jupiter.api.Assertions.*;

class AvatarLibraryAssetsTest {
    @TempDir Path dir;

    @Test void readsEachLegacyCropOnlyWhenItsDimensionsMatchTheRequest() throws Exception {
        String stamp = "unchanged-source-stamp";
        var file = dir.resolve(stamp + ".png");
        for (int[] size : new int[][]{{320,448},{480,448},{320,256},{480,256}}) {
            ImageIO.write(new BufferedImage(size[0],size[1],BufferedImage.TYPE_INT_ARGB), "png",file.toFile());
            assertEquals(size[0]==480 && size[1]==256,MenuAvatarCache.readCached(dir,stamp,HEADSHOT)!=null);
            assertEquals(size[0]==320 && size[1]==448,MenuAvatarCache.readCached(dir,stamp,FULL_BODY)!=null);
            assertTrue(Files.exists(file));
        }
    }

    @Test void bothCachedCropsCanBeReadRepeatedlyForTheSameModel() throws Exception {
        String stamp = "shared-model";
        for (var framing : AvatarPortraitRenderer.Framing.values()) {
            var png = new BufferedImage(framing.width, framing.height, BufferedImage.TYPE_INT_ARGB);
            ImageIO.write(png, "png", MenuAvatarCache.cacheFile(dir, stamp, framing).toFile());
        }
        for (var framing : java.util.List.of(HEADSHOT, FULL_BODY, HEADSHOT)) {
            var image = MenuAvatarCache.readCached(dir, stamp, framing);
            assertNotNull(image);
            assertEquals(framing.width,image.width());assertEquals(framing.height,image.height());
        }
    }

    @Test void readsBothVrmCreditSchemasWithoutInventingMissingAuthors() throws Exception {
        assertEquals("两人、Rue",vrmCredits("{\"VRMC_vrm\":{\"meta\":{\"authors\":[\"两人\",\" Rue \"]}}}"));
        assertEquals("Alix",vrmCredits("{\"VRM\":{\"meta\":{\"title\":\"Demo\",\"author\":\"Alix\"}}}"));
        assertEquals("",vrmCredits("{\"VRM\":{\"meta\":{\"author\":\"null\"}}}"));
        assertEquals("",vrmCredits("{\"VRM\":{\"meta\":{\"title\":\"Demo\"}}}"));
    }

    @Test void mmdCommentsOnlySupplyExplicitlyLabelledCredits() throws Exception {
        Path pmx = dir.resolve("model.pmx");
        try (var out = new DataOutputStream(Files.newOutputStream(pmx))) {
            out.writeBytes("PMX "); out.writeInt(0); out.writeByte(8); out.write(new byte[8]);
            for (String value : new String[]{"模型", "Model", "简介\n作者： 画师", ""}) {
                byte[] bytes = value.getBytes(StandardCharsets.UTF_16LE);
                out.writeInt(Integer.reverseBytes(bytes.length)); out.write(bytes);
            }
        }
        assertEquals("画师", AvatarCredits.read(new ModelInfo("model",dir.toString(),pmx.toString(),"model.pmx",false,false,Files.size(pmx))));
        Path pmd = dir.resolve("model.pmd");
        for (String comment : new String[]{"作者：テスト", "A free-form description"}) {
            try (var out = new DataOutputStream(Files.newOutputStream(pmd))) {
                out.writeBytes("Pmd"); out.write(new byte[24]);
                out.write(java.util.Arrays.copyOf(comment.getBytes(Charset.forName("windows-31j")),256));
            }
            assertEquals(comment.startsWith("作者")?"テスト":"", AvatarCredits.read(
                    new ModelInfo("model",dir.toString(),pmd.toString(),"model.pmd",true,false,Files.size(pmd))));
        }
    }

    private String vrmCredits(String extensions) throws Exception {
        byte[] json=("{\"asset\":{\"version\":\"2.0\"},\"extensions\":"+extensions+"}").getBytes(StandardCharsets.UTF_8);
        Path file=dir.resolve("model.vrm");
        try(var out=new DataOutputStream(Files.newOutputStream(file))){
            out.writeBytes("glTF");out.writeInt(Integer.reverseBytes(2));out.writeInt(Integer.reverseBytes(20+json.length));
            out.writeInt(Integer.reverseBytes(json.length));out.writeBytes("JSON");out.write(json);
        }
        return AvatarCredits.read(new ModelInfo("model",dir.toString(),file.toString(),"model.vrm",false,true,Files.size(file)));
    }
}
