use glam::{Mat4, Quat, Vec3};
use std::collections::HashMap;

use super::bone_mapping;
use super::vrm_extensions::{HumanoidMapping, VrmVersion};
use crate::skeleton::{BoneFlags, BoneLink, BoneSet, IkConfig, IkLink};

/// One metre corresponds to 12.5 PMX units.
const VRM_TO_PMX_SCALE: f32 = 12.5;

/// Reserve virtual bones for the MMD root, center and groove.
pub(crate) const VIRTUAL_BONE_COUNT: usize = 3;

fn build_parent_map(document: &gltf::Document) -> HashMap<usize, usize> {
    let mut parent_map = HashMap::new();
    for node in document.nodes() {
        for child in node.children() {
            parent_map.insert(child.index(), node.index());
        }
    }
    parent_map
}

fn compute_node_world_transforms(document: &gltf::Document) -> HashMap<usize, Mat4> {
    let mut world_transforms = HashMap::new();
    let parent_map = build_parent_map(document);
    let nodes: Vec<_> = document.nodes().collect();
    for node in &nodes {
        compute_world_transform_recursive(node.index(), &nodes, &parent_map, &mut world_transforms);
    }
    world_transforms
}

fn compute_world_transform_recursive(
    node_idx: usize,
    nodes: &[gltf::Node],
    parent_map: &HashMap<usize, usize>,
    cache: &mut HashMap<usize, Mat4>,
) -> Mat4 {
    if let Some(&cached) = cache.get(&node_idx) {
        return cached;
    }
    let local = Mat4::from_cols_array_2d(&nodes[node_idx].transform().matrix());
    let world = match parent_map.get(&node_idx) {
        Some(&parent_idx) => {
            let parent_world =
                compute_world_transform_recursive(parent_idx, nodes, parent_map, cache);
            parent_world * local
        }
        None => local,
    };
    cache.insert(node_idx, world);
    world
}

/// Each glTF node has one animation bone. Separate skin palettes retain per-skin inverse binds.
pub(crate) struct ImportedSkeleton {
    pub bones: BoneSet,
    pub node_to_bone: HashMap<usize, usize>,
    pub skin_joint_bones: Vec<Vec<usize>>,
    pub coordinate_signs: Vec3,
}

