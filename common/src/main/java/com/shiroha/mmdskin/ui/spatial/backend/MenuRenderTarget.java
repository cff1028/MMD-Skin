package com.shiroha.mmdskin.ui.spatial.backend;

import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.platform.Lighting;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.shiroha.mmdskin.compat.vr.VrGlCompat;
import com.shiroha.mmdskin.compat.vr.VrRenderState;
import com.shiroha.mmdskin.ui.spatial.lumen.model.MenuBackend.PreviewTexture;
import com.shiroha.mmdskin.ui.spatial.render.NanoVgGlState;
import net.minecraft.client.renderer.FogParameters;
import net.minecraft.client.renderer.MultiBufferSource;
import org.joml.Matrix4f;
import org.joml.Vector3f;

import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.function.Function;

import static org.lwjgl.opengl.GL33C.*;

/** Private color/depth target for Minecraft draws issued before the NanoVG frame. */
final class MenuRenderTarget implements AutoCloseable {
    private static boolean capturing;
    private final int width, height, filter;
    private int framebuffer, depth;
    private PreviewTexture texture;
    private ByteBufferBuilder memory;
    private MultiBufferSource.BufferSource buffers;

    MenuRenderTarget(int width, int height, int filter) {
        this.width = width;
        this.height = height;
        this.filter = filter;
    }

    static boolean isCapturing() { return capturing; }
    PreviewTexture texture() { return texture; }

    <T> T render(Function<MultiBufferSource.BufferSource, T> draw) {
        if (capturing) throw new IllegalStateException("Recursive menu capture");
        capturing = true;
        try (var raw = new NanoVgGlState(); var game = new GameState()) {
            if (framebuffer == 0) allocate();
            glBindFramebuffer(GL_FRAMEBUFFER, framebuffer);
            RenderSystem.viewport(0, 0, width, height);
            RenderSystem.disableScissor();
            glDisable(GL_STENCIL_TEST);
            NanoVgGlState.disableFramebufferSrgb();
            RenderSystem.colorMask(true, true, true, true);
            RenderSystem.depthMask(true);
            // Other renderers can change GL without updating the game's state cache.
            glDisable(GL_SCISSOR_TEST);
            glColorMask(true, true, true, true);
            glDepthMask(true);
            glDisable(GL_RASTERIZER_DISCARD);
            VrGlCompat.setDepthRange(0, 1);
            RenderSystem.enableDepthTest();
            RenderSystem.depthFunc(GL_LEQUAL);
            RenderSystem.enableCull();
            glClearColor(0, 0, 0, 0);
            VrGlCompat.clearDepth(1);
            glClear(GL_COLOR_BUFFER_BIT | GL_DEPTH_BUFFER_BIT);
            RenderSystem.resetTextureMatrix();
            RenderSystem.setShaderFog(FogParameters.NO_FOG);
            RenderSystem.setShaderColor(1, 1, 1, 1);
            Lighting.setupFor3DItems();
            BufferUploader.invalidate();
            T result = draw.apply(buffers);
            verifyBound();
            return result;
        } finally {
            capturing = false;
        }
    }

