mod bone_link;
mod bone_set;
mod ik_solver;

pub use bone_link::{AppendConfig, BoneFlags, BoneLink, IkConfig, IkLink};
pub use bone_set::BoneSet;
pub use ik_solver::IkSolver;

use glam::{Mat4, Quat, Vec3};

#[derive(Clone, Copy, Debug)]
pub struct BoneTransform {
    pub translation: Vec3,
    pub rotation: Quat,
    pub scale: Vec3,
}

impl Default for BoneTransform {
    fn default() -> Self {
        Self {
            translation: Vec3::ZERO,
            rotation: Quat::IDENTITY,
            scale: Vec3::ONE,
        }
    }
}

impl BoneTransform {
    #[inline]
    pub fn to_matrix(&self) -> Mat4 {
        Mat4::from_scale_rotation_translation(self.scale, self.rotation, self.translation)
    }

    #[inline]
    pub fn from_matrix(m: Mat4) -> Self {
        let (scale, rotation, translation) = m.to_scale_rotation_translation();
        Self {
            translation,
            rotation,
            scale,
        }
    }
}

pub type Bone = BoneLink;

pub type BoneManager = BoneSet;
