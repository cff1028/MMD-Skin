//! Bone transforms follow the parent-relative link model used by nphysics.

use bitflags::bitflags;
use glam::{Mat4, Quat, Vec3};
use mmd::pmx::bone as pmx_bone;
use mmd::pmx::types::DefaultConfig;

bitflags! {
    #[derive(Clone, Copy, Debug, Default)]
    pub struct BoneFlags: u32 {
        const ROTATABLE = 1 << 0;
        const MOVABLE = 1 << 1;
        const IK = 1 << 2;
        const APPEND_ROTATE = 1 << 3;
        const APPEND_TRANSLATE = 1 << 4;
        const APPEND_LOCAL = 1 << 5;
        const FIXED_AXIS = 1 << 6;
        const LOCAL_AXIS = 1 << 7;
        const DEFORM_AFTER_PHYSICS = 1 << 8;
        const IK_ENABLED = 1 << 9;
    }
}

#[derive(Clone, Debug)]
pub struct IkLink {
    pub bone_index: i32,
    pub has_limits: bool,
    /// Limits are expressed in radians in the joint's local frame.
    pub limit_min: Vec3,
    pub limit_max: Vec3,
}

#[derive(Clone, Debug)]
pub struct IkConfig {
    pub target_bone: i32,
    pub iterations: u32,
    /// Maximum angular correction per solver iteration.
    pub limit_angle: f32,
    pub links: Vec<IkLink>,
}

#[derive(Clone, Debug, Default)]
pub struct AppendConfig {
    pub parent: i32,
    pub rate: f32,
}

#[derive(Clone, Debug)]
pub struct BoneLink {
    pub name: String,

    pub(crate) internal_id: usize,

    /// A parent index of -1 denotes a root bone.
    pub parent_index: i32,

    pub transform_level: i32,

    pub flags: BoneFlags,

    pub initial_position: Vec3,

    pub body_shift: Vec3,

    pub inverse_init: Mat4,

    pub ik_config: Option<IkConfig>,

    pub append_config: Option<AppendConfig>,

    pub fixed_axis: Vec3,

    pub local_axis_x: Vec3,

    pub local_axis_z: Vec3,

    /// Rest correction from the VRM T-pose to the MMD A-pose.
    pub rest_rotation: Quat,

    /// Accumulated ancestor rotation for converting into the corrected rest frame.
    pub parent_rest_rotation: Quat,

    /// Preserve the original glTF local axes in PMX space so constraints can recover node-local
    /// coordinates after bind rotations are normalized.
    pub vrm_bind_world_rotation: Option<Quat>,

    pub animation_translate: Vec3,

    pub animation_rotate: Quat,

    pub ik_rotate: Quat,

    pub append_translate: Vec3,

    pub append_rotate: Quat,

    pub local_to_parent: Mat4,

    pub local_to_world: Mat4,

    pub(crate) parent_to_world: Mat4,

    pub(crate) is_leaf: bool,
}

impl BoneLink {
    pub fn new(name: String) -> Self {
        Self {
            name,
            internal_id: 0,
            parent_index: -1,
            transform_level: 0,
            flags: BoneFlags::ROTATABLE,
            initial_position: Vec3::ZERO,
            body_shift: Vec3::ZERO,
            inverse_init: Mat4::IDENTITY,
            ik_config: None,
            append_config: None,
            fixed_axis: Vec3::Z,
            local_axis_x: Vec3::X,
            local_axis_z: Vec3::Z,
            rest_rotation: Quat::IDENTITY,
            parent_rest_rotation: Quat::IDENTITY,
            vrm_bind_world_rotation: None,
            animation_translate: Vec3::ZERO,
            animation_rotate: Quat::IDENTITY,
            ik_rotate: Quat::IDENTITY,
            append_translate: Vec3::ZERO,
            append_rotate: Quat::IDENTITY,
            local_to_parent: Mat4::IDENTITY,
            local_to_world: Mat4::IDENTITY,
            parent_to_world: Mat4::IDENTITY,
            is_leaf: true,
        }
    }

    pub fn from_pmx_bone(pmx: &pmx_bone::Bone<DefaultConfig>) -> Self {
        use mmd::pmx::bone::BoneFlags as PmxBoneFlags;

        let pmx_flags = pmx.bone_flags;

        let position = Vec3::new(pmx.position[0], pmx.position[1], -pmx.position[2]);

        let mut flags = BoneFlags::empty();
        if pmx_flags.contains(PmxBoneFlags::Rotatable) {
            flags.insert(BoneFlags::ROTATABLE);
        }
        if pmx_flags.contains(PmxBoneFlags::Movable) {
            flags.insert(BoneFlags::MOVABLE);
        }
        if pmx_flags.contains(PmxBoneFlags::InverseKinematics) {
            flags.insert(BoneFlags::IK);
        }
        if pmx_flags.contains(PmxBoneFlags::AddRotation) {
            flags.insert(BoneFlags::APPEND_ROTATE);
        }
        if pmx_flags.contains(PmxBoneFlags::AddMovement) {
            flags.insert(BoneFlags::APPEND_TRANSLATE);
        }
        if pmx_flags.contains(PmxBoneFlags::AddLocalDeform) {
            flags.insert(BoneFlags::APPEND_LOCAL);
        }
        if pmx_flags.contains(PmxBoneFlags::FixedAxis) {
            flags.insert(BoneFlags::FIXED_AXIS);
        }
        if pmx_flags.contains(PmxBoneFlags::LocalAxis) {
            flags.insert(BoneFlags::LOCAL_AXIS);
        }
        if pmx_flags.contains(PmxBoneFlags::PhysicalTransform) {
            flags.insert(BoneFlags::DEFORM_AFTER_PHYSICS);
        }

        let mut bone = Self::new(pmx.local_name.clone());
        bone.parent_index = pmx.parent;
        bone.transform_level = pmx.transform_level;
        bone.initial_position = position;
        bone.flags = flags;

        if let Some(ref additional) = pmx.additional {
            bone.append_config = Some(AppendConfig {
                parent: additional.parent,
                rate: additional.rate,
            });
        }

        if let Some(ref axis) = pmx.fixed_axis {
            bone.fixed_axis = Vec3::new(axis[0], axis[1], -axis[2]);
        }

        if let Some(ref local) = pmx.local_axis {
            bone.local_axis_x = Vec3::new(local.x[0], local.x[1], -local.x[2]);
            bone.local_axis_z = Vec3::new(local.z[0], local.z[1], -local.z[2]);
        }

        // Negating angular limits reverses their order. Swap the bounds to match Saba's IK convention.
        if let Some(ref ik) = pmx.inverse_kinematics {
            let links: Vec<IkLink> = ik
                .links
                .iter()
                .map(|link| {
                    let (has_limits, limit_min, limit_max) = match link.limits {
                        Some((min, max)) => (
                            true,
                            Vec3::new(-max[0], -max[1], -max[2]),
                            Vec3::new(-min[0], -min[1], -min[2]),
                        ),
                        None => (false, Vec3::ZERO, Vec3::ZERO),
                    };
                    IkLink {
                        bone_index: link.ik_bone,
                        has_limits,
                        limit_min,
                        limit_max,
                    }
                })
                .collect();

            bone.ik_config = Some(IkConfig {
                target_bone: ik.ik_bone,
                iterations: ik.iterations,
                limit_angle: ik.limit_angle,
                links,
            });
        }

        bone
    }

