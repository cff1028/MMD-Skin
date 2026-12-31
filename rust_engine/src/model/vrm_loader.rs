use glam::{Vec2, Vec3};
use std::collections::HashMap;
use std::path::Path;

use super::runtime::MmdModel;
use super::{vrm_extensions, vrm_material, vrm_mesh, vrm_morph, vrm_skeleton};
use crate::{MmdError, Result};

pub struct LoadedVrmModel {
    pub model: MmdModel,
    pub extensions: vrm_extensions::VrmExtensions,
}

fn remap_extensions_to_runtime_bones(
    mut extensions: vrm_extensions::VrmExtensions,
    node_to_bone: &HashMap<usize, usize>,
) -> vrm_extensions::VrmExtensions {
    extensions.first_person.bone = extensions
        .first_person
        .bone
        .and_then(|node_index| node_to_bone.get(&node_index).copied());

    extensions.node_constraints = extensions
        .node_constraints
        .into_iter()
        .filter_map(|constraint| {
            let target = node_to_bone.get(&constraint.target).copied();
            let source = match &constraint.kind {
                vrm_extensions::NodeConstraintKind::Roll { source, .. }
                | vrm_extensions::NodeConstraintKind::Aim { source, .. }
                | vrm_extensions::NodeConstraintKind::Rotation { source, .. } => {
                    node_to_bone.get(source).copied()
                }
            };

            match (target, source) {
                (Some(target), Some(source)) => Some(vrm_extensions::NodeConstraint {
                    target,
                    kind: match constraint.kind {
                        vrm_extensions::NodeConstraintKind::Roll {
                            roll_axis, weight, ..
                        } => vrm_extensions::NodeConstraintKind::Roll {
                            source,
                            roll_axis,
                            weight,
                        },
                        vrm_extensions::NodeConstraintKind::Aim {
                            aim_axis, weight, ..
                        } => vrm_extensions::NodeConstraintKind::Aim {
                            source,
                            aim_axis,
                            weight,
                        },
                        vrm_extensions::NodeConstraintKind::Rotation { weight, .. } => {
                            vrm_extensions::NodeConstraintKind::Rotation { source, weight }
                        }
                    },
                }),
                _ => {
                    log::warn!(
                        "VRM constraint dropped because source/target node is not part of the node hierarchy"
                    );
                    None
                }
            }
        })
        .collect();

    let mut old_to_new_collider = HashMap::new();
    let mut remapped_colliders = Vec::new();
    for (old_index, collider) in extensions.spring_bones.colliders.into_iter().enumerate() {
        if let Some(node) = node_to_bone.get(&collider.node).copied() {
            old_to_new_collider.insert(old_index, remapped_colliders.len());
            remapped_colliders.push(vrm_extensions::SpringBoneCollider { node, ..collider });
        } else {
            log::warn!(
                "VRM spring-bone collider dropped because collider node is not part of the node hierarchy"
            );
        }
    }

    let remapped_groups = extensions
        .spring_bones
        .collider_groups
        .into_iter()
        .map(|group| vrm_extensions::SpringBoneColliderGroup {
            colliders: group
                .colliders
                .into_iter()
                .filter_map(|index| old_to_new_collider.get(&index).copied())
                .collect(),
        })
        .collect::<Vec<_>>();

    let remapped_springs = extensions
        .spring_bones
        .springs
        .into_iter()
        .filter_map(|spring| {
            let joints = spring
                .joints
                .into_iter()
                .filter_map(|joint| {
                    node_to_bone
                        .get(&joint.node)
                        .copied()
                        .map(|node| vrm_extensions::SpringBoneJoint { node, ..joint })
                })
                .collect::<Vec<_>>();

            if joints.is_empty() {
                log::warn!(
                    "VRM spring-bone chain dropped because no joints could be mapped onto the node hierarchy"
                );
                return None;
            }

            Some(vrm_extensions::SpringBoneSpring {
                joints,
                collider_groups: spring
                    .collider_groups
                    .into_iter()
                    .filter(|index| *index < remapped_groups.len())
                    .collect(),
                center: spring
                    .center
                    .and_then(|center| node_to_bone.get(&center).copied()),
            })
        })
        .collect();

    extensions.spring_bones = vrm_extensions::SpringBoneData {
        springs: remapped_springs,
        colliders: remapped_colliders,
        collider_groups: remapped_groups,
    };

    extensions
}