    void verifyBound() {
        if (glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING) != framebuffer)
            throw new IllegalStateException("Renderer escaped the menu target");
    }

    private void allocate() {
        framebuffer = glGenFramebuffers();
        depth = glGenRenderbuffers();
        texture = new PreviewTexture(glGenTextures(), width, height);
        try {
            glBindFramebuffer(GL_FRAMEBUFFER, framebuffer);
            RenderSystem.activeTexture(GL_TEXTURE0);
            GlStateManager._bindTexture(texture.id());
            glBindBuffer(GL_PIXEL_UNPACK_BUFFER, 0);
            glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, width, height, 0, GL_RGBA, GL_UNSIGNED_BYTE, 0L);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, filter);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, filter);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
            glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, texture.id(), 0);
            glBindRenderbuffer(GL_RENDERBUFFER, depth);
            glRenderbufferStorage(GL_RENDERBUFFER, GL_DEPTH_COMPONENT24, width, height);
            glFramebufferRenderbuffer(GL_FRAMEBUFFER, GL_DEPTH_ATTACHMENT, GL_RENDERBUFFER, depth);
            if (glCheckFramebufferStatus(GL_FRAMEBUFFER) != GL_FRAMEBUFFER_COMPLETE)
                throw new IllegalStateException("Incomplete menu render target");
            memory = new ByteBufferBuilder(1 << 18);
            buffers = MultiBufferSource.immediate(memory);
        } catch (RuntimeException | Error failure) {
            close();
            throw failure;
        }
    }

    @Override public void close() {
        if (memory != null) { memory.close(); memory = null; buffers = null; }
        if (framebuffer != 0) glDeleteFramebuffers(framebuffer);
        if (depth != 0) glDeleteRenderbuffers(depth);
        if (texture != null) GlStateManager._deleteTexture(texture.id());
        framebuffer = depth = 0;
        texture = null;
    }

    private static final class GameState implements AutoCloseable {
        private final VrRenderState game=new VrRenderState();
        private final Matrix4f textureMatrix=new Matrix4f(RenderSystem.getTextureMatrix());
        private final int active=glGetInteger(GL_ACTIVE_TEXTURE),pack=glGetInteger(GL_PIXEL_PACK_BUFFER_BINDING);
        private final int[] textures=new int[12],packParameters={GL_PACK_ALIGNMENT,GL_PACK_ROW_LENGTH,GL_PACK_SKIP_PIXELS,GL_PACK_SKIP_ROWS};
        private final int[] packValues=new int[4];
        private final boolean[] mask=new boolean[4];
        private final Vector3f[] lights=lightDirections();
        private final float[] clearColor=new float[4];
        GameState(){
            for(int i=0;i<textures.length;i++){RenderSystem.activeTexture(GL_TEXTURE0+i);textures[i]=glGetInteger(GL_TEXTURE_BINDING_2D);}
            RenderSystem.activeTexture(active);
            for(int i=0;i<4;i++)packValues[i]=glGetInteger(packParameters[i]);
            try(var stack=org.lwjgl.system.MemoryStack.stackPush()){
                var color=stack.malloc(4);glGetBooleanv(GL_COLOR_WRITEMASK,color);
                for(int i=0;i<4;i++)mask[i]=color.get(i)!=0;
            }
            glGetFloatv(GL_COLOR_CLEAR_VALUE,clearColor);
        }
        @Override public void close(){
            BufferUploader.invalidate();
            RenderSystem.setTextureMatrix(textureMatrix);
            if(lights!=null)RenderSystem.setShaderLights(lights[0],lights[1]);
            for(int i=0;i<textures.length;i++){RenderSystem.activeTexture(GL_TEXTURE0+i);GlStateManager._bindTexture(textures[i]);}
            RenderSystem.activeTexture(active);
            RenderSystem.colorMask(mask[0],mask[1],mask[2],mask[3]);
            RenderSystem.clearColor(clearColor[0],clearColor[1],clearColor[2],clearColor[3]);
            glBindBuffer(GL_PIXEL_PACK_BUFFER,pack);
            for(int i=0;i<4;i++)glPixelStorei(packParameters[i],packValues[i]);
            game.close();
        }
        // RenderSystem exposes a setter but no getter. Identify this stable field by type,
        // avoiding mapped/obfuscated field names in production loaders.
        private static final Field LIGHTS=Arrays.stream(RenderSystem.class.getDeclaredFields()).filter(f->f.getType()==Vector3f[].class).findFirst().map(f->{f.setAccessible(true);return f;}).orElse(null);
        private static Vector3f[] lightDirections(){
            try{if(LIGHTS!=null){var v=(Vector3f[])LIGHTS.get(null);return new Vector3f[]{new Vector3f(v[0]),new Vector3f(v[1])};}}
            catch(IllegalAccessException failure){throw new IllegalStateException(failure);}
            return null;
        }
    }
}
