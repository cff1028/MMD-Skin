//! Constraint runtime adapted from UniVRM's `Vrm10Constraint*` runtime ordering
//! and formulas (MIT).

use glam::{Mat4, Quat, Vec3};
use std::collections::HashMap;

use crate::model::{ConstraintAxis, NodeConstraint, NodeConstraintKind};
use crate::skeleton::BoneManager;

#[derive(Clone, Debug)]
struct ConstraintNodeState {
    target: usize,
    target_init_local_rotation: Quat,
    source: usize,
    source_init_local_rotation: Quat,
    kind: NodeConstraintKind,
}

pub struct ConstraintRuntime {
    constraints: Vec<ConstraintNodeState>,
}

impl ConstraintRuntime {
    pub fn new(constraints: Vec<NodeConstraint>, bones: &BoneManager) -> Self {
        let constraints: Vec<_> = constraints
            .into_iter()
            .filter_map(|constraint| resolve_constraint(constraint, bones))
            .collect();
        Self {
            constraints: dependency_order(constraints, bones),
        }
    }

    pub fn process(&self, bones: &mut BoneManager) {
        for constraint in &self.constraints {
            apply_constraint(bones, constraint);
        }
    }

    #[cfg(test)]
    #[allow(dead_code)]
    pub fn len(&self) -> usize {
        self.constraints.len()
    }
}

fn resolve_constraint(
    constraint: NodeConstraint,
    bones: &BoneManager,
) -> Option<ConstraintNodeState> {
    bones.get_bone(constraint.target)?;
    let (source_index, kind) = match constraint.kind {
        NodeConstraintKind::Roll {
            source,
            roll_axis,
            weight,
        } => (
            source,
            NodeConstraintKind::Roll {
                source,
                roll_axis,
                weight: weight.clamp(0.0, 1.0),
            },
        ),
        NodeConstraintKind::Aim {
            source,
            aim_axis,
            weight,
        } => (
            source,
            NodeConstraintKind::Aim {
                source,
                aim_axis,
                weight: weight.clamp(0.0, 1.0),
            },
        ),
        NodeConstraintKind::Rotation { source, weight } => (
            source,
            NodeConstraintKind::Rotation {
                source,
                weight: weight.clamp(0.0, 1.0),
            },
        ),
    };
    bones.get_bone(source_index)?;

    Some(ConstraintNodeState {
        target: constraint.target,
        target_init_local_rotation: bind_local_rotation(bones, constraint.target),
        source: source_index,
        source_init_local_rotation: bind_local_rotation(bones, source_index),
        kind,
    })
}

fn apply_constraint(bones: &mut BoneManager, state: &ConstraintNodeState) {
    match state.kind {
        NodeConstraintKind::Rotation { weight, .. } => {
            let src_current_local = current_local_rotation(bones, state.source);
            let src_delta_local = state.source_init_local_rotation.inverse() * src_current_local;
            let target_local = state
                .target_init_local_rotation
                .slerp(
                    (state.target_init_local_rotation * src_delta_local).normalize_or_identity(),
                    weight,
                )
                .normalize_or_identity();
            apply_local_rotation(bones, state.target, target_local);
        }
        NodeConstraintKind::Roll {
            roll_axis, weight, ..
        } => {
            let src_current_local = current_local_rotation(bones, state.source);
            let delta_src_quat = state.source_init_local_rotation.inverse() * src_current_local;
            let delta_src_quat_in_parent = state.source_init_local_rotation
                * delta_src_quat
                * state.source_init_local_rotation.inverse();
            let delta_src_quat_in_dst = state.target_init_local_rotation.inverse()
                * delta_src_quat_in_parent
                * state.target_init_local_rotation;

            let roll_axis = axis_vector(roll_axis);
            let to_vec = (delta_src_quat_in_dst * roll_axis).normalize_or_zero();
            if to_vec.length_squared() <= 1e-6 {
                return;
            }
            let from_to_quat = Quat::from_rotation_arc(roll_axis, to_vec);
            let desired_local =
                state.target_init_local_rotation * from_to_quat.inverse() * delta_src_quat_in_dst;
            let target_local = state
                .target_init_local_rotation
                .slerp(desired_local, weight)
                .normalize_or_identity();
            apply_local_rotation(bones, state.target, target_local);
        }
        NodeConstraintKind::Aim {
            aim_axis, weight, ..
        } => {
            let target = match bones.get_bone(state.target) {
                Some(target) => target,
                None => return,
            };
            let source = match bones.get_bone(state.source) {
                Some(source) => source,
                None => return,
            };
            let dst_parent_world_rot = parent_node_world_rotation(bones, state.target);
            let from_vec =
                (dst_parent_world_rot * state.target_init_local_rotation) * axis_vector(aim_axis);
            let to_vec = (source.position() - target.position()).normalize_or_zero();
            if from_vec.length_squared() <= 1e-6 || to_vec.length_squared() <= 1e-6 {
                return;
            }
            let from_to_quat = Quat::from_rotation_arc(from_vec.normalize(), to_vec);
            let desired_local = dst_parent_world_rot.inverse()
                * from_to_quat
                * dst_parent_world_rot
                * state.target_init_local_rotation;
            let target_local = state
                .target_init_local_rotation
                .slerp(desired_local, weight)
                .normalize_or_identity();
            apply_local_rotation(bones, state.target, target_local);
        }
    }
}

