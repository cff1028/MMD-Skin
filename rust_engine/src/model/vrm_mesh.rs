use glam::{Vec2, Vec3, Vec4};

use super::vrm_skeleton::ImportedSkeleton;
use super::{RuntimeVertex, SubMesh, VertexWeight};
use crate::{MmdError, Result};

#[derive(Clone, Debug)]
pub(crate) struct MorphTargetData {
    pub position_offsets: Vec<Vec3>,
    pub normal_offsets: Vec<Vec3>,
}

#[derive(Clone, Debug)]
pub(crate) struct MergedMesh {
    pub vertices: Vec<RuntimeVertex>,
    pub material_uv1: Vec<Vec2>,
    pub material_colors: Vec<Vec4>,
    pub indices: Vec<u32>,
    pub weights: Vec<VertexWeight>,
    pub submeshes: Vec<SubMesh>,
    pub morph_targets: Vec<MorphTargetData>,
    pub primitive_meshes: Vec<usize>,
}

pub(crate) fn merge_meshes(
    document: &gltf::Document,
    buffers: &[gltf::buffer::Data],
    skeleton: &ImportedSkeleton,
) -> Result<MergedMesh> {
    let signs = skeleton.coordinate_signs;
    let mut primitive_meshes = Vec::new();
    let mut vertices = Vec::new();
    let mut material_uv1 = Vec::new();
    let mut material_colors = Vec::new();
    let mut indices = Vec::new();
    let mut weights = Vec::new();
    let mut submeshes = Vec::new();
    let mut max_morph_count: usize = 0;
    let mut primitive_morphs: Vec<(usize, Vec<MorphTargetData>)> = Vec::new();

    // Resolve JOINTS_0 through the mesh node's skin. Instances of one mesh may use different skins.
    for node in document.nodes() {
        let Some(mesh) = node.mesh() else { continue };
        let palette = node
            .skin()
            .map(|skin| &skeleton.skin_joint_bones[skin.index()]);
        for primitive in mesh.primitives() {
            if primitive.mode() != gltf::mesh::Mode::Triangles {
                return Err(MmdError::VrmParse(
                    "VRM mesh must use triangle primitives".into(),
                ));
            }
            primitive_meshes.push(mesh.index());
            let reader = primitive.reader(|buffer| Some(&buffers[buffer.index()]));
            let vertex_offset = vertices.len() as u32;

            // VRM 1.0 already faces +Z.
            let positions: Vec<Vec3> = reader
                .read_positions()
                .map(|iter| iter.map(|p| Vec3::from_array(p) * signs).collect())
                .unwrap_or_default();
            let vertex_count = positions.len();

            let normals: Vec<Vec3> = reader
                .read_normals()
                .map(|iter| iter.map(|n| Vec3::from_array(n) * signs).collect())
                .unwrap_or_else(|| vec![Vec3::new(0.0, 0.0, 1.0); vertex_count]);

            // Flip V to match the vertical flip applied when uploading textures.
            let uvs: Vec<Vec2> = reader
                .read_tex_coords(0)
                .map(|tc| {
                    tc.into_f32()
                        .map(|uv| Vec2::new(uv[0], 1.0 - uv[1]))
                        .collect()
                })
                .unwrap_or_else(|| vec![Vec2::ZERO; vertex_count]);

            let uv1: Vec<Vec2> = reader.read_tex_coords(1)
                .map(|tc| tc.into_f32().map(|uv| Vec2::new(uv[0], 1.0 - uv[1])).collect())
                .unwrap_or_else(|| vec![Vec2::new(0.0, 1.0); vertex_count]);
            let colors: Vec<Vec4> = reader.read_colors(0)
                .map(|c| c.into_rgba_f32().map(Vec4::from_array).collect())
                .unwrap_or_else(|| vec![Vec4::ONE; vertex_count]);
            if normals.len() != vertex_count || uvs.len() != vertex_count
                || uv1.len() != vertex_count || colors.len() != vertex_count {
                return Err(MmdError::VrmParse("Inconsistent VRM vertex attribute counts".into()));
            }
            material_uv1.extend(uv1);
            material_colors.extend(colors);
            for i in 0..vertex_count {
                vertices.push(RuntimeVertex {
                    position: positions[i],
                    normal: normals[i],
                    uv: uvs[i],
                });
            }

            let joints: Option<Vec<[u16; 4]>> =
                reader.read_joints(0).map(|j| j.into_u16().collect());
            let weight_values: Option<Vec<[f32; 4]>> =
                reader.read_weights(0).map(|w| w.into_f32().collect());

            match (palette, joints, weight_values) {
                (Some(palette), Some(j), Some(w)) => {
                    for i in 0..vertex_count {
                        let mut mapped = [0i32; 4];
                        for slot in 0..4 {
                            // Ignore unused slots: exporters may leave arbitrary values there.
                            if w[i][slot] > 0.0 {
                                mapped[slot] =
                                    *palette.get(j[i][slot] as usize).ok_or_else(|| {
                                        MmdError::VrmParse(format!(
                                            "Node {} has an invalid skin joint {}",
                                            node.index(),
                                            j[i][slot]
                                        ))
                                    })? as i32;
                            }
                        }
                        weights.push(VertexWeight::Bdef4 {
                            bones: mapped,
                            weights: w[i],
                        });
                    }
                }
                (None, _, _) => {
                    weights.extend(std::iter::repeat_n(
                        VertexWeight::Bdef1 {
                            bone: skeleton.node_to_bone[&node.index()] as i32,
                        },
                        vertex_count,
                    ));
                }
                _ => {
                    return Err(MmdError::VrmParse(format!(
                        "Skinned node {} is missing joint weights",
                        node.index()
                    )))
                }
            }

            // Reversing both X and Z preserves winding.
            let index_begin = indices.len() as u32;
            let index_count = match reader.read_indices() {
                Some(idx) => {
                    let raw: Vec<u32> = idx.into_u32().collect();
                    let count = raw.len() as u32;
                    for tri in raw.chunks(3) {
                        if tri.len() == 3 {
                            indices.push(tri[0] + vertex_offset);
                            indices.push(tri[1] + vertex_offset);
                            indices.push(tri[2] + vertex_offset);
                        }
                    }
                    count
                }
                None => {
                    indices.extend((0..vertex_count as u32).map(|index| index + vertex_offset));
                    vertex_count as u32
                }
            };

            let material_id = primitive.material().index().unwrap_or(document.materials().len());
            submeshes.push(SubMesh::new(index_begin, index_count, material_id as i32));

            let prim_targets: Vec<MorphTargetData> = reader
                .read_morph_targets()
                .map(|(positions, normals, _tangents)| {
                    let position_offsets = positions
                        .map(|iter| iter.map(|p| Vec3::from_array(p) * signs).collect())
                        .unwrap_or_else(|| vec![Vec3::ZERO; vertex_count]);
                    let normal_offsets = normals
                        .map(|iter| iter.map(|n| Vec3::from_array(n) * signs).collect())
                        .unwrap_or_default();
                    MorphTargetData {
                        position_offsets,
                        normal_offsets,
                    }
                })
                .collect();
            max_morph_count = max_morph_count.max(prim_targets.len());
            primitive_morphs.push((vertex_offset as usize, prim_targets));
        }
    }

    let total_vertices = vertices.len();
    let morph_targets = merge_morph_targets(primitive_morphs, max_morph_count, total_vertices);

    Ok(MergedMesh {
        vertices,
        material_uv1,
        material_colors,
        indices,
        weights,
        submeshes,
        morph_targets,
        primitive_meshes,
    })
}

