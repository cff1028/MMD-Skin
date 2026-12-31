//! Subframe sampling for mdanceio-style motion tracks.

use glam::{Mat3, Mat4, Quat, Vec3};
use std::collections::BTreeMap;

use super::bezier_curve::BezierCurveFactory;
use super::interpolation::{
    coefficient, lerp_element_wise, lerp_f32, BoneKeyframeInterpolation, KeyframeInterpolationPoint,
};
use super::keyframe::{BoneKeyframe, IkKeyframe, MorphKeyframe};

#[derive(Debug, Clone, Copy)]
pub struct BoneFrameTransform {
    pub translation: Vec3,
    pub orientation: Quat,
    pub interpolation: BoneKeyframeInterpolation,
    /// Local transform weight during a transition between physics and animation.
    pub local_transform_mix: Option<f32>,
    pub enable_physics: bool,
    pub disable_physics: bool,
}

impl Default for BoneFrameTransform {
    fn default() -> Self {
        Self {
            translation: Vec3::ZERO,
            orientation: Quat::IDENTITY,
            interpolation: BoneKeyframeInterpolation::default(),
            local_transform_mix: None,
            enable_physics: false,
            disable_physics: false,
        }
    }
}

impl BoneFrameTransform {
    pub fn mixed_translation(&self, local_user_translation: Vec3) -> Vec3 {
        if let Some(coef) = self.local_transform_mix {
            local_user_translation.lerp(self.translation, coef)
        } else {
            self.translation
        }
    }

    pub fn mixed_orientation(&self, local_user_orientation: Quat) -> Quat {
        if let Some(coef) = self.local_transform_mix {
            local_user_orientation.slerp(self.orientation, coef)
        } else {
            self.orientation
        }
    }
}

pub trait MotionTrack {
    type Frame;

    fn find(&self, frame_index: u32) -> Option<Self::Frame>;

    fn search_closest(&self, frame_index: u32) -> (Option<u32>, Option<u32>);

    fn seek(&self, frame_index: u32, bezier_factory: &dyn BezierCurveFactory) -> Self::Frame;

    fn seek_precisely(
        &self,
        frame_index: u32,
        amount: f32,
        bezier_factory: &dyn BezierCurveFactory,
    ) -> Self::Frame;

    fn len(&self) -> usize;

    fn is_empty(&self) -> bool {
        self.len() == 0
    }

    fn max_frame_index(&self) -> u32;
}

#[derive(Debug, Clone)]
pub struct BoneMotionTrack {
    pub keyframes: BTreeMap<u32, BoneKeyframe>,
}

impl BoneMotionTrack {
    pub fn new() -> Self {
        Self {
            keyframes: BTreeMap::new(),
        }
    }

    pub fn insert_keyframe(&mut self, keyframe: BoneKeyframe) -> Option<BoneKeyframe> {
        self.keyframes.insert(keyframe.frame_index, keyframe)
    }

    pub fn remove_keyframe(&mut self, frame_index: u32) -> Option<BoneKeyframe> {
        self.keyframes.remove(&frame_index)
    }

    fn search_closest_keyframes(
        &self,
        frame_index: u32,
    ) -> (Option<&BoneKeyframe>, Option<&BoneKeyframe>) {
        let mut prev = None;
        let mut next = None;

        for (idx, kf) in &self.keyframes {
            if *idx <= frame_index {
                prev = Some(kf);
            } else {
                next = Some(kf);
                break;
            }
        }

        (prev, next)
    }
}

impl Default for BoneMotionTrack {
    fn default() -> Self {
        Self::new()
    }
}

impl MotionTrack for BoneMotionTrack {
    type Frame = BoneFrameTransform;

    fn find(&self, frame_index: u32) -> Option<Self::Frame> {
        self.keyframes
            .get(&frame_index)
            .map(|kf| BoneFrameTransform {
                translation: kf.translation,
                orientation: kf.orientation,
                interpolation: BoneKeyframeInterpolation::build(
                    &kf.interpolation_x,
                    &kf.interpolation_y,
                    &kf.interpolation_z,
                    &kf.interpolation_r,
                ),
                local_transform_mix: None,
                enable_physics: kf.is_physics_simulation_enabled,
                disable_physics: false,
            })
    }

    fn search_closest(&self, frame_index: u32) -> (Option<u32>, Option<u32>) {
        let mut prev = None;
        let mut next = None;

        for idx in self.keyframes.keys() {
            if *idx <= frame_index {
                prev = Some(*idx);
            } else {
                next = Some(*idx);
                break;
            }
        }

        (prev, next)
    }

