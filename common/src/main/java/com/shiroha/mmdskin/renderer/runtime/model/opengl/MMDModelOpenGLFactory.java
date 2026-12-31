package com.shiroha.mmdskin.renderer.runtime.model.opengl;

import com.shiroha.mmdskin.NativeFunc;
import com.shiroha.mmdskin.renderer.runtime.texture.MMDTextureManager;
import com.shiroha.mmdskin.renderer.runtime.texture.MMDTextureUpload;
import com.shiroha.mmdskin.renderer.runtime.model.shared.MMDMaterial;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import static org.lwjgl.opengl.GL33C.*;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

final class MMDModelOpenGLFactory {
    private static final Logger logger = LogManager.getLogger();

    private MMDModelOpenGLFactory() {
    }

    static MMDModelOpenGL create(String modelFilename, String modelDir, boolean isPMD, long layerCount) {
        if (!MMDModelOpenGL.isShaderInited && MMDModelOpenGL.isMMDShaderEnabled) {
            MMDModelOpenGL.InitShader();
        }

        NativeFunc nf = NativeFunc.GetInst();
        long model;
        if (isPMD) {
            model = nf.LoadModelPMD(modelFilename, modelDir, layerCount);
        } else {
            model = nf.LoadModelPMX(modelFilename, modelDir, layerCount);
        }
        if (model == 0) {
            logger.warn(String.format("Cannot open model: '%s'.", modelFilename));
            return null;
        }

        MMDModelOpenGL result = createFromHandle(model, modelDir);
        if (result == null) {
            nf.DeleteModel(model);
        }
        return result;
    }

    static MMDModelOpenGL createFromHandle(long handle, String directory) {
        var model = new MMDModelOpenGL();
        var keys = new ArrayList<String>();
        model.applyBaseState(handle, directory, keys);
        try {
            var uploads = new ModelUploadPlan();
            prepareGeometry(model, uploads);
            boolean vrm = NativeFunc.GetInst().IsVrmModel(handle);
            if (!vrm) for (var material : model.mats) bindSharedTexture(material, keys);
            bindSharedTexture(model.lightMapMaterial, keys);
            uploads.finishImmediately();
            ensureLightMap(model);
            return model;
        } catch (RuntimeException | Error failure) {
            // The caller retains the native handle when construction fails.
            model.applyBaseState(0, directory, keys);
            model.dispose();
            if (failure instanceof Error error) throw error;
            logger.error("CPU 蒙皮模型创建失败", failure);
            return null;
        }
    }

    private static void bindSharedTexture(MMDMaterial material, List<String> keys) {
        if (material.texturePath.isEmpty()) return;
        var texture = MMDTextureManager.GetTexture(material.texturePath);
        if (texture == null) return;
        material.tex = texture.tex;
        material.hasAlpha = texture.hasAlpha;
        MMDTextureManager.addRef(material.texturePath);
        keys.add(material.texturePath);
    }