/// Align morph targets by index across primitives.
fn merge_morph_targets(
    primitive_morphs: Vec<(usize, Vec<MorphTargetData>)>,
    max_morph_count: usize,
    total_vertices: usize,
) -> Vec<MorphTargetData> {
    if max_morph_count == 0 {
        return Vec::new();
    }

    (0..max_morph_count)
        .map(|target_idx| {
            let mut position_offsets = vec![Vec3::ZERO; total_vertices];
            let mut normal_offsets = vec![Vec3::ZERO; total_vertices];

            for (vertex_offset, targets) in &primitive_morphs {
                if let Some(target) = targets.get(target_idx) {
                    for (i, &pos) in target.position_offsets.iter().enumerate() {
                        position_offsets[vertex_offset + i] = pos;
                    }
                    for (i, &norm) in target.normal_offsets.iter().enumerate() {
                        normal_offsets[vertex_offset + i] = norm;
                    }
                }
            }

            MorphTargetData {
                position_offsets,
                normal_offsets,
            }
        })
        .collect()
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::model::{vrm_extensions::HumanoidMapping, vrm_skeleton};
    use glam::{Mat4, Quat};
    use serde_json::json;

    #[test]
    fn node_instances_use_their_own_palette_bind_matrix_and_rigid_transform() {
        let mut data = Vec::new();
        let mut views = Vec::new();
        let mut accessors = Vec::new();
        let mut floats = |values: &[f32], count, kind: &str| {
            let offset = data.len();
            for value in values {
                data.extend_from_slice(&value.to_le_bytes());
            }
            let index = views.len();
            views.push(json!({"buffer":0,"byteOffset":offset,"byteLength":values.len()*4}));
            accessors
                .push(json!({"bufferView":index,"componentType":5126,"count":count,"type":kind}));
            index
        };
        let positions = floats(&[0.1, 0.2, 0.3, 0.4, 0.2, 0.3, 0.1, 0.5, 0.3], 3, "VEC3");
        let material_uvs = floats(&[0.2, 0.3, 0.5, 0.7, 0.9, 1.0], 3, "VEC2");
        let colors = floats(&[0.2, 0.4, 0.6, 0.8].repeat(3), 3, "VEC4");
        let weights = floats(&[0.25, 0.75, 0.0, 0.0].repeat(3), 3, "VEC4");
        // The same joint legitimately has a different bind in the second skin.
        let first =
            Mat4::from_rotation_translation(Quat::from_rotation_x(0.3), Vec3::new(0.5, 0.0, 0.0));
        let second = Mat4::from_scale_rotation_translation(
            Vec3::splat(0.8),
            Quat::from_rotation_y(0.5),
            Vec3::Y,
        );
        let ibm0 = floats(
            &[first.to_cols_array(), Mat4::IDENTITY.to_cols_array()].concat(),
            2,
            "MAT4",
        );
        let ibm1 = floats(
            &[Mat4::IDENTITY.to_cols_array(), second.to_cols_array()].concat(),
            2,
            "MAT4",
        );
        let joints = views.len();
        let offset = data.len();
        data.extend_from_slice(&[0, 1, 255, 255].repeat(3));
        views.push(json!({"buffer":0,"byteOffset":offset,"byteLength":12}));
        accessors.push(json!({"bufferView":joints,"componentType":5121,"count":3,"type":"VEC4"}));
        accessors[positions]["min"] = json!([0.1, 0.2, 0.3]);
        accessors[positions]["max"] = json!([0.4, 0.5, 0.3]);
        let q = Quat::from_rotation_z(0.4);
        let description = json!({
            "asset":{"version":"2.0"}, "buffers":[{"byteLength":data.len()}],
            "bufferViews":views,"accessors":accessors,
            "nodes":[
                {"translation":[1,0,0],"mesh":1},
                {"translation":[0,1,0]},
                {"translation":[0,2,0],"rotation":q.to_array(),"children":[0,1]},
                {"mesh":0,"skin":0}, {"mesh":0,"skin":1}
            ],
            "meshes":[
                {"primitives":[{"attributes":{"POSITION":positions,"JOINTS_0":joints,"WEIGHTS_0":weights,
                    "TEXCOORD_1":material_uvs,"COLOR_0":colors}}]},
                {"primitives":[{"attributes":{"POSITION":positions}}]}
            ],
            "skins":[{"joints":[0,1],"inverseBindMatrices":ibm0},{"joints":[1,0],"inverseBindMatrices":ibm1}]
        });
        let gltf = gltf::Gltf::from_slice(&serde_json::to_vec(&description).unwrap()).unwrap();
        let buffers = vec![gltf::buffer::Data(data)];
        let mut skeleton = vrm_skeleton::build_skeleton(
            &gltf.document,
            &buffers,
            &HumanoidMapping::default(),
            crate::model::VrmVersion::V0x,
        )
        .unwrap();
        let mesh = merge_meshes(&gltf.document, &buffers, &skeleton).unwrap();
        assert_eq!(mesh.vertices.len(), 9);
        assert_eq!(mesh.indices.len(), 9);
        assert_eq!(mesh.material_uv1.len(), mesh.vertices.len());
        assert_eq!(mesh.material_colors.len(), mesh.vertices.len());
        assert_eq!(mesh.material_uv1[0], Vec2::new(0.0, 1.0));
        assert_eq!(mesh.material_colors[0], Vec4::ONE);
        for offset in [3, 6] {
            assert_eq!(mesh.material_uv1[offset], Vec2::new(0.2, 0.7));
            assert_eq!(mesh.material_uv1[offset + 2], Vec2::new(0.9, 0.0));
            assert_eq!(mesh.material_colors[offset], Vec4::new(0.2, 0.4, 0.6, 0.8));
        }
        assert!(mesh.submeshes.iter().all(|s| s.material_id == gltf.document.materials().len() as i32));
        let c = Mat4::from_scale(Vec3::new(-12.5, 12.5, -12.5));
        let root = Mat4::from_rotation_translation(q, Vec3::new(0.0, 2.0, 0.0));
        let world0 = root * Mat4::from_translation(Vec3::X);
        let world1 = root * Mat4::from_translation(Vec3::Y);
        let p = Vec3::new(0.1, 0.2, 0.3);
        for rotation in [Quat::IDENTITY, Quat::from_rotation_y(0.7)] {
            let root_index = skeleton.node_to_bone[&2];
            skeleton.bones.set_bone_rotation(root_index, rotation);
            skeleton.bones.update_transforms(false);
            skeleton.bones.end_update();
            let matrices = skeleton.bones.get_skinning_matrices();
            let actual = |index: usize| {
                let v = mesh.vertices[index].position * 12.5;
                match mesh.weights[index] {
                    VertexWeight::Bdef1 { bone } => matrices[bone as usize].transform_point3(v),
                    VertexWeight::Bdef4 { bones, weights } => (0..4)
                        .map(|i| matrices[bones[i] as usize].transform_point3(v) * weights[i])
                        .sum(),
                    _ => panic!("unexpected weight"),
                }
            };
            let center = c.transform_point3(Vec3::new(0.0, 2.0, 0.0));
            let delta = Mat4::from_translation(center)
                * Mat4::from_quat(rotation)
                * Mat4::from_translation(-center);
            let convert = |point| delta.transform_point3(c.transform_point3(point));
            assert!(
                actual(0).distance(convert(world0.transform_point3(p))) < 1.0e-4,
                "rigid mesh on a skin joint must not inherit an inverse bind"
            );
            let expected0 = convert((world0 * first).transform_point3(p)) * 0.25
                + convert(world1.transform_point3(p)) * 0.75;
            let expected1 = convert(world1.transform_point3(p)) * 0.25
                + convert((world0 * second).transform_point3(p)) * 0.75;
            assert!(actual(3).distance(expected0) < 1.0e-4);
            assert!(
                actual(6).distance(expected1) < 1.0e-4,
                "reordered palette and different inverse bind must be preserved"
            );
        }
    }
}