fn extract_textures(model_dir: &Path, images: &[gltf::image::Data]) -> Vec<String> {
    // Portrait and avatar loads can race. Publish complete images atomically and reuse unchanged
    // textures.
    static EXTRACTION: std::sync::Mutex<()> = std::sync::Mutex::new(());
    let _guard = EXTRACTION.lock().unwrap_or_else(|error| error.into_inner());
    let mut paths = Vec::new();

    for (i, img_data) in images.iter().enumerate() {
        use std::hash::{Hash, Hasher};
        let mut hash = std::collections::hash_map::DefaultHasher::new();
        img_data.width.hash(&mut hash);
        img_data.height.hash(&mut hash);
        format!("{:?}", img_data.format).hash(&mut hash);
        img_data.pixels.hash(&mut hash);
        let filename = format!(".vrm_tex_{}_{:016x}.png", i, hash.finish());
        let full_path = model_dir.join(&filename);

        let result = (|| -> std::result::Result<(), Box<dyn std::error::Error>> {
            if full_path.is_file() {
                return Ok(());
            }
            let (color_type, pixels) = texture_pixels(img_data)?;
            let temporary = full_path.with_extension(format!("{}.tmp", std::process::id()));
            let write = image::save_buffer_with_format(
                &temporary,
                pixels.as_ref(),
                img_data.width,
                img_data.height,
                color_type,
                image::ImageFormat::Png,
            );
            if let Err(error) = write {
                let _ = std::fs::remove_file(&temporary);
                return Err(error.into());
            }
            if let Err(error) = std::fs::rename(&temporary, &full_path) {
                let _ = std::fs::remove_file(&temporary);
                // Another process may have published the same content first.
                if !full_path.is_file() {
                    return Err(error.into());
                }
            }
            Ok(())
        })();

        match result {
            Ok(_) => {
                log::debug!(
                    "纹理提取: {} ({}x{})",
                    filename,
                    img_data.width,
                    img_data.height
                );
                paths.push(full_path.to_string_lossy().replace('\\', "/"));
            }
            Err(e) => {
                log::warn!("纹理写入失败 {}: {}", filename, e);
                paths.push(String::new());
            }
        }
    }

    paths
}

/// Normalize decoded images to eight bits per channel and reject truncated buffers before encoding.
fn texture_pixels(data: &gltf::image::Data) -> std::result::Result<(image::ColorType, std::borrow::Cow<'_, [u8]>), String> {
    use gltf::image::Format::*;
    let (channels, bytes, color) = match data.format {
        R8 => (1,1,image::ColorType::L8), R8G8 => (2,1,image::ColorType::La8),
        R8G8B8 => (3,1,image::ColorType::Rgb8), R8G8B8A8 => (4,1,image::ColorType::Rgba8),
        R16 => (1,2,image::ColorType::L8), R16G16 => (2,2,image::ColorType::La8),
        R16G16B16 => (3,2,image::ColorType::Rgb8), R16G16B16A16 => (4,2,image::ColorType::Rgba8),
        R32G32B32FLOAT => (3,4,image::ColorType::Rgb8), R32G32B32A32FLOAT => (4,4,image::ColorType::Rgba8),
    };
    let expected = (data.width as usize).checked_mul(data.height as usize)
        .and_then(|size|size.checked_mul(channels * bytes)).ok_or("texture dimensions overflow")?;
    if data.width == 0 || data.height == 0 || data.pixels.len() != expected {
        return Err("texture dimensions do not match pixel data".into());
    }
    let pixels = match bytes {
        1 => std::borrow::Cow::Borrowed(&data.pixels[..]),
        2 => std::borrow::Cow::Owned(data.pixels.chunks_exact(2).map(|v|
            ((u16::from_ne_bytes([v[0],v[1]]) as u32 + 128)/257) as u8).collect()),
        _ => std::borrow::Cow::Owned(data.pixels.chunks_exact(4).map(|v| {
            let value = f32::from_ne_bytes([v[0],v[1],v[2],v[3]]);
            if value.is_finite() { (value.clamp(0.0,1.0)*255.0).round() as u8 } else {0}
        }).collect()),
    };
    Ok((color,pixels))
}

