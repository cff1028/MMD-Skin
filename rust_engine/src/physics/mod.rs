use glam::{Mat4, Vec3};

pub mod bullet_ffi;
pub mod config;
mod mmd_joint;
mod mmd_physics;
mod mmd_rigid_body;

/// Convert between the right-handed skeleton and left-handed Bullet space using Saba's `Z * M * Z`
/// convention, where `Z = diag(1, 1, -1, 1)`.
#[inline]
pub(crate) fn inv_z(m: Mat4) -> Mat4 {
    let z = Mat4::from_scale(Vec3::new(1.0, 1.0, -1.0));
    z * m * z
}

pub use bullet_ffi::{get_alloc_stats, BulletAllocStats};
pub use config::{get_config, reset_config, set_config, PhysicsConfig};
pub use mmd_joint::MmdJointData;
pub use mmd_physics::MMDPhysics;
pub use mmd_rigid_body::{MmdRigidBodyData, PhysicsMode};