pub(crate) fn build_skeleton(
    document: &gltf::Document,
    buffers: &[gltf::buffer::Data],
    humanoid_mapping: &HumanoidMapping,
    version: VrmVersion,
) -> crate::Result<ImportedSkeleton> {
    let parent_map = build_parent_map(document);
    let world = compute_node_world_transforms(document);
    // Conjugating by this transform converts both the basis and translation units.
    // PMX and VRM 1.0 face +Z. Only VRM 0.x needs a half turn to align the avatar and its arm pose.
    let (coordinate_signs, basis) = match version {
        VrmVersion::V0x => (
            Vec3::new(-1.0, 1.0, -1.0),
            Quat::from_rotation_y(std::f32::consts::PI),
        ),
        VrmVersion::V1_0 => (Vec3::ONE, Quat::IDENTITY),
    };
    let convert = Mat4::from_scale(coordinate_signs * VRM_TO_PMX_SCALE);
    let unconvert = convert.inverse();
    let node_to_bone: HashMap<usize, usize> = document
        .nodes()
        .map(|node| (node.index(), node.index() + VIRTUAL_BONE_COUNT))
        .collect();
    let hips = humanoid_mapping
        .map
        .iter()
        .find_map(|(&node, name)| (name == "hips").then_some(node));
    let hips_pos = hips
        .map(|node| convert.transform_point3(world[&node].w_axis.truncate()))
        .unwrap_or(Vec3::ZERO);
    let mut bones = BoneSet::new();
    bones.set_vrm(true);
    inject_virtual_bones(&mut bones, hips_pos);
    for bone in bones.links_mut() {
        bone.vrm_bind_world_rotation = Some(basis);
    }

    // Keep intervening helpers and all skin nodes, including nodes without weights.
    // Detaching hips from its imported parent would lose constraints on that parent.
    for node in document.nodes() {
        let name = humanoid_mapping
            .map
            .get(&node.index())
            .map(|name| bone_mapping::vrm_to_mmd_bone_name(name).to_string())
            .unwrap_or_else(|| node.name().unwrap_or("unknown").to_string());
        let mut bone = BoneLink::new(name);
        bone.initial_position = convert.transform_point3(world[&node.index()].w_axis.truncate());
        bone.parent_index = parent_map
            .get(&node.index())
            .map(|parent| node_to_bone[parent] as i32)
            .unwrap_or(2); // Imported roots follow the MMD master/center/groove chain.
        bone.vrm_bind_world_rotation =
            Some((basis * world[&node.index()].to_scale_rotation_translation().1).normalize());
        bone.flags = BoneFlags::ROTATABLE | BoneFlags::MOVABLE;
        bones.add_bone(bone);
    }

    // Preserve the full inverse bind matrix (IBM) so each animation delta D yields D * nodeWorld * IBM,
    // including rotation and scale.
    let mut bindings: HashMap<usize, Vec<(Mat4, usize)>> = HashMap::new();
    let mut inverse_binds = Vec::new();
    for node in document.nodes() {
        let bone_index = node_to_bone[&node.index()];
        let position = bones.get_bone(bone_index).unwrap().initial_position;
        inverse_binds.push((
            bone_index,
            Mat4::from_translation(-position) * convert * world[&node.index()] * unconvert,
        ));
    }
    let mut skin_joint_bones = Vec::new();
    for skin in document.skins() {
        let matrices: Vec<Mat4> = skin
            .reader(|buffer| Some(&buffers[buffer.index()]))
            .read_inverse_bind_matrices()
            .map(|values| values.map(|m| Mat4::from_cols_array_2d(&m)).collect())
            .unwrap_or_default();
        let mut palette = Vec::new();
        for (slot, node) in skin.joints().enumerate() {
            let matrix = matrices.get(slot).copied().unwrap_or(Mat4::IDENTITY);
            let entries = bindings.entry(node.index()).or_default();
            if let Some((_, bone_index)) = entries.iter().find(|(existing, _)| *existing == matrix)
            {
                palette.push(*bone_index);
                continue;
            }
            let canonical = node_to_bone[&node.index()];
            let position = bones.get_bone(canonical).unwrap().initial_position;
            // A rigid mesh on a joint still needs its node transform, without IBM.
            let rigid_mesh = node.mesh().is_some() && node.skin().is_none();
            let bone_index = if entries.is_empty() && !rigid_mesh {
                canonical
            } else {
                let index = bones.bone_count();
                let mut binding =
                    BoneLink::new(format!("__vrm_skin_{}_joint_{}", skin.index(), slot));
                binding.initial_position = position;
                binding.parent_index = canonical as i32;
                binding.vrm_bind_world_rotation =
                    bones.get_bone(canonical).unwrap().vrm_bind_world_rotation;
                bones.add_bone(binding);
                index
            };
            inverse_binds.push((
                bone_index,
                Mat4::from_translation(-position)
                    * convert
                    * world[&node.index()]
                    * matrix
                    * unconvert,
            ));
            entries.push((matrix, bone_index));
            palette.push(bone_index);
        }
        skin_joint_bones.push(palette);
    }

    inject_ik_bones(&mut bones);
    bones.build_hierarchy();
    for (index, matrix) in inverse_binds {
        bones.set_inverse_init(index, matrix);
    }
    apply_arm_rest_rotations(&mut bones);
    bones.update_skinning_matrices();
    Ok(ImportedSkeleton {
        bones,
        node_to_bone,
        skin_joint_bones,
        coordinate_signs,
    })
}

/// Add VMD leg chains from knee to ankle and separate ankle chains for toe IK.
fn inject_ik_bones(bone_set: &mut BoneSet) {
    let ik_defs = [
        ("左足ＩＫ", "左足首", &["左ひざ", "左足"][..], "全ての親"),
        ("右足ＩＫ", "右足首", &["右ひざ", "右足"][..], "全ての親"),
        ("左つま先ＩＫ", "左つま先", &["左足首"][..], "左足ＩＫ"),
        ("右つま先ＩＫ", "右つま先", &["右足首"][..], "右足ＩＫ"),
    ];

    for (ik_name, target_name, chain_names, parent_name) in &ik_defs {
        let target_idx = match bone_set.find_bone_by_name(target_name) {
            Some(idx) => idx,
            None => {
                log::warn!("IK 注入跳过 {}: 目标骨骼 {} 未找到", ik_name, target_name);
                continue;
            }
        };

        let target_pos = bone_set
            .get_bone(target_idx)
            .map(|b| b.initial_position)
            .unwrap_or(Vec3::ZERO);

        let parent_idx = bone_set
            .find_bone_by_name(parent_name)
            .map(|idx| idx as i32)
            .unwrap_or(0);

        let links: Vec<IkLink> = chain_names
            .iter()
            .filter_map(|&name| {
                bone_set.find_bone_by_name(name).map(|idx| {
                    let is_knee = name.contains("ひざ");
                    IkLink {
                        bone_index: idx as i32,
                        has_limits: is_knee,
                        // After the X and Z reflections, knees flex around positive X.
                        limit_min: if is_knee {
                            Vec3::new(0.008726646, 0.0, 0.0)
                        } else {
                            Vec3::ZERO
                        },
                        limit_max: if is_knee {
                            Vec3::new(std::f32::consts::PI, 0.0, 0.0)
                        } else {
                            Vec3::ZERO
                        },
                    }
                })
            })
            .collect();

        if links.is_empty() {
            log::warn!("IK 注入跳过 {}: IK 链骨骼未找到", ik_name);
            continue;
        }

        let mut ik_bone = BoneLink::new(ik_name.to_string());
        ik_bone.initial_position = target_pos;
        ik_bone.parent_index = parent_idx;
        ik_bone.flags = BoneFlags::ROTATABLE | BoneFlags::MOVABLE | BoneFlags::IK;
        ik_bone.ik_config = Some(IkConfig {
            target_bone: target_idx as i32,
            iterations: 40,
            limit_angle: 2.0_f32.to_radians(),
            links,
        });

        for name in *chain_names {
            if let Some(idx) = bone_set.find_bone_by_name(name) {
                if let Some(bone) = bone_set.get_bone_mut(idx) {
                    bone.flags.insert(BoneFlags::IK_ENABLED);
                }
            }
        }

        bone_set.add_bone(ik_bone);
        log::info!(
            "IK 注入: {} → 目标={} 链长={}",
            ik_name,
            target_name,
            chain_names.len()
        );
    }
}

