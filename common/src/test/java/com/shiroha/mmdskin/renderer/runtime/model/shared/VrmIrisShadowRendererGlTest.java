package com.shiroha.mmdskin.renderer.runtime.model.shared;

import com.mojang.blaze3d.systems.RenderSystem;
import com.shiroha.mmdskin.NativeFunc;
import com.shiroha.mmdskin.renderer.pipeline.shader.ShaderCompiler;
import org.joml.Matrix4f;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;

import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.opengl.GL33C.*;

@EnabledIfSystemProperty(named="mmdskin.test.gl", matches="true")
class VrmIrisShadowRendererGlTest {
    private long window;
    private int program, target, depth, fbo, position, normal, uv0, uv1, color, indices;
    private final FloatBuffer identity = new Matrix4f().get(BufferUtils.createFloatBuffer(16));
    private ByteBuffer meshes;
    private VrmMaterialTextures textures;
    private VrmIrisShadowRenderer renderer;
    private FakeNative nativeInput;
    private int applications, clears;
    private VrmIrisShadowRenderer.ProgramAccess pack;

    @BeforeEach void setup() {
        assertTrue(glfwInit()); glfwDefaultWindowHints(); glfwWindowHint(GLFW_VISIBLE, GLFW_FALSE);
        glfwWindowHint(GLFW_CONTEXT_VERSION_MAJOR, 3); glfwWindowHint(GLFW_CONTEXT_VERSION_MINOR, 3);
        glfwWindowHint(GLFW_OPENGL_PROFILE, GLFW_OPENGL_CORE_PROFILE);
        window = glfwCreateWindow(32,32,"VRM pack shadow regression",0,0); assertNotEquals(0,window);
        glfwMakeContextCurrent(window); GL.createCapabilities();
        if (!RenderSystem.isOnRenderThread()) RenderSystem.initRenderThread();
        program=ShaderCompiler.compileRenderProgram("""
                #version 330 core
                layout(location=0) in vec3 iris_Position;
                layout(location=1) in vec2 iris_UV0;
                layout(location=2) in vec4 iris_Color;
                uniform mat4 iris_ModelViewMat,iris_ProjMat;
                out vec2 uv;out vec4 tint;
                void main(){vec4 p=iris_ProjMat*iris_ModelViewMat*vec4(iris_Position,1);
                    p.x=p.x/(1.0+abs(p.x));gl_Position=p;uv=iris_UV0;tint=iris_Color;}
                """, """
                #version 330 core
                in vec2 uv;in vec4 tint;
                uniform sampler2D Base;
                uniform vec4 iris_ColorModulator;
                uniform float iris_currentAlphaTest;
                layout(location=0) out vec4 result;
                void main(){float a=texture(Base,uv).a*tint.a*iris_ColorModulator.a;
                    if(a<iris_currentAlphaTest||a<=0.0) discard;result=vec4(1,0,0,1);}
                """, "synthetic distorted Iris shadow");
        assertNotEquals(0,program); glUseProgram(program);
        glUniform1i(glGetUniformLocation(program,"Base"),0);
        glUniformMatrix4fv(glGetUniformLocation(program,"iris_ModelViewMat"),false,identity);
        glUniformMatrix4fv(glGetUniformLocation(program,"iris_ProjMat"),false,identity);
        glUniform4f(glGetUniformLocation(program,"iris_ColorModulator"),.2f,.3f,.4f,.6f);
        glUniform1f(glGetUniformLocation(program,"iris_currentAlphaTest"),.33f);
        target=glGenTextures();glBindTexture(GL_TEXTURE_2D,target);
        glTexImage2D(GL_TEXTURE_2D,0,GL_RGBA8,32,32,0,GL_RGBA,GL_UNSIGNED_BYTE,(ByteBuffer)null);
        depth=glGenRenderbuffers();glBindRenderbuffer(GL_RENDERBUFFER,depth);glRenderbufferStorage(GL_RENDERBUFFER,GL_DEPTH_COMPONENT24,32,32);
        fbo=glGenFramebuffers();glBindFramebuffer(GL_FRAMEBUFFER,fbo);
        glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,target,0);
        glFramebufferRenderbuffer(GL_FRAMEBUFFER,GL_DEPTH_ATTACHMENT,GL_RENDERBUFFER,depth);
        assertEquals(GL_FRAMEBUFFER_COMPLETE,glCheckFramebufferStatus(GL_FRAMEBUFFER));
        glViewport(0,0,32,32);glDisable(GL_SCISSOR_TEST);glDisable(GL_CULL_FACE);glDepthFunc(GL_LESS);
        position=buffer(-1,-1,-.5f, 1,-1,-.5f, 1,1,-.5f, -1,1,-.5f);
        normal=buffer(0,0,1,0,0,1,0,0,1,0,0,1);
        uv0=buffer(.25f,.5f,.25f,.5f,.25f,.5f,.25f,.5f);
        uv1=buffer(.75f,.5f,.75f,.5f,.75f,.5f,.75f,.5f);
        color=buffer(new float[16]);
        indices=glGenBuffers();glBindBuffer(GL_ARRAY_BUFFER,indices);glBufferData(GL_ARRAY_BUFFER,new int[]{0,1,2,0,2,3},GL_STATIC_DRAW);
        meshes=MemoryUtil.memAlloc(20).order(ByteOrder.nativeOrder());meshes.putInt(0,0);meshes.putInt(4,0);meshes.putInt(8,6);meshes.put(16,(byte)1);
        nativeInput=new FakeNative();textures=new VrmMaterialTextures();renderer=new VrmIrisShadowRenderer(textures);
        pack=new VrmIrisShadowRenderer.ProgramAccess(){public int id(){return program;}public void apply(){applications++;glUseProgram(program);glBindFramebuffer(GL_FRAMEBUFFER,fbo);}public void clear(){clears++;glUseProgram(0);}};
        clear();
    }
    @AfterEach void cleanup() {
        assertEquals(GL_NO_ERROR,glGetError());
        renderer.close();textures.close();nativeInput.close();MemoryUtil.memFree(meshes);
        for(int b:new int[]{position,normal,uv0,uv1,color,indices})glDeleteBuffers(b);
        glDeleteProgram(program);glDeleteTextures(target);glDeleteRenderbuffers(depth);glDeleteFramebuffers(fbo);
        glfwMakeContextCurrent(0);GL.setCapabilities(null);glfwDestroyWindow(window);glfwTerminate();
    }
    @Test void preservesPackDistortionAndDoesNotWriteShadowColorOrUseZeroMtoonVertexAlpha() {
        draw(material("mtoon","OPAQUE",0,""),0,true);
        assertEquals(.25f,depthAt(16,16),.0001f);
        assertEquals(1,depthAt(2,16),.0001f,"The pack's nonlinear shadow vertex transform must remain active");
        ByteBuffer pixel=BufferUtils.createByteBuffer(4);glReadPixels(16,16,1,1,GL_RGBA,GL_UNSIGNED_BYTE,pixel);
        assertEquals(51,Byte.toUnsignedInt(pixel.get(0)),1,"Bridge must not pollute pack shadowcolor");
        assertEquals(.33f,glGetUniformf(program,glGetUniformLocation(program,"iris_currentAlphaTest")),.0001f);
        assertEquals(1,clears);assertEquals(2,applications,"Managed program is reapplied on restoration");
    }
    @Test void honorsCutoffAndStaticUvTransformWithoutReadingBackSkinnedUvs() {
        draw(material("mtoon","MASK",1,"\"textures\":{\"baseColor\":{\"path\":\"base\",\"offset\":[0.5,0],\"minFilter\":9728,\"magFilter\":9728}}"),0,true);
        assertEquals(.25f,depthAt(16,16),.0001f);
        clear();draw(material("mtoon","MASK",.4f,"\"textures\":{\"baseColor\":{\"path\":\"base\",\"texCoord\":1}}"),0,true);
        assertEquals(1,depthAt(16,16),.0001f,"Source alpha remains below authored cutoff");
    }
    @Test void usesUv1AndRetainsPbrVertexAlpha() {
        String tex="\"textures\":{\"baseColor\":{\"path\":\"base\",\"texCoord\":1}}";
        draw(material("mtoon","MASK",1,tex),0,true);assertEquals(.25f,depthAt(16,16),.0001f);
        clear();draw(material("pbr","MASK",1,tex),0,true);assertEquals(1,depthAt(16,16),.0001f);
    }
    @Test void unmaskedUvAnimationIsGpuTransformedAndFeatureToggleStopsIt() {
        VrmMaterial material=material("mtoon","MASK",1,"\"uvScroll\":[0.5,0],\"textures\":{\"baseColor\":{\"path\":\"base\"}}");
        draw(material,1,true);assertEquals(.25f,depthAt(16,16),.0001f);
        clear();draw(material,1,false);assertEquals(1,depthAt(16,16),.0001f);
    }
    @Test void maskedUvAnimationUsesTheDocumentedStaticShadowMapping() {
        draw(material("mtoon","MASK",1,"\"uvScroll\":[0.5,0],\"textures\":{\"baseColor\":{\"path\":\"base\"},\"uvAnimationMask\":{\"path\":\"mask\"}}"),1,true);
        assertEquals(1,depthAt(16,16),.0001f);
    }
    @Test void obeysAuthoredCullModeAndHiddenSubmeshes() {
        draw(VrmMaterial.fromJson("{\"kind\":\"mtoon\",\"cullMode\":1}"),0,true);
        assertEquals(1,depthAt(16,16),.0001f,"Front-culling must remove this front-facing quad");
        clear();draw(VrmMaterial.fromJson("{\"kind\":\"mtoon\",\"cullMode\":2}"),0,true);
        assertEquals(.25f,depthAt(16,16),.0001f);
        clear();meshes.put(16,(byte)0);draw(material("mtoon","OPAQUE",1,""),0,true);
        assertEquals(1,depthAt(16,16),.0001f,"First-person hidden geometry must not be reintroduced");
    }
    @Test void uvTransformFeedbackRetainsCallerBindingsAndDiscardState() {
        int caller=glGenBuffers();glBindBuffer(GL_TRANSFORM_FEEDBACK_BUFFER,caller);
        glBufferData(GL_TRANSFORM_FEEDBACK_BUFFER,64,GL_STATIC_DRAW);
        glBindBufferRange(GL_TRANSFORM_FEEDBACK_BUFFER,0,caller,8,32);
        int oldProgram=glGetInteger(GL_CURRENT_PROGRAM),oldVao=glGetInteger(GL_VERTEX_ARRAY_BINDING);
        int oldArray=glGetInteger(GL_ARRAY_BUFFER_BINDING);
        glEnable(GL_RASTERIZER_DISCARD);
        try(VrmShadowUv transformer=new VrmShadowUv()) {
            int result=transformer.prepare(material("mtoon","MASK",1,
                    "\"textures\":{\"baseColor\":{\"offset\":[0.5,0]}}"),uv0,uv1,4,0,true);
            assertNotEquals(0,result);
            assertTrue(glIsEnabled(GL_RASTERIZER_DISCARD));
            assertEquals(caller,glGetIntegeri(GL_TRANSFORM_FEEDBACK_BUFFER_BINDING,0));
            assertEquals(caller,glGetInteger(GL_TRANSFORM_FEEDBACK_BUFFER_BINDING));
            assertEquals(8,glGetInteger64i(GL_TRANSFORM_FEEDBACK_BUFFER_START,0));
            assertEquals(32,glGetInteger64i(GL_TRANSFORM_FEEDBACK_BUFFER_SIZE,0));
            assertEquals(oldProgram,glGetInteger(GL_CURRENT_PROGRAM));
            assertEquals(oldVao,glGetInteger(GL_VERTEX_ARRAY_BINDING));
            assertEquals(oldArray,glGetInteger(GL_ARRAY_BUFFER_BINDING));
            glBindBuffer(GL_ARRAY_BUFFER,result);float[] mapped=new float[8];glGetBufferSubData(GL_ARRAY_BUFFER,0,mapped);
            assertArrayEquals(new float[]{.75f,.5f,.75f,.5f,.75f,.5f,.75f,.5f},mapped,.0001f);
        } finally {glDisable(GL_RASTERIZER_DISCARD);glDeleteBuffers(caller);}
    }
    @Test void restoresFramebufferDepthMaskColorMaskAndGenericColor() {
        glDepthMask(false);glColorMask(true,false,true,false);glVertexAttrib4f(2,.1f,.2f,.3f,.4f);
        ByteBuffer beforeMask=BufferUtils.createByteBuffer(4);glGetBooleanv(GL_COLOR_WRITEMASK,beforeMask);
        assertArrayEquals(new byte[]{1,0,1,0},new byte[]{beforeMask.get(0),beforeMask.get(1),beforeMask.get(2),beforeMask.get(3)},"Precondition color mask");
        glGetBooleani_v(GL_COLOR_WRITEMASK,0,beforeMask);
        assertArrayEquals(new byte[]{1,0,1,0},new byte[]{beforeMask.get(0),beforeMask.get(1),beforeMask.get(2),beforeMask.get(3)},"Precondition indexed color mask");
        try(VrmGlState state=new VrmGlState()){glColorMask(false,false,false,false);}
        glGetBooleanv(GL_COLOR_WRITEMASK,beforeMask);
        assertArrayEquals(new byte[]{1,0,1,0},new byte[]{beforeMask.get(0),beforeMask.get(1),beforeMask.get(2),beforeMask.get(3)},"Independent VrmGlState restore");
        int oldProgram=glGetInteger(GL_CURRENT_PROGRAM),oldArray=glGetInteger(GL_ARRAY_BUFFER_BINDING);
        draw(material("mtoon","OPAQUE",1,""),0,true);
        assertFalse(glGetBoolean(GL_DEPTH_WRITEMASK));
        ByteBuffer mask=BufferUtils.createByteBuffer(4);glGetBooleanv(GL_COLOR_WRITEMASK,mask);
        assertArrayEquals(new byte[]{1,0,1,0},new byte[]{mask.get(0),mask.get(1),mask.get(2),mask.get(3)});
        float[] value=new float[4];glGetVertexAttribfv(2,GL_CURRENT_VERTEX_ATTRIB,value);assertArrayEquals(new float[]{.1f,.2f,.3f,.4f},value,.0001f);
        assertEquals(fbo,glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING));assertEquals(oldProgram,glGetInteger(GL_CURRENT_PROGRAM));assertEquals(oldArray,glGetInteger(GL_ARRAY_BUFFER_BINDING));
    }
    @Test void basePassRetainsPackMrtMappingAndOpaqueRgbWithoutColorModulator() {
        useNativeColorProgram();
        nativeInput.pixels.put(0,(byte)128).put(1,(byte)64).put(2,(byte)32);
        int second=glGenTextures();
        try {
            glBindTexture(GL_TEXTURE_2D,second);glTexImage2D(GL_TEXTURE_2D,0,GL_RGBA8,32,32,0,GL_RGBA,GL_UNSIGNED_BYTE,(ByteBuffer)null);
            glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT1,GL_TEXTURE_2D,second,0);
            glDrawBuffers(new int[]{GL_COLOR_ATTACHMENT1,GL_COLOR_ATTACHMENT0});
            VrmMaterial material=VrmMaterial.fromJson("{\"kind\":\"mtoon\",\"alphaMode\":\"OPAQUE\",\"baseColor\":[0.5,1,0.25,0],\"cullMode\":0,\"textures\":{\"baseColor\":{\"path\":\"base\"}}}");
            drawBase(material,1,(224<<16)|16);
            assertArrayEquals(new int[]{64,64,8,255},pixel(GL_COLOR_ATTACHMENT1));
            assertArrayEquals(new int[]{17,238,191,255},pixel(GL_COLOR_ATTACHMENT0));
            assertEquals(.25f,depthAt(16,16),.0001f);
            assertEquals(GL_COLOR_ATTACHMENT1,glGetInteger(GL_DRAW_BUFFER0));
            assertEquals(GL_COLOR_ATTACHMENT0,glGetInteger(GL_DRAW_BUFFER1));
            glBindTexture(GL_TEXTURE_2D,textures.irisBaseColor(nativeInput,material));
            assertEquals(GL_ALPHA,glGetTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_SWIZZLE_A),"Opaque alpha override must not change later material sampling");
        } finally {
            glDrawBuffer(GL_COLOR_ATTACHMENT0);glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT1,GL_TEXTURE_2D,0,0);glDeleteTextures(second);
        }
    }
    @Test void nativePbrMultipliesVertexColorAndFactorWithoutModulatorButOpaqueIgnoresAlpha() {
        useNativeColorProgram();
        float[] source={.5f,.25f,1,0,.5f,.25f,1,0,.5f,.25f,1,0,.5f,.25f,1,0};
        glBindBuffer(GL_ARRAY_BUFFER,color);glBufferSubData(GL_ARRAY_BUFFER,0,source);
        VrmMaterial material=VrmMaterial.fromJson("{\"kind\":\"pbr\",\"alphaMode\":\"OPAQUE\",\"baseColor\":[0.4,0.8,0.2,0.1],\"cullMode\":0,\"textures\":{\"baseColor\":{\"path\":\"base\"}}}");
        drawBase(material,1,0x00F000F0);
        assertArrayEquals(new int[]{51,51,51,255},pixel(GL_COLOR_ATTACHMENT0));
        glBindBuffer(GL_ARRAY_BUFFER,color);float[] after=new float[16];glGetBufferSubData(GL_ARRAY_BUFFER,0,after);
        assertArrayEquals(source,after,"GPU factor input must not mutate the model's vertex colors");
    }
    @Test void nativeBasePassPreservesMaskFactorAndSkipsBlendOrFadedGeometry() {
        useNativeColorProgram();
        String tex="\"textures\":{\"baseColor\":{\"path\":\"base\",\"texCoord\":1}}";
        drawBase(material("mtoon","MASK",.4f,tex),1,0x00F000F0);
        assertEquals(1,depthAt(16,16),.0001f,"Authored cutout alpha applies without ColorModulator");
        clear();drawBase(material("mtoon","MASK",.8f,tex),1,0x00F000F0);
        assertEquals(.25f,depthAt(16,16),.0001f);
        for(String mode:new String[]{"OPAQUE","MASK","BLEND"}) {
            clear();int[] before=pixel(GL_COLOR_ATTACHMENT0);
            drawBase(material("mtoon",mode,1,tex),mode.equals("BLEND")?1:.9f,0x00F000F0);
            assertArrayEquals(before,pixel(GL_COLOR_ATTACHMENT0));assertEquals(1,depthAt(16,16),.0001f);
        }
    }
    @Test void opaqueNativeBaseStillUsesAuthoredUvTransforms() {
        useNativeColorProgram();
        nativeInput.pixels.put(0,(byte)255).put(1,(byte)0).put(2,(byte)0);
        nativeInput.pixels.put(4,(byte)0).put(5,(byte)255).put(6,(byte)0);
        drawBase(material("mtoon","OPAQUE",1,"\"textures\":{\"baseColor\":{\"path\":\"base\",\"offset\":[0.5,0]}}"),1,0x00F000F0);
        assertArrayEquals(new int[]{0,255,0,255},pixel(GL_COLOR_ATTACHMENT0));
    }
    private void useNativeColorProgram() {
        glUseProgram(0);glDeleteProgram(program);
        program=ShaderCompiler.compileRenderProgram("""
                #version 330 core
                layout(location=0) in vec3 iris_Position;
                layout(location=1) in vec2 iris_UV0;
                layout(location=2) in vec4 iris_Color;
                layout(location=3) in ivec2 iris_UV2;
                uniform mat4 iris_ModelViewMat,iris_ProjMat;
                out vec2 uv;out vec4 tint;flat out vec2 light;
                void main(){vec4 p=iris_ProjMat*iris_ModelViewMat*vec4(iris_Position,1);
                    p.x=p.x/(1.0+abs(p.x));gl_Position=p;uv=iris_UV0;tint=iris_Color;light=vec2(iris_UV2)/240.0;}
                """, """
                #version 330 core
                in vec2 uv;in vec4 tint;flat in vec2 light;
                uniform sampler2D Base;
                uniform float iris_currentAlphaTest;
                layout(location=0) out vec4 packColor;
                layout(location=1) out vec4 packMetadata;
                void main(){vec4 base=texture(Base,uv)*tint;
                    if(base.a<iris_currentAlphaTest||base.a<=0.0) discard;
                    packColor=base;packMetadata=vec4(light,0.75,1);}
                ""","synthetic native Iris MRT without ColorModulator");
        assertNotEquals(0,program);glUseProgram(program);glUniform1i(glGetUniformLocation(program,"Base"),0);
        assertEquals(-1,glGetUniformLocation(program,"iris_ColorModulator"));
    }
    private int[] pixel(int attachment) {
        glReadBuffer(attachment);ByteBuffer value=BufferUtils.createByteBuffer(4);
        glReadPixels(16,16,1,1,GL_RGBA,GL_UNSIGNED_BYTE,value);
        return new int[]{Byte.toUnsignedInt(value.get(0)),Byte.toUnsignedInt(value.get(1)),Byte.toUnsignedInt(value.get(2)),Byte.toUnsignedInt(value.get(3))};
    }
    private void drawBase(VrmMaterial material,float opacity,int packedLight) {
        assertTrue(renderer.drawBaseColor(pack,nativeInput,new VrmMaterial[]{material},meshes,1,4,GL_UNSIGNED_INT,
                indices,position,normal,uv0,uv1,color,identity,identity,0,true,(m,a)->opacity,packedLight));
    }
    private void draw(VrmMaterial material,float time,boolean features) {
        assertTrue(renderer.draw(pack,nativeInput,new VrmMaterial[]{material},meshes,1,4,GL_UNSIGNED_INT,
                indices,position,normal,uv0,uv1,color,identity,identity,time,features,(m,a)->1));
    }
    private static VrmMaterial material(String kind,String mode,float alpha,String extra) {
        return VrmMaterial.fromJson("{\"kind\":\""+kind+"\",\"alphaMode\":\""+mode+"\",\"baseColor\":[1,1,1,"+alpha+"],\"alphaCutoff\":0.5,\"cullMode\":0"+(extra.isEmpty()?"":","+extra)+"}");
    }
    private static int buffer(float... data){int b=glGenBuffers();glBindBuffer(GL_ARRAY_BUFFER,b);glBufferData(GL_ARRAY_BUFFER,data,GL_STATIC_DRAW);return b;}
    private void clear(){glBindFramebuffer(GL_FRAMEBUFFER,fbo);glColorMask(true,true,true,true);glDepthMask(true);glClearColor(.2f,.3f,.4f,1);glClearDepth(1);glClear(GL_COLOR_BUFFER_BIT|GL_DEPTH_BUFFER_BIT);}
    private float depthAt(int x,int y){FloatBuffer p=BufferUtils.createFloatBuffer(1);glReadPixels(x,y,1,1,GL_DEPTH_COMPONENT,GL_FLOAT,p);return p.get(0);}
    private static final class FakeNative extends NativeFunc implements AutoCloseable {
        final ByteBuffer pixels=MemoryUtil.memAlloc(8).put(new byte[]{-1,-1,-1,0,-1,-1,-1,-1}).flip();
        @Override public long LoadTexture(String path){return 1;}
        @Override public void DeleteTexture(long handle){}
        @Override public int GetTextureX(long handle){return 2;}
        @Override public int GetTextureY(long handle){return 1;}
        @Override public boolean TextureHasAlpha(long handle){return true;}
        @Override public long GetTextureData(long handle){return MemoryUtil.memAddress(pixels);}
        @Override public void CopyDataToByteBuffer(ByteBuffer target,long data,long bytes){MemoryUtil.memCopy(data,MemoryUtil.memAddress(target),bytes);}
        @Override public void close(){MemoryUtil.memFree(pixels);}
    }
}
