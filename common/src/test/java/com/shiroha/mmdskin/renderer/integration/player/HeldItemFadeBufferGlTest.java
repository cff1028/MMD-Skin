package com.shiroha.mmdskin.renderer.integration.player;

import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.blaze3d.vertex.VertexFormatElement;
import com.mojang.blaze3d.vertex.VertexSorting;
import com.shiroha.mmdskin.compat.vr.VrGlCompat;
import com.shiroha.mmdskin.ui.spatial.render.NanoVgGlState;
import net.minecraft.client.renderer.RenderType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.lwjgl.opengl.GL;
import org.lwjgl.system.MemoryStack;

import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.opengl.ARBImaging.GL_BLEND_COLOR;
import static org.lwjgl.opengl.GL33C.*;

@EnabledIfSystemProperty(named = "mmdskin.test.gl", matches = "true")
class HeldItemFadeBufferGlTest {
    @Test void completeItemImagePreservesOcclusionMaterialsAndRenderState() {
        assertTrue(glfwInit());
        glfwWindowHint(GLFW_VISIBLE, GLFW_FALSE);
        glfwWindowHint(GLFW_CONTEXT_VERSION_MAJOR, 3);
        glfwWindowHint(GLFW_CONTEXT_VERSION_MINOR, 3);
        glfwWindowHint(GLFW_OPENGL_PROFILE, GLFW_OPENGL_CORE_PROFILE);
        long window = glfwCreateWindow(64, 48, "Held-item composition regression", 0, 0);
        assertNotEquals(0, window);
        try {
            glfwMakeContextCurrent(window);GL.createCapabilities();
            if (!RenderSystem.isOnRenderThread()) RenderSystem.initRenderThread();
            // Raw-GL tests use separate contexts while Minecraft's state cache lives for
            // the whole JVM. This driver can retain a false depth-write flag across the
            // context switch; force both cache and driver to agree before clearing depth.
            RenderSystem.depthMask(false);
            RenderSystem.depthMask(true);
            assertTrue(glGetBoolean(GL_DEPTH_WRITEMASK), "Fresh fixture must be able to clear scene depth");
            try (Fixture fixture = new Fixture()) {
                selfOcclusion(fixture);
                materials(fixture);
                clippingAndState(fixture);
                formats(fixture);
                untouchedBackground(fixture);
                noUncoveredFragments(fixture);
            }
            assertEquals(GL_NO_ERROR, glGetError());
        } finally {
            HeldItemFadeTarget.release();
            glfwMakeContextCurrent(0);GL.setCapabilities(null);
            glfwDestroyWindow(window);glfwTerminate();
        }
    }

    private static void selfOcclusion(Fixture f) {
        for (int depth : new int[]{GL_DEPTH24_STENCIL8, GL_DEPTH_COMPONENT32F, 0}) {
            try (Source source = new Source(GL_RGBA8, depth, 0, false)) {
                for (float fade : new float[]{.05f, .25f, .5f, .75f, 1}) {
                    source.clear(0,0,1,.25f);seedState();
                    f.render(fade, batch -> {
                        quad(batch.getBuffer(f.base), .5f, 0,240,0,255);
                        quad(batch.getBuffer(f.base), 0, 240,60,20,255);
                    });
                    near(new float[]{240/255f*fade,60/255f*fade,1-fade+20/255f*fade}, source.pixel(32,28), .012f);
                    near(new float[]{0,0,1}, source.pixel(12,8), .005f);
                    if (depth != 0) assertEquals(1,source.depth(32,28),1e-6,"Scene depth must stay unchanged");
                    assertState(f);
                }
            }
        }
    }

    private static void materials(Fixture f) {
        try (Source source = new Source(GL_RGBA8,GL_DEPTH_COMPONENT32F,0,false)) {
            source.clear(0,0,1,1);
            f.render(.5f,batch -> quad(batch.getBuffer(f.translucent),0,240,60,20,128));
            float a=.5f*128/255f;
            near(new float[]{240/255f*a,60/255f*a,1-a+20/255f*a},source.pixel(32,28),.012f);
            source.clear(0,0,1,1);
            f.render(.5f,batch -> {
                quad(batch.getBuffer(f.base),0,80,80,80,255);
                quad(batch.getBuffer(f.foil),0,80,80,80,255);
            });
            float full=80/255f+(80/255f*.7f)*(80/255f*.7f);
            near(new float[]{full*.5f,full*.5f,.5f+full*.5f},source.pixel(32,28),.015f);
            assertEquals(.7f,RenderSystem.getShaderGlintAlpha(),1e-6,"Foil must not fade twice");
        }
    }

