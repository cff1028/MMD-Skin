//! Split Auto meshes by head-bone influence once, without duplicating materials
//! or modifying the source model. Both CPU and GPU draws use the same groups.
use super::{FirstPersonConfig, FirstPersonType, SubMesh, VertexWeight, vrm_mesh::MergedMesh};
use crate::skeleton::BoneManager;

pub(crate) fn split_auto_meshes(
    mesh: &mut MergedMesh,
    bones: &BoneManager,
    config: &FirstPersonConfig,
    primitive_meshes: &[usize],
) {
    let head = bones.find_bone_by_name("頭");
    let mut head_bones = vec![false; bones.bone_count()];
    if let Some(head) = head {
        for (index, flag) in head_bones.iter_mut().enumerate() {
            let mut current = Some(index);
            for _ in 0..bones.bone_count() {
                let Some(node) = current else { break };
                if node == head { *flag = true; break; }
                current = bones.get_bone(node).and_then(|bone|
                    (bone.parent_index >= 0).then_some(bone.parent_index as usize));
            }
        }
    }
    let head_vertex: Vec<bool> = mesh.weights.iter().map(|weight| {
        let influenced = |bone: i32, weight: f32| weight > 0.0
            && bone >= 0 && head_bones.get(bone as usize).copied().unwrap_or(false);
        match weight {
            VertexWeight::Bdef1 { bone } => influenced(*bone, 1.0),
            VertexWeight::Bdef2 { bones, weight } | VertexWeight::Sdef { bones, weight, .. } =>
                influenced(bones[0], *weight) || influenced(bones[1], 1.0 - weight),
            VertexWeight::Bdef4 { bones, weights } | VertexWeight::Qdef { bones, weights } =>
                bones.iter().zip(weights).any(|(&bone, &weight)| influenced(bone, weight)),
        }
    }).collect();
    let mut indices = Vec::with_capacity(mesh.indices.len());
    let mut submeshes = Vec::new();
    for (index, submesh) in mesh.submeshes.iter().enumerate() {
        let mode = primitive_meshes.get(index).and_then(|mesh| config.mesh_types.get(mesh))
            .copied().unwrap_or(FirstPersonType::Auto);
        let source = &mesh.indices[submesh.begin_index as usize..(submesh.begin_index + submesh.index_count) as usize];
        let mut append = |values: &[u32], mode| {
            if values.is_empty() { return; }
            let mut group = SubMesh::new(indices.len() as u32, values.len() as u32, submesh.material_id);
            group.first_person_type = Some(mode);
            indices.extend_from_slice(values);
            submeshes.push(group);
        };
        if mode != FirstPersonType::Auto {
            append(source, mode);
        } else {
            let mut body = Vec::new();
            let mut head = Vec::new();
            for triangle in source.chunks_exact(3) {
                if triangle.iter().any(|&v| head_vertex.get(v as usize).copied().unwrap_or(false)) {
                    head.extend_from_slice(triangle);
                } else {
                    body.extend_from_slice(triangle);
                }
            }
            append(&body, FirstPersonType::Both);
            append(&head, FirstPersonType::ThirdPersonOnly);
        }
    }
    mesh.indices = indices;
    mesh.submeshes = submeshes;
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::skeleton::BoneLink;

    #[test]
    fn auto_splits_shared_material_and_ignores_zero_weight_head_slots() {
        let mut bones = BoneManager::new();
        bones.add_bone(BoneLink::new("hips".into()));
        let mut head = BoneLink::new("頭".into()); head.parent_index = 0; bones.add_bone(head);
        let mut hair = BoneLink::new("hair".into()); hair.parent_index = 1; bones.add_bone(hair);
        let body = VertexWeight::Bdef4 { bones: [0,1,2,0], weights: [1.0,0.0,0.0,0.0] };
        let mut mesh = MergedMesh { vertices: vec![], material_uv1: vec![], material_colors: vec![], weights: vec![body.clone(),body.clone(),body,
            VertexWeight::Bdef1 { bone: 2 }], indices: vec![0,1,2,0,1,3],
            submeshes: vec![SubMesh::new(0,6,0)], morph_targets: vec![], primitive_meshes: vec![] };
        split_auto_meshes(&mut mesh, &bones, &FirstPersonConfig::default(), &[0]);
        assert_eq!(mesh.indices, vec![0,1,2,0,1,3]);
        assert_eq!(mesh.submeshes.len(), 2);
        assert_eq!(mesh.submeshes[0].first_person_type, Some(FirstPersonType::Both));
        assert_eq!(mesh.submeshes[1].first_person_type, Some(FirstPersonType::ThirdPersonOnly));
        assert!(mesh.submeshes.iter().all(|s| s.material_id == 0 && s.index_count == 3));

        // Explicit Both overrides automatic head removal, even with the same material.
        let mut config = FirstPersonConfig::default(); config.mesh_types.insert(0, FirstPersonType::Both);
        split_auto_meshes(&mut mesh, &bones, &config, &[0,0]);
        assert!(mesh.submeshes.iter().all(|s| s.first_person_type == Some(FirstPersonType::Both)));
    }
}