    fn seek(&self, frame_index: u32, bezier_factory: &dyn BezierCurveFactory) -> Self::Frame {
        if let Some(frame) = self.find(frame_index) {
            return frame;
        }

        let (prev_kf, next_kf) = self.search_closest_keyframes(frame_index);

        match (prev_kf, next_kf) {
            (Some(prev), Some(next)) => {
                let interval = next.frame_index - prev.frame_index;
                let coef = coefficient(prev.frame_index, next.frame_index, frame_index);

                let prev_enabled = prev.is_physics_simulation_enabled;
                let next_enabled = next.is_physics_simulation_enabled;

                if prev_enabled && !next_enabled {
                    BoneFrameTransform {
                        translation: next.translation,
                        orientation: next.orientation,
                        interpolation: BoneKeyframeInterpolation::build(
                            &next.interpolation_x,
                            &next.interpolation_y,
                            &next.interpolation_z,
                            &next.interpolation_r,
                        ),
                        local_transform_mix: Some(coef),
                        enable_physics: false,
                        disable_physics: true,
                    }
                } else {
                    let translation_interpolation = [
                        KeyframeInterpolationPoint::new(&next.interpolation_x),
                        KeyframeInterpolationPoint::new(&next.interpolation_y),
                        KeyframeInterpolationPoint::new(&next.interpolation_z),
                    ];

                    let amounts = Vec3::new(
                        translation_interpolation[0].curve_value(interval, coef, bezier_factory),
                        translation_interpolation[1].curve_value(interval, coef, bezier_factory),
                        translation_interpolation[2].curve_value(interval, coef, bezier_factory),
                    );

                    let translation =
                        lerp_element_wise(prev.translation, next.translation, amounts);

                    let orientation_interpolation =
                        KeyframeInterpolationPoint::new(&next.interpolation_r);
                    let amount =
                        orientation_interpolation.curve_value(interval, coef, bezier_factory);
                    let orientation = prev.orientation.slerp(next.orientation, amount);

                    BoneFrameTransform {
                        translation,
                        orientation,
                        interpolation: BoneKeyframeInterpolation::build(
                            &next.interpolation_x,
                            &next.interpolation_y,
                            &next.interpolation_z,
                            &next.interpolation_r,
                        ),
                        local_transform_mix: None,
                        enable_physics: prev_enabled && next_enabled,
                        disable_physics: false,
                    }
                }
            }
            (Some(prev), None) => {
                BoneFrameTransform {
                    translation: prev.translation,
                    orientation: prev.orientation,
                    interpolation: BoneKeyframeInterpolation::build(
                        &prev.interpolation_x,
                        &prev.interpolation_y,
                        &prev.interpolation_z,
                        &prev.interpolation_r,
                    ),
                    local_transform_mix: None,
                    enable_physics: prev.is_physics_simulation_enabled,
                    disable_physics: false,
                }
            }
            (None, Some(next)) => {
                BoneFrameTransform {
                    translation: next.translation,
                    orientation: next.orientation,
                    interpolation: BoneKeyframeInterpolation::build(
                        &next.interpolation_x,
                        &next.interpolation_y,
                        &next.interpolation_z,
                        &next.interpolation_r,
                    ),
                    local_transform_mix: None,
                    enable_physics: next.is_physics_simulation_enabled,
                    disable_physics: false,
                }
            }
            (None, None) => {
                BoneFrameTransform::default()
            }
        }
    }

    fn seek_precisely(
        &self,
        frame_index: u32,
        amount: f32,
        bezier_factory: &dyn BezierCurveFactory,
    ) -> Self::Frame {
        let f0 = self.seek(frame_index, bezier_factory);

        if amount > 0.0 {
            let f1 = self.seek(frame_index.saturating_add(1), bezier_factory);

            let local_transform_mix = match (f0.local_transform_mix, f1.local_transform_mix) {
                (Some(a0), Some(a1)) => Some(lerp_f32(a0, a1, amount)),
                (None, Some(a1)) => Some(amount * a1),
                (Some(a0), None) => Some((1.0 - amount) * a0),
                _ => None,
            };

            BoneFrameTransform {
                translation: f0.translation.lerp(f1.translation, amount),
                orientation: f0.orientation.slerp(f1.orientation, amount),
                interpolation: f0.interpolation.lerp(f1.interpolation, amount),
                local_transform_mix,
                enable_physics: f0.enable_physics && f1.enable_physics,
                disable_physics: f0.disable_physics || f1.disable_physics,
            }
        } else {
            f0
        }
    }

