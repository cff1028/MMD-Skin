use jni::objects::{JByteBuffer, JClass, JString};
use jni::sys::{jboolean, jbyte, jfloat, jfloatArray, jint, jlong, jstring};
use jni::JNIEnv;
use std::ptr;
use std::sync::Arc;

use crate::animation::fbx_loader;
use crate::animation::{VmdAnimation, VmdFile};
use crate::model::{load_pmx, load_vrm};
use crate::texture::load_texture;

use super::{
    register_animation, register_model, ANIMATIONS, FBX_CACHE, MODELS, TEXTURES,
};

const VERSION: &str = "v1.0.6";

/// Check the signed vertex count against both buffers before converting it to a byte count.
fn checked_vertex_copy_bytes<T>(source_elements: usize, vertex_count: jint,
    components: usize, destination_capacity: usize) -> Option<usize> {
    let vertices = usize::try_from(vertex_count).ok().filter(|count| *count > 0)?;
    if components == 0 { return None; }
    let elements = vertices.checked_mul(components)?;
    if elements > source_elements { return None; }
    let bytes = elements.checked_mul(std::mem::size_of::<T>())?;
    (bytes > 0 && bytes <= destination_capacity).then_some(bytes)
}

fn copy_packed_vertices<T: Copy>(env: &JNIEnv, buffer: &JByteBuffer,
    source: &[T], vertex_count: jint, components: usize) -> jint {
    let Ok(capacity) = env.get_direct_buffer_capacity(buffer) else { return 0; };
    let Some(bytes) = checked_vertex_copy_bytes::<T>(source.len(), vertex_count, components, capacity)
        else { return 0; };
    let Ok(destination) = env.get_direct_buffer_address(buffer) else { return 0; };
    if destination.is_null() { return 0; }
    // The model lock keeps the source live. JNI must supply a separate direct buffer.
    unsafe { ptr::copy_nonoverlapping(source.as_ptr().cast::<u8>(), destination, bytes); }
    vertex_count
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetVersion(
    env: JNIEnv,
    _class: JClass,
) -> jstring {
    match env.new_string(VERSION) {
        Ok(s) => s.into_raw(),
        Err(_) => ptr::null_mut(),
    }
}

/// # Safety
/// The caller must keep `data` alive and `pos` within the allocation for the entire read.
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_ReadByte(
    _env: JNIEnv,
    _class: JClass,
    data: jlong,
    pos: jlong,
) -> jbyte {
    if data == 0 {
        return 0;
    }
    unsafe {
        let ptr = (data + pos) as *const u8;
        *ptr as jbyte
    }
}

/// # Safety
/// The caller must provide `len` readable bytes at `data` that do not overlap the direct buffer.
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_CopyDataToByteBuffer(
    env: JNIEnv,
    _class: JClass,
    buffer: JByteBuffer,
    data: jlong,
    len: jlong,
) {
    if data == 0 || len <= 0 {
        return;
    }

    let dst = match env.get_direct_buffer_address(&buffer) {
        Ok(p) => p,
        Err(_) => return,
    };
    let capacity = match env.get_direct_buffer_capacity(&buffer) {
        Ok(c) => c,
        Err(_) => return,
    };
    let copy_len = len as usize;
    if copy_len > capacity {
        log::error!(
            "CopyDataToByteBuffer: 长度 {} 超过缓冲区容量 {}，已阻止越界写入",
            copy_len,
            capacity
        );
        return;
    }
    unsafe {
        let src = data as *const u8;
        ptr::copy_nonoverlapping(src, dst, copy_len);
    }
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_LoadModelPMX(
    mut env: JNIEnv,
    _class: JClass,
    filename: JString,
    _dir: JString,
    _layer_count: jlong,
) -> jlong {
    let filename_str: String = match env.get_string(&filename) {
        Ok(s) => s.into(),
        Err(_) => return 0,
    };

    match load_pmx(&filename_str) {
        Ok(mut model) => {
            if !model.rigid_bodies.is_empty() {
                log::info!(
                    "模型包含 {} 个刚体, {} 个关节, 自动初始化物理",
                    model.rigid_bodies.len(),
                    model.joints.len()
                );
                model.init_physics();
            }
            register_model(model)
        }
        Err(e) => {
            log::error!("Failed to load PMX: {}", e);
            0
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_LoadModelPMD(
    _env: JNIEnv,
    _class: JClass,
    _filename: JString,
    _dir: JString,
    _layer_count: jlong,
) -> jlong {
    log::warn!("PMD format not supported yet");
    0
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_DeleteModel(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) {
    let removed = MODELS.write().unwrap_or_else(|e| e.into_inner()).remove(&model);
    drop(removed); // Destruction of a large preview must not hold the world model registry lock.
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_UpdateModel(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    delta_time: jfloat,
) {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let mut model = model_arc.lock().unwrap();
        model.tick_animation(delta_time);
    }
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetVertexCount(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jlong {
    let models = MODELS.read().unwrap();
    models
        .get(&model)
        .map(|m| m.lock().unwrap().vertex_count() as jlong)
        .unwrap_or(0)
}

/// # Safety
/// Read this address within the current frame, before any model update or release.
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetPoss(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jlong {
    let models = MODELS.read().unwrap();
    models
        .get(&model)
        .map(|m| {
            let mg = m.lock().unwrap();
            if mg.update_positions_raw.is_empty() {
                0
            } else {
                mg.get_positions_ptr() as jlong
            }
        })
        .unwrap_or(0)
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetNormals(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jlong {
    let models = MODELS.read().unwrap();
    models
        .get(&model)
        .map(|m| {
            let mg = m.lock().unwrap();
            if mg.update_normals_raw.is_empty() {
                0
            } else {
                mg.get_normals_ptr() as jlong
            }
        })
        .unwrap_or(0)
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetUVs(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jlong {
    let models = MODELS.read().unwrap();
    models
        .get(&model)
        .map(|m| {
            let mg = m.lock().unwrap();
            if mg.update_uvs_raw.is_empty() {
                0
            } else {
                mg.get_uvs_ptr() as jlong
            }
        })
        .unwrap_or(0)
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetIndexElementSize(
    _env: JNIEnv,
    _class: JClass,
    _model: jlong,
) -> jlong {
    4
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetIndexCount(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jlong {
    let models = MODELS.read().unwrap();
    models
        .get(&model)
        .map(|m| m.lock().unwrap().index_count() as jlong)
        .unwrap_or(0)
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetIndices(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jlong {
    let models = MODELS.read().unwrap();
    models
        .get(&model)
        .map(|m| m.lock().unwrap().get_indices_ptr() as jlong)
        .unwrap_or(0)
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetMaterialCount(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jlong {
    let models = MODELS.read().unwrap();
    models
        .get(&model)
        .map(|m| m.lock().unwrap().material_count() as jlong)
        .unwrap_or(0)
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetMaterialTex(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
    pos: jlong,
) -> jstring {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let model = model_arc.lock().unwrap();
        let idx = pos as usize;
        if idx < model.materials.len() {
            let tex_idx = model.materials[idx].texture_index;
            if tex_idx >= 0 && (tex_idx as usize) < model.texture_paths.len() {
                if let Ok(s) = env.new_string(&model.texture_paths[tex_idx as usize]) {
                    return s.into_raw();
                }
            }
        }
    }
    env.new_string("")
        .map(|s| s.into_raw())
        .unwrap_or(ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetMaterialSpTex(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
    pos: jlong,
) -> jstring {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let model = model_arc.lock().unwrap();
        let idx = pos as usize;
        if idx < model.materials.len() {
            let env_idx = model.materials[idx].environment_index;
            if env_idx >= 0 && (env_idx as usize) < model.texture_paths.len() {
                if let Ok(s) = env.new_string(&model.texture_paths[env_idx as usize]) {
                    return s.into_raw();
                }
            }
        }
    }
    env.new_string("")
        .map(|s| s.into_raw())
        .unwrap_or(ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetMaterialToonTex(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
    pos: jlong,
) -> jstring {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let model = model_arc.lock().unwrap();
        let idx = pos as usize;
        if idx < model.materials.len() {
            let toon_idx = model.materials[idx].toon_index;
            if toon_idx >= 0 && (toon_idx as usize) < model.texture_paths.len() {
                if let Ok(s) = env.new_string(&model.texture_paths[toon_idx as usize]) {
                    return s.into_raw();
                }
            }
        }
    }
    env.new_string("")
        .map(|s| s.into_raw())
        .unwrap_or(ptr::null_mut())
}

// Keep separate color buffers so querying one channel cannot invalidate another channel's pointer.
thread_local! {
    static AMBIENT_BUFFER: std::cell::RefCell<[f32; 4]> = std::cell::RefCell::new([0.0; 4]);
    static DIFFUSE_BUFFER: std::cell::RefCell<[f32; 4]> = std::cell::RefCell::new([0.0; 4]);
    static SPECULAR_BUFFER: std::cell::RefCell<[f32; 4]> = std::cell::RefCell::new([0.0; 4]);
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetMaterialAmbient(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    pos: jlong,
) -> jlong {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let model = model_arc.lock().unwrap();
        let idx = pos as usize;
        if idx < model.materials.len() {
            let ambient = model.materials[idx].ambient;
            AMBIENT_BUFFER.with(|buf| {
                let mut b = buf.borrow_mut();
                b[0] = ambient.x;
                b[1] = ambient.y;
                b[2] = ambient.z;
                b[3] = 1.0;
                b.as_ptr() as jlong
            })
        } else {
            0
        }
    } else {
        0
    }
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetMaterialDiffuse(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    pos: jlong,
) -> jlong {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let model = model_arc.lock().unwrap();
        let idx = pos as usize;
        if idx < model.materials.len() {
            let diffuse = model.materials[idx].diffuse;
            DIFFUSE_BUFFER.with(|buf| {
                let mut b = buf.borrow_mut();
                b[0] = diffuse.x;
                b[1] = diffuse.y;
                b[2] = diffuse.z;
                b[3] = diffuse.w;
                b.as_ptr() as jlong
            })
        } else {
            0
        }
    } else {
        0
    }
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetMaterialSpecular(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    pos: jlong,
) -> jlong {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let model = model_arc.lock().unwrap();
        let idx = pos as usize;
        if idx < model.materials.len() {
            let specular = model.materials[idx].specular;
            SPECULAR_BUFFER.with(|buf| {
                let mut b = buf.borrow_mut();
                b[0] = specular.x;
                b[1] = specular.y;
                b[2] = specular.z;
                b[3] = 1.0;
                b.as_ptr() as jlong
            })
        } else {
            0
        }
    } else {
        0
    }
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetMaterialSpecularPower(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    pos: jlong,
) -> jfloat {
    let models = MODELS.read().unwrap();
    models
        .get(&model)
        .and_then(|m| {
            let model = m.lock().unwrap();
            model
                .materials
                .get(pos as usize)
                .map(|mat| mat.specular_strength)
        })
        .unwrap_or(1.0)
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetMaterialAlpha(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    pos: jlong,
) -> jfloat {
    let models = MODELS.read().unwrap();
    models
        .get(&model)
        .and_then(|m| {
            let model = m.lock().unwrap();
            model.materials.get(pos as usize).map(|mat| mat.diffuse.w)
        })
        .unwrap_or(1.0)
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetMaterialTextureMulFactor(
    _env: JNIEnv,
    _class: JClass,
    _model: jlong,
    _pos: jlong,
) -> jlong {
    static DEFAULT_MUL: [f32; 4] = [1.0, 1.0, 1.0, 1.0];
    DEFAULT_MUL.as_ptr() as jlong
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetMaterialTextureAddFactor(
    _env: JNIEnv,
    _class: JClass,
    _model: jlong,
    _pos: jlong,
) -> jlong {
    static DEFAULT_ADD: [f32; 4] = [0.0, 0.0, 0.0, 0.0];
    DEFAULT_ADD.as_ptr() as jlong
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetMaterialSpTextureMode(
    _env: JNIEnv,
    _class: JClass,
    _model: jlong,
    _pos: jlong,
) -> jint {
    0
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetMaterialSpTextureMulFactor(
    _env: JNIEnv,
    _class: JClass,
    _model: jlong,
    _pos: jlong,
) -> jlong {
    static DEFAULT_MUL: [f32; 4] = [1.0, 1.0, 1.0, 1.0];
    DEFAULT_MUL.as_ptr() as jlong
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetMaterialSpTextureAddFactor(
    _env: JNIEnv,
    _class: JClass,
    _model: jlong,
    _pos: jlong,
) -> jlong {
    static DEFAULT_ADD: [f32; 4] = [0.0, 0.0, 0.0, 0.0];
    DEFAULT_ADD.as_ptr() as jlong
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetMaterialToonTextureMulFactor(
    _env: JNIEnv,
    _class: JClass,
    _model: jlong,
    _pos: jlong,
) -> jlong {
    static DEFAULT_MUL: [f32; 4] = [1.0, 1.0, 1.0, 1.0];
    DEFAULT_MUL.as_ptr() as jlong
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetMaterialToonTextureAddFactor(
    _env: JNIEnv,
    _class: JClass,
    _model: jlong,
    _pos: jlong,
) -> jlong {
    static DEFAULT_ADD: [f32; 4] = [0.0, 0.0, 0.0, 0.0];
    DEFAULT_ADD.as_ptr() as jlong
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetMaterialBothFace(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    pos: jlong,
) -> jboolean {
    let models = MODELS.read().unwrap();
    models
        .get(&model)
        .and_then(|m| {
            let model = m.lock().unwrap();
            model
                .materials
                .get(pos as usize)
                .map(|mat| mat.is_double_sided())
        })
        .map(|v| if v { 1u8 } else { 0u8 })
        .unwrap_or(0u8)
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetSubMeshCount(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jlong {
    let models = MODELS.read().unwrap();
    models
        .get(&model)
        .map(|m| m.lock().unwrap().submesh_count() as jlong)
        .unwrap_or(0)
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetSubMeshMaterialID(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    pos: jlong,
) -> jint {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let model = model_arc.lock().unwrap();
        let idx = pos as usize;
        if idx < model.submeshes.len() {
            return model.submeshes[idx].material_id;
        }
    }
    0
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetSubMeshBeginIndex(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    pos: jlong,
) -> jint {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let model = model_arc.lock().unwrap();
        let idx = pos as usize;
        if idx < model.submeshes.len() {
            return model.submeshes[idx].begin_index as jint;
        }
    }
    0
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_IsSubMeshVisible(
    _env: JNIEnv, _class: JClass, model: jlong, pos: jlong,
) -> jboolean {
    let models = MODELS.read().unwrap();
    models.get(&model).map(|model| model.lock().unwrap().is_submesh_visible(pos as usize) as u8).unwrap_or(0)
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetSubMeshVertexCount(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    pos: jlong,
) -> jint {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let model = model_arc.lock().unwrap();
        let idx = pos as usize;
        if idx < model.submeshes.len() {
            return model.submeshes[idx].index_count as jint;
        }
    }
    0
}

/// Layer 0 is the base pose. Layers 1 through 3 are overlays.
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_ChangeModelAnim(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    anim: jlong,
    layer: jlong,
) {
    // Release the animation lock before taking the model lock to avoid lock inversion.
    let anim_opt = {
        let animations = ANIMATIONS.read().unwrap();
        animations.get(&anim).cloned()
    };
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let mut model = model_arc.lock().unwrap();
        let layer_id = layer as usize;
        model.set_layer_animation(layer_id, anim_opt);
        model.play_layer(layer_id);
    }
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_ResetModelPhysics(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let mut model = model_arc.lock().unwrap();
        model.reset_physics();
    }
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_LoadAnimation(
    mut env: JNIEnv,
    _class: JClass,
    model_handle: jlong,
    filename: JString,
) -> jlong {
    let filename_str: String = match env.get_string(&filename) {
        Ok(s) => s.into(),
        Err(_) => return 0,
    };

    // Use `path.fbx#StackName` to select a take from a multi-stack FBX file.
    let (file_path, stack_name) = if let Some(pos) = filename_str.rfind('#') {
        let lower = filename_str[..pos].to_ascii_lowercase();
        if lower.ends_with(".fbx") {
            (&filename_str[..pos], Some(&filename_str[pos + 1..]))
        } else {
            (filename_str.as_str(), None)
        }
    } else {
        (filename_str.as_str(), None)
    };

    let lower = file_path.to_ascii_lowercase();
    let is_fbx = lower.ends_with(".fbx");

    // Copy the arm reference pose before parsing the FBX so file I/O never holds the model lock.
    let arm_positions = if is_fbx {
        let models = MODELS.read().unwrap();
        if let Some(model_arc) = models.get(&model_handle) {
            let model = model_arc.lock().unwrap();
            let mut pos = std::collections::HashMap::new();
            for name in &[
                "左肩",
                "左腕",
                "左ひじ",
                "左手首",
                "右肩",
                "右腕",
                "右ひじ",
                "右手首",
            ] {
                if let Some(idx) = model.bone_manager.find_bone_by_name(name) {
                    if let Some(bone) = model.bone_manager.get_bone(idx) {
                        pos.insert(name.to_string(), bone.initial_position);
                    }
                }
            }
            pos
        } else {
            std::collections::HashMap::new()
        }
    } else {
        std::collections::HashMap::new()
    };

    let result = if is_fbx {
        let cache = {
            let cache_map = FBX_CACHE.read().unwrap();
            cache_map.get(file_path).cloned()
        };
        let cache = match cache {
            Some(c) => c,
            None => match fbx_loader::FbxCache::load(file_path) {
                Ok(c) => {
                    let arc = Arc::new(c);
                    let mut cache_map = FBX_CACHE.write().unwrap();
                    cache_map.insert(file_path.to_string(), arc.clone());
                    arc
                }
                Err(e) => {
                    log::error!("FBX 解析失败: {}", e);
                    return 0;
                }
            },
        };
        cache.load_animation(stack_name).map(|mut anim| {
            fbx_loader::apply_arm_retarget_correction_with_reference(
                &mut anim,
                &arm_positions,
                Some(cache.arm_reference_dirs()),
            );
            register_animation(anim)
        })
    } else {
        VmdFile::load(file_path).map(|vmd| register_animation(VmdAnimation::from_vmd_file(vmd)))
    };

    match result {
        Ok(handle) => handle,
        Err(e) => {
            log::error!("Failed to load animation: {}", e);
            0
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_PreloadFbxFile(
    mut env: JNIEnv,
    _class: JClass,
    filename: JString,
) -> jboolean {
    let path: String = match env.get_string(&filename) {
        Ok(s) => s.into(),
        Err(_) => return 0,
    };
    {
        let cache_map = FBX_CACHE.read().unwrap();
        if cache_map.contains_key(&path) {
            return 1;
        }
    }
    match fbx_loader::FbxCache::load(&path) {
        Ok(c) => {
            let mut cache_map = FBX_CACHE.write().unwrap();
            cache_map.insert(path, Arc::new(c));
            1
        }
        Err(e) => {
            log::error!("FBX 预加载失败: {}", e);
            0
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_ListFbxStacks(
    mut env: JNIEnv,
    _class: JClass,
    filename: JString,
) -> jstring {
    let path: String = match env.get_string(&filename) {
        Ok(s) => s.into(),
        Err(_) => return ptr::null_mut(),
    };
    let stacks = {
        let cache_map = FBX_CACHE.read().unwrap();
        cache_map.get(&path).map(|c| c.stack_names().to_vec())
    };
    let stacks = match stacks {
        Some(s) => s,
        None => match fbx_loader::list_fbx_stacks(&path) {
            Ok(s) => s,
            Err(e) => {
                log::error!("列出 FBX Stack 失败: {}", e);
                return ptr::null_mut();
            }
        },
    };
    let json = serde_json::to_string(&stacks).unwrap_or_else(|_| "[]".to_string());
    match env.new_string(&json) {
        Ok(s) => s.into_raw(),
        Err(_) => ptr::null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_ClearFbxCache(
    _env: JNIEnv,
    _class: JClass,
) {
    let mut cache_map = FBX_CACHE.write().unwrap();
    cache_map.clear();
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_DeleteAnimation(
    _env: JNIEnv,
    _class: JClass,
    anim: jlong,
) {
    let mut animations = ANIMATIONS.write().unwrap_or_else(|e| e.into_inner());
    animations.remove(&anim);
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_HasCameraData(
    _env: JNIEnv,
    _class: JClass,
    anim: jlong,
) -> jboolean {
    let animations = ANIMATIONS.read().unwrap();
    if let Some(animation) = animations.get(&anim) {
        if animation.has_camera() {
            1u8
        } else {
            0u8
        }
    } else {
        0u8
    }
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetAnimMaxFrame(
    _env: JNIEnv,
    _class: JClass,
    anim: jlong,
) -> jfloat {
    let animations = ANIMATIONS.read().unwrap();
    if let Some(animation) = animations.get(&anim) {
        animation.max_frame() as jfloat
    } else {
        0.0
    }
}

/// Write a 32-byte record with position (3 floats), Euler angles in radians (3 floats), field of view
/// (1 float) and perspective flag (1 integer).
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetCameraTransform(
    env: JNIEnv,
    _class: JClass,
    anim: jlong,
    frame: jfloat,
    buffer: JByteBuffer,
) {
    let animations = ANIMATIONS.read().unwrap();
    if let Some(animation) = animations.get(&anim) {
        let transform = animation.get_camera_transform(frame);

        let dst = match env.get_direct_buffer_address(&buffer) {
            Ok(p) => p,
            Err(_) => return,
        };
        let capacity = env.get_direct_buffer_capacity(&buffer).unwrap_or(0);
        if capacity < 32 {
            log::error!("GetCameraTransform: 缓冲区容量 {} < 32 字节", capacity);
            return;
        }
        unsafe {
            let ptr = dst as *mut f32;
            *ptr.add(0) = transform.position.x;
            *ptr.add(1) = transform.position.y;
            *ptr.add(2) = transform.position.z;
            *ptr.add(3) = transform.rotation.x;
            *ptr.add(4) = transform.rotation.y;
            *ptr.add(5) = transform.rotation.z;
            *ptr.add(6) = transform.fov;
            let i_ptr = ptr.add(7) as *mut i32;
            *i_ptr = if transform.is_perspective { 1 } else { 0 };
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_HasBoneData(
    _env: JNIEnv,
    _class: JClass,
    anim: jlong,
) -> jboolean {
    let animations = ANIMATIONS.read().unwrap();
    if let Some(animation) = animations.get(&anim) {
        if animation.has_bones() {
            1u8
        } else {
            0u8
        }
    } else {
        0u8
    }
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_HasMorphData(
    _env: JNIEnv,
    _class: JClass,
    anim: jlong,
) -> jboolean {
    let animations = ANIMATIONS.read().unwrap();
    if let Some(animation) = animations.get(&anim) {
        if animation.has_morphs() {
            1u8
        } else {
            0u8
        }
    } else {
        0u8
    }
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_MergeAnimation(
    _env: JNIEnv,
    _class: JClass,
    target: jlong,
    source: jlong,
) {
    let (target_clone, source_ref) = {
        let animations = ANIMATIONS.read().unwrap();
        let t = animations.get(&target).cloned();
        let s = animations.get(&source).cloned();
        (t, s)
    };

    if let (Some(target_arc), Some(source_arc)) = (target_clone, source_ref) {
        let mut merged = (*target_arc).clone();
        merged.merge(&source_arc);
        let mut animations = ANIMATIONS.write().unwrap();
        animations.insert(target, Arc::new(merged));
    }
}

/// Java passes a column-major 4x4 transform as 16 floats.
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetModelTransform(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    m00: jfloat,
    m01: jfloat,
    m02: jfloat,
    m03: jfloat,
    m10: jfloat,
    m11: jfloat,
    m12: jfloat,
    m13: jfloat,
    m20: jfloat,
    m21: jfloat,
    m22: jfloat,
    m23: jfloat,
    m30: jfloat,
    m31: jfloat,
    m32: jfloat,
    m33: jfloat,
) {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let mut model = model_arc.lock().unwrap();
        let transform = glam::Mat4::from_cols_array(&[
            m00, m01, m02, m03, m10, m11, m12, m13, m20, m21, m22, m23, m30, m31, m32, m33,
        ]);
        model.set_model_transform(transform);
    }
}

/// Inertia uses scaled model coordinates and yaw in radians.
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetModelPositionAndYaw(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    pos_x: jfloat,
    pos_y: jfloat,
    pos_z: jfloat,
    yaw: jfloat,
) {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let mut model = model_arc.lock().unwrap();
        model.set_model_position_and_yaw(pos_x, pos_y, pos_z, yaw);
    }
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetHeadAngle(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    head_x: jfloat,
    head_y: jfloat,
    head_z: jfloat,
    _is_head_in_sync: jboolean,
) {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let mut model = model_arc.lock().unwrap();
        model.set_head_angle(head_x, head_y, head_z);
    }
}

/// Eye angles are in radians. Positive X looks up and positive Y looks left.
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetEyeAngle(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    eye_x: jfloat,
    eye_y: jfloat,
) {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let mut model = model_arc.lock().unwrap();
        model.set_eye_angle(eye_x, eye_y);
    }
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetEyeMaxAngle(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    max_angle: jfloat,
) {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let mut model = model_arc.lock().unwrap();
        model.set_eye_max_angle(max_angle);
    }
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetEyeTrackingEnabled(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    enabled: jboolean,
) {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let mut model = model_arc.lock().unwrap();
        model.set_eye_tracking_enabled(enabled != 0);
    }
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_IsEyeTrackingEnabled(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jboolean {
    let models = MODELS.read().unwrap();
    models
        .get(&model)
        .map(|m| {
            let model = m.lock().unwrap();
            if model.is_eye_tracking_enabled() {
                1u8
            } else {
                0u8
            }
        })
        .unwrap_or(0u8)
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetAutoBlinkEnabled(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    enabled: jboolean,
) {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let mut model = model_arc.lock().unwrap();
        model.set_auto_blink_enabled(enabled != 0);
    }
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_IsAutoBlinkEnabled(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jboolean {
    let models = MODELS.read().unwrap();
    models
        .get(&model)
        .map(|m| {
            let model = m.lock().unwrap();
            if model.is_auto_blink_enabled() {
                1u8
            } else {
                0u8
            }
        })
        .unwrap_or(0u8)
}

/// Both the blink interval and the duration are measured in seconds.
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetBlinkParams(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    interval: jfloat,
    duration: jfloat,
) {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let mut model = model_arc.lock().unwrap();
        model.set_blink_params(interval, duration);
    }
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_PlayLayer(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    layer: jlong,
) {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let mut model = model_arc.lock().unwrap();
        model.play_layer(layer as usize);
    }
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_StopLayer(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    layer: jlong,
) {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let mut model = model_arc.lock().unwrap();
        model.stop_layer(layer as usize);
    }
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_PauseLayer(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    layer: jlong,
) {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let mut model = model_arc.lock().unwrap();
        model.pause_layer(layer as usize);
    }
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_ResumeLayer(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    layer: jlong,
) {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let mut model = model_arc.lock().unwrap();
        model.resume_layer(layer as usize);
    }
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetLayerWeight(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    layer: jlong,
    weight: jfloat,
) {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let mut model = model_arc.lock().unwrap();
        model.set_layer_weight(layer as usize, weight);
    }
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetLayerSpeed(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    layer: jlong,
    speed: jfloat,
) {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let mut model = model_arc.lock().unwrap();
        model.set_layer_speed(layer as usize, speed);
    }
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SeekLayer(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    layer: jlong,
    frame: jfloat,
) {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let mut model = model_arc.lock().unwrap();
        model.seek_layer(layer as usize, frame);
    }
}

/// Fade durations are measured in seconds.
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetLayerFadeTimes(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    layer: jlong,
    fade_in: jfloat,
    fade_out: jfloat,
) {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let mut model = model_arc.lock().unwrap();
        model.set_layer_fade_times(layer as usize, fade_in, fade_out);
    }
}

/// Crossfade from the current pose over `transition_time` seconds. A zero animation handle clears the
/// layer.
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_TransitionLayerTo(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    layer: jlong,
    animation: jlong,
    transition_time: jfloat,
) {
    let anim = if animation != 0 {
        let animations = ANIMATIONS.read().unwrap();
        animations.get(&animation).cloned()
    } else {
        None
    };
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let mut model = model_arc.lock().unwrap();
        model.transition_layer_to(layer as usize, anim, transition_time);
    }
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetLayerMaxFrame(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    layer: jlong,
) -> jfloat {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let model = model_arc.lock().unwrap();
        return model.get_layer_max_frame(layer as usize) as jfloat;
    }
    0.0
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_IsLayerAnimationFinished(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    layer: jlong,
) -> jboolean {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let model = model_arc.lock().unwrap();
        if model.is_layer_finished(layer as usize) {
            1
        } else {
            0
        }
    } else {
        1 // Treat a missing model as finished so callers waiting for playback can proceed.
    }
}

/// Limit playback to the named bone and its descendants. Pass null to clear the mask.
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetLayerBoneMask(
    mut env: JNIEnv,
    _class: JClass,
    model: jlong,
    layer: jlong,
    bone_name: JString,
) -> jboolean {
    let name_opt: Option<String> = if bone_name.is_null() {
        None
    } else {
        match env.get_string(&bone_name) {
            Ok(s) => Some(s.into()),
            Err(_) => return 0,
        }
    };

    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let mut model = model_arc.lock().unwrap();
        let ok = model.set_layer_bone_mask_by_name(layer as usize, name_opt.as_deref());
        if ok {
            1
        } else {
            0
        }
    } else {
        0
    }
}

/// Protect the named subtree from this layer. Pass null to clear the exclusion.
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetLayerBoneExclude(
    mut env: JNIEnv,
    _class: JClass,
    model: jlong,
    layer: jlong,
    bone_name: JString,
) -> jboolean {
    let name_opt: Option<String> = if bone_name.is_null() {
        None
    } else {
        match env.get_string(&bone_name) {
            Ok(s) => Some(s.into()),
            Err(_) => return 0,
        }
    };

    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let mut model = model_arc.lock().unwrap();
        let ok = model.set_layer_bone_exclude_by_name(layer as usize, name_opt.as_deref());
        if ok {
            1
        } else {
            0
        }
    } else {
        0
    }
}

/// Non-looping animations hold the final pose.
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetLayerLoop(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    layer: jlong,
    loop_play: jboolean,
) {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let mut model = model_arc.lock().unwrap();
        model.set_layer_loop(layer as usize, loop_play != 0);
    }
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_LoadTexture(
    mut env: JNIEnv,
    _class: JClass,
    filename: JString,
) -> jlong {
    let filename_str: String = match env.get_string(&filename) {
        Ok(s) => s.into(),
        Err(_) => return 0,
    };

    if let Some(id) = TEXTURES.write().unwrap().retain(&filename_str) {
        return id;
    }

    match load_texture(&filename_str) {
        Ok(texture) => {
            // Decoding runs outside the registry lock. Another reader can win that race.
            let mut textures = TEXTURES.write().unwrap();
            if let Some(id) = textures.retain(&filename_str) { return id; }
            textures.insert(filename_str, texture)
        }
        Err(e) => {
            log::error!("Failed to load texture: {}", e);
            0
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_DeleteTexture(
    _env: JNIEnv,
    _class: JClass,
    tex: jlong,
) {
    let removed = TEXTURES.write().unwrap_or_else(|e| e.into_inner()).release(tex);
    drop(removed);
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetTextureX(
    _env: JNIEnv,
    _class: JClass,
    tex: jlong,
) -> jint {
    let textures = TEXTURES.read().unwrap();
    textures.get(&tex).map(|t| t.width as jint).unwrap_or(0)
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetTextureY(
    _env: JNIEnv,
    _class: JClass,
    tex: jlong,
) -> jint {
    let textures = TEXTURES.read().unwrap();
    textures.get(&tex).map(|t| t.height as jint).unwrap_or(0)
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetTextureData(
    _env: JNIEnv,
    _class: JClass,
    tex: jlong,
) -> jlong {
    let textures = TEXTURES.read().unwrap();
    textures
        .get(&tex)
        .map(|t| t.data.as_ptr() as jlong)
        .unwrap_or(0)
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_TextureHasAlpha(
    _env: JNIEnv,
    _class: JClass,
    tex: jlong,
) -> jboolean {
    let textures = TEXTURES.read().unwrap();
    textures
        .get(&tex)
        .map(|t| if t.has_alpha { 1u8 } else { 0u8 })
        .unwrap_or(0u8)
}

use once_cell::sync::Lazy;
use std::sync::Mutex;

/// Hand out stable IDs so growing the registry cannot invalidate Java handles.
static MATRICES: Lazy<Mutex<std::collections::HashMap<i64, glam::Mat4>>> =
    Lazy::new(|| Mutex::new(std::collections::HashMap::new()));

fn next_matrix_id() -> i64 {
    use std::sync::atomic::{AtomicI64, Ordering};
    static MAT_COUNTER: AtomicI64 = AtomicI64::new(1);
    MAT_COUNTER.fetch_add(1, Ordering::SeqCst)
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_CreateMat(
    _env: JNIEnv,
    _class: JClass,
) -> jlong {
    let id = next_matrix_id();
    let mut matrices = MATRICES.lock().unwrap();
    matrices.insert(id, glam::Mat4::IDENTITY);
    id
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_DeleteMat(
    _env: JNIEnv,
    _class: JClass,
    mat: jlong,
) {
    let mut matrices = MATRICES.lock().unwrap_or_else(|e| e.into_inner());
    matrices.remove(&mat);
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_CopyMatToBuffer(
    env: JNIEnv,
    _class: JClass,
    mat: jlong,
    buffer: JByteBuffer,
) -> jboolean {
    let matrices = MATRICES.lock().unwrap();
    if let Some(m) = matrices.get(&mat) {
        let dst = match env.get_direct_buffer_address(&buffer) {
            Ok(p) => p,
            Err(_) => return 0,
        };
        let capacity = env.get_direct_buffer_capacity(&buffer).unwrap_or(0);
        if capacity < 64 {
            log::error!("CopyMatToBuffer: 缓冲区容量 {} < 64 字节", capacity);
            return 0;
        }
        unsafe {
            let src = m as *const glam::Mat4 as *const u8;
            ptr::copy_nonoverlapping(src, dst, 64);
        }
        return 1;
    }
    0
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetRightHandMat(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    mat: jlong,
) {
    set_hand_grip_matrix(model, mat, true, glam::Vec3::ZERO);
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetLeftHandMat(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    mat: jlong,
) {
    set_hand_grip_matrix(model, mat, false, glam::Vec3::ZERO);
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetHandGripMat(
    _env: JNIEnv, _class: JClass, model: jlong, mat: jlong, right: jboolean,
    x: jfloat, y: jfloat, z: jfloat,
) -> jboolean {
    set_hand_grip_matrix(model, mat, right != 0, glam::Vec3::new(x, y, z)) as jboolean
}

fn set_hand_grip_matrix(model: jlong, mat: jlong, right: bool, offset: glam::Vec3) -> bool {
    let models = MODELS.read().unwrap();
    let Some(model_arc) = models.get(&model) else { return false; };
    let grip = model_arc.lock().unwrap().hand_grip_matrix(right, offset);
    drop(models);
    let mut matrices = MATRICES.lock().unwrap();
    let Some(target) = matrices.get_mut(&mat) else { return false; };
    *target = grip;
    true
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_InitPhysics(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jboolean {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let mut model = model_arc.lock().unwrap();
        if model.init_physics() {
            return 1;
        }
    }
    0
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_ResetPhysics(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let mut model = model_arc.lock().unwrap();
        model.reset_physics();
    }
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetPhysicsEnabled(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    enabled: jboolean,
) {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let mut model = model_arc.lock().unwrap();
        model.set_physics_enabled(enabled != 0);
    }
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_IsPhysicsEnabled(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jboolean {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let model = model_arc.lock().unwrap();
        if model.is_physics_enabled() {
            return 1;
        }
    }
    0
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_HasPhysics(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jboolean {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let model = model_arc.lock().unwrap();
        if model.has_physics() {
            return 1;
        }
    }
    0
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetPhysicsDebugInfo(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jstring {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let model = model_arc.lock().unwrap();
        let debug_info = model.get_physics_debug_info();
        if let Ok(s) = env.new_string(&debug_info) {
            return s.into_raw();
        }
    }
    env.new_string("{}")
        .map(|s| s.into_raw())
        .unwrap_or(ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_IsMaterialVisible(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    index: jint,
) -> jboolean {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let model = model_arc.lock().unwrap();
        if model.is_material_visible(index as usize) {
            1
        } else {
            0
        }
    } else {
        1
    }
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetMaterialVisible(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    index: jint,
    visible: jboolean,
) {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let mut model = model_arc.lock().unwrap();
        model.set_material_visible(index as usize, visible != 0);
    }
}

/// Match partial material names and return the number of matching materials.
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetMaterialVisibleByName(
    mut env: JNIEnv,
    _class: JClass,
    model: jlong,
    name: JString,
    visible: jboolean,
) -> jint {
    let name_str: String = match env.get_string(&name) {
        Ok(s) => s.into(),
        Err(_) => return 0,
    };
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let mut model = model_arc.lock().unwrap();
        model.set_material_visible_by_name(&name_str, visible != 0) as jint
    } else {
        0
    }
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetAllMaterialsVisible(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    visible: jboolean,
) {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let mut model = model_arc.lock().unwrap();
        model.set_all_materials_visible(visible != 0);
    }
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetMaterialName(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
    index: jint,
) -> jstring {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let model = model_arc.lock().unwrap();
        if let Some(name) = model.get_material_name(index as usize) {
            if let Ok(s) = env.new_string(name) {
                return s.into_raw();
            }
        }
    }
    env.new_string("")
        .map(|s| s.into_raw())
        .unwrap_or(ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetMaterialNames(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jstring {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let model = model_arc.lock().unwrap();
        let names = model.get_material_names();
        let json = format!(
            "[{}]",
            names
                .iter()
                .map(|n| format!("\"{}\"", n.replace('"', "\\\"")))
                .collect::<Vec<_>>()
                .join(",")
        );
        if let Ok(s) = env.new_string(&json) {
            return s.into_raw();
        }
    }
    env.new_string("[]")
        .map(|s| s.into_raw())
        .unwrap_or(ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetBoneCount(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jint {
    let models = MODELS.read().unwrap();
    models
        .get(&model)
        .map(|m| m.lock().unwrap().bone_manager.bone_count() as jint)
        .unwrap_or(0)
}

/// Each skinning matrix is the global bone transform multiplied by its inverse bind.
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetSkinningMatrices(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jlong {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let model = model_arc.lock().unwrap();
        let matrices = model.bone_manager.get_skinning_matrices();
        if !matrices.is_empty() {
            return matrices.as_ptr() as jlong;
        }
    }
    0
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_CopySkinningMatricesToBuffer(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
    buffer: JByteBuffer,
) -> jint {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let model = model_arc.lock().unwrap();
        let matrices = model.bone_manager.get_skinning_matrices();
        if matrices.is_empty() {
            return 0;
        }

        let dst = match env.get_direct_buffer_address(&buffer) {
            Ok(p) => p,
            Err(_) => return 0,
        };
        let bone_count = matrices.len();
        let byte_size = bone_count * 64;
        let capacity = env.get_direct_buffer_capacity(&buffer).unwrap_or(0);
        if byte_size > capacity {
            log::error!(
                "CopySkinningMatricesToBuffer: 需要 {} 字节, 容量 {}",
                byte_size,
                capacity
            );
            return 0;
        }
        unsafe {
            let src = matrices.as_ptr() as *const u8;
            ptr::copy_nonoverlapping(src, dst, byte_size);
        }
        return bone_count as jint;
    }
    0
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetBoneIndices(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jlong {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let model = model_arc.lock().unwrap();
        let ptr = model.get_bone_indices_ptr();
        if ptr.is_null() {
            return 0;
        }
        return ptr as jlong;
    }
    0
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_CopyBoneIndicesToBuffer(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
    buffer: JByteBuffer,
    vertex_count: jint,
) -> jint {
    let models = MODELS.read().unwrap();
    let Some(model) = models.get(&model) else { return 0; };
    let model = model.lock().unwrap();
    if model.get_bone_indices_ptr().is_null() { return 0; }
    copy_packed_vertices(&env, &buffer, model.get_bone_indices(), vertex_count, 4)
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetBoneWeights(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jlong {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let model = model_arc.lock().unwrap();
        let ptr = model.get_bone_weights_ptr();
        if ptr.is_null() {
            return 0;
        }
        return ptr as jlong;
    }
    0
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_CopyBoneWeightsToBuffer(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
    buffer: JByteBuffer,
    vertex_count: jint,
) -> jint {
    let models = MODELS.read().unwrap();
    let Some(model) = models.get(&model) else { return 0; };
    let model = model.lock().unwrap();
    if model.get_bone_weights_ptr().is_null() { return 0; }
    copy_packed_vertices(&env, &buffer, model.get_bone_weights(), vertex_count, 4)
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetOriginalPositions(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jlong {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let model = model_arc.lock().unwrap();
        let ptr = model.get_original_positions_ptr();
        if ptr.is_null() {
            return 0;
        }
        return ptr as jlong;
    }
    0
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_CopyOriginalPositionsToBuffer(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
    buffer: JByteBuffer,
    vertex_count: jint,
) -> jint {
    let models = MODELS.read().unwrap();
    let Some(model) = models.get(&model) else { return 0; };
    let model = model.lock().unwrap();
    if model.get_original_positions_ptr().is_null() { return 0; }
    copy_packed_vertices(&env, &buffer, model.get_original_positions(), vertex_count, 3)
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetOriginalNormals(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jlong {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let model = model_arc.lock().unwrap();
        let ptr = model.get_original_normals_ptr();
        if ptr.is_null() {
            return 0;
        }
        return ptr as jlong;
    }
    0
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_CopyOriginalNormalsToBuffer(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
    buffer: JByteBuffer,
    vertex_count: jint,
) -> jint {
    let models = MODELS.read().unwrap();
    let Some(model) = models.get(&model) else { return 0; };
    let model = model.lock().unwrap();
    if model.get_original_normals_ptr().is_null() { return 0; }
    copy_packed_vertices(&env, &buffer, model.get_original_normals(), vertex_count, 3)
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetGpuSkinningDebugInfo<'a>(
    env: JNIEnv<'a>,
    _class: JClass,
    model: jlong,
) -> jstring {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let model = model_arc.lock().unwrap();

        let vertex_count = model.vertices.len();
        let bone_count = model.bone_manager.bone_count();
        let bone_indices = model.get_bone_indices();
        let bone_weights = model.get_bone_weights();

        if model.get_bone_indices_ptr().is_null() || model.get_bone_weights_ptr().is_null() {
            let info = format!("GPU skinning data not initialized: vertices={}, bones={}", vertex_count, bone_count);
            return env.new_string(info).map(|s| s.into_raw()).unwrap_or(ptr::null_mut());
        }

        let mut max_bone_idx = -1i32;
        let mut invalid_idx_count = 0usize;
        let mut zero_weight_count = 0usize;
        let mut bdef1_count = 0usize;
        let mut bdef2_count = 0usize;
        let mut bdef4_count = 0usize;

        for i in 0..vertex_count {
            let base = i * 4;
            let mut total_weight = 0.0f32;
            let mut valid_bones = 0;
            let mut used_slots = 0;

            for j in 0..4 {
                let idx = bone_indices[base + j];
                let weight = bone_weights[base + j];

                if idx > max_bone_idx {
                    max_bone_idx = idx;
                }
                if idx >= 0 {
                    used_slots += 1;
                    if idx < bone_count as i32 {
                        valid_bones += 1;
                        total_weight += weight;
                    } else {
                        invalid_idx_count += 1;
                    }
                }
            }

            if valid_bones > 0 && total_weight < 0.001 {
                zero_weight_count += 1;
            }

            match used_slots {
                1 => bdef1_count += 1,
                2 => bdef2_count += 1,
                _ => bdef4_count += 1,
            }
        }

        let physics_enabled = model.is_physics_enabled();
        let dynamic_bones = model.get_dynamic_bone_count();

        let info = format!(
            "顶点:{}, 骨骼:{}, 最大索引:{}, 无效索引:{}, 零权重:{}, BDEF1:{}, BDEF2:{}, BDEF4+:{}, 物理:{}, 动态骨骼:{}",
            vertex_count, bone_count, max_bone_idx, invalid_idx_count, zero_weight_count,
            bdef1_count, bdef2_count, bdef4_count, physics_enabled, dynamic_bones
        );

        if let Ok(s) = env.new_string(&info) {
            return s.into_raw();
        }
    }

    ptr::null_mut()
}

/// Advance the pose without CPU skinning when the GPU owns vertex deformation.
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_UpdateAnimationOnly(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    delta_time: jfloat,
) {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let mut model = model_arc.lock().unwrap();
        model.tick_animation_no_skinning(delta_time);
    }
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_InitGpuSkinningData(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let mut model = model_arc.lock().unwrap();
        model.init_gpu_skinning_data();
    }
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_InitGpuMorphData(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let mut model = model_arc.lock().unwrap();
        model.init_gpu_morph_data();
    }
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetVertexMorphCount(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jint {
    let models = MODELS.read().unwrap();
    models
        .get(&model)
        .map(|m| m.lock().unwrap().get_vertex_morph_count() as jint)
        .unwrap_or(0)
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetGpuMorphOffsets(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jlong {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let model = model_arc.lock().unwrap();
        return model.get_gpu_morph_offsets_ptr() as jlong;
    }
    0
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetGpuMorphOffsetsSize(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jlong {
    let models = MODELS.read().unwrap();
    models
        .get(&model)
        .map(|m| m.lock().unwrap().get_gpu_morph_offsets_size() as jlong)
        .unwrap_or(0)
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetGpuMorphWeights(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jlong {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let model = model_arc.lock().unwrap();
        return model.get_gpu_morph_weights_ptr() as jlong;
    }
    0
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SyncGpuMorphWeights(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let mut model = model_arc.lock().unwrap();
        model.sync_gpu_morph_weights();
    }
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_CopyGpuMorphOffsetsToBuffer(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
    buffer: JByteBuffer,
) -> jlong {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let model = model_arc.lock().unwrap();
        let size = model.get_gpu_morph_offsets_size();
        if size == 0 {
            return 0;
        }

        let dst = match env.get_direct_buffer_address(&buffer) {
            Ok(p) => p,
            Err(_) => return 0,
        };
        let capacity = env.get_direct_buffer_capacity(&buffer).unwrap_or(0);
        if size > capacity {
            log::error!(
                "CopyGpuMorphOffsetsToBuffer: 需要 {} 字节, 容量 {}",
                size,
                capacity
            );
            return 0;
        }
        unsafe {
            let src = model.get_gpu_morph_offsets_ptr() as *const u8;
            ptr::copy_nonoverlapping(src, dst, size);
        }
        return size as jlong;
    }
    0
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_CopyGpuMorphWeightsToBuffer(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
    buffer: JByteBuffer,
) -> jint {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let model = model_arc.lock().unwrap();
        let morph_count = model.get_vertex_morph_count();
        if morph_count == 0 {
            return 0;
        }

        let byte_size = morph_count * 4;
        let dst = match env.get_direct_buffer_address(&buffer) {
            Ok(p) => p,
            Err(_) => return 0,
        };
        let capacity = env.get_direct_buffer_capacity(&buffer).unwrap_or(0);
        if byte_size > capacity {
            log::error!(
                "CopyGpuMorphWeightsToBuffer: 需要 {} 字节, 容量 {}",
                byte_size,
                capacity
            );
            return 0;
        }
        unsafe {
            let src = model.get_gpu_morph_weights_ptr() as *const u8;
            ptr::copy_nonoverlapping(src, dst, byte_size);
        }
        return morph_count as jint;
    }
    0
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_IsGpuMorphInitialized(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jboolean {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let model = model_arc.lock().unwrap();
        if model.is_gpu_morph_initialized() {
            return 1;
        }
    }
    0
}

/// Apply both bone poses and morph weights. The upper 16 bits count matched bones and the lower 16
/// count matched morphs.
/// Return -1 on load failure or -2 if the model is missing.
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_ApplyVpdMorph(
    mut env: JNIEnv,
    _class: JClass,
    model: jlong,
    filename: JString,
) -> jint {
    use crate::animation::VpdFile;

    let filename_str: String = match env.get_string(&filename) {
        Ok(s) => s.into(),
        Err(_) => return -1,
    };

    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let mut model = model_arc.lock().unwrap();

        match VpdFile::load(&filename_str) {
            Ok(vpd) => {
                let mut morph_count = 0i32;
                let mut bone_count = 0i32;

                for morph_data in &vpd.morphs {
                    if let Some(idx) = model.morph_manager.find_morph_by_name(&morph_data.name) {
                        model.morph_manager.set_morph_weight(idx, morph_data.weight);
                        morph_count += 1;
                    }
                }

                model.clear_vpd_bone_overrides();
                for bone_data in &vpd.bones {
                    if let Some(idx) = model.bone_manager.find_bone_by_name(&bone_data.name) {
                        model.set_vpd_bone_override(idx, bone_data.translation, bone_data.rotation);
                        bone_count += 1;
                    }
                }

                model.sync_gpu_morph_weights();

                return ((bone_count & 0xFFFF) << 16) | (morph_count & 0xFFFF);
            }
            Err(_) => {
                return -1;
            }
        }
    }
    -2
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_ResetAllMorphs(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let mut model = model_arc.lock().unwrap();
        model.morph_manager.reset_all_weights();
        model.clear_vpd_bone_overrides();
        model.sync_gpu_morph_weights();
    }
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetMorphWeightByName(
    mut env: JNIEnv,
    _class: JClass,
    model: jlong,
    morph_name: JString,
    weight: jfloat,
) -> jboolean {
    let name_str: String = match env.get_string(&morph_name) {
        Ok(s) => s.into(),
        Err(_) => return 0,
    };

    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let mut model = model_arc.lock().unwrap();
        if let Some(idx) = model.morph_manager.find_morph_by_name(&name_str) {
            model.morph_manager.set_morph_weight(idx, weight);
            model.sync_gpu_morph_weights();
            return 1;
        }
    }
    0
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetMorphCount(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jlong {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let model = model_arc.lock().unwrap();
        return model.morph_manager.morph_count() as jlong;
    }
    0
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetMorphName(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
    index: jint,
) -> jstring {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let model = model_arc.lock().unwrap();
        if let Some(morph) = model.morph_manager.get_morph(index as usize) {
            if let Ok(s) = env.new_string(&morph.name) {
                return s.into_raw();
            }
        }
    }
    env.new_string("")
        .map(|s| s.into_raw())
        .unwrap_or(ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetMorphWeight(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    index: jint,
) -> jfloat {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let model = model_arc.lock().unwrap();
        if let Some(morph) = model.morph_manager.get_morph(index as usize) {
            return morph.weight;
        }
    }
    0.0
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetMorphWeight(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    index: jint,
    weight: jfloat,
) {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let mut model = model_arc.lock().unwrap();
        model.morph_manager.set_morph_weight(index as usize, weight);
    }
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_InitGpuUvMorphData(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let mut model = model_arc.lock().unwrap();
        model.init_gpu_uv_morph_data();
    }
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetUvMorphCount(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jint {
    let models = MODELS.read().unwrap();
    models
        .get(&model)
        .map(|m| m.lock().unwrap().get_uv_morph_count() as jint)
        .unwrap_or(0)
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetGpuUvMorphOffsetsSize(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jlong {
    let models = MODELS.read().unwrap();
    models
        .get(&model)
        .map(|m| m.lock().unwrap().get_gpu_uv_morph_offsets_size() as jlong)
        .unwrap_or(0)
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_CopyGpuUvMorphOffsetsToBuffer(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
    buffer: JByteBuffer,
) -> jlong {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let model = model_arc.lock().unwrap();
        let size = model.get_gpu_uv_morph_offsets_size();
        if size == 0 {
            return 0;
        }

        let dst = match env.get_direct_buffer_address(&buffer) {
            Ok(p) => p,
            Err(_) => return 0,
        };
        let capacity = env.get_direct_buffer_capacity(&buffer).unwrap_or(0);
        if size > capacity {
            log::error!(
                "CopyGpuUvMorphOffsetsToBuffer: 需要 {} 字节, 容量 {}",
                size,
                capacity
            );
            return 0;
        }
        unsafe {
            let src = model.get_gpu_uv_morph_offsets_ptr() as *const u8;
            ptr::copy_nonoverlapping(src, dst, size);
        }
        return size as jlong;
    }
    0
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_CopyGpuUvMorphWeightsToBuffer(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
    buffer: JByteBuffer,
) -> jint {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let model = model_arc.lock().unwrap();
        let morph_count = model.get_uv_morph_count();
        if morph_count == 0 {
            return 0;
        }

        let byte_size = morph_count * 4;
        let dst = match env.get_direct_buffer_address(&buffer) {
            Ok(p) => p,
            Err(_) => return 0,
        };
        let capacity = env.get_direct_buffer_capacity(&buffer).unwrap_or(0);
        if byte_size > capacity {
            log::error!(
                "CopyGpuUvMorphWeightsToBuffer: 需要 {} 字节, 容量 {}",
                byte_size,
                capacity
            );
            return 0;
        }
        unsafe {
            let src = model.get_gpu_uv_morph_weights_ptr() as *const u8;
            ptr::copy_nonoverlapping(src, dst, byte_size);
        }
        return morph_count as jint;
    }
    0
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetMaterialMorphResultCount(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jint {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let model = model_arc.lock().unwrap();
        return model.get_material_morph_result_count() as jint;
    }
    0
}

/// Each material uses two 28-float blocks. Compute `base * multiplier + offset` in the shader.
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_CopyMaterialMorphResultsToBuffer(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
    buffer: JByteBuffer,
) -> jint {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let mut model = model_arc.lock().unwrap();
        let result_count = model.get_material_morph_result_count();
        let flat = model.get_material_morph_results_flat();
        if flat.is_empty() {
            return 0;
        }

        let byte_size = flat.len() * 4;
        let dst = match env.get_direct_buffer_address(&buffer) {
            Ok(p) => p,
            Err(_) => return 0,
        };
        let capacity = env.get_direct_buffer_capacity(&buffer).unwrap_or(0);
        if byte_size > capacity {
            log::error!(
                "CopyMaterialMorphResultsToBuffer: 需要 {} 字节, 容量 {}",
                byte_size,
                capacity
            );
            return 0;
        }
        unsafe {
            let src = flat.as_ptr() as *const u8;
            ptr::copy_nonoverlapping(src, dst, byte_size);
        }
        return result_count as jint;
    }
    0
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetPhysicsConfig(
    _env: JNIEnv,
    _class: JClass,
    enabled: jboolean,
    gravity_y: jfloat,
    physics_fps: jfloat,
    max_substep_count: jint,
    inertia_strength: jfloat,
    max_linear_velocity: jfloat,
    max_angular_velocity: jfloat,
    joints_enabled: jboolean,
    kinematic_filter: jboolean,
    debug_log: jboolean,
) {
    use crate::physics::config::{set_config, PhysicsConfig};

    let config = PhysicsConfig {
        enabled: enabled != 0,
        gravity_y,
        physics_fps,
        max_substep_count: max_substep_count as i32,
        inertia_strength,
        max_linear_velocity,
        max_angular_velocity,
        joints_enabled: joints_enabled != 0,
        kinematic_filter: kinematic_filter != 0,
        debug_log: debug_log != 0,
    };

    set_config(config);

    if debug_log != 0 {
        log::info!(
            "[Bullet3 物理配置] 重力={}, FPS={}, 惯性={}",
            gravity_y,
            physics_fps,
            inertia_strength
        );
    }
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetFirstPersonMode(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    enabled: jboolean,
) {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let mut model = model_arc.lock().unwrap();
        model.set_first_person_mode(enabled != 0);
    }
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_IsFirstPersonMode(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jboolean {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let model = model_arc.lock().unwrap();
        if model.is_first_person_enabled() {
            1
        } else {
            0
        }
    } else {
        0
    }
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetHeadBonePositionY(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jfloat {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let mut model = model_arc.lock().unwrap();
        model.get_head_bone_rest_position_y()
    } else {
        0.0
    }
}

/// Write the animated eye position in model space only when `out` holds at least three floats.
#[no_mangle]
#[allow(unused_mut)]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetEyeBonePosition(
    mut env: JNIEnv,
    _class: JClass,
    model: jlong,
    out: jni::objects::JFloatArray,
) {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let mut model = model_arc.lock().unwrap();
        let pos = model.get_eye_bone_animated_position();
        let buf: [f32; 3] = [pos.x, pos.y, pos.z];
        let _ = env.set_float_array_region(&out, 0, &buf);
    }
}

/// Each 20-byte record contains three i32 values (material, first index, count), f32 alpha, two
/// visibility and culling flags, and two padding bytes.
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_BatchGetSubMeshData(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
    buffer: JByteBuffer,
) -> jint {
    let out_ptr = match env.get_direct_buffer_address(&buffer) {
        Ok(p) => p,
        Err(_) => return 0,
    };
    let out_cap = match env.get_direct_buffer_capacity(&buffer) {
        Ok(c) => c,
        Err(_) => return 0,
    };
    let output = unsafe { std::slice::from_raw_parts_mut(out_ptr, out_cap) };

    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let model = model_arc.lock().unwrap();
        model.batch_get_sub_mesh_data(output) as jint
    } else {
        0
    }
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetBoneNames(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jstring {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let model = model_arc.lock().unwrap();
        let bone_count = model.bone_manager.bone_count();
        let mut names = Vec::with_capacity(bone_count);
        for i in 0..bone_count {
            if let Some(bone) = model.bone_manager.get_bone(i) {
                names.push(format!("\"{}\"", bone.name.replace('"', "\\\"")));
            }
        }
        let json = format!("[{}]", names.join(","));
        if let Ok(s) = env.new_string(&json) {
            return s.into_raw();
        }
    }
    env.new_string("[]")
        .map(|s| s.into_raw())
        .unwrap_or(ptr::null_mut())
}

/// Write world-space bone positions as tightly packed XYZ triples (12 bytes per bone).
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_CopyBonePositionsToBuffer(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
    buffer: JByteBuffer,
) -> jint {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let model = model_arc.lock().unwrap();
        let bone_count = model.bone_manager.bone_count();
        if bone_count == 0 {
            return 0;
        }

        let byte_size = bone_count * 12;
        let dst = match env.get_direct_buffer_address(&buffer) {
            Ok(p) => p,
            Err(_) => return 0,
        };
        let capacity = env.get_direct_buffer_capacity(&buffer).unwrap_or(0);
        if byte_size > capacity {
            log::error!(
                "CopyBonePositionsToBuffer: 需要 {} 字节, 容量 {}",
                byte_size,
                capacity
            );
            return 0;
        }

        let dst_floats = unsafe { std::slice::from_raw_parts_mut(dst as *mut f32, bone_count * 3) };
        for i in 0..bone_count {
            if let Some(bone) = model.bone_manager.get_bone(i) {
                let pos = bone.position();
                dst_floats[i * 3] = pos.x;
                dst_floats[i * 3 + 1] = pos.y;
                dst_floats[i * 3 + 2] = pos.z;
            }
        }
        return bone_count as jint;
    }
    0
}

/// Write UV pairs after morphing (8 bytes per vertex).
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_CopyRealtimeUVsToBuffer(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
    buffer: JByteBuffer,
) -> jint {
    let models = MODELS.read().unwrap();
    let Some(model) = models.get(&model) else { return 0; };
    let model = model.lock().unwrap();
    if model.get_uvs_ptr().is_null() { return 0; }
    let Ok(vertex_count) = jint::try_from(model.vertex_count()) else { return 0; };
    copy_packed_vertices(&env, &buffer, &model.update_uvs_raw, vertex_count, 2)
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetModelMemoryUsage(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jlong {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let m = model_arc.lock().unwrap();
        m.memory_usage() as jlong
    } else {
        0
    }
}

/// Desktop movement uses model units. NaN at index 7 marks an unknown water level.
/// A disabled sample may pass a null buffer.
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetDesktopPose(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
    sample_id: jlong,
    enabled: jboolean,
    mode: jint,
    values: jni::objects::JFloatArray,
) {
    let mut packet = [0.0f32; 14];
    if enabled != 0 && (env.get_array_length(&values).unwrap_or(0) < packet.len() as i32
        || env.get_float_array_region(&values, 0, &mut packet).is_err()) { return; }
    let models = MODELS.read().unwrap_or_else(|e| e.into_inner());
    if let Some(model) = models.get(&model) {
        model.lock().unwrap_or_else(|e| e.into_inner())
            .set_desktop_pose(sample_id, enabled != 0, mode, &packet);
    }
}

/// Each of the three tracking points supplies a position and a quaternion (21 floats total).
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetVRTrackingData(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
    tracking_data: jni::objects::JFloatArray,
) {
    let mut buf = [0.0f32; 21];
    if env
        .get_float_array_region(&tracking_data, 0, &mut buf)
        .is_err()
    {
        return;
    }
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let mut m = model_arc.lock().unwrap();
        m.set_vr_tracking_data(&buf);
    }
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_ApplyVRTrackingInput(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
    tracking_data: jni::objects::JFloatArray,
) {
    let mut buf = [0.0f32; 21];
    if env
        .get_float_array_region(&tracking_data, 0, &mut buf)
        .is_err()
    {
        return;
    }

    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let mut m = model_arc.lock().unwrap();
        m.apply_java_vr_tracking_input_packet(&buf);
    }
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_ApplyVRTrackingInputScaled(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
    tracking_data: jni::objects::JFloatArray,
    model_units_per_world_unit: jfloat,
) {
    if !model_units_per_world_unit.is_finite() || model_units_per_world_unit <= 0.0 {
        return;
    }
    let mut buf = [0.0f32; 21];
    if env.get_float_array_region(&tracking_data, 0, &mut buf).is_err() {
        return;
    }
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let mut m = model_arc.lock().unwrap();
        m.apply_java_vr_tracking_input_packet_with_scale(&buf, model_units_per_world_unit);
    }
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetVREnabled(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    enabled: jboolean,
) {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let mut m = model_arc.lock().unwrap();
        m.set_vr_enabled(enabled != 0);
    }
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_CopyModelPose(
    _env: JNIEnv,
    _class: JClass,
    source: jlong,
    destination: jlong,
) -> jboolean {
    let models = MODELS.read().unwrap_or_else(|e| e.into_inner());
    let (Some(src), Some(dst)) = (models.get(&source), models.get(&destination)) else { return 0; };
    if source == destination { return 1; }
    // Globally ordered locks make opposite-direction concurrent copies safe.
    if source < destination {
        let src = src.lock().unwrap_or_else(|e| e.into_inner());
        let mut dst = dst.lock().unwrap_or_else(|e| e.into_inner());
        dst.copy_pose_from(&src) as jboolean
    } else {
        let mut dst = dst.lock().unwrap_or_else(|e| e.into_inner());
        let src = src.lock().unwrap_or_else(|e| e.into_inner());
        dst.copy_pose_from(&src) as jboolean
    }
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetVRIKParams(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    arm_ik_strength: jfloat,
) {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let mut m = model_arc.lock().unwrap();
        m.set_vr_ik_strength(arm_ik_strength);
    }
}

/// Retarget hand positions using the user-to-model arm length ratio, clamped to 0.25 through 4.0. Bone
/// lengths stay fixed.
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetVRArmLengthScale(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    scale: jfloat,
) {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        model_arc.lock().unwrap().set_vr_arm_length_scale(scale);
    }
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetVRFingerTracking(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
    joint_angles: jni::objects::JFloatArray,
    valid_hands: jint,
) {
    let mut angles = [0.0; 40];
    let valid = valid_hands & 3;
    // A zero mask is also the explicit reset API, including a null array.
    if valid != 0 && (env.get_array_length(&joint_angles).unwrap_or(0) < 40
        || env.get_float_array_region(&joint_angles, 0, &mut angles).is_err()) {
        return;
    }
    let models = MODELS.read().unwrap_or_else(|e| e.into_inner());
    if let Some(model) = models.get(&model) {
        model.lock().unwrap_or_else(|e| e.into_inner())
            .set_vr_finger_tracking(&angles, valid as u8);
    }
}

/// Runtime-only thumb flexion-plane correction, radians in [-PI, PI].
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetVRThumbCalibration(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    left_twist_radians: jfloat,
    right_twist_radians: jfloat,
) {
    let models = MODELS.read().unwrap_or_else(|e| e.into_inner());
    if let Some(model) = models.get(&model) {
        model.lock().unwrap_or_else(|e| e.into_inner())
            .set_vr_thumb_calibration(left_twist_radians, right_twist_radians);
    }
}

/// Once-per-render-frame locomotion sample in the same player-local model basis as tracking.
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetVRLocomotion(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    sample_id: jlong,
    velocity_x: jfloat,
    velocity_z: jfloat,
    turn_rate: jfloat,
    allowed: jboolean,
    crouching: jboolean,
) {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        model_arc.lock().unwrap().set_vr_locomotion(
            sample_id, velocity_x, velocity_z, turn_rate, allowed != 0, crouching != 0,
        );
    }
}

/// Three-dimensional movement in player-local model units/second.
/// Mode values are defined by VrMovementMode; the legacy ground API stays valid.
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetVRMovement(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    sample_id: jlong,
    velocity_x: jfloat,
    velocity_y: jfloat,
    velocity_z: jfloat,
    turn_rate: jfloat,
    mode: jint,
    crouching: jboolean,
) {
    let models = MODELS.read().unwrap_or_else(|e| e.into_inner());
    if let Some(model_arc) = models.get(&model) {
        model_arc.lock().unwrap_or_else(|e| e.into_inner()).set_vr_movement(
            sample_id, velocity_x, velocity_y, velocity_z, turn_rate, mode, crouching != 0,
        );
    }
}

/// Live per-model movement controls. This does not disable HMD/controller IK.
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetVRMovementOptions(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    flight_enabled: jboolean,
    swim_enabled: jboolean,
    flight_max_tilt: jfloat,
) {
    let models = MODELS.read().unwrap_or_else(|e| e.into_inner());
    if let Some(model_arc) = models.get(&model) {
        model_arc.lock().unwrap_or_else(|e| e.into_inner()).set_vr_movement_options(
            flight_enabled != 0, swim_enabled != 0, flight_max_tilt,
        );
    }
}

/// Rest measurements in model units are eye height, both arm lengths and the left and right shoulder
/// positions.
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetVRCalibrationDimensions(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jfloatArray {
    let values = {
        let models = MODELS.read().unwrap();
        match models.get(&model) {
            Some(model_arc) => model_arc.lock().unwrap().vr_calibration_dimensions(),
            None => [0.0; 9],
        }
    };
    let Ok(array) = env.new_float_array(values.len() as jint) else {
        return ptr::null_mut();
    };
    if env.set_float_array_region(&array, 0, &values).is_err() {
        return ptr::null_mut();
    }
    array.into_raw()
}

/// Mode 0 draws the full body, 1 the left hand and 2 the right hand.
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetVRHandMode(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    mode: jint,
) {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let mut m = model_arc.lock().unwrap();
        m.set_vr_hand_mode(mode as u8);
    }
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_LoadModelVRM(
    mut env: JNIEnv,
    _class: JClass,
    filename: JString,
    _dir: JString,
    _layer_count: jlong,
) -> jlong {
    let filename_str: String = match env.get_string(&filename) {
        Ok(s) => s.into(),
        Err(_) => return 0,
    };

    match load_vrm(&filename_str) {
        Ok(model) => register_model(model),
        Err(e) => {
            log::error!("Failed to load VRM: {}", e);
            0
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_IsVrmModel(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jboolean {
    let models = MODELS.read().unwrap();
    if let Some(m) = models.get(&model) {
        let m = m.lock().unwrap();
        if m.is_vrm() {
            1
        } else {
            0
        }
    } else {
        0
    }
}

/// Versioned VRM material data. Invalid handles, indices, and PMX return an empty string.
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetVrmMaterialJson(
    env: JNIEnv, _class: JClass, model: jlong, material: jlong,
) -> jstring {
    let models = MODELS.read().unwrap();
    let value = models.get(&model).map(|m| m.lock().unwrap().vrm_material_json(material as usize))
        .unwrap_or_default();
    env.new_string(value).map(|s|s.into_raw()).unwrap_or(ptr::null_mut())
}

/// Simulation time advances only when the shared native animation state advances.
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetVrmMaterialTime(
    _env: JNIEnv, _class: JClass, model: jlong,
) -> jfloat {
    MODELS.read().unwrap().get(&model).map(|m|m.lock().unwrap().vrm_material_time as f32).unwrap_or(0.0)
}

/// Copy tightly packed UV1 and COLOR_0 without exposing glam's native alignment.
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_CopyVrmVertexAttributes(
    env: JNIEnv, _class: JClass, model: jlong, uv1: JByteBuffer, colors: JByteBuffer,
) -> jboolean {
    let models = MODELS.read().unwrap();
    let Some(model) = models.get(&model) else {return 0};
    let model = model.lock().unwrap();
    if !model.is_vrm() || model.vrm_uv1.len()!=model.vertices.len() || model.vrm_colors.len()!=model.vertices.len() { return 0; }
    let Ok(uv_capacity) = env.get_direct_buffer_capacity(&uv1) else {return 0};
    let Ok(color_capacity) = env.get_direct_buffer_capacity(&colors) else {return 0};
    let Some(uv_size) = model.vertices.len().checked_mul(8) else {return 0};
    let Some(color_size) = model.vertices.len().checked_mul(16) else {return 0};
    if uv_capacity < uv_size || color_capacity < color_size {return 0;}
    let Ok(uv_dst) = env.get_direct_buffer_address(&uv1) else {return 0};
    let Ok(color_dst) = env.get_direct_buffer_address(&colors) else {return 0};
    for (i, uv) in model.vrm_uv1.iter().enumerate() {
        for (j, value) in uv.to_array().iter().enumerate() {
            unsafe {ptr::copy_nonoverlapping(value.to_ne_bytes().as_ptr(),uv_dst.add(i*8+j*4),4);}
        }
    }
    for (i, color) in model.vrm_colors.iter().enumerate() {
        for (j, value) in color.to_array().iter().enumerate() {
            unsafe {ptr::copy_nonoverlapping(value.to_ne_bytes().as_ptr(),color_dst.add(i*16+j*4),4);}
        }
    }
    1
}

/// Bone-following submesh centers for transparent sorting, tightly packed xyz.
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_CopyVrmSubmeshCenters(
    env: JNIEnv, _class: JClass, model: jlong, centers: JByteBuffer,
) -> jboolean {
    let models = MODELS.read().unwrap();
    let Some(model) = models.get(&model) else {return 0};
    let mut model = model.lock().unwrap();
    if !model.is_vrm() {return 0;}
    let Ok(capacity) = env.get_direct_buffer_capacity(&centers) else {return 0};
    let Some(required) = model.submeshes.len().checked_mul(12) else {return 0};
    if capacity < required {return 0;}
    let Ok(destination) = env.get_direct_buffer_address(&centers) else {return 0};
    for (i,center) in model.vrm_submesh_centers().iter().enumerate() {
        for (j,value) in center.to_array().iter().enumerate() {
            unsafe {ptr::copy_nonoverlapping(value.to_ne_bytes().as_ptr(),destination.add(i*12+j*4),4);}
        }
    }
    1
}

#[cfg(test)]
mod vertex_copy_bounds_tests {
    use super::checked_vertex_copy_bytes;
    #[test]
    fn vertex_copy_checks_source_count_destination_and_arithmetic_before_access() {
        for components in [2,3,4] {
            let available=6*components;
            assert_eq!(checked_vertex_copy_bytes::<f32>(available,6,components,96),Some(available*4));
            assert_eq!(checked_vertex_copy_bytes::<f32>(available,1,components,96),Some(components*4));
            // A larger destination must never allow a read past the end of the source.
            assert_eq!(checked_vertex_copy_bytes::<f32>(available,7,components,128),None);
            assert_eq!(checked_vertex_copy_bytes::<f32>(0,6,components,128),None);
            for count in [i32::MIN,-1,0,i32::MAX] {
                assert_eq!(checked_vertex_copy_bytes::<f32>(available,count,components,128),None);
            }
            assert_eq!(checked_vertex_copy_bytes::<f32>(available,6,components,available*4-1),None);
        }
        assert_eq!(checked_vertex_copy_bytes::<i32>(24,6,4,96),Some(96));
        assert_eq!(checked_vertex_copy_bytes::<f32>(usize::MAX,2,usize::MAX,usize::MAX),None);
        assert_eq!(checked_vertex_copy_bytes::<f32>(usize::MAX,1,usize::MAX/2,usize::MAX),None);
        assert_eq!(checked_vertex_copy_bytes::<f32>(18,1,0,72),None);
    }
}