pub fn load_vrm<P: AsRef<Path>>(path: P) -> Result<MmdModel> {
    load_vrm_with_extensions(path).map(|loaded| loaded.model)
}

/// Loads a VRM model and returns both the runtime model and parsed VRM metadata.
pub fn load_vrm_with_extensions<P: AsRef<Path>>(path: P) -> Result<LoadedVrmModel> {
    let path = path.as_ref();
    let model_dir = path.parent().unwrap_or_else(|| Path::new("."));

    // Allow only required extensions handled by this engine, then let gltf-rs validate the core
    // document.
    let file = std::fs::File::open(path)?;
    let gltf = gltf::Gltf::from_reader_without_validation(std::io::BufReader::new(file))
        .map_err(|e| MmdError::VrmParse(format!("glTF 加载失败: {}", e)))?;
    let mut json_root = gltf.document.into_json();
    json_root.extensions_required.retain(|name| !matches!(name.as_str(),
        "VRM" | "VRMC_vrm" | "VRMC_springBone" | "VRMC_node_constraint" |
        "VRMC_materials_mtoon" | "KHR_texture_transform" | "KHR_materials_emissive_strength"));
    let document = gltf::Document::from_json(json_root)
        .map_err(|e| MmdError::VrmParse(format!("glTF 验证失败: {}", e)))?;
    let buffers = gltf::import_buffers(&document, Some(model_dir), gltf.blob)
        .map_err(|e| MmdError::VrmParse(format!("glTF 缓冲区加载失败: {}", e)))?;
    let images = gltf::import_images(&document, Some(model_dir), &buffers)
        .map_err(|e| MmdError::VrmParse(format!("glTF 贴图加载失败: {}", e)))?;

    let vrm_ext = vrm_extensions::parse_vrm_extensions(&document)?;
    let imported =
        vrm_skeleton::build_skeleton(&document, &buffers, &vrm_ext.humanoid, vrm_ext.version)?;
    let mut mesh = vrm_mesh::merge_meshes(&document, &buffers, &imported)?;

    // Convert metres to PMX units at 12.5 units per metre.
    const VRM_TO_PMX_SCALE: f32 = 12.5;
    for v in &mut mesh.vertices {
        v.position *= VRM_TO_PMX_SCALE;
    }
    for target in &mut mesh.morph_targets {
        for offset in &mut target.position_offsets {
            *offset *= VRM_TO_PMX_SCALE;
        }
    }

    let vrm_ext = remap_extensions_to_runtime_bones(vrm_ext, &imported.node_to_bone);
    let bone_manager = imported.bones;
    let primitive_meshes = std::mem::take(&mut mesh.primitive_meshes);
    super::vrm_first_person::split_auto_meshes(
        &mut mesh,
        &bone_manager,
        &vrm_ext.first_person,
        &primitive_meshes,
    );

    let (mut materials, _placeholder_paths) = vrm_material::convert_materials(&document, &vrm_ext);

    let texture_paths = extract_textures(model_dir, &images);
    vrm_material::resolve_texture_paths(&mut materials, &texture_paths);

    let morph_manager = vrm_morph::convert_morph_targets(
        &mesh.morph_targets,
        &vrm_ext.expressions,
        mesh.vertices.len(),
        materials.len(),
    );

    let name = path
        .file_stem()
        .and_then(|s| s.to_str())
        .unwrap_or("vrm_model")
        .to_string();

    let update_positions: Vec<Vec3> = mesh.vertices.iter().map(|v| v.position).collect();
    let update_normals: Vec<Vec3> = mesh.vertices.iter().map(|v| v.normal).collect();
    let update_uvs: Vec<Vec2> = mesh.vertices.iter().map(|v| v.uv).collect();

    let mut model = MmdModel::new();
    model.name = name;
    model.set_vrm(true);
    model.vertices = mesh.vertices;
    model.vrm_uv1 = mesh.material_uv1;
    model.vrm_colors = mesh.material_colors;
    model.indices = mesh.indices;
    model.weights = mesh.weights;
    model.materials = materials;
    model.submeshes = mesh.submeshes;
    model.texture_paths = texture_paths;
    model.rigid_bodies = Vec::new();
    model.joints = Vec::new();
    model.update_positions = update_positions;
    model.update_normals = update_normals;
    model.update_uvs = update_uvs;
    model.bone_manager = bone_manager;
    model.morph_manager = morph_manager;

    model
        .morph_manager
        .set_material_count(model.materials.len());
    model.morph_manager.set_vertex_count(model.vertices.len());
    model.init_material_visibility();
    model.initialize_animation();
    model.tick_animation(0.0);
    model.initialize_vrm_runtime(vrm_ext.clone());

    log::info!(
        "VRM 加载完成: {} (顶点:{}, 面:{}, 材质:{}, 骨骼:{}, 纹理:{})",
        model.name,
        model.vertex_count(),
        model.index_count() / 3,
        model.material_count(),
        model.bone_manager.bone_count(),
        model.texture_paths.len(),
    );

    Ok(LoadedVrmModel {
        model,
        extensions: vrm_ext,
    })
}