    #[inline]
    pub fn link_id(&self) -> usize {
        self.internal_id
    }

    #[inline]
    pub fn parent_id(&self) -> Option<usize> {
        if self.parent_index >= 0 {
            Some(self.parent_index as usize)
        } else {
            None
        }
    }

    #[inline]
    pub fn is_root(&self) -> bool {
        self.parent_index < 0
    }

    #[inline]
    pub fn position(&self) -> Vec3 {
        self.local_to_world.col(3).truncate()
    }

    #[inline]
    pub fn rotation(&self) -> Quat {
        Quat::from_mat4(&self.local_to_world)
    }

    #[inline]
    pub fn reset_animation(&mut self) {
        self.animation_translate = Vec3::ZERO;
        self.animation_rotate = Quat::IDENTITY;
        self.ik_rotate = Quat::IDENTITY;
        self.append_translate = Vec3::ZERO;
        self.append_rotate = Quat::IDENTITY;
    }

    pub fn compute_local_transform(&mut self) {
        let mut translate = self.body_shift + self.animation_translate;
        if self.flags.contains(BoneFlags::APPEND_TRANSLATE) {
            translate += self.append_translate;
        }

        let p = self.parent_rest_rotation;
        let mut rotation = p.inverse() * self.animation_rotate * p * self.rest_rotation;
        if self.flags.contains(BoneFlags::IK_ENABLED) {
            rotation = self.ik_rotate * rotation;
        }
        if self.flags.contains(BoneFlags::APPEND_ROTATE) {
            rotation = rotation * self.append_rotate;
        }

        self.local_to_parent = Mat4::from_rotation_translation(rotation, translate);
    }

    #[inline]
    pub fn get_skinning_matrix(&self) -> Mat4 {
        self.local_to_world * self.inverse_init
    }

    #[inline]
    pub fn global_transform(&self) -> Mat4 {
        self.local_to_world
    }

    #[inline]
    pub fn set_global_transform(&mut self, transform: Mat4) {
        self.local_to_world = transform;
    }

    #[inline]
    pub fn local_transform(&self) -> Mat4 {
        self.local_to_parent
    }

    #[inline]
    pub fn set_local_transform(&mut self, transform: Mat4) {
        self.local_to_parent = transform;
    }

    #[inline]
    pub fn update_local_transform(&mut self) {
        self.compute_local_transform();
    }

    #[inline]
    pub fn bone_offset(&self) -> Vec3 {
        self.body_shift
    }

    #[inline]
    pub fn inverse_bind_matrix(&self) -> Mat4 {
        self.inverse_init
    }

    #[inline]
    pub fn is_rotatable(&self) -> bool {
        self.flags.contains(BoneFlags::ROTATABLE)
    }

    #[inline]
    pub fn is_movable(&self) -> bool {
        self.flags.contains(BoneFlags::MOVABLE)
    }

    #[inline]
    pub fn is_ik(&self) -> bool {
        self.flags.contains(BoneFlags::IK)
    }

    #[inline]
    pub fn is_append_rotate(&self) -> bool {
        self.flags.contains(BoneFlags::APPEND_ROTATE)
    }

    #[inline]
    pub fn is_append_translate(&self) -> bool {
        self.flags.contains(BoneFlags::APPEND_TRANSLATE)
    }

    #[inline]
    pub fn is_append_local(&self) -> bool {
        self.flags.contains(BoneFlags::APPEND_LOCAL)
    }

    #[inline]
    pub fn deform_after_physics(&self) -> bool {
        self.flags.contains(BoneFlags::DEFORM_AFTER_PHYSICS)
    }

    #[inline]
    pub fn enable_ik(&self) -> bool {
        self.flags.contains(BoneFlags::IK_ENABLED)
    }

    #[inline]
    pub fn set_enable_ik(&mut self, enabled: bool) {
        if enabled {
            self.flags.insert(BoneFlags::IK_ENABLED);
        } else {
            self.flags.remove(BoneFlags::IK_ENABLED);
        }
    }
}

impl Default for BoneLink {
    fn default() -> Self {
        Self::new(String::new())
    }
}
