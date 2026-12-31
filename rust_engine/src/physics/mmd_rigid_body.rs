//! Rigid body transforms adapted from babylon-mmd's `MmdRigidBodyData`.

use glam::{Mat4, Quat, Vec3};

use mmd::pmx::rigid_body::{RigidBody as PmxRigidBody, RigidBodyMode, RigidBodyShape};

use super::bullet_ffi::{BulletRigidBody, BulletShape, RigidBodyInfo};

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum PhysicsMode {
    FollowBone,
    Physics,
    /// Physics controls rotation while the bone supplies translation.
    PhysicsWithBone,
}

impl From<RigidBodyMode> for PhysicsMode {
    fn from(mode: RigidBodyMode) -> Self {
        match mode {
            RigidBodyMode::Static => PhysicsMode::FollowBone,
            RigidBodyMode::Dynamic => PhysicsMode::Physics,
            RigidBodyMode::DynamicWithBonePosition => PhysicsMode::PhysicsWithBone,
        }
    }
}

/// Declare the body before its borrowed shape so Rust drops the body first.
pub struct MmdRigidBodyData {
    pub name: String,
    pub bone_index: i32,
    pub physics_mode: PhysicsMode,
    pub group: u8,
    pub group_mask: u16,
    /// Body offset in the bone's rest frame, `inverse(B0) * R0`.
    pub body_offset_matrix: Mat4,
    pub body_offset_matrix_inverse: Mat4,
    pub initial_transform: Mat4,
    pub bullet_body: Option<BulletRigidBody>,
    pub bullet_shape: Option<BulletShape>,
    pub mass: f32,
}

impl MmdRigidBodyData {
    pub fn from_pmx(pmx_rb: &PmxRigidBody, bone_global_transform: Option<Mat4>) -> Self {
        let physics_mode = PhysicsMode::from(pmx_rb.mode);

        // Use the Y-X-Z rotation order from babylon-mmd's `FromEulerAngles`.
        let rotation = Quat::from_euler(
            glam::EulerRot::YXZ,
            pmx_rb.rotation[1],
            pmx_rb.rotation[0],
            pmx_rb.rotation[2],
        );

        let position = Vec3::new(pmx_rb.position[0], pmx_rb.position[1], pmx_rb.position[2]);

        let rb_world_matrix = Mat4::from_rotation_translation(rotation, position);

        // Reflect the bone into the body's left-handed basis before computing their relative transform.
        let body_offset_matrix = if let Some(bone_transform) = bone_global_transform {
            let bone_left = super::inv_z(bone_transform);
            bone_left.inverse() * rb_world_matrix
        } else {
            rb_world_matrix
        };
        let body_offset_matrix_inverse = body_offset_matrix.inverse();

        Self {
            name: pmx_rb.local_name.clone(),
            bone_index: pmx_rb.bone_index,
            physics_mode,
            group: pmx_rb.group,
            group_mask: pmx_rb.un_collision_group_flag,
            body_offset_matrix,
            body_offset_matrix_inverse,
            initial_transform: rb_world_matrix,
            bullet_body: None,
            bullet_shape: None,
            mass: pmx_rb.mass,
        }
    }

    pub fn create_shape(pmx_rb: &PmxRigidBody) -> Option<BulletShape> {
        match pmx_rb.shape {
            RigidBodyShape::Sphere => BulletShape::sphere(pmx_rb.size[0]),
            RigidBodyShape::Box => {
                BulletShape::r#box(pmx_rb.size[0], pmx_rb.size[1], pmx_rb.size[2])
            }
            RigidBodyShape::Capsule => BulletShape::capsule(pmx_rb.size[0], pmx_rb.size[1]),
        }
    }

    pub fn create_rigid_body(
        &self,
        pmx_rb: &PmxRigidBody,
        shape: &BulletShape,
    ) -> Option<BulletRigidBody> {
        let is_kinematic = self.physics_mode == PhysicsMode::FollowBone;

        let is_zero_volume = match pmx_rb.shape {
            RigidBodyShape::Sphere => pmx_rb.size[0] <= 0.0,
            RigidBodyShape::Box => {
                pmx_rb.size[0] <= 0.0 || pmx_rb.size[1] <= 0.0 || pmx_rb.size[2] <= 0.0
            }
            RigidBodyShape::Capsule => pmx_rb.size[0] <= 0.0 || pmx_rb.size[1] <= 0.0,
        };

        let info = RigidBodyInfo {
            mass: pmx_rb.mass,
            linear_damping: pmx_rb.move_attenuation,
            angular_damping: pmx_rb.rotation_attenuation,
            friction: pmx_rb.friction,
            restitution: pmx_rb.repulsion,
            additional_damping: true,
            is_kinematic,
            disable_deactivation: true,
            no_contact_response: is_zero_volume,
            initial_transform: self.initial_transform,
        };

        BulletRigidBody::new(&info, shape)
    }

    /// Reconstruct the body as `bone * offset`.
    pub fn compute_body_matrix(&self, bone_world_matrix: Mat4) -> Mat4 {
        bone_world_matrix * self.body_offset_matrix
    }

    /// Recover the bone as `body * inverse(offset)`.
    pub fn compute_bone_matrix(&self, rb_matrix: Mat4) -> Mat4 {
        rb_matrix * self.body_offset_matrix_inverse
    }

    pub fn compute_bone_matrix_rotation_only(&self, rb_matrix: Mat4, bone_position: Vec3) -> Mat4 {
        let mut result = rb_matrix * self.body_offset_matrix_inverse;
        result.w_axis.x = bone_position.x;
        result.w_axis.y = bone_position.y;
        result.w_axis.z = bone_position.z;
        result
    }
}