    private static void clippingAndState(Fixture f) {
        try (Source source = new Source(GL_RGBA8,GL_DEPTH24_STENCIL8,0,true)) {
            source.clear(0,0,1,.25f);
            float[] other=source.pixel(32,28,GL_COLOR_ATTACHMENT1);
            seedState();
            RenderSystem.colorMask(false,true,true,false);
            RenderSystem.enableScissor(8,4,16,32);
            VrGlCompat.setDepthRange(0,.02);
            glBlendEquationSeparate(GL_FUNC_REVERSE_SUBTRACT,GL_FUNC_REVERSE_SUBTRACT);
            f.render(.5f,batch -> {
                quad(batch.getBuffer(f.base),.5f,0,240,0,255);
                quad(batch.getBuffer(f.base),0,240,60,20,255);
            });
            near(new float[]{0,30/255f,.5f+10/255f,.25f},source.pixel(16,28),.012f);
            near(new float[]{0,0,1,.25f},source.pixel(32,28),.005f);
            near(new float[]{0,0,1,.25f},source.pixel(2,2),.005f);
            near(other,source.pixel(32,28,GL_COLOR_ATTACHMENT1),.005f);
            assertArrayEquals(new int[]{GL_COLOR_ATTACHMENT0,GL_COLOR_ATTACHMENT1},
                    new int[]{glGetInteger(GL_DRAW_BUFFER0),glGetInteger(GL_DRAW_BUFFER1)});
            assertTrue(glIsEnabled(GL_SCISSOR_TEST));
            assertEquals(GL_FUNC_REVERSE_SUBTRACT,glGetInteger(GL_BLEND_EQUATION_RGB));
            assertEquals(.02,VrGlCompat.captureDepthRange().far(),1e-6);
            try (MemoryStack stack=MemoryStack.stackPush()) {
                var mask=stack.malloc(4);glGetBooleanv(GL_COLOR_WRITEMASK,mask);
                assertEquals(0,mask.get(0));assertEquals(1,mask.get(1));
                assertEquals(1,mask.get(2));assertEquals(0,mask.get(3));
            }
            int target=glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING);
            assertThrows(IllegalStateException.class,()->HeldItemFadeTarget.compose(.5f,bind->{
                bind.run();throw new IllegalStateException("special-item failure");
            }));
            assertEquals(target,glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING));
            assertEquals(.02,VrGlCompat.captureDepthRange().far(),1e-6);
            RenderSystem.disableScissor();RenderSystem.colorMask(true,true,true,true);
            VrGlCompat.setDepthRange(0,1);
        }
    }

    private static void formats(Fixture f) {
        for (boolean encode : new boolean[]{false,true}) {
            try (Source source=new Source(GL_SRGB8_ALPHA8,GL_DEPTH_COMPONENT32F,0,false)) {
                if(encode)glEnable(GL_FRAMEBUFFER_SRGB);else glDisable(GL_FRAMEBUFFER_SRGB);
                source.clear(.2f,.4f,.6f,.3f);
                float[] before=source.pixel(32,28);
                f.render(.37f,batch->{});
                near(before,source.pixel(32,28),.006f);
                assertEquals(encode,glIsEnabled(GL_FRAMEBUFFER_SRGB));
            }
        }
        glDisable(GL_FRAMEBUFFER_SRGB);
        try (Source source=new Source(GL_RGBA16F,GL_DEPTH_COMPONENT32F,0,false)) {
            source.clear(2,.4f,.6f,.3f);
            f.render(.5f,batch->{});
            near(new float[]{2,.4f,.6f,.3f},source.pixel(32,28),.003f);
        }
        if(glGetInteger(GL_MAX_SAMPLES)>=4) {
            try(Source source=new Source(GL_RGBA8,GL_DEPTH24_STENCIL8,4,false)) {
                source.clear(0,0,1,1);
                f.render(.5f,batch->{
                    quad(batch.getBuffer(f.base),.5f,0,240,0,255);
                    quad(batch.getBuffer(f.base),0,240,60,20,255);
                });
                near(new float[]{120/255f,30/255f,.5f+10/255f},source.pixel(32,28),.012f);
                assertEquals(GL_NO_ERROR,glGetError());
            }
        }
    }

    /** An independent geometry oracle, never a color/alpha difference derived from the compositor. */
    private static boolean localItemCovers(int x,int y) {
        return x>=16&&x<32&&y>=12&&y<28 && !(x<24&&y<20);
    }

    private static void untouchedBackground(Fixture f) {
        for(int format:new int[]{GL_RGBA8,GL_SRGB8_ALPHA8})for(boolean encode:new boolean[]{false,true}) {
            if(encode)glEnable(GL_FRAMEBUFFER_SRGB);else glDisable(GL_FRAMEBUFFER_SRGB);
            for(int samples:glGetInteger(GL_MAX_SAMPLES)>=4?new int[]{0,4}:new int[]{0}) {
                try(Source source=new Source(format,GL_DEPTH24_STENCIL8,samples,false)) {
                    for(boolean poison:new boolean[]{false,true})for(float fade:new float[]{.05f,.5f,.95f}) {
                        Runnable copiedSceneTransform=()->{
                            if(poison)glClearBufferfv(GL_COLOR,0,new float[]{.015f,.025f,.04f,.125f});
                        };
                        String scenario="format="+format+", sRGB="+encode+", samples="+samples+", poison="+poison+", fade="+fade;
                        source.pattern();byte[] before=source.image();
                        f.render(fade,batch->{},copiedSceneTransform);
                        assertArrayEquals(before,source.image(),"Empty batch: "+scenario);
                        assertExtraTextureState(f);

                        for(RenderType type:new RenderType[]{f.base,f.translucent,f.noDepth}) {
                            source.pattern();before=source.image();
                            f.render(fade,batch->localQuad(batch.getBuffer(type),type==f.base?255:128),copiedSceneTransform);
                            byte[] after=source.image();
                            assertBackgroundEqual(before,after,scenario+", material="+type);
                            assertSomeItemChanged(before,after,scenario);
                            assertExtraTextureState(f);
                        }
                        source.pattern();before=source.image();
                        f.render(fade,batch->{
                            localQuad(batch.getBuffer(f.base),255);
                            localQuad(batch.getBuffer(f.foil),255);
                        },copiedSceneTransform);
                        assertBackgroundEqual(before,source.image(),"Foil: "+scenario);
                        assertExtraTextureState(f);

                        source.pattern();source.sceneDepth(.25f);before=source.image();
                        f.render(fade,batch->localQuad(batch.getBuffer(f.base),255),copiedSceneTransform);
                        assertArrayEquals(before,source.image(),"Fully occluded: "+scenario);
                        if(samples==0)assertEquals(.25f,source.depth(24,24),1e-6,"Item composition must preserve scene depth");
                        assertExtraTextureState(f);
                    }
                }
            }
        }
        glDisable(GL_FRAMEBUFFER_SRGB);
    }

    /** Color equality alone could pass even if a fullscreen pass needlessly rewrites every pixel. */
    private static void noUncoveredFragments(Fixture f) {
        try(Source source=new Source(GL_RGBA8,GL_DEPTH_COMPONENT32F,0,false)) {
            for(boolean poison:new boolean[]{false,true}) {
                Runnable copiedSceneTransform=()->{
                    if(poison)glClearBufferfv(GL_COLOR,0,new float[]{.015f,.025f,.04f,.125f});
                };
                source.pattern();byte[] before=source.image();
                assertZeroSamples(()->f.render(.5f,batch->{},copiedSceneTransform),"Empty batch");
                assertArrayEquals(before,source.image());

                source.pattern();before=source.image();
                // This scissor lies inside the viewport but outside the item rectangle.
                RenderSystem.enableScissor(9,5,5,5);
                assertZeroSamples(()->f.render(.5f,batch->localQuad(batch.getBuffer(f.base),255),copiedSceneTransform),"Uncovered scissor");
                assertArrayEquals(before,source.image());
                RenderSystem.disableScissor();

                source.pattern();source.sceneDepth(.25f);before=source.image();
                assertZeroSamples(()->f.render(.5f,batch->localQuad(batch.getBuffer(f.base),255),copiedSceneTransform),"Depth-occluded item");
                assertArrayEquals(before,source.image());
                assertExtraTextureState(f);
            }
        }
    }

    private static void assertZeroSamples(Runnable draw,String scenario) {
        int query=glGenQueries();
        try {
            glBeginQuery(GL_SAMPLES_PASSED,query);
            try {draw.run();} finally {glEndQuery(GL_SAMPLES_PASSED);}
            assertEquals(0,glGetQueryObjectui(query,GL_QUERY_RESULT),scenario+" must not submit uncovered fragments");
        } finally {glDeleteQueries(query);}
    }

    private static void assertBackgroundEqual(byte[] before,byte[] after,String scenario) {
        for(int y=0;y<48;y++)for(int x=0;x<64;x++)if(!localItemCovers(x,y)) {
            int offset=(y*64+x)*4;
            for(int channel=0;channel<4;channel++)assertEquals(before[offset+channel],after[offset+channel],
                    scenario+", uncovered pixel ("+x+","+y+") channel "+channel);
        }
    }

    private static void assertSomeItemChanged(byte[] before,byte[] after,String scenario) {
        for(int y=12;y<28;y++)for(int x=16;x<32;x++)if(localItemCovers(x,y)) {
            int offset=(y*64+x)*4;
            for(int channel=0;channel<3;channel++)if(before[offset+channel]!=after[offset+channel])return;
        }
        fail("The visible item must still render: "+scenario);
    }

    private static void seedState() {
        RenderSystem.disableBlend();RenderSystem.blendFuncSeparate(GL_ONE,GL_ZERO,GL_ONE,GL_ZERO);
        RenderSystem.depthFunc(GL_GREATER);RenderSystem.depthMask(false);
        RenderSystem.setShaderColor(.2f,.4f,.6f,.8f);RenderSystem.setShaderGlintAlpha(.7f);
        glBlendColor(.1f,.2f,.3f,.4f);
    }
    private static void assertState(Fixture f) {
        assertFalse(glIsEnabled(GL_BLEND));assertEquals(GL_ONE,glGetInteger(GL_BLEND_SRC_RGB));
        assertEquals(GL_ZERO,glGetInteger(GL_BLEND_DST_RGB));assertEquals(GL_GREATER,glGetInteger(GL_DEPTH_FUNC));
        assertFalse(glGetBoolean(GL_DEPTH_WRITEMASK));assertEquals(.7f,RenderSystem.getShaderGlintAlpha(),1e-6);
        assertArrayEquals(new float[]{.2f,.4f,.6f,.8f},RenderSystem.getShaderColor(),1e-6f);
        float[] color=new float[4];glGetFloatv(GL_BLEND_COLOR,color);
        assertArrayEquals(new float[]{.1f,.2f,.3f,.4f},color,1e-6f);
        assertEquals(f.texture,glGetInteger(GL_TEXTURE_BINDING_2D));
        assertExtraTextureState(f);
        int[] viewport=new int[4];glGetIntegerv(GL_VIEWPORT,viewport);
        assertArrayEquals(new int[]{8,4,32,32},viewport);assertEquals(GL_NO_ERROR,glGetError());
    }
    private static void assertExtraTextureState(Fixture f) {
        int active=glGetInteger(GL_ACTIVE_TEXTURE);
        try {
            glActiveTexture(GL_TEXTURE1);
            assertEquals(f.extraTexture,glGetInteger(GL_TEXTURE_BINDING_2D),"The before-image texture must not leak into unit 1");
            assertEquals(f.extraSampler,glGetIntegeri(GL_SAMPLER_BINDING,1),"Unit 1 sampler must be restored");
        } finally {glActiveTexture(active);}
    }
    private static void near(float[] expected,float[] actual,float tolerance) {
        for(int i=0;i<expected.length;i++)assertEquals(expected[i],actual[i],tolerance,"channel "+i);
    }
    private static void quad(VertexConsumer v,float z,int r,int g,int b,int a) {
        for(float[] xy:new float[][]{{-1,-1},{1,-1},{1,1},{-1,1}})
            v.addVertex(xy[0],xy[1],z).setColor(r,g,b,a).setUv((xy[0]+1)/2,(xy[1]+1)/2);
    }
    private static void localQuad(VertexConsumer v,int alpha) {
        for(float[] xy:new float[][]{{-.5f,-.5f},{.5f,-.5f},{.5f,.5f},{-.5f,.5f}})
            v.addVertex(xy[0],xy[1],0).setColor(240,60,20,alpha).setUv(xy[0]+.5f,xy[1]+.5f);
    }

    private static final class Fixture implements AutoCloseable {
        final VertexFormat format=VertexFormat.builder().add("Position",VertexFormatElement.POSITION)
                .add("Color",VertexFormatElement.COLOR).add("UV0",VertexFormatElement.UV0).build();
        final int program=program(),texture=glGenTextures(),extraTexture=glGenTextures(),extraSampler=glGenSamplers();
        final RenderType base=type("opaque",false,false),translucent=type("translucent",true,false),foil=type("foil",true,true),
                noDepth=type("no_depth_write",true,false,false);
        Fixture() {
            RenderSystem.activeTexture(GL_TEXTURE1);GlStateManager._bindTexture(extraTexture);
            glTexImage2D(GL_TEXTURE_2D,0,GL_RGBA8,1,1,0,GL_RGBA,GL_UNSIGNED_BYTE,0L);
            glSamplerParameteri(extraSampler,GL_TEXTURE_MIN_FILTER,GL_NEAREST);
            glSamplerParameteri(extraSampler,GL_TEXTURE_MAG_FILTER,GL_NEAREST);
            glBindSampler(1,extraSampler);
            RenderSystem.activeTexture(GL_TEXTURE0);GlStateManager._bindTexture(texture);
            glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MIN_FILTER,GL_NEAREST);glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MAG_FILTER,GL_NEAREST);
            try(MemoryStack stack=MemoryStack.stackPush()) {
                glTexImage2D(GL_TEXTURE_2D,0,GL_RGBA8,2,2,0,GL_RGBA,GL_UNSIGNED_BYTE,
                        stack.bytes((byte)255,(byte)255,(byte)255,(byte)0,
                                (byte)255,(byte)255,(byte)255,(byte)255,
                                (byte)255,(byte)255,(byte)255,(byte)255,
                                (byte)255,(byte)255,(byte)255,(byte)255));
            }
            RenderSystem.disableCull();RenderSystem.setShaderGlintAlpha(.7f);
        }
        RenderType type(String name,boolean blend,boolean glint) {
            return type(name,blend,glint,!glint);
        }
        RenderType type(String name,boolean blend,boolean glint,boolean depthWrite) {
            return new RenderType(name,format,VertexFormat.Mode.QUADS,256,false,false,()->{
                glBindFramebuffer(GL_DRAW_FRAMEBUFFER,0); // Simulate RenderType output-target selection.
                RenderSystem.enableDepthTest();RenderSystem.depthFunc(glint?GL_EQUAL:GL_LEQUAL);
                RenderSystem.depthMask(depthWrite);RenderSystem.colorMask(true,true,true,true);
                if(blend) {
                    RenderSystem.enableBlend();
                    RenderSystem.blendFuncSeparate(glint?GL_SRC_COLOR:GL_SRC_ALPHA,
                            glint?GL_ONE:GL_ONE_MINUS_SRC_ALPHA,GL_ONE,GL_ONE_MINUS_SRC_ALPHA);
                } else RenderSystem.disableBlend();
            },()->{}){};
        }
        void render(float fade,Consumer<HeldItemFadeBuffer> vertices) {
            render(fade,vertices,()->{});
        }
        void render(float fade,Consumer<HeldItemFadeBuffer> vertices,Runnable copiedSceneTransform) {
            try(HeldItemFadeBuffer batch=new HeldItemFadeBuffer(fade)) {
                vertices.accept(batch);
                HeldItemFadeTarget.compose(fade,target->batch.finish((type,mesh)->
                        HeldItemFadeBuffer.drawLayer(type,target,()->{
                            GlStateManager._glUseProgram(program);
                            glUniform1i(glGetUniformLocation(program,"image"),0);
                            glUniform1f(glGetUniformLocation(program,"glow"),type==foil?RenderSystem.getShaderGlintAlpha():1);
                            glBindFramebuffer(GL_DRAW_FRAMEBUFFER,0); // Simulate Iris Shader.apply selecting another FBO.
                            target.run();
                            BufferUploader.draw(mesh);
                        }),VertexSorting.DISTANCE_TO_ORIGIN),copiedSceneTransform);
            }
        }
        @Override public void close() {
            HeldItemFadeTarget.release();GlStateManager._glUseProgram(0);glDeleteProgram(program);
            GlStateManager._deleteTexture(texture);format.getImmediateDrawVertexBuffer().close();BufferUploader.invalidate();
            RenderSystem.activeTexture(GL_TEXTURE1);GlStateManager._bindTexture(0);
            GlStateManager._deleteTexture(extraTexture);glBindSampler(1,0);glDeleteSamplers(extraSampler);
            RenderSystem.activeTexture(GL_TEXTURE0);
            RenderSystem.depthFunc(GL_LEQUAL);RenderSystem.depthMask(true);RenderSystem.setShaderColor(1,1,1,1);
            RenderSystem.setShaderGlintAlpha(1);
        }
    }

    private static final class Source implements AutoCloseable {
        final int fbo,color,second,depth,resolve,resolveColor,samples;
        Source(int colorFormat,int depthFormat,int samples,boolean mrt) {
            this.samples=samples;
            try(NanoVgGlState ignored=new NanoVgGlState()) {
                fbo=glGenFramebuffers();glBindFramebuffer(GL_FRAMEBUFFER,fbo);
                color=attach(GL_COLOR_ATTACHMENT0,colorFormat,samples);
                second=mrt?attach(GL_COLOR_ATTACHMENT1,colorFormat,samples):0;
                depth=depthFormat==0?0:attach(depthFormat==GL_DEPTH24_STENCIL8?GL_DEPTH_STENCIL_ATTACHMENT:GL_DEPTH_ATTACHMENT,depthFormat,samples);
                if(mrt)glDrawBuffers(new int[]{GL_COLOR_ATTACHMENT0,GL_COLOR_ATTACHMENT1});
                assertEquals(GL_FRAMEBUFFER_COMPLETE,glCheckFramebufferStatus(GL_FRAMEBUFFER));
                if(samples>0) {
                    resolve=glGenFramebuffers();glBindFramebuffer(GL_FRAMEBUFFER,resolve);
                    resolveColor=attach(GL_COLOR_ATTACHMENT0,colorFormat,0);
                    assertEquals(GL_FRAMEBUFFER_COMPLETE,glCheckFramebufferStatus(GL_FRAMEBUFFER));
                } else {resolve=resolveColor=0;}
            }
            glBindFramebuffer(GL_FRAMEBUFFER,fbo);RenderSystem.viewport(8,4,32,32);
        }
        static int attach(int point,int format,int samples) {
            int buffer=glGenRenderbuffers();glBindRenderbuffer(GL_RENDERBUFFER,buffer);
            if(samples>0)glRenderbufferStorageMultisample(GL_RENDERBUFFER,samples,format,64,48);
            else glRenderbufferStorage(GL_RENDERBUFFER,format,64,48);
            glFramebufferRenderbuffer(GL_FRAMEBUFFER,point,GL_RENDERBUFFER,buffer);return buffer;
        }
        void clear(float r,float g,float b,float a) {
            glBindFramebuffer(GL_FRAMEBUFFER,fbo);RenderSystem.viewport(8,4,32,32);
            RenderSystem.disableScissor();RenderSystem.colorMask(true,true,true,true);RenderSystem.depthMask(true);
            VrGlCompat.setDepthRange(0,1);VrGlCompat.clearDepth(1);
            glClearBufferfv(GL_COLOR,0,new float[]{r,g,b,a});
            if(second!=0)glClearBufferfv(GL_COLOR,1,new float[]{.15f,.3f,.45f,1});
            if(depth!=0)glClear(GL_DEPTH_BUFFER_BIT|GL_STENCIL_BUFFER_BIT);
            RenderSystem.disableBlend();glBlendEquationSeparate(GL_FUNC_ADD,GL_FUNC_ADD);
        }
        void pattern() {
            clear(.11f,.23f,.47f,.37f);
            float[] alphas={0,.125f,.5f,1};
            RenderSystem.enableScissor(0,0,64,48);
            for(int y=0;y<6;y++)for(int x=0;x<8;x++) {
                RenderSystem.enableScissor(x*8,y*8,8,8);
                glClearBufferfv(GL_COLOR,0,new float[]{.12f+.8f*x/7,.07f+.7f*y/5,
                        .15f+.6f*((x*3+y*5)%7)/6,alphas[(x+y)%4]});
            }
            RenderSystem.disableScissor();
        }
        void sceneDepth(float value) {
            RenderSystem.disableScissor();RenderSystem.depthMask(true);
            VrGlCompat.clearDepth(value);glClear(GL_DEPTH_BUFFER_BIT);
        }
        byte[] image() {
            try(NanoVgGlState ignored=new NanoVgGlState();MemoryStack stack=MemoryStack.stackPush()) {
                glBindFramebuffer(GL_READ_FRAMEBUFFER,fbo);int previousRead=glGetInteger(GL_READ_BUFFER);
                glReadBuffer(GL_COLOR_ATTACHMENT0);
                if(samples>0) {
                    glDisable(GL_SCISSOR_TEST);glBindFramebuffer(GL_DRAW_FRAMEBUFFER,resolve);
                    glBlitFramebuffer(0,0,64,48,0,0,64,48,GL_COLOR_BUFFER_BIT,GL_NEAREST);
                    glBindFramebuffer(GL_READ_FRAMEBUFFER,resolve);
                }
                glBindBuffer(GL_PIXEL_PACK_BUFFER,0);
                var bytes=stack.malloc(64*48*4);glReadPixels(0,0,64,48,GL_RGBA,GL_UNSIGNED_BYTE,bytes);
                byte[] result=new byte[64*48*4];bytes.get(result);
                glBindFramebuffer(GL_READ_FRAMEBUFFER,fbo);glReadBuffer(previousRead);return result;
            }
        }
        float[] pixel(int x,int y){return pixel(x,y,GL_COLOR_ATTACHMENT0);}
        float[] pixel(int x,int y,int attachment) {
            try(NanoVgGlState ignored=new NanoVgGlState();MemoryStack stack=MemoryStack.stackPush()) {
                glBindFramebuffer(GL_READ_FRAMEBUFFER,fbo);int previousRead=glGetInteger(GL_READ_BUFFER);
                glReadBuffer(attachment);
                if(samples>0) {
                    glDisable(GL_SCISSOR_TEST);glBindFramebuffer(GL_DRAW_FRAMEBUFFER,resolve);
                    glBlitFramebuffer(0,0,64,48,0,0,64,48,GL_COLOR_BUFFER_BIT,GL_NEAREST);
                    glBindFramebuffer(GL_READ_FRAMEBUFFER,resolve);
                }
                var data=stack.mallocFloat(4);glReadPixels(x,y,1,1,GL_RGBA,GL_FLOAT,data);
                float[] result=new float[4];data.get(result);
                glBindFramebuffer(GL_READ_FRAMEBUFFER,fbo);glReadBuffer(previousRead);return result;
            }
        }
        float depth(int x,int y) {
            try(MemoryStack stack=MemoryStack.stackPush()) {
                var data=stack.mallocFloat(1);glReadPixels(x,y,1,1,GL_DEPTH_COMPONENT,GL_FLOAT,data);return data.get(0);
            }
        }
        @Override public void close() {
            glBindFramebuffer(GL_FRAMEBUFFER,0);glDeleteFramebuffers(fbo);glDeleteRenderbuffers(color);
            if(second!=0)glDeleteRenderbuffers(second);if(depth!=0)glDeleteRenderbuffers(depth);
            if(resolve!=0)glDeleteFramebuffers(resolve);if(resolveColor!=0)glDeleteRenderbuffers(resolveColor);
        }
    }

    private static int program() {
        int vertex=shader(GL_VERTEX_SHADER,"#version 330 core\nlayout(location=0) in vec3 p;layout(location=1) in vec4 c;layout(location=2) in vec2 t;out vec4 color;out vec2 uv;void main(){gl_Position=vec4(p,1);color=c;uv=t;}");
        int fragment=shader(GL_FRAGMENT_SHADER,"#version 330 core\nuniform sampler2D image;uniform float glow;in vec4 color;in vec2 uv;out vec4 result;void main(){vec4 tex=texture(image,uv);if(tex.a<0.1)discard;result=tex*color;result.rgb*=glow;}");
        int program=glCreateProgram();glAttachShader(program,vertex);glAttachShader(program,fragment);glLinkProgram(program);
        assertEquals(GL_TRUE,glGetProgrami(program,GL_LINK_STATUS),glGetProgramInfoLog(program));
        glDeleteShader(vertex);glDeleteShader(fragment);return program;
    }
    private static int shader(int type,String code) {
        int shader=glCreateShader(type);glShaderSource(shader,code);glCompileShader(shader);
        assertEquals(GL_TRUE,glGetShaderi(shader,GL_COMPILE_STATUS),glGetShaderInfoLog(shader));return shader;
    }
}