fn apply_local_rotation(bones: &mut BoneManager, target_index: usize, target_local_rotation: Quat) {
    let Some(target) = bones.get_bone(target_index) else {
        return;
    };
    if let Some(bind_world) = target.vrm_bind_world_rotation {
        // Runtime bones use world-aligned bind axes. Convert the constrained
        // original node rotation back to that basis, without moving its origin.
        let world_rotation = (parent_node_world_rotation(bones, target_index)
            * target_local_rotation
            * bind_world.inverse())
        .normalize_or_identity();
        let (scale, _, position) = target.global_transform().to_scale_rotation_translation();
        bones.set_global_transform(
            target_index,
            Mat4::from_scale_rotation_translation(scale, world_rotation, position),
        );
        return;
    }
    let (scale, _, local_translation) = target.local_transform().to_scale_rotation_translation();
    let parent_world = target
        .parent_id()
        .and_then(|index| bones.get_bone(index))
        .map(|parent| parent.global_transform())
        .unwrap_or(Mat4::IDENTITY);
    let world_transform = parent_world
        * Mat4::from_scale_rotation_translation(scale, target_local_rotation, local_translation);
    bones.set_global_transform(target_index, world_transform);
}

fn current_local_rotation(bones: &BoneManager, index: usize) -> Quat {
    if bones
        .get_bone(index)
        .is_some_and(|bone| bone.vrm_bind_world_rotation.is_some())
    {
        return (parent_node_world_rotation(bones, index).inverse()
            * node_world_rotation(bones, index))
        .normalize_or_identity();
    }
    bones
        .get_bone(index)
        .map(|bone| local_rotation(bone.local_transform()))
        .unwrap_or(Quat::IDENTITY)
}

fn local_rotation(transform: Mat4) -> Quat {
    transform
        .to_scale_rotation_translation()
        .1
        .normalize_or_identity()
}

fn vrm_basis() -> Quat {
    Quat::from_rotation_y(std::f32::consts::PI)
}

fn bind_local_rotation(bones: &BoneManager, index: usize) -> Quat {
    let bone = bones.get_bone(index).expect("resolved constraint bone");
    match bone.vrm_bind_world_rotation {
        Some(bind_world) => {
            let parent_bind = bone
                .parent_id()
                .and_then(|parent| bones.get_bone(parent))
                .and_then(|parent| parent.vrm_bind_world_rotation)
                .unwrap_or_else(vrm_basis);
            (parent_bind.inverse() * bind_world).normalize_or_identity()
        }
        None => local_rotation(bone.local_transform()),
    }
}

fn node_world_rotation(bones: &BoneManager, index: usize) -> Quat {
    let bone = bones.get_bone(index).expect("resolved constraint bone");
    (local_rotation(bone.global_transform())
        * bone.vrm_bind_world_rotation.unwrap_or(Quat::IDENTITY))
    .normalize_or_identity()
}

fn parent_node_world_rotation(bones: &BoneManager, index: usize) -> Quat {
    let bone = bones.get_bone(index).expect("resolved constraint bone");
    bone.parent_id()
        .map(|parent| node_world_rotation(bones, parent))
        .unwrap_or_else(|| {
            if bone.vrm_bind_world_rotation.is_some() {
                vrm_basis()
            } else {
                Quat::IDENTITY
            }
        })
}

