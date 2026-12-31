package com.shiroha.mmdskin.ui.spatial.backend;

import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static com.shiroha.mmdskin.ui.spatial.backend.AvatarPortraitRenderer.*;
import static com.shiroha.mmdskin.ui.spatial.backend.AvatarPortraitRenderer.Framing.*;

class AvatarPortraitRendererTest {
    @Test void libraryShowsHeadAndShouldersWhileFullBodyIncludesBothFeetAndTransparentMargins() {
        // Upper body is green, head red and both legs blue in the modern skin atlas.
        int[] pixels=new int[64*64];Arrays.fill(pixels,0xFF00FF00);
        for(int y=0;y<16;y++) Arrays.fill(pixels,y*64,y*64+32,0xFFFF0000);
        for(int y=16;y<32;y++) Arrays.fill(pixels,y*64,y*64+16,0xFF0000FF);
        for(int y=48;y<64;y++) Arrays.fill(pixels,y*64+16,y*64+32,0xFF0000FF);
        var mesh=skin(new Texture(64,64,pixels),false,0);
        var image=render(mesh, HEADSHOT);
        assertEquals(480,image.width());assertEquals(256,image.height());
        int head=0, shoulders=0, legs=0, soft=0;
        for(int i=0;i<image.rgba().length;i+=4){
            int a=image.rgba()[i+3]&255;if(a==0)continue;
            if ((image.rgba()[i]&255)>150) head++;
            if ((image.rgba()[i+1]&255)>150) shoulders++;
            if ((image.rgba()[i+2]&255)>150) legs++;
            if(a<255)soft++;
        }
        assertTrue(head>image.width()*image.height()*.18);assertTrue(shoulders>500);assertEquals(0,legs);assertTrue(soft>100);
        assertTrue((image.rgba()[(image.height()*2/5*image.width()+image.width()/2)*4]&255)>150);

        var full = render(mesh, FULL_BODY);
        assertEquals(320,full.width());assertEquals(448,full.height());
        int minX=full.width(), minY=full.height(), maxX=-1, maxY=-1, feet=0;
        for (int y=0;y<full.height();y++) for (int x=0;x<full.width();x++) {
            int i=(y*full.width()+x)*4;
            if (full.rgba()[i+3]==0) continue;
            minX=Math.min(minX,x);maxX=Math.max(maxX,x);minY=Math.min(minY,y);maxY=Math.max(maxY,y);
            if (y>full.height()*.8 && (full.rgba()[i+2]&255)>150) feet++;
        }
        assertTrue(minX>0 && maxX<full.width()-1 && minY>0 && maxY<full.height()-1);
        assertTrue(maxY-minY>full.height()*.85);
        assertTrue(feet>100);
    }
    @Test void slimGeometryAndOuterLayersChangeTheCachedPixels() {
        int[] pixels=new int[64*64];Arrays.fill(pixels,0xFFFF0000);
        for(int y=0;y<16;y++)for(int x=32;x<64;x++)pixels[y*64+x]=0xFF00FF00;
        var texture=new Texture(64,64,pixels);
        for (Framing framing : Framing.values()) {
            var base=render(skin(texture,false,0),framing);var hat=render(skin(texture,false,64),framing);var slim=render(skin(texture,true,0),framing);
            assertNotEquals(base.key(),hat.key());assertNotEquals(base.key(),slim.key());
            assertEquals(base.key(),render(skin(texture,false,0),framing).key());
        }
    }
    @Test void hiddenDistantGeometryDoesNotShrinkVisibleModel() {
        float[] pos={-1,0,0,1,0,0,0,2,0,10000,10000,10000};float[] normals={0,0,1,0,0,1,0,0,1,0,0,1};
        var material=new Material(null,1,1,1,1);
        for (Framing framing : Framing.values()) {
            var first=render(new Mesh(pos,normals,new float[8],new int[]{0,1,2},List.of(new Part(0,3,material))),framing);
            var second=render(new Mesh(Arrays.copyOf(pos,9),Arrays.copyOf(normals,9),new float[6],new int[]{0,1,2},List.of(new Part(0,3,material))),framing);
            assertArrayEquals(first.rgba(),second.rgba());
        }
    }
    @Test void legacySkinAndTranslucentMaterialsRemainRenderable() {
        int[] legacy=new int[64*32];Arrays.fill(legacy,0xFFB08050);
        assertNotNull(render(skin(new Texture(64,32,legacy),false,0),FULL_BODY));
        float[] p={-1,0,0,1,0,0,0,2,0},n={0,0,1,0,0,1,0,0,1};
        var result=render(new Mesh(p,n,new float[6],new int[]{0,1,2},List.of(new Part(0,3,new Material(null,1,0,0,.5f)))),FULL_BODY);
        int maxAlpha=0;for(int i=3;i<result.rgba().length;i+=4)maxAlpha=Math.max(maxAlpha,result.rgba()[i]&255);
        assertEquals(128,maxAlpha);
        assertThrows(IllegalArgumentException.class,()->render(new Mesh(p,n,new float[6],new int[]{0,1,10},List.of(new Part(0,3,new Material(null,1,1,1,1)))),FULL_BODY));
    }
}