    fn len(&self) -> usize {
        self.keyframes.len()
    }

    fn max_frame_index(&self) -> u32 {
        self.keyframes.keys().last().copied().unwrap_or(0)
    }
}

#[derive(Debug, Clone)]
pub struct MorphMotionTrack {
    pub keyframes: BTreeMap<u32, MorphKeyframe>,
}

impl MorphMotionTrack {
    pub fn new() -> Self {
        Self {
            keyframes: BTreeMap::new(),
        }
    }

    pub fn insert_keyframe(&mut self, keyframe: MorphKeyframe) -> Option<MorphKeyframe> {
        self.keyframes.insert(keyframe.frame_index, keyframe)
    }

    pub fn remove_keyframe(&mut self, frame_index: u32) -> Option<MorphKeyframe> {
        self.keyframes.remove(&frame_index)
    }

    fn search_closest_keyframes(
        &self,
        frame_index: u32,
    ) -> (Option<&MorphKeyframe>, Option<&MorphKeyframe>) {
        let mut prev = None;
        let mut next = None;

        for (idx, kf) in &self.keyframes {
            if *idx <= frame_index {
                prev = Some(kf);
            } else {
                next = Some(kf);
                break;
            }
        }

        (prev, next)
    }
}

impl Default for MorphMotionTrack {
    fn default() -> Self {
        Self::new()
    }
}

impl MotionTrack for MorphMotionTrack {
    type Frame = f32;

    fn find(&self, frame_index: u32) -> Option<Self::Frame> {
        self.keyframes.get(&frame_index).map(|kf| kf.weight)
    }

    fn search_closest(&self, frame_index: u32) -> (Option<u32>, Option<u32>) {
        let mut prev = None;
        let mut next = None;

        for idx in self.keyframes.keys() {
            if *idx <= frame_index {
                prev = Some(*idx);
            } else {
                next = Some(*idx);
                break;
            }
        }

        (prev, next)
    }

    fn seek(&self, frame_index: u32, _bezier_factory: &dyn BezierCurveFactory) -> Self::Frame {
        if let Some(weight) = self.find(frame_index) {
            return weight;
        }

        let (prev_kf, next_kf) = self.search_closest_keyframes(frame_index);

        match (prev_kf, next_kf) {
            (Some(prev), Some(next)) => {
                let coef = coefficient(prev.frame_index, next.frame_index, frame_index);
                lerp_f32(prev.weight, next.weight, coef)
            }
            (Some(prev), None) => prev.weight,
            (None, Some(next)) => next.weight,
            (None, None) => 0.0,
        }
    }

    fn seek_precisely(
        &self,
        frame_index: u32,
        amount: f32,
        bezier_factory: &dyn BezierCurveFactory,
    ) -> Self::Frame {
        let w0 = self.seek(frame_index, bezier_factory);

        if amount > 0.0 {
            let w1 = self.seek(frame_index.saturating_add(1), bezier_factory);
            lerp_f32(w0, w1, amount)
        } else {
            w0
        }
    }

    fn len(&self) -> usize {
        self.keyframes.len()
    }

    fn max_frame_index(&self) -> u32 {
        self.keyframes.keys().last().copied().unwrap_or(0)
    }
}

#[derive(Debug, Clone)]
pub struct IkMotionTrack {
    pub keyframes: BTreeMap<u32, IkKeyframe>,
}

impl IkMotionTrack {
    pub fn new() -> Self {
        Self {
            keyframes: BTreeMap::new(),
        }
    }

    pub fn insert_keyframe(&mut self, keyframe: IkKeyframe) -> Option<IkKeyframe> {
        self.keyframes.insert(keyframe.frame_index, keyframe)
    }

    pub fn is_enabled_at(&self, frame_index: u32) -> bool {
        let mut enabled = true;
        for (idx, kf) in &self.keyframes {
            if *idx <= frame_index {
                enabled = kf.enabled;
            } else {
                break;
            }
        }
        enabled
    }

    pub fn max_frame_index(&self) -> u32 {
        self.keyframes.keys().last().copied().unwrap_or(0)
    }
}

impl Default for IkMotionTrack {
    fn default() -> Self {
        Self::new()
    }
}

#[derive(Debug, Clone, Copy)]
pub struct CameraFrameTransform {
    pub position: Vec3,
    /// Pitch, yaw and roll in radians.
    pub rotation: Vec3,
    pub fov: f32,
    pub is_perspective: bool,
}