    /** Only the queued actions need a graphics context. The native handle owns the index view. */
    static void prepareGeometry(MMDModelOpenGL model, ModelUploadPlan uploads) {
        NativeFunc nf = NativeFunc.GetInst();
        long handle = model.getModelHandle();
        int vertices = Math.toIntExact(nf.GetVertexCount(handle));
        model.vertexCount = vertices;
        int xyz = Math.multiplyExact(vertices, 12);
        int uv = Math.multiplyExact(vertices, 8);
        int rgba = Math.multiplyExact(vertices, 16);
        model.posBuffer = MemoryUtil.memAlloc(xyz);
        model.norBuffer = MemoryUtil.memAlloc(xyz);
        model.uv0Buffer = MemoryUtil.memAlloc(uv);
        model.uv1Buffer = MemoryUtil.memAlloc(uv);
        model.uv2Buffer = MemoryUtil.memAlloc(uv);
        model.colorBuffer = MemoryUtil.memAlloc(rgba);
        nf.CopyDataToByteBuffer(model.uv0Buffer, nf.GetUVs(handle), uv);
        if (nf.IsVrmModel(handle)) {
            if (!nf.CopyVrmVertexAttributes(handle, model.uv1Buffer, model.colorBuffer))
                throw new IllegalStateException("VRM vertex attributes do not match the mesh");
        } else {
            var colors = model.colorBuffer.asFloatBuffer();
            for (int i = 0; i < colors.capacity(); i++) colors.put(1f);
            var light = model.uv1Buffer.asIntBuffer();
            for (int i = 0; i < light.capacity(); i++) light.put(15);
        }
        model.indexElementSize = Math.toIntExact(nf.GetIndexElementSize(handle));
        model.indexType = switch (model.indexElementSize) {
            case 1 -> GL_UNSIGNED_BYTE;
            case 2 -> GL_UNSIGNED_SHORT;
            case 4 -> GL_UNSIGNED_INT;
            default -> throw new IllegalArgumentException("Invalid model index size");
        };
        int indexBytes = Math.toIntExact(nf.GetIndexCount(handle) * model.indexElementSize);
        ByteBuffer indices = MemoryUtil.memByteBuffer(nf.GetIndices(handle), indexBytes);
        uploads.once(() -> {
            if (!MMDModelOpenGL.isShaderInited && MMDModelOpenGL.isMMDShaderEnabled) MMDModelOpenGL.InitShader();
            model.vertexArrayObject = glGenVertexArrays();
        });
        uploads.buffer(indexBytes, indices, GL_STATIC_DRAW, id -> model.indexBufferObject = id);
        uploads.buffer(xyz, null, GL_DYNAMIC_DRAW, id -> model.vertexBufferObject = id);
        uploads.buffer(xyz, null, GL_DYNAMIC_DRAW, id -> model.normalBufferObject = id);
        uploads.buffer(uv, model.uv0Buffer, GL_DYNAMIC_DRAW, id -> model.texcoordBufferObject = id);
        uploads.buffer(uv, model.uv1Buffer, GL_STATIC_DRAW, id -> model.uv1BufferObject = id);
        uploads.buffer(rgba, model.colorBuffer, GL_STATIC_DRAW, id -> model.colorBufferObject = id);
        uploads.buffer(uv, null, GL_DYNAMIC_DRAW, id -> model.uv2BufferObject = id);

        model.mats = new MMDMaterial[Math.toIntExact(nf.GetMaterialCount(handle))];
        for (int i = 0; i < model.mats.length; i++) {
            var material = model.mats[i] = new MMDMaterial();
            material.name = Objects.toString(nf.GetMaterialName(handle, i), "");
            material.texturePath = Objects.toString(nf.GetMaterialTex(handle, i), "");
        }
        model.lightMapMaterial = new MMDMaterial();
        model.lightMapMaterial.texturePath = model.getModelDir() + "/lightMap.png";
        model.hasUvMorph = nf.GetUvMorphCount(handle) > 0;
        model.modelViewMatBuff = MemoryUtil.memAllocFloat(16);
        model.projMatBuff = MemoryUtil.memAllocFloat(16);
        model.light0Buff = MemoryUtil.memAllocFloat(3);
        model.light1Buff = MemoryUtil.memAllocFloat(3);
        int morphCount = Math.toIntExact(nf.GetMaterialMorphResultCount(handle));
        if (morphCount > 0)
            model.applyMaterialMorphState(morphCount, MemoryUtil.memAlloc(Math.multiplyExact(morphCount, 56 * 4)));
        model.subMeshCount = Math.toIntExact(nf.GetSubMeshCount(handle));
        model.subMeshDataBuf = MemoryUtil.memAlloc(Math.multiplyExact(model.subMeshCount, 20));
        nf.SetAutoBlinkEnabled(handle, true);
    }

    static void ensureLightMap(MMDModelOpenGL model) {
        if (model.lightMapMaterial.tex != 0) return;
        model.lightMapMaterial.tex = MMDTextureUpload.createWhiteLightMap();
        model.lightMapMaterial.ownsTexture = true;
        model.lightMapMaterial.hasAlpha = true;
    }
}
