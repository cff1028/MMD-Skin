//! Keyframe types based on mdanceio's motion format.

use glam::{Quat, Vec3};

#[derive(Debug, Clone)]
pub struct BoneKeyframe {
    pub frame_index: u32,
    pub translation: Vec3,
    pub orientation: Quat,
    /// Each curve stores two control points in `[x1, y1, x2, y2]` order.
    pub interpolation_x: [u8; 4],
    pub interpolation_y: [u8; 4],
    pub interpolation_z: [u8; 4],
    pub interpolation_r: [u8; 4],
    pub is_physics_simulation_enabled: bool,
}

impl Default for BoneKeyframe {
    fn default() -> Self {
        Self {
            frame_index: 0,
            translation: Vec3::ZERO,
            orientation: Quat::IDENTITY,
            interpolation_x: [20, 20, 107, 107],
            interpolation_y: [20, 20, 107, 107],
            interpolation_z: [20, 20, 107, 107],
            interpolation_r: [20, 20, 107, 107],
            is_physics_simulation_enabled: true,
        }
    }
}

impl BoneKeyframe {
    pub const DEFAULT_BEZIER_CONTROL_POINT: [u8; 4] = [20, 20, 107, 107];

    pub fn new(frame_index: u32) -> Self {
        Self {
            frame_index,
            ..Default::default()
        }
    }

    pub fn with_transform(frame_index: u32, translation: Vec3, orientation: Quat) -> Self {
        Self {
            frame_index,
            translation,
            orientation,
            ..Default::default()
        }
    }
}

#[derive(Debug, Clone)]
pub struct MorphKeyframe {
    pub frame_index: u32,
    pub weight: f32,
}

impl Default for MorphKeyframe {
    fn default() -> Self {
        Self {
            frame_index: 0,
            weight: 0.0,
        }
    }
}

impl MorphKeyframe {
    pub fn new(frame_index: u32, weight: f32) -> Self {
        Self {
            frame_index,
            weight,
        }
    }
}

#[derive(Debug, Clone)]
pub struct CameraKeyframe {
    pub frame_index: u32,
    pub look_at: Vec3,
    pub angle: Vec3,
    pub distance: f32,
    pub fov: f32,
    pub is_perspective: bool,
    pub interpolation: CameraInterpolation,
}

#[derive(Debug, Clone)]
pub struct CameraInterpolation {
    pub lookat_x: [u8; 4],
    pub lookat_y: [u8; 4],
    pub lookat_z: [u8; 4],
    pub angle: [u8; 4],
    pub fov: [u8; 4],
    pub distance: [u8; 4],
}

impl Default for CameraInterpolation {
    fn default() -> Self {
        Self {
            lookat_x: [20, 20, 107, 107],
            lookat_y: [20, 20, 107, 107],
            lookat_z: [20, 20, 107, 107],
            angle: [20, 20, 107, 107],
            fov: [20, 20, 107, 107],
            distance: [20, 20, 107, 107],
        }
    }
}

impl Default for CameraKeyframe {
    fn default() -> Self {
        Self {
            frame_index: 0,
            look_at: Vec3::ZERO,
            angle: Vec3::ZERO,
            distance: -45.0,
            fov: 30.0,
            is_perspective: true,
            interpolation: CameraInterpolation::default(),
        }
    }
}

#[derive(Debug, Clone)]
pub struct IkKeyframe {
    pub frame_index: u32,
    pub ik_name: String,
    pub enabled: bool,
}

impl IkKeyframe {
    pub fn new(frame_index: u32, ik_name: String, enabled: bool) -> Self {
        Self {
            frame_index,
            ik_name,
            enabled,
        }
    }
}
