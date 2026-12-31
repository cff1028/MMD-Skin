//! Optional regression for the real VRM1_Constraint_Twist_Sample asset.
//! Set MMD_TEST_VRM_SAMPLE to a disposable copy and run with --ignored.
//! The test makes another private copy before loading: decoded textures never
//! get written beside the supplied fixture or the user's original model.

use glam::{Mat4, Quat, Vec3};
use mmd_engine::model::{load_vrm, FirstPersonType, MmdModel, VertexWeight};
use mmd_engine::skeleton::BoneFlags;
use std::path::PathBuf;
use std::sync::atomic::{AtomicU64, Ordering};

const SCALE: f32 = 12.5;
const VIRTUAL_BONES: usize = 3;
const POSITION_EPSILON: f32 = 1.0e-3;

struct Fixture(PathBuf);

impl Fixture {
    fn copy() -> Self {
        static NEXT: AtomicU64 = AtomicU64::new(0);
        let source = std::env::var_os("MMD_TEST_VRM_SAMPLE")
            .expect("MMD_TEST_VRM_SAMPLE must point to a copied VRM1_Constraint_Twist_Sample.vrm");
        let directory = std::env::temp_dir().join(format!(
            "mmd-vrm-multiskin-{}-{}-{}",
            std::process::id(),
            std::time::SystemTime::now()
                .duration_since(std::time::UNIX_EPOCH)
                .unwrap()
                .as_nanos(),
            NEXT.fetch_add(1, Ordering::Relaxed)
        ));
        std::fs::create_dir(&directory).unwrap();
        let fixture = Self(directory);
        std::fs::copy(source, fixture.path()).unwrap();
        fixture
    }

    fn path(&self) -> PathBuf {
        self.0.join("VRM1_Constraint_Twist_Sample.vrm")
    }
}

impl Drop for Fixture {
    fn drop(&mut self) {
        // Only our exclusively created temporary directory is removed.
        let _ = std::fs::remove_dir_all(&self.0);
    }
}

#[derive(Clone, Copy, Default)]
struct Influence {
    node: usize,
    weight: f32,
    /// Original glTF worldJoint * inverseBindMatrix * position, in PMX space.
    bind_point: Vec3,
}

struct Oracle {
    vertices: Vec<[Influence; 4]>,
    head_vertex: Vec<bool>,
    node_positions: Vec<Vec3>,
}

fn pmx(point: Vec3) -> Vec3 {
    // This fixture is VRM 1.0: its authored +Z forward / +X left basis is
    // already the engine's normalized basis. The VRM 0.x Y180 conversion is
    // incorrect here even if the vertices and skin matrices agree with it.
    point * SCALE
}