/// glTF node/skin array order does not prescribe evaluation order. Rotation
/// and roll consume a source local rotation; aim additionally consumes world
/// positions and therefore depends on constraints on either ancestor chain.
fn dependency_order(
    constraints: Vec<ConstraintNodeState>,
    bones: &BoneManager,
) -> Vec<ConstraintNodeState> {
    let targets: HashMap<_, _> = constraints
        .iter()
        .enumerate()
        .map(|(index, state)| (state.target, index))
        .collect();
    let dependencies: Vec<Vec<usize>> = constraints
        .iter()
        .map(|state| {
            let mut dependencies = Vec::new();
            if let Some(&dependency) = targets.get(&state.source) {
                dependencies.push(dependency);
            }
            if matches!(state.kind, NodeConstraintKind::Aim { .. }) {
                for node in [state.source, state.target] {
                    let mut parent = bones.get_bone(node).and_then(|bone| bone.parent_id());
                    // Invalid scene hierarchies must not make dependency discovery loop.
                    for _ in 0..bones.bone_count() {
                        let Some(index) = parent else {
                            break;
                        };
                        if let Some(&dependency) = targets.get(&index) {
                            dependencies.push(dependency);
                        }
                        parent = bones.get_bone(index).and_then(|bone| bone.parent_id());
                    }
                }
            }
            dependencies.sort_unstable();
            dependencies.dedup();
            dependencies
        })
        .collect();
    let mut done = vec![false; constraints.len()];
    let mut sorted = Vec::with_capacity(constraints.len());
    loop {
        let before = sorted.len();
        for (index, state) in constraints.iter().enumerate() {
            if !done[index]
                && dependencies[index]
                    .iter()
                    .all(|&dependency| done[dependency])
            {
                done[index] = true;
                sorted.push(state.clone());
            }
        }
        if before == sorted.len() {
            break;
        }
    }
    if sorted.len() != constraints.len() {
        log::warn!(
            "Skipping {} VRM node constraints with circular dependencies",
            constraints.len() - sorted.len()
        );
    }
    sorted
}

fn axis_vector(axis: ConstraintAxis) -> Vec3 {
    match axis {
        ConstraintAxis::X => Vec3::X,
        ConstraintAxis::Y => Vec3::Y,
        ConstraintAxis::Z => Vec3::Z,
        ConstraintAxis::NegativeX => -Vec3::X,
        ConstraintAxis::NegativeY => -Vec3::Y,
        ConstraintAxis::NegativeZ => -Vec3::Z,
    }
}

trait NormalizeOrIdentity {
    fn normalize_or_identity(self) -> Self;
}

