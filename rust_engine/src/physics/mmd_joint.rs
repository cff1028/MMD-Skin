//! Bullet spring joints adapted from babylon-mmd.

use glam::{Mat4, Quat, Vec3};

use mmd::pmx::joint::Joint as PmxJoint;

use super::bullet_ffi::{BulletConstraint, BulletRigidBody, BT_CONSTRAINT_STOP_ERP};

pub struct MmdJointData {
    pub name: String,
    pub rigid_body_a_index: i32,
    pub rigid_body_b_index: i32,
    pub constraint: Option<BulletConstraint>,
}

impl MmdJointData {
    /// Interpret PMX joint angles as intrinsic XYZ rotations, matching Saba's `setEulerZYX` convention.
    pub fn from_pmx(
        pmx_joint: &PmxJoint,
        rb_a: &BulletRigidBody,
        rb_b: &BulletRigidBody,
        rb_a_initial_transform: Mat4,
        rb_b_initial_transform: Mat4,
    ) -> Self {
        let position = Vec3::new(
            pmx_joint.position[0],
            pmx_joint.position[1],
            pmx_joint.position[2],
        );

        let rotation = Quat::from_euler(
            glam::EulerRot::XYZ,
            pmx_joint.rotation[0],
            pmx_joint.rotation[1],
            pmx_joint.rotation[2],
        );

        let joint_transform = Mat4::from_rotation_translation(rotation, position);

        // Express the joint in each body's local frame using the inverse initial body transform.
        let frame_a = rb_a_initial_transform.inverse() * joint_transform;
        let frame_b = rb_b_initial_transform.inverse() * joint_transform;

        let constraint = BulletConstraint::new_6dof_spring(rb_a, rb_b, frame_a, frame_b, true);

        if let Some(ref c) = constraint {
            for axis in 0..6 {
                c.set_param(BT_CONSTRAINT_STOP_ERP, 0.475, axis);
            }

            c.set_linear_lower_limit(
                pmx_joint.position_min[0],
                pmx_joint.position_min[1],
                pmx_joint.position_min[2],
            );
            c.set_linear_upper_limit(
                pmx_joint.position_max[0],
                pmx_joint.position_max[1],
                pmx_joint.position_max[2],
            );
            c.set_angular_lower_limit(
                pmx_joint.rotation_min[0],
                pmx_joint.rotation_min[1],
                pmx_joint.rotation_min[2],
            );
            c.set_angular_upper_limit(
                pmx_joint.rotation_max[0],
                pmx_joint.rotation_max[1],
                pmx_joint.rotation_max[2],
            );

            for i in 0..3 {
                let stiffness = pmx_joint.position_spring[i];
                if stiffness.abs() > 1e-6 {
                    c.set_stiffness(i as i32, stiffness);
                    c.enable_spring(i as i32, true);
                } else {
                    c.enable_spring(i as i32, false);
                }
            }

            for i in 0..3 {
                let stiffness = pmx_joint.rotation_spring[i];
                c.set_stiffness(i as i32 + 3, stiffness);
                c.enable_spring(i as i32 + 3, true);
            }
        }

        Self {
            name: pmx_joint.local_name.clone(),
            rigid_body_a_index: pmx_joint.rigid_body_a_index,
            rigid_body_b_index: pmx_joint.rigid_body_b_index,
            constraint,
        }
    }
}