fn inject_virtual_bones(bone_set: &mut BoneSet, hips_pos: Vec3) {
    let mut master = BoneLink::new("全ての親".to_string());
    master.initial_position = Vec3::ZERO;
    master.parent_index = -1;
    master.flags = BoneFlags::ROTATABLE | BoneFlags::MOVABLE;
    bone_set.add_bone(master);

    let mut center = BoneLink::new("センター".to_string());
    center.initial_position = hips_pos;
    center.parent_index = 0;
    center.flags = BoneFlags::ROTATABLE | BoneFlags::MOVABLE;
    bone_set.add_bone(center);

    let mut groove = BoneLink::new("グルーブ".to_string());
    groove.initial_position = hips_pos;
    groove.parent_index = 1;
    groove.flags = BoneFlags::ROTATABLE | BoneFlags::MOVABLE;
    bone_set.add_bone(groove);
}

const ARM_REST_ANGLE_DEG: f32 = 35.0;

fn apply_arm_rest_rotations(bone_set: &mut BoneSet) {
    apply_single_arm_rest(bone_set, "左腕", "左ひじ", true);
    apply_single_arm_rest(bone_set, "右腕", "右ひじ", false);
    propagate_parent_rest_rotation(bone_set);
}

fn apply_single_arm_rest(
    bone_set: &mut BoneSet,
    upper_name: &str,
    lower_name: &str,
    is_left: bool,
) {
    let upper_idx = match bone_set.find_bone_by_name(upper_name) {
        Some(i) => i,
        None => return,
    };
    let lower_idx = match bone_set.find_bone_by_name(lower_name) {
        Some(i) => i,
        None => return,
    };

    let upper_pos = bone_set.get_bone(upper_idx).unwrap().initial_position;
    let lower_pos = bone_set.get_bone(lower_idx).unwrap().initial_position;

    let diff = lower_pos - upper_pos;
    let horizontal_len = (diff.x * diff.x + diff.z * diff.z).sqrt();

    if horizontal_len < 0.001 {
        return;
    }

    let current_angle = diff.y.atan2(horizontal_len);
    let target_angle = -ARM_REST_ANGLE_DEG.to_radians();
    let correction = target_angle - current_angle;

    if correction.abs() < 3.0_f32.to_radians() {
        return;
    }

    let z_angle = if is_left { correction } else { -correction };
    let rotation = Quat::from_axis_angle(Vec3::Z, z_angle);

    if let Some(bone) = bone_set.get_bone_mut(upper_idx) {
        bone.rest_rotation = rotation;
    }

    log::info!(
        "VRM 手臂修正: {} 当前={:.1}° 目标={:.1}° 修正={:.1}°",
        upper_name,
        current_angle.to_degrees(),
        target_angle.to_degrees(),
        correction.to_degrees()
    );
}

fn propagate_parent_rest_rotation(bone_set: &mut BoneSet) {
    // glTF skin palettes and node arrays need not list parents before children.
    fn visit(index: usize, bones: &mut BoneSet, visited: &mut [bool]) {
        if visited[index] {
            return;
        }
        visited[index] = true;
        let parent = bones.get_bone(index).unwrap().parent_index;
        if parent < 0 {
            return;
        }
        let parent = parent as usize;
        visit(parent, bones, visited);
        let source = bones.get_bone(parent).unwrap();
        let inherited = source.parent_rest_rotation * source.rest_rotation;
        bones.get_bone_mut(index).unwrap().parent_rest_rotation = inherited;
    }
    let mut visited = vec![false; bone_set.bone_count()];
    for index in 0..visited.len() {
        visit(index, bone_set, &mut visited);
    }
}