impl NormalizeOrIdentity for Quat {
    fn normalize_or_identity(self) -> Self {
        if !self.is_finite() || self.length_squared() <= 1e-6 {
            Quat::IDENTITY
        } else {
            self.normalize()
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::skeleton::{BoneLink, BoneManager};

    fn build_simple_bones() -> BoneManager {
        let mut bones = BoneManager::new();

        let mut root = BoneLink::new("root".to_string());
        root.initial_position = Vec3::ZERO;
        root.parent_index = -1;
        bones.add_bone(root);

        let mut source = BoneLink::new("source".to_string());
        source.initial_position = Vec3::new(0.0, 1.0, 0.0);
        source.parent_index = 0;
        bones.add_bone(source);

        let mut target = BoneLink::new("target".to_string());
        target.initial_position = Vec3::new(1.0, 1.0, 0.0);
        target.parent_index = 0;
        bones.add_bone(target);

        bones.build_hierarchy();
        bones
    }

    #[test]
    fn rotation_constraint_should_copy_source_local_rotation() {
        let mut bones = build_simple_bones();
        let runtime = ConstraintRuntime::new(
            vec![NodeConstraint {
                target: 2,
                kind: NodeConstraintKind::Rotation {
                    source: 1,
                    weight: 1.0,
                },
            }],
            &bones,
        );
        let source_rotation = Quat::from_rotation_y(0.5);
        bones.set_global_transform(
            1,
            Mat4::from_rotation_translation(source_rotation, Vec3::new(0.0, 1.0, 0.0)),
        );
        runtime.process(&mut bones);

        let target_local = local_rotation(bones.get_bone(2).unwrap().local_transform());
        assert!((target_local.dot(source_rotation).abs() - 1.0).abs() < 1e-4);
    }

    #[test]
    fn roll_constraint_should_rotate_only_around_requested_axis() {
        let mut bones = build_simple_bones();
        let runtime = ConstraintRuntime::new(
            vec![NodeConstraint {
                target: 2,
                kind: NodeConstraintKind::Roll {
                    source: 1,
                    roll_axis: ConstraintAxis::X,
                    weight: 1.0,
                },
            }],
            &bones,
        );
        let source_rotation = Quat::from_rotation_x(0.6);
        bones.set_global_transform(
            1,
            Mat4::from_rotation_translation(source_rotation, Vec3::new(0.0, 1.0, 0.0)),
        );
        runtime.process(&mut bones);

        let target_local = local_rotation(bones.get_bone(2).unwrap().local_transform());
        let rotated_up = target_local * Vec3::Y;
        assert!(rotated_up.z.abs() > 0.0);
    }

    #[test]
    fn aim_constraint_should_turn_towards_source() {
        let mut bones = build_simple_bones();
        bones.set_global_transform(
            1,
            Mat4::from_rotation_translation(Quat::IDENTITY, Vec3::new(2.0, 1.0, -1.0)),
        );

        let runtime = ConstraintRuntime::new(
            vec![NodeConstraint {
                target: 2,
                kind: NodeConstraintKind::Aim {
                    source: 1,
                    aim_axis: ConstraintAxis::NegativeZ,
                    weight: 1.0,
                },
            }],
            &bones,
        );
        runtime.process(&mut bones);

        let target_rotation = bones.get_bone(2).unwrap().rotation();
        let facing = target_rotation * -Vec3::Z;
        let to_source = (bones.get_bone(1).unwrap().position()
            - bones.get_bone(2).unwrap().position())
        .normalize();
        assert!(facing.dot(to_source) > 0.99);
    }

    fn assert_rotation(actual: Quat, expected: Quat) {
        assert!(
            (actual.normalize().dot(expected.normalize()).abs() - 1.0).abs() < 1e-4,
            "actual={actual:?}, expected={expected:?}"
        );
    }

    fn bind_bases(bones: &mut BoneManager, parent: Quat, source: Quat, target: Quat) {
        for (index, basis) in [(0, parent), (1, parent * source), (2, parent * target)] {
            bones.get_bone_mut(index).unwrap().vrm_bind_world_rotation = Some(basis);
        }
    }

    fn set_rotation(bones: &mut BoneManager, index: usize, rotation: Quat) {
        let position = bones.get_bone(index).unwrap().position();
        bones.set_global_transform(index, Mat4::from_rotation_translation(rotation, position));
    }

    #[test]
    fn vrm_aim_must_use_original_axes_after_coordinate_conversion() {
        let mut bones = build_simple_bones();
        let parent_basis = vrm_basis() * Quat::from_rotation_x(0.2);
        let target_rest = Quat::from_rotation_z(0.45);
        bind_bases(&mut bones, parent_basis, Quat::IDENTITY, target_rest);
        let position = bones.get_bone(2).unwrap().position();
        let direction = parent_basis * target_rest * Vec3::X;
        bones.set_global_transform(1, Mat4::from_translation(position + direction * 2.0));
        let runtime = ConstraintRuntime::new(
            vec![NodeConstraint {
                target: 2,
                kind: NodeConstraintKind::Aim {
                    source: 1,
                    aim_axis: ConstraintAxis::X,
                    weight: 1.0,
                },
            }],
            &bones,
        );
        runtime.process(&mut bones);
        assert_rotation(
            local_rotation(bones.get_global_transform(2)),
            Quat::IDENTITY,
        );
        assert!((bones.get_bone(2).unwrap().position() - position).length() < 1e-5);

        // Moving the entire character must not change the rest-relative answer.
        let body_rotation = Quat::from_rotation_y(0.7);
        set_rotation(&mut bones, 0, body_rotation);
        runtime.process(&mut bones);
        assert_rotation(local_rotation(bones.get_global_transform(2)), body_rotation);
    }

    #[test]
    fn vrm_rotation_recovers_original_local_frames_and_not_current_a_pose() {
        let mut bones = build_simple_bones();
        let parent_basis = vrm_basis() * Quat::from_rotation_x(0.2);
        let source_rest = Quat::from_rotation_y(0.6);
        let target_rest = Quat::from_rotation_z(-0.4);
        bind_bases(&mut bones, parent_basis, source_rest, target_rest);
        let delta = Quat::from_rotation_x(0.9);
        let source_world =
            parent_basis * source_rest * delta * (parent_basis * source_rest).inverse();
        // Runtime construction happens after the synthetic A-pose has been set.
        set_rotation(&mut bones, 1, source_world);
        let runtime = ConstraintRuntime::new(
            vec![NodeConstraint {
                target: 2,
                kind: NodeConstraintKind::Rotation {
                    source: 1,
                    weight: 1.0,
                },
            }],
            &bones,
        );
        runtime.process(&mut bones);
        let expected = parent_basis * target_rest * delta * (parent_basis * target_rest).inverse();
        assert_rotation(local_rotation(bones.get_global_transform(2)), expected);
    }

    #[test]
    fn vrm_roll_transfers_weighted_twist_between_nonidentity_bind_frames() {
        let mut bones = build_simple_bones();
        let parent_basis = vrm_basis() * Quat::from_rotation_x(0.2);
        let source_rest = Quat::from_rotation_z(0.6);
        let target_rest = Quat::from_rotation_y(-0.4);
        bind_bases(&mut bones, parent_basis, source_rest, target_rest);
        let twist = Quat::from_rotation_x(0.8);
        let source_delta =
            source_rest.inverse() * target_rest * twist * target_rest.inverse() * source_rest;
        let runtime = ConstraintRuntime::new(
            vec![NodeConstraint {
                target: 2,
                kind: NodeConstraintKind::Roll {
                    source: 1,
                    roll_axis: ConstraintAxis::X,
                    weight: 0.5,
                },
            }],
            &bones,
        );
        set_rotation(
            &mut bones,
            1,
            parent_basis * source_rest * source_delta * (parent_basis * source_rest).inverse(),
        );
        let before_position = bones.get_bone(2).unwrap().position();
        runtime.process(&mut bones);
        let expected = parent_basis
            * target_rest
            * Quat::from_rotation_x(0.4)
            * (parent_basis * target_rest).inverse();
        assert_rotation(local_rotation(bones.get_global_transform(2)), expected);
        assert!((bones.get_bone(2).unwrap().position() - before_position).length() < 1e-5);
    }

    #[test]
    fn dependent_constraints_are_evaluated_in_dependency_order() {
        let mut bones = build_simple_bones();
        let mut driver = BoneLink::new("driver".into());
        driver.parent_index = 0;
        bones.add_bone(driver);
        bones.build_hierarchy();
        let runtime = ConstraintRuntime::new(
            vec![
                NodeConstraint {
                    target: 2,
                    kind: NodeConstraintKind::Rotation {
                        source: 1,
                        weight: 1.0,
                    },
                },
                NodeConstraint {
                    target: 1,
                    kind: NodeConstraintKind::Rotation {
                        source: 3,
                        weight: 1.0,
                    },
                },
            ],
            &bones,
        );
        let rotation = Quat::from_rotation_y(0.7);
        set_rotation(&mut bones, 3, rotation);
        runtime.process(&mut bones);
        assert_rotation(local_rotation(bones.get_global_transform(2)), rotation);
    }

    #[test]
    fn aim_waits_for_constraints_moving_its_source_ancestor() {
        let mut bones = build_simple_bones();
        let mut source_child = BoneLink::new("source child".into());
        source_child.initial_position = Vec3::new(1.0, 2.0, 0.0);
        source_child.parent_index = 1;
        bones.add_bone(source_child);
        let driver = BoneLink::new("driver".into());
        bones.add_bone(driver);
        bones.build_hierarchy();
        let runtime = ConstraintRuntime::new(
            vec![
                NodeConstraint {
                    target: 2,
                    kind: NodeConstraintKind::Aim {
                        source: 3,
                        aim_axis: ConstraintAxis::X,
                        weight: 1.0,
                    },
                },
                NodeConstraint {
                    target: 1,
                    kind: NodeConstraintKind::Rotation {
                        source: 4,
                        weight: 1.0,
                    },
                },
            ],
            &bones,
        );
        set_rotation(&mut bones, 4, Quat::from_rotation_z(0.8));
        runtime.process(&mut bones);
        let facing = local_rotation(bones.get_global_transform(2)) * Vec3::X;
        let direction = (bones.get_bone(3).unwrap().position()
            - bones.get_bone(2).unwrap().position())
        .normalize();
        assert!(facing.dot(direction) > 0.999);
    }

    #[test]
    fn invalid_circular_constraints_are_skipped() {
        let bones = build_simple_bones();
        let runtime = ConstraintRuntime::new(
            vec![
                NodeConstraint {
                    target: 2,
                    kind: NodeConstraintKind::Rotation {
                        source: 1,
                        weight: 1.0,
                    },
                },
                NodeConstraint {
                    target: 1,
                    kind: NodeConstraintKind::Rotation {
                        source: 2,
                        weight: 1.0,
                    },
                },
            ],
            &bones,
        );
        assert_eq!(runtime.len(), 0);
    }
}
