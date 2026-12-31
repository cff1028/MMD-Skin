//! VMD interpolation follows mdanceio's per-channel curve model.

use crate::animation::bezier_curve::{BezierCurveFactory, Curve};
use glam::Vec3;

#[inline]
pub fn coefficient(prev_frame_index: u32, next_frame_index: u32, frame_index: u32) -> f32 {
    if prev_frame_index >= next_frame_index {
        1.0
    } else {
        let interval = next_frame_index - prev_frame_index;
        let coef = frame_index.saturating_sub(prev_frame_index) as f32 / interval as f32;
        coef.clamp(0.0, 1.0)
    }
}

#[derive(Debug, Clone, Copy)]
pub struct KeyframeInterpolationPoint {
    pub control_point1: [u8; 2],
    pub control_point2: [u8; 2],
    pub is_linear: bool,
}

impl Default for KeyframeInterpolationPoint {
    fn default() -> Self {
        Self {
            control_point1: [20, 20],
            control_point2: [107, 107],
            is_linear: true,
        }
    }
}

impl From<[u8; 4]> for KeyframeInterpolationPoint {
    fn from(v: [u8; 4]) -> Self {
        Self::new(&v)
    }
}

impl KeyframeInterpolationPoint {
    pub fn zero() -> Self {
        Self::default()
    }

    #[inline]
    pub fn is_linear_interpolation(interpolation: &[u8; 4]) -> bool {
        interpolation[0] == interpolation[1] && interpolation[2] == interpolation[3]
    }

    /// VMD orders control point coordinates as `[x1, y1, x2, y2]`.
    pub fn new(interpolation: &[u8; 4]) -> Self {
        if Self::is_linear_interpolation(interpolation) {
            Self::default()
        } else {
            Self {
                control_point1: [interpolation[0], interpolation[1]],
                control_point2: [interpolation[2], interpolation[3]],
                is_linear: false,
            }
        }
    }

    pub fn bezier_control_point(&self) -> [u8; 4] {
        [
            self.control_point1[0],
            self.control_point1[1],
            self.control_point2[0],
            self.control_point2[1],
        ]
    }

    pub fn lerp(&self, other: Self, amount: f32) -> Self {
        let lerp_u8 = |a: u8, b: u8, t: f32| -> u8 {
            let result = a as f32 * (1.0 - t) + b as f32 * t;
            result.clamp(0.0, 255.0) as u8
        };

        Self {
            control_point1: [
                lerp_u8(self.control_point1[0], other.control_point1[0], amount),
                lerp_u8(self.control_point1[1], other.control_point1[1], amount),
            ],
            control_point2: [
                lerp_u8(self.control_point2[0], other.control_point2[0], amount),
                lerp_u8(self.control_point2[1], other.control_point2[1], amount),
            ],
            is_linear: self.is_linear,
        }
    }

    pub fn curve_value(
        &self,
        interval: u32,
        amount: f32,
        bezier_factory: &dyn BezierCurveFactory,
    ) -> f32 {
        if self.is_linear {
            amount
        } else {
            let curve =
                bezier_factory.get_or_new(self.control_point1, self.control_point2, interval);
            curve.value(amount)
        }
    }
}

/// Translation axes and rotation each use an independent curve.
#[derive(Debug, Clone, Copy)]
pub struct BoneKeyframeInterpolation {
    pub translation: [KeyframeInterpolationPoint; 3],
    pub orientation: KeyframeInterpolationPoint,
}

impl Default for BoneKeyframeInterpolation {
    fn default() -> Self {
        Self {
            translation: [
                KeyframeInterpolationPoint::default(),
                KeyframeInterpolationPoint::default(),
                KeyframeInterpolationPoint::default(),
            ],
            orientation: KeyframeInterpolationPoint::default(),
        }
    }
}

impl BoneKeyframeInterpolation {
    pub fn zero() -> Self {
        Self::default()
    }

    pub fn build(
        translation_x: &[u8; 4],
        translation_y: &[u8; 4],
        translation_z: &[u8; 4],
        orientation: &[u8; 4],
    ) -> Self {
        Self {
            translation: [
                KeyframeInterpolationPoint::new(translation_x),
                KeyframeInterpolationPoint::new(translation_y),
                KeyframeInterpolationPoint::new(translation_z),
            ],
            orientation: KeyframeInterpolationPoint::new(orientation),
        }
    }

    pub fn lerp(&self, other: Self, amount: f32) -> Self {
        Self {
            translation: [
                self.translation[0].lerp(other.translation[0], amount),
                self.translation[1].lerp(other.translation[1], amount),
                self.translation[2].lerp(other.translation[2], amount),
            ],
            orientation: self.orientation.lerp(other.orientation, amount),
        }
    }
}

#[inline]
pub fn lerp_element_wise(a: Vec3, b: Vec3, amounts: Vec3) -> Vec3 {
    Vec3::new(
        a.x + (b.x - a.x) * amounts.x,
        a.y + (b.y - a.y) * amounts.y,
        a.z + (b.z - a.z) * amounts.z,
    )
}

#[inline]
pub fn lerp_f32(a: f32, b: f32, t: f32) -> f32 {
    a + (b - a) * t
}