impl Default for CameraFrameTransform {
    fn default() -> Self {
        Self {
            position: Vec3::ZERO,
            rotation: Vec3::ZERO,
            fov: 30.0,
            is_perspective: true,
        }
    }
}

/// Interpolate the original camera parameters before deriving angles to avoid jumps at the atan2 wrap.
#[derive(Debug, Clone, Copy)]
struct CameraRawFrame {
    look_at: Vec3,
    angle: Vec3,
    distance: f32,
    fov: f32,
    is_perspective: bool,
}

impl Default for CameraRawFrame {
    fn default() -> Self {
        Self {
            look_at: Vec3::ZERO,
            angle: Vec3::ZERO,
            distance: 0.0,
            fov: 30.0,
            is_perspective: true,
        }
    }
}

use super::keyframe::CameraKeyframe;

#[derive(Debug, Clone)]
pub struct CameraMotionTrack {
    pub keyframes: BTreeMap<u32, CameraKeyframe>,
}

impl CameraMotionTrack {
    pub fn new() -> Self {
        Self {
            keyframes: BTreeMap::new(),
        }
    }

    pub fn insert_keyframe(&mut self, keyframe: CameraKeyframe) -> Option<CameraKeyframe> {
        self.keyframes.insert(keyframe.frame_index, keyframe)
    }

    pub fn is_empty(&self) -> bool {
        self.keyframes.is_empty()
    }

    pub fn len(&self) -> usize {
        self.keyframes.len()
    }

    pub fn max_frame_index(&self) -> u32 {
        self.keyframes.keys().last().copied().unwrap_or(0)
    }

    fn search_closest_keyframes(
        &self,
        frame_index: u32,
    ) -> (Option<&CameraKeyframe>, Option<&CameraKeyframe>) {
        let mut prev = None;
        let mut next = None;

        for (idx, kf) in &self.keyframes {
            if *idx <= frame_index {
                prev = Some(kf);
            } else {
                next = Some(kf);
                break;
            }
        }

        (prev, next)
    }

    fn compute_camera_transform(
        look_at: Vec3,
        angle: Vec3,
        distance: f32,
        fov: f32,
        is_perspective: bool,
    ) -> CameraFrameTransform {
        // Match mdanceio's Z-X-Y camera order and negative distance convention.
        let qx = Quat::from_rotation_x(angle.x);
        let qy = Quat::from_rotation_y(angle.y);
        let qz = Quat::from_rotation_z(angle.z);
        let view_orientation = qz * qx * qy;

        let rot_mat = Mat4::from_quat(view_orientation);
        let trans_mat = Mat4::from_translation(-look_at);
        let mut view_matrix = rot_mat * trans_mat;

        view_matrix.w_axis.z += -distance;

        let inv = view_matrix.inverse();
        let position_mmd = Vec3::new(inv.w_axis.x, inv.w_axis.y, inv.w_axis.z);

        // Reverse Z when converting from MMD to Minecraft coordinates.
        let position_mc = Vec3::new(position_mmd.x, position_mmd.y, -position_mmd.z);
        let look_at_mc = Vec3::new(look_at.x, look_at.y, -look_at.z);

        let dir = (look_at_mc - position_mc).normalize_or_zero();
        let mc_pitch = (-dir.y).asin();
        let mc_yaw = (-dir.x).atan2(dir.z);

        // Measure roll about the viewing direction against an upright reference.
        let cam_world = view_orientation.inverse();
        let r = Mat3::from_quat(cam_world);
        let actual_up = Vec3::new(r.y_axis.x, r.y_axis.y, -r.y_axis.z);
        let world_up = Vec3::Y;
        let right = dir.cross(world_up).normalize_or_zero();
        let no_roll_up = if right.length_squared() > 1e-6 {
            right.cross(dir).normalize()
        } else {
            // A vertical view has no unique horizontal reference for roll.
            Vec3::Y
        };
        let mc_roll = no_roll_up.cross(actual_up).dot(dir).atan2(no_roll_up.dot(actual_up));

        CameraFrameTransform {
            position: position_mc,
            rotation: Vec3::new(mc_pitch, mc_yaw, mc_roll),
            fov,
            is_perspective,
        }
    }

