use glam::Vec3;

use super::vrm_extensions::VrmExpressions;
use super::vrm_mesh::MorphTargetData;
use crate::morph::{Morph, MorphManager, MorphType, VertexMorphOffset};

const EPSILON: f32 = 1e-6;

/// Translate lowercase VRM expression names to MMD aliases across both VRM versions.
pub(crate) fn vrm_expression_to_mmd(vrm_name: &str) -> &str {
    match vrm_name {
        "blink" => "まばたき",
        "blinkleft" | "blink_l" => "ウィンク",
        "blinkright" | "blink_r" => "ウィンク右",
        "aa" | "a" => "あ",
        "ih" | "i" => "い",
        "ou" | "u" => "う",
        "ee" | "e" => "え",
        "oh" | "o" => "お",
        "happy" | "joy" => "にこり",
        "angry" => "怒り",
        "sad" | "sorrow" => "悲しい",
        "surprised" | "fun" => "びっくり",
        other => other,
    }
}

fn collect_vertex_offsets(target: &MorphTargetData) -> Vec<VertexMorphOffset> {
    target
        .position_offsets
        .iter()
        .enumerate()
        .filter(|(_, offset)| offset.length_squared() > EPSILON * EPSILON)
        .map(|(i, &offset)| VertexMorphOffset {
            vertex_index: i as u32,
            offset,
        })
        .collect()
}

pub(crate) fn convert_morph_targets(
    morph_targets: &[MorphTargetData],
    vrm_expressions: &VrmExpressions,
    vertex_count: usize,
    material_count: usize,
) -> MorphManager {
    let mut manager = MorphManager::new();
    manager.set_vertex_count(vertex_count);
    manager.set_material_count(material_count);

    for (idx, target) in morph_targets.iter().enumerate() {
        let offsets = collect_vertex_offsets(target);
        log::debug!(
            "VRM morph target[{}]: {} 个非零顶点偏移",
            idx,
            offsets.len()
        );
        let mut morph = Morph::new(format!("morph_{}", idx), MorphType::Vertex);
        morph.vertex_offsets = offsets;
        manager.add_morph(morph);
    }

    log::info!(
        "VRM Morph 阶段1: {} 个原始 morph target, {} 个 VRM 表情待烘焙",
        morph_targets.len(),
        vrm_expressions.map.len()
    );

    // Independent world and preview loads must assign identical morph indices and resolve duplicate
    // aliases deterministically.
    let mut expressions: Vec<_> = vrm_expressions.map.iter().collect();
    expressions.sort_unstable_by(|(left, _), (right, _)| left.cmp(right));

    // Bake each expression's weighted targets into one MMD vertex morph.
    for (expr_name, clip) in expressions {
        let mmd_name = vrm_expression_to_mmd(expr_name).to_string();
        let binds = &clip.morph_target_binds;

        if manager.find_morph_by_name(&mmd_name).is_some() {
            log::debug!("VRM 表情 '{}' → '{}' 已存在，跳过", expr_name, mmd_name);
            continue;
        }

        let combined_offsets = bake_expression_offsets(morph_targets, binds, vertex_count);
        log::info!(
            "VRM 表情 '{}' → '{}': binds={:?}, 烘焙偏移={} 个",
            expr_name,
            mmd_name,
            binds,
            combined_offsets.len()
        );
        if combined_offsets.is_empty() && !clip.has_material_binds {
            log::warn!("VRM 表情 '{}' 烘焙结果为空，跳过注册", expr_name);
            continue;
        }

        let mut morph = Morph::new(mmd_name, MorphType::Vertex);
        morph.vertex_offsets = combined_offsets;
        manager.add_morph(morph);
    }

    log::info!(
        "VRM Morph 阶段2完成: MorphManager 共 {} 个 morph",
        manager.morph_count()
    );
    manager
}

fn bake_expression_offsets(
    morph_targets: &[MorphTargetData],
    binds: &[(usize, f32)],
    vertex_count: usize,
) -> Vec<VertexMorphOffset> {
    let mut combined = vec![Vec3::ZERO; vertex_count];

    for &(target_idx, weight) in binds {
        if let Some(target) = morph_targets.get(target_idx) {
            for (i, &offset) in target.position_offsets.iter().enumerate() {
                if i < vertex_count {
                    combined[i] += offset * weight;
                }
            }
        }
    }

    combined
        .iter()
        .enumerate()
        .filter(|(_, v)| v.length_squared() > EPSILON * EPSILON)
        .map(|(i, &offset)| VertexMorphOffset {
            vertex_index: i as u32,
            offset,
        })
        .collect()
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::model::vrm_extensions::VrmExpressionClip;

    #[test]
    fn independent_expression_maps_keep_pose_snapshot_indices_and_aliases_compatible() {
        let targets = [MorphTargetData {
            position_offsets: vec![Vec3::X],
            normal_offsets: vec![Vec3::ZERO],
        }];
        let names = ["a", "aa", "blink", "happy", "joy", "sad", "custom"];
        let mut reference = None;
        // Separate hash seeds, insertion order and capacity simulate independent
        // async loads. Alias winners must agree in both name and baked offsets.
        for load in 0..32 {
            let mut expressions = VrmExpressions::default();
            expressions.map.reserve(load * 3);
            for i in 0..names.len() {
                let index = (load + i) % names.len();
                expressions.map.insert(
                    names[index].into(),
                    VrmExpressionClip {
                        morph_target_binds: vec![(0, (index + 1) as f32 * 0.1)],
                        ..Default::default()
                    },
                );
            }
            let manager = convert_morph_targets(&targets, &expressions, 1, 0);
            let layout: Vec<_> = (0..manager.morph_count())
                .map(|index| {
                    let morph = manager.get_morph(index).unwrap();
                    (morph.name.clone(), morph.vertex_offsets[0].offset)
                })
                .collect();
            assert_eq!(layout.len(), 6);
            assert_eq!(layout[0], ("morph_0".into(), Vec3::X));
            if let Some(expected) = &reference {
                assert_eq!(
                    &layout, expected,
                    "pose snapshot layout changed on reload {load}"
                );
            } else {
                reference = Some(layout);
            }
        }
    }
}