impl Oracle {
    fn read(path: &std::path::Path) -> Self {
        let (document, buffers, _) = gltf::import(path).unwrap();
        assert_eq!(
            document.skins().count(),
            3,
            "this regression needs the original multi-skin fixture"
        );
        let nodes: Vec<_> = document.nodes().collect();
        let mut parents = vec![None; nodes.len()];
        for node in &nodes {
            for child in node.children() {
                parents[child.index()] = Some(node.index());
            }
        }
        fn world(index: usize, nodes: &[gltf::Node<'_>], parents: &[Option<usize>]) -> Mat4 {
            let local = Mat4::from_cols_array_2d(&nodes[index].transform().matrix());
            parents[index]
                .map(|parent| world(parent, nodes, parents))
                .unwrap_or(Mat4::IDENTITY)
                * local
        }
        let worlds: Vec<_> = (0..nodes.len())
            .map(|index| world(index, &nodes, &parents))
            .collect();
        let root: serde_json::Value = serde_json::to_value(document.as_json()).unwrap();
        assert_eq!(
            root["extensions"]["VRMC_vrm"]["specVersion"], "1.0",
            "this oracle requires the VRM 1.0 Twist sample, with +Z forward"
        );
        let head = root["extensions"]["VRMC_vrm"]["humanoid"]["humanBones"]["head"]["node"]
            .as_u64()
            .unwrap() as usize;
        let is_head = |mut index: usize| loop {
            if index == head {
                return true;
            }
            match parents[index] {
                Some(parent) => index = parent,
                None => return false,
            }
        };
        let mut vertices = Vec::new();
        let mut head_vertex = Vec::new();
        // Mesh instances, not the mesh resource array, select the applicable skin.
        for node in &nodes {
            let Some(mesh) = node.mesh() else { continue };
            let skin = node.skin().expect("sample mesh must have its own skin");
            let joints: Vec<_> = skin.joints().map(|joint| joint.index()).collect();
            let matrices: Vec<_> = skin
                .reader(|buffer| Some(&buffers[buffer.index()]))
                .read_inverse_bind_matrices()
                .unwrap()
                .map(|matrix| Mat4::from_cols_array_2d(&matrix))
                .collect();
            for primitive in mesh.primitives() {
                let reader = primitive.reader(|buffer| Some(&buffers[buffer.index()]));
                let positions: Vec<_> = reader
                    .read_positions()
                    .unwrap()
                    .map(Vec3::from_array)
                    .collect();
                let local_joints: Vec<_> = reader.read_joints(0).unwrap().into_u16().collect();
                let weights: Vec<_> = reader.read_weights(0).unwrap().into_f32().collect();
                for ((position, joint_slots), weights) in
                    positions.into_iter().zip(local_joints).zip(weights)
                {
                    assert!((weights.iter().sum::<f32>() - 1.0).abs() < 1.0e-5);
                    let influences = std::array::from_fn(|slot| {
                        let local_joint = joint_slots[slot] as usize;
                        let joint_node = joints[local_joint];
                        Influence {
                            node: joint_node,
                            weight: weights[slot],
                            bind_point: pmx((worlds[joint_node] * matrices[local_joint])
                                .transform_point3(position)),
                        }
                    });
                    head_vertex.push(
                        influences
                            .iter()
                            .any(|influence| influence.weight > 0.0 && is_head(influence.node)),
                    );
                    vertices.push(influences);
                }
            }
        }
        assert_eq!(
            vertices.len(),
            24_951,
            "sample geometry changed; re-audit the fixture"
        );
        Self {
            vertices,
            head_vertex,
            node_positions: worlds
                .iter()
                .map(|matrix| pmx(matrix.w_axis.truncate()))
                .collect(),
        }
    }

    fn assert_skin_bindings(&self, model: &MmdModel) {
        assert_eq!(model.vertex_count(), self.vertices.len());
        for (index, (actual, expected)) in model.weights.iter().zip(&self.vertices).enumerate() {
            let VertexWeight::Bdef4 { bones, weights } = actual else {
                panic!("vertex {index}: expected four glTF influence slots")
            };
            for slot in 0..4 {
                let expected = expected[slot];
                if expected.weight <= 1.0e-7 {
                    continue;
                }
                assert!(
                    (weights[slot] - expected.weight).abs() < 1.0e-5,
                    "vertex {index} weight {slot}"
                );
                let actual = usize::try_from(bones[slot]).expect("negative bone index");
                let canonical = expected.node + VIRTUAL_BONES;
                let same_node = actual == canonical
                    || (actual >= self.node_positions.len() + VIRTUAL_BONES
                        && model.bone_manager.get_bone(actual).unwrap().parent_id()
                            == Some(canonical));
                assert!(same_node, "vertex {index} influence {slot}: glTF node {} incorrectly mapped to runtime bone {actual} ({})",
                    expected.node, model.bone_manager.get_bone(actual).unwrap().name);
            }
        }
    }

    fn assert_facing_and_relaxed_idle(&self, model: &mut MmdModel) {
        let bind_position = |name: &str| {
            let index = model.bone_manager.find_bone_by_name(name).expect(name);
            model.bone_manager.get_bone(index).unwrap().initial_position
        };
        let left = bind_position("左手首");
        let right = bind_position("右手首");
        assert!(
            left.x > 0.0 && right.x < 0.0 && left.x > right.x,
            "VRM1 must retain +X left / -X right, got wrists {left:?} / {right:?}"
        );
        for side in ["左", "右"] {
            let foot = bind_position(&format!("{side}足首"));
            let toe = bind_position(&format!("{side}つま先"));
            assert!(
                toe.z > foot.z + 0.05,
                "VRM1 must face +Z, got {side} foot {foot:?}, toe {toe:?}"
            );
        }
        model.tick_animation(0.016);
        for side in ["左", "右"] {
            let position = |suffix: &str| {
                let index = model
                    .bone_manager
                    .find_bone_by_name(&format!("{side}{suffix}"))
                    .unwrap();
                model
                    .bone_manager
                    .get_global_transform(index)
                    .w_axis
                    .truncate()
            };
            let shoulder = position("肩");
            let wrist = position("手首");
            assert!(
                wrist.y < shoulder.y - 0.5,
                "idle A-pose must lower {side} arm: shoulder {shoulder:?}, wrist {wrist:?}"
            );
        }
    }

    /// Compare every CPU-skinned vertex against independent glTF matrices. For a
    /// posed frame, transform each original binding by that node's solved delta.
    fn assert_positions(&self, model: &MmdModel, posed: bool) -> f32 {
        let deltas: Vec<_> = self
            .node_positions
            .iter()
            .enumerate()
            .map(|(node, position)| {
                if posed {
                    model
                        .bone_manager
                        .get_global_transform(node + VIRTUAL_BONES)
                        * Mat4::from_translation(-*position)
                } else {
                    Mat4::IDENTITY
                }
            })
            .collect();
        let mut max_error = 0.0f32;
        for (index, (actual, influences)) in model
            .update_positions
            .iter()
            .zip(&self.vertices)
            .enumerate()
        {
            let expected = influences
                .iter()
                .map(|influence| {
                    deltas[influence.node].transform_point3(influence.bind_point) * influence.weight
                })
                .sum::<Vec3>();
            let error = actual.distance(expected);
            assert!(
                actual.is_finite() && error < POSITION_EPSILON,
                "vertex {index}: {actual:?}, glTF reference {expected:?}, error {error} PMX units"
            );
            max_error = max_error.max(error);
        }
        max_error
    }

    fn assert_first_person(&self, model: &mut MmdModel) {
        let mut hidden = 0;
        let mut visible = 0;
        model.set_first_person_mode(true);
        for (index, group) in model.submeshes.iter().enumerate() {
            let triangles = &model.indices
                [group.begin_index as usize..(group.begin_index + group.index_count) as usize];
            for triangle in triangles.chunks_exact(3) {
                let head = triangle
                    .iter()
                    .any(|&vertex| self.head_vertex[vertex as usize]);
                assert_eq!(
                    group.first_person_type == Some(FirstPersonType::ThirdPersonOnly),
                    head,
                    "triangle {triangle:?} classified using a different skin's head influence"
                );
                assert_eq!(model.is_submesh_visible_in_view(index, true), !head);
                if head {
                    hidden += 1;
                } else {
                    visible += 1;
                }
            }
        }
        assert!(
            hidden > 0 && visible > 0,
            "head must hide while the body remains visible"
        );
        model.set_first_person_mode(false);
        assert!(
            (0..model.submesh_count()).all(|index| model.is_submesh_visible_in_view(index, false))
        );
        println!(
            "first person: {hidden} head/hair triangles hidden; {visible} body triangles retained"
        );
    }
}

#[test]
#[ignore = "requires MMD_TEST_VRM_SAMPLE pointing to a copied VRM1_Constraint_Twist_Sample.vrm"]
fn multiskin_asset_matches_gltf_bindings_and_inverse_bind_matrices() {
    let fixture = Fixture::copy();
    let oracle = Oracle::read(&fixture.path());
    let mut model = load_vrm(fixture.path()).unwrap();
    oracle.assert_facing_and_relaxed_idle(&mut model);
    oracle.assert_skin_bindings(&model);
    // Neutralize runtime animation, A-pose conversion and IK; do not rebuild the
    // hierarchy, which would replace the imported per-skin inverse bind matrices.
    for bone in model.bone_manager.links_mut() {
        bone.rest_rotation = Quat::IDENTITY;
        bone.parent_rest_rotation = Quat::IDENTITY;
        bone.reset_animation();
        bone.flags.remove(BoneFlags::IK | BoneFlags::IK_ENABLED);
    }
    model.bone_manager.update_transforms(false);
    model.bone_manager.update_transforms(true);
    model.bone_manager.end_update();
    model.update_positions = model
        .vertices
        .iter()
        .map(|vertex| vertex.position)
        .collect();
    model.update();
    let max_error = oracle.assert_positions(&model, false);
    oracle.assert_first_person(&mut model);
    println!("PASS multi-skin sample: {} vertices independently compared to glTF, max bind-pose error {max_error} PMX units", model.vertex_count());
}

#[test]
#[ignore = "requires MMD_TEST_VRM_SAMPLE pointing to a copied VRM1_Constraint_Twist_Sample.vrm"]
fn multiskin_asset_stays_coherent_during_vr_motion_and_finger_tracking() {
    let fixture = Fixture::copy();
    let oracle = Oracle::read(&fixture.path());
    let mut model = load_vrm(fixture.path()).unwrap();
    oracle.assert_facing_and_relaxed_idle(&mut model);
    model.set_auto_blink_enabled(false);
    model.set_vr_ik_strength(1.0);
    let eye_height = model.vr_calibration_dimensions()[0] / SCALE;
    assert!(
        (1.0..2.0).contains(&eye_height),
        "invalid calibration height {eye_height}"
    );
    let fingers: Vec<_> = ["左人指１", "右人指１", "左親指０", "右親指０"]
        .iter()
        .map(|name| model.bone_manager.find_bone_by_name(name).expect(name))
        .collect();
    let mut open_fingers = Vec::new();
    let mut max_error = 0.0f32;
    for frame in 0..60 {
        let t = frame as f32 / 59.0;
        let head = Vec3::new(0.08 * t, eye_height - 0.25 * t, -0.05 * t);
        let left_rotation = Quat::from_euler(glam::EulerRot::XYZ, 0.6 * t, -0.5 * t, 0.8 * t);
        let right_rotation = Quat::from_euler(glam::EulerRot::XYZ, -0.4 * t, 0.7 * t, -0.6 * t);
        let mut packet = [
            head.x,
            head.y,
            head.z,
            0.0,
            0.0,
            0.0,
            1.0,
            0.27,
            eye_height - 0.45 - 0.12 * t,
            -0.35 - 0.08 * t,
            0.0,
            0.0,
            0.0,
            1.0,
            -0.27,
            eye_height - 0.40 - 0.10 * t,
            -0.30 - 0.10 * t,
            0.0,
            0.0,
            0.0,
            1.0,
        ];
        packet[10..14].copy_from_slice(&left_rotation.to_array());
        packet[17..21].copy_from_slice(&right_rotation.to_array());
        model.apply_java_vr_tracking_input_packet(&packet);
        model.set_vr_locomotion(frame, 0.8 * t, 1.5 * t, 0.2 * t, true, t > 0.5);
        let mut curl = [0.0; 40];
        if frame > 0 {
            curl.fill(0.65 * t);
        }
        model.set_vr_finger_tracking(&curl, 3);
        model.tick_animation(1.0 / 90.0);
        if frame == 0 {
            open_fingers = fingers
                .iter()
                .map(|&index| model.bone_manager.get_global_transform(index))
                .collect();
        }
        assert!(model.is_vr_enabled());
        assert!(model
            .bone_manager
            .links()
            .all(|bone| bone.global_transform().is_finite()));
        assert!(model.update_normals.iter().all(|normal| normal.is_finite()));
        let mut min = Vec3::splat(f32::INFINITY);
        let mut max = Vec3::splat(f32::NEG_INFINITY);
        for position in &model.update_positions {
            assert!(position.is_finite());
            min = min.min(*position);
            max = max.max(*position);
        }
        let extent = (max - min) / SCALE;
        assert!(extent.max_element() < 3.0 && min.length() < 4.0*SCALE && max.length() < 4.0*SCALE,
            "frame {frame}: avatar exploded, model-space bounds {min:?}..{max:?}, meter extent {extent:?}");
        assert!(
            model
                .get_eye_bone_animated_position()
                .distance(head * SCALE)
                < 0.1,
            "frame {frame}: VR eye anchor no longer follows the headset"
        );
        max_error = max_error.max(oracle.assert_positions(&model, true));
    }
    for (index, before) in fingers.into_iter().zip(open_fingers) {
        assert!(
            !model
                .bone_manager
                .get_global_transform(index)
                .abs_diff_eq(before, 1.0e-4),
            "finger {index} did not move"
        );
    }
    oracle.assert_first_person(&mut model);
    println!("PASS multi-skin VR: 60 frames of crouch/walk/wrist rotation/finger tracking; finite bounded geometry; max posed glTF error {max_error} PMX units");
}