    fn seek_raw(
        &self,
        frame_index: u32,
        bezier_factory: &dyn BezierCurveFactory,
    ) -> CameraRawFrame {
        if self.keyframes.is_empty() {
            return CameraRawFrame::default();
        }

        if let Some(kf) = self.keyframes.get(&frame_index) {
            return CameraRawFrame {
                look_at: kf.look_at,
                angle: kf.angle,
                distance: kf.distance,
                fov: kf.fov,
                is_perspective: kf.is_perspective,
            };
        }

        let (prev_kf, next_kf) = self.search_closest_keyframes(frame_index);

        match (prev_kf, next_kf) {
            (Some(prev), Some(next)) => {
                let interval = next.frame_index - prev.frame_index;
                let coef = coefficient(prev.frame_index, next.frame_index, frame_index);
                Self::interpolate_keyframes_raw(prev, next, interval, coef, bezier_factory)
            }
            (Some(kf), None) | (None, Some(kf)) => CameraRawFrame {
                look_at: kf.look_at,
                angle: kf.angle,
                distance: kf.distance,
                fov: kf.fov,
                is_perspective: kf.is_perspective,
            },
            (None, None) => CameraRawFrame::default(),
        }
    }

    pub fn seek(
        &self,
        frame_index: u32,
        bezier_factory: &dyn BezierCurveFactory,
    ) -> CameraFrameTransform {
        let raw = self.seek_raw(frame_index, bezier_factory);
        Self::compute_camera_transform(
            raw.look_at,
            raw.angle,
            raw.distance,
            raw.fov,
            raw.is_perspective,
        )
    }

    pub fn seek_precisely(
        &self,
        frame_index: u32,
        amount: f32,
        bezier_factory: &dyn BezierCurveFactory,
    ) -> CameraFrameTransform {
        let f0 = self.seek_raw(frame_index, bezier_factory);

        if amount > 0.0 {
            let f1 = self.seek_raw(frame_index.saturating_add(1), bezier_factory);

            let raw = CameraRawFrame {
                look_at: f0.look_at.lerp(f1.look_at, amount),
                angle: Vec3::new(
                    lerp_f32(f0.angle.x, f1.angle.x, amount),
                    lerp_f32(f0.angle.y, f1.angle.y, amount),
                    lerp_f32(f0.angle.z, f1.angle.z, amount),
                ),
                distance: lerp_f32(f0.distance, f1.distance, amount),
                fov: lerp_f32(f0.fov, f1.fov, amount),
                is_perspective: f0.is_perspective,
            };
            Self::compute_camera_transform(
                raw.look_at,
                raw.angle,
                raw.distance,
                raw.fov,
                raw.is_perspective,
            )
        } else {
            Self::compute_camera_transform(
                f0.look_at,
                f0.angle,
                f0.distance,
                f0.fov,
                f0.is_perspective,
            )
        }
    }

    fn interpolate_keyframes_raw(
        prev: &CameraKeyframe,
        next: &CameraKeyframe,
        interval: u32,
        coef: f32,
        bezier_factory: &dyn BezierCurveFactory,
    ) -> CameraRawFrame {
        let interp = &next.interpolation;

        let ip_x = KeyframeInterpolationPoint::new(&interp.lookat_x);
        let ip_y = KeyframeInterpolationPoint::new(&interp.lookat_y);
        let ip_z = KeyframeInterpolationPoint::new(&interp.lookat_z);
        let ip_angle = KeyframeInterpolationPoint::new(&interp.angle);
        let ip_distance = KeyframeInterpolationPoint::new(&interp.distance);
        let ip_fov = KeyframeInterpolationPoint::new(&interp.fov);

        let ax = ip_x.curve_value(interval, coef, bezier_factory);
        let ay = ip_y.curve_value(interval, coef, bezier_factory);
        let az = ip_z.curve_value(interval, coef, bezier_factory);
        let a_angle = ip_angle.curve_value(interval, coef, bezier_factory);
        let a_distance = ip_distance.curve_value(interval, coef, bezier_factory);
        let a_fov = ip_fov.curve_value(interval, coef, bezier_factory);

        let look_at = Vec3::new(
            lerp_f32(prev.look_at.x, next.look_at.x, ax),
            lerp_f32(prev.look_at.y, next.look_at.y, ay),
            lerp_f32(prev.look_at.z, next.look_at.z, az),
        );

        let angle = Vec3::new(
            lerp_f32(prev.angle.x, next.angle.x, a_angle),
            lerp_f32(prev.angle.y, next.angle.y, a_angle),
            lerp_f32(prev.angle.z, next.angle.z, a_angle),
        );

        let distance = lerp_f32(prev.distance, next.distance, a_distance);
        let fov = lerp_f32(prev.fov, next.fov, a_fov);

        CameraRawFrame {
            look_at,
            angle,
            distance,
            fov,
            is_perspective: prev.is_perspective,
        }
    }
}

impl Default for CameraMotionTrack {
    fn default() -> Self {
        Self::new()
    }
}