#[cfg(test)]
mod material_loading_tests {
    use super::*;
    use serde_json::json;
    use std::sync::atomic::{AtomicU64,Ordering};
    static ID: AtomicU64=AtomicU64::new(0);
    fn temp_dir() -> std::path::PathBuf {
        let dir=std::env::temp_dir().join(format!("mmd-vrm-material-test-{}-{}",std::process::id(),ID.fetch_add(1,Ordering::Relaxed)));
        std::fs::create_dir_all(&dir).unwrap();dir
    }
    #[test]
    fn embedded_glb_emission_required_extensions_and_material_only_expression_load_end_to_end() {
        let dir=temp_dir();
        let result=std::panic::catch_unwind(||{
            let mut png=std::io::Cursor::new(Vec::new());
            image::RgbaImage::from_raw(1,1,vec![80,120,240,96]).unwrap()
                .write_to(&mut png,image::ImageFormat::Png).unwrap();
            let mut bin=Vec::new();
            for v in [0.0f32,0.0,0.0, 1.0,0.0,0.0, 0.0,1.0,0.0] {bin.extend(v.to_le_bytes());}
            let image_offset=bin.len();bin.extend(png.into_inner());let image_length=bin.len()-image_offset;
            while bin.len()%4!=0 {bin.push(0);}
            let mut root=json!({"asset":{"version":"2.0"},
                "extensionsRequired":["VRMC_vrm","VRMC_materials_mtoon","KHR_texture_transform","KHR_materials_emissive_strength"],
                "extensionsUsed":["VRMC_vrm","VRMC_materials_mtoon","KHR_texture_transform","KHR_materials_emissive_strength"],
                "extensions":{"VRMC_vrm":{"humanoid":{"humanBones":{}},"expressions":{"custom":{"glow":{
                    "materialColorBinds":[{"material":0,"type":"emissionColor","targetValue":[1,0.5,0.25]}]}}}}},
                "buffers":[{"byteLength":bin.len()}],
                "bufferViews":[{"buffer":0,"byteOffset":0,"byteLength":36},{"buffer":0,"byteOffset":image_offset,"byteLength":image_length}],
                "accessors":[{"bufferView":0,"componentType":5126,"count":3,"type":"VEC3","min":[0,0,0],"max":[1,1,0]}],
                "nodes":[{"mesh":0}],"scenes":[{"nodes":[0]}],"scene":0,
                "meshes":[{"primitives":[{"attributes":{"POSITION":0},"material":0},{"attributes":{"POSITION":0}}]}],
                "images":[{"bufferView":1,"mimeType":"image/png"}],"textures":[{"source":0}],
                "materials":[{"alphaMode":"MASK","alphaCutoff":0.7,"emissiveFactor":[0.2,0.1,0.0],"emissiveTexture":{"index":0},
                    "extensions":{"VRMC_materials_mtoon":{"specVersion":"1.0"},"KHR_materials_emissive_strength":{"emissiveStrength":3}}}]
            });
            let write=|root:&serde_json::Value,name:&str|{
                let mut json=serde_json::to_vec(root).unwrap();while json.len()%4!=0 {json.push(b' ');}
                let mut file=Vec::new();
                for value in [0x46546c67u32,2,(12+8+json.len()+8+bin.len()) as u32,json.len() as u32,0x4e4f534a] {file.extend(value.to_le_bytes());}
                file.extend(json);file.extend((bin.len() as u32).to_le_bytes());file.extend(0x004e4942u32.to_le_bytes());file.extend(&bin);
                let path=dir.join(name);std::fs::write(&path,file).unwrap();path
            };
            let path=write(&root,"material.vrm");
            let mut model=load_vrm(&path).unwrap();
            assert_eq!(model.materials.len(),2);assert_eq!(model.submeshes[1].material_id,1);
            let properties:serde_json::Value=serde_json::from_str(&model.vrm_material_json(0)).unwrap();
            assert_eq!(properties["kind"],"mtoon");assert_eq!(properties["emissiveStrength"].as_f64(),Some(3.0));
            let texture=properties["textures"]["emissive"]["path"].as_str().unwrap();assert!(Path::new(texture).is_file());
            assert_eq!(image::open(texture).unwrap().to_rgba8().get_pixel(0,0).0,[80,120,240,96]);
            let expression=model.morph_manager.find_morph_by_name("glow").unwrap();
            model.morph_manager.set_morph_weight(expression,0.5);model.tick_animation(0.025);
            let properties:serde_json::Value=serde_json::from_str(&model.vrm_material_json(0)).unwrap();
            assert!((properties["emissive"][0].as_f64().unwrap()-0.6).abs()<1e-6,"Minecraft morph inputs must reach materials");
            assert!((model.vrm_material_time-0.025).abs()<1e-6);model.tick_animation(0.0);
            assert!((model.vrm_material_time-0.025).abs()<1e-6,"paused samples must not advance UV animations");
            root["extensionsRequired"]=json!(["KHR_draco_mesh_compression"]);
            assert!(load_vrm(write(&root,"unsupported.vrm")).is_err());
            root["extensionsRequired"]=json!(["VRMC_vrm"]);root["accessors"][0]["bufferView"]=json!(99);
            assert!(load_vrm(write(&root,"invalid.vrm")).is_err(),"core reference validation must remain enabled");
        });
        std::fs::remove_dir_all(dir).unwrap();result.unwrap();
    }
    #[test]
    fn all_imported_pixel_formats_and_truncated_buffers_are_handled() {
        use gltf::image::Format::*;
        for (format,channels,bytes) in [(R8,1,1),(R8G8,2,1),(R8G8B8,3,1),(R8G8B8A8,4,1),
            (R16,1,2),(R16G16,2,2),(R16G16B16,3,2),(R16G16B16A16,4,2),(R32G32B32FLOAT,3,4),(R32G32B32A32FLOAT,4,4)] {
            let sample=match bytes {1=>vec![128],2=>32768u16.to_ne_bytes().to_vec(),_=>0.5f32.to_ne_bytes().to_vec()};
            let mut data=gltf::image::Data{pixels:sample.repeat(channels),format,width:1,height:1};
            let (_,pixels)=texture_pixels(&data).unwrap();assert_eq!(pixels.len(),channels);
            assert!(pixels.iter().all(|v|*v==128));data.pixels.pop();assert!(texture_pixels(&data).is_err());
        }
    }
}
