//! Model-proportional VR movement, suspended foot targets and rotation-only leg IK.
//! Tracking still owns the head/hands. A render sample advances this state
//! once; stereo eyes and mirror passes can only reuse the resulting pose.

use std::collections::HashSet;

use glam::{Mat4, Quat, Vec3};

use crate::skeleton::BoneManager;

const FLIGHT_MAX_TILT_RADIANS: f32 = 1.50;
const DEFAULT_FLIGHT_TILT: f32 = 0.25;
pub(crate) const WATER_PADDLE_TILT: f32 = 20.0_f32.to_radians();
pub(crate) const SWIM_MAX_TILT: f32 = 80.0_f32.to_radians();
const SWIM_START_SPEED: f32 = 1.25;
const SWIM_FULL_SPEED: f32 = 3.0;

#[derive(Clone, Copy, Debug)]
struct MovementTracking {
    head_rotation: Quat,
    head_valid: bool,
    world_units_per_model_unit: f32,
}

impl Default for MovementTracking {
    fn default() -> Self {
        Self { head_rotation: Quat::IDENTITY, head_valid: false,
            world_units_per_model_unit: 1.0 / super::XR_TO_MODEL_SCALE }
    }
}

#[derive(Clone, Copy, Debug, PartialEq)]
struct MovementOptions {
    flight_enabled: bool,
    swim_enabled: bool,
    flight_max_tilt: f32,
}

impl Default for MovementOptions {
    fn default() -> Self {
        Self { flight_enabled: true, swim_enabled: true, flight_max_tilt: DEFAULT_FLIGHT_TILT }
    }
}

impl MovementOptions {
    fn allows(self, mode: VrMovementMode) -> bool {
        match mode {
            VrMovementMode::Flight | VrMovementMode::Glide => self.flight_enabled,
            VrMovementMode::Swim | VrMovementMode::Water => self.swim_enabled,
            _ => true,
        }
    }
}

/// Stable values shared with NativeFunc.SetVRMovement. Unknown modes fail closed.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
#[repr(i32)]
pub(crate) enum VrMovementMode {
    Disabled = 0,
    Ground = 1,
    Flight = 2,
    Airborne = 3,
    Swim = 4,
    Glide = 5,
    /// In water without Minecraft's actual swimming flag: tread or gently paddle.
    Water = 6,
}

impl VrMovementMode {
    pub fn from_id(value: i32) -> Self {
        match value {
            1 => Self::Ground,
            2 => Self::Flight,
            3 => Self::Airborne,
            4 => Self::Swim,
            5 => Self::Glide,
            6 => Self::Water,
            _ => Self::Disabled,
        }
    }
}

#[derive(Clone, Copy, Debug)]
pub(crate) struct VrLocomotionInput {
    pub sample_id: i64,
    /// Player-local model units/second, with +Z forward (same basis as Java tracking).
    pub velocity: Vec3,
    /// Right-handed angular velocity about model +Y, radians/second.
    pub turn_rate: f32,
    /// False for missing tracking, disabled animation, riding, sleep and pause.
    pub allowed: bool,
    pub mode: VrMovementMode,
    pub crouching: bool,
}

#[derive(Clone, Copy, Debug, Default)]
struct SuspendedPose {
    weight: f32,
    /// Rest-leg-relative offset in the posed torso basis, in model units.
    offset: Vec3,
    foot_pitch: f32,
}

#[derive(Debug)]
struct Leg {
    upper: Vec<usize>,
    lower: Vec<usize>,
    upper_length: f32,
    lower_length: f32,
    rest_foot: Vec3,
    rest_rotation: Quat,
    bend_forward: Vec3,
    parent: Option<usize>,
    rest_parent_inverse: Mat4,
}

#[derive(Debug)]
struct Stance {
    rest_hip_center: Vec3,
    rest_hip_direction: Vec3,
    rest_foot_center: Vec3,
    rest_outward_left: Vec3,
    minimum_half_width: f32,
}

#[derive(Clone, Copy)]
struct FootBoundary {
    center: Vec3,
    outward_left: Vec3,
    minimum_half_width: f32,
}

impl FootBoundary {
    fn constrain(self, target: Vec3, side: usize) -> Vec3 {
        let outward = self.outward_left * if side == 0 { 1.0 } else { -1.0 };
        let distance = (target - self.center).dot(outward);
        target + outward * (self.minimum_half_width - distance).max(0.0)
    }
}

impl Leg {
    fn resolve(bones: &BoneManager, left: bool) -> Option<Self> {
        let (upper_names, lower_names, foot_names, toe_names): (&[&str], &[&str], &[&str], &[&str]) =
            if left {
                (&["左足", "leftUpperLeg", "LeftUpLeg", "left_thigh", "thigh_l"],
                 &["左ひざ", "左膝", "leftLowerLeg", "LeftLeg", "left_calf", "calf_l"],
                 &["左足首", "leftFoot", "left_ankle", "foot_l"],
                 &["左つま先", "leftToes", "LeftToeBase", "toe_l"])
            } else {
                (&["右足", "rightUpperLeg", "RightUpLeg", "right_thigh", "thigh_r"],
                 &["右ひざ", "右膝", "rightLowerLeg", "RightLeg", "right_calf", "calf_r"],
                 &["右足首", "rightFoot", "right_ankle", "foot_r"],
                 &["右つま先", "rightToes", "RightToeBase", "toe_r"])
            };
        let thigh = find_bone(bones, upper_names)?;
        let knee = find_bone(bones, lower_names)?;
        let foot = find_bone(bones, foot_names)?;
        let upper = parent_chain(bones, thigh, knee)?;
        let lower = parent_chain(bones, knee, foot)?;
        let length = |chain: &[usize]| -> f32 {
            chain.windows(2).map(|pair| {
                (bones.get_bone(pair[1]).unwrap().initial_position
                    - bones.get_bone(pair[0]).unwrap().initial_position).length()
            }).sum()
        };
        let upper_length = length(&upper);
        let lower_length = length(&lower);
        if !upper_length.is_finite() || !lower_length.is_finite()
            || upper_length < 1e-5 || lower_length < 1e-5
        {
            return None;
        }
        let thigh_bone = bones.get_bone(thigh)?;
        let knee_position = bones.get_bone(knee)?.initial_position;
        let foot_bone = bones.get_bone(foot)?;
        let rest_foot = foot_bone.initial_position;
        let direction = (rest_foot - thigh_bone.initial_position).normalize_or_zero();
        let knee_offset = knee_position - thigh_bone.initial_position;
        let bend_hint = knee_offset - direction * knee_offset.dot(direction);
        let toe_forward = find_bone(bones, toe_names)
            .and_then(|i| bones.get_bone(i))
            .map(|b| horizontal(b.initial_position - rest_foot))
            .and_then(Vec3::try_normalize)
            .unwrap_or(Vec3::Z);
        let bend_forward = if bend_hint.length() > (upper_length + lower_length) * 0.015 {
            bend_hint.normalize()
        } else {
            toe_forward
        };
        let parent = thigh_bone.parent_id();
        Some(Self {
            upper,
            lower,
            upper_length,
            lower_length,
            rest_foot,
            // VRM canonical bones have world-aligned bind axes. Their skinning
            // inverse bind may also contain a mesh-specific binding correction;
            // that correction must never rotate or translate an IK target.
            rest_rotation: if foot_bone.vrm_bind_world_rotation.is_some() {
                Quat::IDENTITY
            } else {
                foot_bone.inverse_init.inverse().to_scale_rotation_translation().1
            },
            bend_forward,
            parent,
            rest_parent_inverse: parent
                .and_then(|i| bones.get_bone(i))
                .map(|b| if b.vrm_bind_world_rotation.is_some() {
                    Mat4::from_translation(-b.initial_position)
                } else {
                    b.inverse_init
                })
                .unwrap_or(Mat4::IDENTITY),
        })
    }

    fn length(&self) -> f32 { self.upper_length + self.lower_length }

    fn solve(&self, bones: &mut BoneManager, offset: Vec3, suspended: SuspendedPose, weight: f32,
        boundary: Option<FootBoundary>, side: usize) {
        let thigh = self.upper[0];
        let knee = self.lower[0];
        let foot = *self.lower.last().unwrap();
        let parent_delta = self.parent
            .map(|i| bones.get_global_transform(i) * self.rest_parent_inverse)
            .unwrap_or(Mat4::IDENTITY);
        let facing = horizontal(parent_delta.transform_vector3(Vec3::Z))
            .try_normalize().unwrap_or(Vec3::Z);
        let yaw = Quat::from_rotation_y(facing.x.atan2(facing.z));
        let mut neutral = parent_delta.transform_point3(self.rest_foot);
        // The head can lower the pelvis; the planted sole remains on the model's
        // rest floor. Horizontal room-scale movement still follows the body.
        neutral.y = self.rest_foot.y;
        let planted_target = boundary.map(|limit| limit.constrain(neutral + offset, side))
            .unwrap_or(neutral + offset);
        let hip_position = position(bones, thigh);
        let body_rotation = parent_delta.to_scale_rotation_translation().1.normalize();
        let rest_hip = bones.get_bone(thigh).unwrap().initial_position;
        // Air/water feet follow the hip, never the model's rest floor. Rotating
        // this vector with the torso keeps a swimming knee in its anatomical plane.
        let floating_target = hip_position
            + body_rotation * (self.rest_foot - rest_hip + suspended.offset);
        let target = planted_target.lerp(floating_target, suspended.weight);
        let to_target = target - hip_position;
        let direction = to_target.try_normalize().unwrap_or(Vec3::NEG_Y);
        let margin = self.upper_length.min(self.lower_length) * 0.002;
        let distance = to_target.length().clamp(
            (self.upper_length - self.lower_length).abs() + margin,
            self.length() - margin,
        );
        let forward = yaw.slerp(body_rotation, suspended.weight) * self.bend_forward;
        let hint = (forward - direction * forward.dot(direction))
            .try_normalize().unwrap_or_else(|| direction.any_orthonormal_vector());
        let cos_angle = ((self.upper_length * self.upper_length + distance * distance
            - self.lower_length * self.lower_length) / (2.0 * self.upper_length * distance))
            .clamp(-1.0, 1.0);
        let knee_target = hip_position + direction * (cos_angle * self.upper_length)
            + hint * (self.upper_length * (1.0 - cos_angle * cos_angle).max(0.0).sqrt());
        let ankle_target = hip_position + direction * distance;
        rotate_chain(bones, &self.upper, knee_target - hip_position, weight);
        rotate_chain(bones, &self.lower, ankle_target - position(bones, knee), weight);
        let old_rotation = bones.get_global_transform(foot).to_scale_rotation_translation().1;
        let foot_rotation = (yaw * self.rest_rotation).slerp(
            body_rotation * Quat::from_rotation_x(suspended.foot_pitch) * self.rest_rotation,
            suspended.weight,
        );
        set_world_rotation(bones, foot, old_rotation.slerp(foot_rotation, weight));
    }
}

#[derive(Debug, Default)]
pub(crate) struct VrLocomotion {
    options: MovementOptions,
    tracking: MovementTracking,
    input: Option<VrLocomotionInput>,
    last_sample: Option<i64>,
    cached_bone_count: Option<usize>,
    legs: [Option<Leg>; 2],
    stance: Option<Stance>,
    ik_names: Vec<String>,
    owned_bones: HashSet<usize>,
    phase: f32,
    velocity: Vec3,
    world_velocity: Vec3,
    turn_rate: f32,
    motion_weight: f32,
    pose_weight: f32,
    offsets: [Vec3; 2],
    mode_weights: [f32; 6],
    air_phase: f32,
    air_time: f64,
    air_cadence: f32,
    swim_streamline: f32,
    last_water_tilt: f32,
    water_neutral_tilt: f32,
    suspended: [SuspendedPose; 2],
    body_rotation: Quat,
    // Desktop views do not require the HMD's anti-inversion comfort envelope.
    desktop_water: bool,
}

impl VrLocomotion {
    pub(super) fn set_desktop_water(&mut self) { self.desktop_water = true; }
    pub fn set_tracking_scale(&mut self, model_units_per_world_unit: f32) {
        if model_units_per_world_unit.is_finite() && model_units_per_world_unit > 1e-6 {
            self.tracking.world_units_per_model_unit = 1.0 / model_units_per_world_unit;
        }
    }

    pub fn set_head_pose(&mut self, head: Option<super::VrTrackedPose>) {
        self.set_view_rotation(head.filter(|head| head.valid).map(|head| head.rotation));
    }

    /// A desktop look direction is an animation input, not an XR tracking frame.
    pub(super) fn set_view_rotation(&mut self, rotation: Option<Quat>) {
        self.tracking.head_valid = rotation.is_some_and(|rotation| rotation.is_finite()
            && rotation.length_squared() > 1e-6);
        if let Some(rotation) = rotation.filter(|_| self.tracking.head_valid) {
            self.tracking.head_rotation = rotation.normalize();
        }
    }

    pub(super) fn arm_motion(&self) -> (f32, f32, f32, Vec3, [f32; 6]) {
        (self.phase, self.air_phase, self.motion_weight, self.velocity, self.mode_weights)
    }

    pub fn set_options(&mut self, flight_enabled: bool, swim_enabled: bool, flight_max_tilt: f32) {
        let options = MovementOptions {
            flight_enabled,
            swim_enabled,
            flight_max_tilt: if flight_max_tilt.is_finite() { flight_max_tilt.clamp(0.0, 1.0) }
                else { DEFAULT_FLIGHT_TILT },
        };
        if options == self.options { return; }
        let previous = self.options;
        self.options = options;
        if let Some(input) = self.input {
            if !options.allows(input.mode) {
                // A GUI toggle must release this pose even between stereo passes.
                // Keep the raw sample so re-enabling can start without waiting for
                // a different frame ID; options survive resets and VR toggles.
                self.reset();
                self.input = Some(input);
            } else if !previous.allows(input.mode) {
                self.last_sample = None;
            } else if matches!(input.mode, VrMovementMode::Flight | VrMovementMode::Glide) {
                // Reducing the limit (especially to zero) is authoritative now,
                // rather than leaving a stale large tilt until the next sample.
                self.body_rotation = limit_rotation(self.body_rotation,
                    FLIGHT_MAX_TILT_RADIANS * options.flight_max_tilt);
            }
        }
    }

    pub fn set_input(&mut self, mut input: VrLocomotionInput) {
        if !input.velocity.is_finite() || !input.turn_rate.is_finite() {
            input.allowed = false;
            input.velocity = Vec3::ZERO;
            input.turn_rate = 0.0;
        }
        input.allowed &= input.mode != VrMovementMode::Disabled;
        if input.mode == VrMovementMode::Ground { input.velocity.y = 0.0; }
        input.turn_rate = input.turn_rate.clamp(-6.0, 6.0);
        if !matches!(input.mode, VrMovementMode::Swim | VrMovementMode::Water)
            || self.input.is_none_or(|previous| !matches!(previous.mode, VrMovementMode::Swim | VrMovementMode::Water)) {
            self.last_water_tilt = 0.0;
        }
        // Disable/reset is authoritative even when pause or tracking loss reuses
        // the last render ID. Never let the stereo deduplication retain a pose.
        if !input.allowed || !self.options.allows(input.mode) { self.reset(); }
        self.input = Some(input);
    }

    pub fn reset(&mut self) {
        self.input = None;
        self.last_sample = None;
        self.velocity = Vec3::ZERO;
        self.world_velocity = Vec3::ZERO;
        self.turn_rate = 0.0;
        self.phase = 0.0;
        self.pose_weight = 0.0;
        self.motion_weight = 0.0;
        self.offsets = [Vec3::ZERO; 2];
        self.mode_weights = [0.0; 6];
        self.air_phase = 0.0;
        self.air_time = 0.0;
        self.air_cadence = 0.0;
        self.swim_streamline = 0.0;
        self.last_water_tilt = 0.0;
        self.water_neutral_tilt = 0.0;
        self.suspended = [SuspendedPose::default(); 2];
        self.body_rotation = Quat::IDENTITY;
    }

    /// Called after animation evaluation but before any standard PMX IK pass.
    pub fn prepare(&mut self, bones: &mut BoneManager, elapsed: f32) {
        let Some(mut input) = self.input else { return; };
        input.allowed &= self.options.allows(input.mode);
        self.ensure_cache(bones);
        if self.last_sample != Some(input.sample_id) {
            self.last_sample = Some(input.sample_id);
            self.advance(input, elapsed);
        }
        if !self.active() { return; }
        for name in &self.ik_names {
            bones.set_ik_enabled_by_name(name, false);
        }
        for leg in self.legs.iter().flatten() {
            for &index in leg.upper.iter().chain(leg.lower.iter()) {
                if let Some(bone) = bones.get_bone_mut(index) {
                    bone.animation_translate = Vec3::ZERO;
                    bone.ik_rotate = Quat::IDENTITY;
                }
            }
        }
    }

    /// Applied after head/hand/body IK. Rotations alone preserve every segment.
    pub fn apply(&self, bones: &mut BoneManager) {
        if !self.active() { return; }
        let boundary = self.foot_boundary(bones);
        for (side, leg) in self.legs.iter().enumerate() {
            if let Some(leg) = leg {
                leg.solve(bones, self.offsets[side], self.suspended[side], self.pose_weight, boundary, side);
            }
        }
        // Some PMX meshes put the skin weights on duplicate leg and knee bones outside the IK chain.
        bones.update_transforms(false);
    }

    pub fn controls_bone(&self, index: usize) -> bool {
        self.active() && self.owned_bones.contains(&index)
    }

    /// Consumed by body IK before tracked head and hand solving.
    pub fn body_rotation(&self) -> Quat { self.body_rotation }

    pub fn accept_water_projection(&mut self, weight: f32, visible_tilt: f32, neutral_tilt: f32) {
        if weight.is_finite() && weight < 1.0 {
            self.body_rotation = Quat::IDENTITY.slerp(self.body_rotation, weight.clamp(0.0, 1.0)).normalize();
        }
        if self.input.is_some_and(|input| matches!(input.mode, VrMovementMode::Swim | VrMovementMode::Water)) {
            if neutral_tilt.is_finite() { self.water_neutral_tilt = neutral_tilt.max(0.0); }
            let recovering = self.last_water_tilt > 0.0
                || (self.input.is_some_and(|input| input.mode == VrMovementMode::Swim)
                    && self.swim_intensity() > 0.01 && visible_tilt > WATER_PADDLE_TILT + 0.01);
            // Do not open a recovery allowance from tiny projection tolerances
            // in fresh Water. Once authorized, keep the exact visible boundary
            // until it is actually inside 20 degrees, including duplicate eyes.
            self.last_water_tilt = if recovering && visible_tilt.is_finite() && visible_tilt > WATER_PADDLE_TILT {
                visible_tilt.min(SWIM_MAX_TILT)
            } else { 0.0 };
        }
    }

    /// Read again for every eye, even when locomotion time did not advance.
    /// Current tracking must constrain a cached pose after a quick head turn.
    pub fn water_pose_limit(&self) -> Option<f32> {
        let input = self.input?;
        if !self.options.swim_enabled || !input.allowed { return None; }
        let water = matches!(input.mode, VrMovementMode::Swim | VrMovementMode::Water);
        if !water && self.mode_weights[3] + self.mode_weights[5] <= 1e-4 { return None; }
        let target_limit = if input.mode == VrMovementMode::Water { WATER_PADDLE_TILT }
            else if input.mode == VrMovementMode::Swim {
                WATER_PADDLE_TILT + (SWIM_MAX_TILT - WATER_PADDLE_TILT) * self.swim_intensity()
            } else { SWIM_MAX_TILT };
        // Slowing down or clearing Minecraft's swimming flag changes the TARGET,
        // not the current pose in a single frame. Allow the already visible safe
        // tilt to retreat under normal angular damping. Fresh Water/slow Swim
        // has no such allowance. Current gaze safety still wins immediately.
        let pitch_limit = WATER_PADDLE_TILT + (SWIM_MAX_TILT - WATER_PADDLE_TILT) * self.water_pitch_comfort();
        let recovery_limit = self.last_water_tilt.max(WATER_PADDLE_TILT).min(pitch_limit);
        Some(target_limit.max(recovery_limit))
    }

    fn swim_intensity(&self) -> f32 {
        if !self.tracking.head_valid { return 0.0; }
        let world_velocity = self.world_velocity;
        let speed = world_velocity.length();
        let direction = world_velocity.try_normalize().unwrap_or(Vec3::ZERO);
        // Vivecraft/OpenXR forward is -Z; the model head's extra Y-pi is not
        // part of the tracking quaternion. Never infer gaze from body yaw.
        let gaze = self.tracking.head_rotation * Vec3::NEG_Z;
        let agreement = smooth_range(0.5, 25.0_f32.to_radians().cos(), direction.dot(gaze));
        // An 80-degree torso tilt cannot follow a steep downward gaze without
        // folding/inverting the avatar. Fade to upright paddling in that case.
        let pitch_comfort = self.water_pitch_comfort();
        smooth_range(SWIM_START_SPEED, SWIM_FULL_SPEED, speed) * agreement * pitch_comfort
    }

    fn water_pitch_comfort(&self) -> f32 {
        if !self.tracking.head_valid { return 0.0; }
        if self.desktop_water { return 1.0; }
        let gaze = self.tracking.head_rotation * Vec3::NEG_Z;
        smooth_range((-45.0_f32).to_radians().sin(), (-15.0_f32).to_radians().sin(), gaze.y)
    }

    fn active(&self) -> bool {
        self.pose_weight > 1e-4 && self.legs.iter().any(Option::is_some)
    }

    fn foot_boundary(&self, bones: &BoneManager) -> Option<FootBoundary> {
        let stance = self.stance.as_ref()?;
        let left = self.legs[0].as_ref()?;
        let right = self.legs[1].as_ref()?;
        let left_hip = position(bones, left.upper[0]);
        let right_hip = position(bones, right.upper[0]);
        let yaw = if let Some(direction) = horizontal(left_hip - right_hip).try_normalize() {
            Quat::from_rotation_y(direction.x.atan2(direction.z)
                - stance.rest_hip_direction.x.atan2(stance.rest_hip_direction.z))
        } else {
            let parent_delta = left.parent
                .map(|i| bones.get_global_transform(i) * left.rest_parent_inverse)
                .unwrap_or(Mat4::IDENTITY);
            let facing = horizontal(parent_delta.transform_vector3(Vec3::Z))
                .try_normalize().unwrap_or(Vec3::Z);
            Quat::from_rotation_y(facing.x.atan2(facing.z))
        };
        Some(FootBoundary {
            center: (left_hip + right_hip) * 0.5
                + yaw * (stance.rest_foot_center - stance.rest_hip_center),
            outward_left: yaw * stance.rest_outward_left,
            minimum_half_width: stance.minimum_half_width,
        })
    }

    fn ensure_cache(&mut self, bones: &BoneManager) {
        if self.cached_bone_count == Some(bones.bone_count()) { return; }
        self.cached_bone_count = Some(bones.bone_count());
        self.legs = [Leg::resolve(bones, true), Leg::resolve(bones, false)];
        self.stance = match (&self.legs[0], &self.legs[1]) {
            (Some(left), Some(right)) => {
                let across_feet = horizontal(left.rest_foot - right.rest_foot);
                across_feet.try_normalize().map(|outward| {
                    let left_hip = bones.get_bone(left.upper[0]).unwrap().initial_position;
                    let right_hip = bones.get_bone(right.upper[0]).unwrap().initial_position;
                    Stance {
                        rest_hip_center: (left_hip + right_hip) * 0.5,
                        rest_hip_direction: horizontal(left_hip - right_hip)
                            .try_normalize().unwrap_or(outward),
                        rest_foot_center: (left.rest_foot + right.rest_foot) * 0.5,
                        rest_outward_left: outward,
                        // Leave a small fraction of the original stance between the
                        // feet, independent of leg length. Outward travel is untouched.
                        minimum_half_width: across_feet.length() * 0.10,
                    }
                })
            }
            _ => None,
        };
        self.owned_bones.clear();
        for leg in self.legs.iter().flatten() {
            self.owned_bones.extend(leg.upper.iter().chain(leg.lower.iter()).copied());
        }
        self.ik_names = bones.links().filter(|bone| {
            bone.ik_config.as_ref().is_some_and(|ik| {
                self.owned_bones.contains(&(ik.target_bone as usize))
                    || ik.links.iter().any(|link| self.owned_bones.contains(&(link.bone_index as usize)))
            })
        }).map(|bone| bone.name.clone()).collect();
        // Include append copies (including multi-level copies) in animation ownership.
        // Hair/skirt children remain physics driven; only explicit append dependencies follow.
        loop {
            let mut changed = false;
            for (index, bone) in bones.links().enumerate() {
                if bone.append_config.as_ref().is_some_and(|a| self.owned_bones.contains(&(a.parent as usize))) {
                    changed |= self.owned_bones.insert(index);
                }
            }
            if !changed { break; }
        }
    }

    fn advance(&mut self, input: VrLocomotionInput, elapsed: f32) {
        let dt = if elapsed.is_finite() { elapsed.clamp(0.0, 0.05) } else { 0.0 };
        let count = self.legs.iter().flatten().count();
        if count == 0 { return; }
        let leg_length = self.legs.iter().flatten().map(Leg::length).sum::<f32>() / count as f32;
        let desired_velocity = if input.allowed && input.velocity.length() > leg_length * 0.025 {
            input.velocity.clamp_length_max(leg_length * if input.mode == VrMovementMode::Ground { 5.0 } else { 12.0 })
        } else { Vec3::ZERO };
        let desired_turn = if input.allowed && input.turn_rate.abs() > 0.06 { input.turn_rate } else { 0.0 };
        let smoothing = 1.0 - (-dt / 0.12).exp();
        self.velocity = self.velocity.lerp(desired_velocity, smoothing);
        let world_velocity = input.velocity * self.tracking.world_units_per_model_unit;
        let desired_world_velocity = if input.allowed && world_velocity.is_finite() {
            world_velocity.clamp_length_max(160.0)
        } else { Vec3::ZERO };
        // Physical swim thresholds must not inherit the leg-length amplitude
        // clamp above: a small avatar still swims at the same world speed.
        self.world_velocity = self.world_velocity.lerp(desired_world_velocity, smoothing);
        self.turn_rate += (desired_turn - self.turn_rate) * smoothing;
        let moving = input.mode == VrMovementMode::Ground
            && (desired_velocity.length_squared() > 0.0 || desired_turn != 0.0);
        let envelope = 1.0 - (-dt / if moving { 0.12 } else { 0.18 }).exp();
        self.motion_weight += (if moving { 1.0 } else { 0.0 } - self.motion_weight) * envelope;
        self.pose_weight += (if input.allowed { 1.0 } else { 0.0 } - self.pose_weight)
            * (1.0 - (-dt / 0.10).exp());
        let speed = horizontal(self.velocity).length();
        let activity = (speed / leg_length).max(self.turn_rate.abs() * 0.22);
        let cadence = (0.65 + activity * 0.65).clamp(0.65, 2.4);
        if moving {
            self.phase = (self.phase + cadence * dt).fract();
        } else if self.motion_weight < 0.001 {
            self.phase = 0.0;
            self.motion_weight = 0.0;
            if input.mode == VrMovementMode::Ground || !input.allowed {
                self.velocity = Vec3::ZERO;
                self.turn_rate = 0.0;
            }
        }
        let center = self.legs.iter().flatten().map(|l| l.rest_foot).sum::<Vec3>() / count as f32;
        for (side, leg) in self.legs.iter().enumerate() {
            let Some(leg) = leg else { continue; };
            let radius = horizontal(leg.rest_foot - center);
            let foot_velocity = horizontal(self.velocity) + Vec3::Y.cross(radius) * self.turn_rate;
            let crouch_scale = if input.crouching { 0.65 } else { 1.0 };
            let amplitude = (foot_velocity / (4.0 * cadence))
                .clamp_length_max(leg.length() * 0.36) * crouch_scale;
            let phase = (self.phase + side as f32 * 0.5).fract();
            let (sweep, lift) = if phase < 0.5 {
                let t = phase * 2.0;
                (2.0 * t * t * (3.0 - 2.0 * t) - 1.0,
                 (std::f32::consts::PI * t).sin().powi(2))
            } else {
                (1.0 - (phase - 0.5) * 4.0, 0.0)
            };
            let lift_height = leg.length() * (0.04 + activity * 0.025).min(0.13) * crouch_scale;
            self.offsets[side] = (amplitude * sweep + Vec3::Y * (lift * lift_height)) * self.motion_weight;
        }
        self.advance_suspended(input, dt, leg_length, center);
    }

    fn advance_suspended(&mut self, input: VrLocomotionInput, dt: f32, leg_length: f32, center: Vec3) {
        let blend = 1.0 - (-dt / 0.16).exp();
        for (index, weight) in self.mode_weights.iter_mut().enumerate() {
            let target = if input.allowed && input.mode as usize == index + 1 { 1.0 } else { 0.0 };
            *weight += (target - *weight) * blend;
        }
        if !self.options.flight_enabled { self.mode_weights[1] = 0.0; self.mode_weights[4] = 0.0; }
        if !self.options.swim_enabled { self.mode_weights[3] = 0.0; self.mode_weights[5] = 0.0; }
        let total = self.mode_weights.iter().sum::<f32>();
        let air = self.mode_weights[1..].iter().sum::<f32>();
        let free_weight = if total > 1e-6 { air / total } else { 0.0 };
        let v = self.velocity / leg_length;
        let travel = horizontal(v);
        let horizontal_speed = travel.length();
        let direction = travel.try_normalize().unwrap_or(Vec3::Z);
        let cruise = horizontal_speed / (horizontal_speed + 0.8);
        let world_velocity = self.world_velocity;
        let world_speed = world_velocity.length();
        let paddle_activity = smooth_range(0.15, SWIM_START_SPEED, world_speed);
        let streamline_target = if input.mode == VrMovementMode::Swim { self.swim_intensity() } else { 0.0 };
        self.swim_streamline += (streamline_target - self.swim_streamline) * blend;
        if streamline_target == 0.0 && self.swim_streamline < 0.001 { self.swim_streamline = 0.0; }
        let streamline = self.swim_streamline;
        let propulsion = paddle_activity * 0.25 + streamline * 0.75;
        let rising = (v.y / 2.0).clamp(0.0, 1.0);
        let falling = (-v.y / 3.0).clamp(0.0, 1.0);

        if air > 1e-5 {
            let swimming = (self.mode_weights[3] + self.mode_weights[5]) / air;
            let base_cadence = 0.65 + swimming * (0.20 + paddle_activity * 0.25 + streamline * 0.90);
            // Continuous low-frequency modulation changes the duration of each
            // stroke, deterministically. Midpoint integration keeps 60/90/120 Hz
            // cadence close without any random per-frame impulses.
            let midpoint = self.air_time + f64::from(dt) * 0.5;
            let modulation = 1.0 + 0.14 * (midpoint * 1.07).sin()
                + 0.08 * (midpoint * 1.93 + 0.8).sin();
            self.air_cadence = base_cadence * modulation as f32;
            self.air_phase = (self.air_phase + self.air_cadence * dt).fract();
            self.air_time += f64::from(dt);
        } else {
            self.air_phase = 0.0;
            self.air_time = 0.0;
            self.air_cadence = 0.0;
        }
        let time = self.air_time;
        let hover_bob = ((time * 1.3).sin() * 0.018 + (time * 0.47 + 0.7).sin() * 0.008) as f32;
        let recovery_bias = (time * 0.71).sin() as f32;
        let flight_tilt = (horizontal_speed / 2.2).atan() * 0.85 * (1.0 - 0.25 * rising);
        let fall_tilt = (horizontal_speed / 3.0).atan() * 0.35 + falling * 0.10 - rising * 0.06;
        let glide_tilt = (1.10 + (-v.y).atan() * 0.12 + cruise * 0.25).clamp(0.75, 1.50);
        let axis = Vec3::Y.cross(direction);
        let flight_weight = self.mode_weights[1] + self.mode_weights[4];
        let flight_angle = if flight_weight > 1e-6 {
            (self.mode_weights[1] * flight_tilt + self.mode_weights[4] * glide_tilt) / flight_weight
        } else { 0.0 };
        let bank = self.turn_rate.clamp(-2.0, 2.0) * cruise * 0.035;
        let flight_rotation = limit_rotation(
            Quat::from_axis_angle(axis, flight_angle) * Quat::from_rotation_z(-bank),
            FLIGHT_MAX_TILT_RADIANS,
        );
        // Scale the complete flight orientation, including bank. A zero limit
        // keeps the torso upright while all suspended leg motion remains active.
        let flight_rotation = Quat::IDENTITY.slerp(flight_rotation, self.options.flight_max_tilt);

        // Explicit game swimming, sufficient WORLD speed and gaze agreement are
        // all required for a prone pose. In-water motion alone only paddles.
        let gaze = self.tracking.head_rotation * Vec3::NEG_Z;
        let gaze_heading = water_view_heading(self.tracking.head_rotation);
        let motion_heading = horizontal(world_velocity).try_normalize().unwrap_or(gaze_heading);
        let yaw = signed_yaw(gaze_heading, motion_heading).clamp(-35.0_f32.to_radians(), 35.0_f32.to_radians());
        let swim_heading = Quat::from_rotation_y(yaw) * gaze_heading;
        let swim_axis = Vec3::Y.cross(swim_heading);
        let maximum_pitch = if self.desktop_water { 170.0_f32.to_radians() } else { SWIM_MAX_TILT };
        let swim_pitch = horizontal(world_velocity).length().atan2(world_velocity.y).clamp(0.0, maximum_pitch);
        let swimming_rotation = Quat::from_axis_angle(swim_axis, swim_pitch);
        let forward_motion = world_velocity.try_normalize().unwrap_or(Vec3::ZERO).dot(gaze).max(0.0);
        let paddle_tilt = (0.07 + 0.018 * recovery_bias + paddle_activity * forward_motion * 0.24)
            .min(WATER_PADDLE_TILT - 0.02);
        // The anatomical neutral chest/hip axis may already lean a few degrees.
        // Budget for it in the mild target too, so a soft exit can actually settle
        // inside the final 20-degree geometry envelope without a late hard snap.
        let treading_rotation = limit_rotation(
            Quat::from_axis_angle(swim_axis, paddle_tilt)
                * Quat::from_rotation_z((time * 1.13 + 0.4).sin() as f32 * 0.012),
            (WATER_PADDLE_TILT - self.water_neutral_tilt - 0.01).max(0.0),
        );
        let swim_rotation = treading_rotation.slerp(swimming_rotation, streamline);
        let target_rotation = (Quat::IDENTITY.slerp(flight_rotation, flight_weight)
            * Quat::IDENTITY.slerp(Quat::from_axis_angle(axis, fall_tilt), self.mode_weights[2])
            * Quat::IDENTITY.slerp(swim_rotation, self.mode_weights[3] + self.mode_weights[5])).normalize();
        // Direction is undefined at zero horizontal speed. A glide keeps a large
        // base tilt, so normalizing +/- tiny velocities can reverse its axis.
        // Damp the final orientation and bound angular speed as well as velocity.
        let angle = self.body_rotation.angle_between(target_rotation);
        let rotation_blend = (1.0 - (-dt / 0.10).exp()).min(if angle > 1e-5 { dt * 4.0 / angle } else { 1.0 });
        self.body_rotation = self.body_rotation.slerp(target_rotation, rotation_blend).normalize();
        // Flight targets (including bank) already obey the configured limit.
        // Do not clamp the blended output to a shrinking mode-weight budget:
        // leaving a head-first dive would otherwise snap the body upright faster
        // than the angular speed limit. Explicit slider reductions are immediate
        // in set_options; ordinary state changes retain the smooth transition.
        for (side, leg) in self.legs.iter().enumerate() {
            let Some(leg) = leg else { continue; };
            // One leg leads while the other recovers; unequal phase/amplitude
            // avoids the mechanical mirror-image motion of two sine waves.
            let phase_offset = if side == 0 { 0.0 } else { 0.46 + 0.025 * recovery_bias };
            let theta = std::f32::consts::TAU * (self.air_phase + phase_offset);
            let warped = theta + 0.23 * theta.sin();
            let cycle = warped.sin();
            let scull = warped.cos();
            let asymmetry = if side == 0 { 0.018 } else { -0.014 };
            let stroke_scale = if side == 0 { 0.92 } else { 1.08 };
            let outward = horizontal(leg.rest_foot - center).try_normalize().unwrap_or(Vec3::ZERO);
            // These are offsets from a straight rest leg, before the body tilt.
            // Opposite phases tread water at rest and become compact flutter kicks
            // with travel. Flight/fall have no ground-walking cadence.
            let flight = Vec3::new(0.0,
                0.11 + asymmetry + rising * 0.10 + falling * 0.05
                    + hover_bob * (1.0 - cruise * 0.7) + cycle * 0.022 * stroke_scale,
                -0.08 - cruise * 0.12 + scull * 0.025 * stroke_scale)
                - travel.clamp_length_max(1.0) * 0.045;
            let airborne = Vec3::new(0.0, 0.12 + rising * 0.22 + falling * 0.07,
                -0.06 - rising * 0.12 - falling * 0.08)
                + outward * (0.025 + falling * 0.05)
                - travel.clamp_length_max(1.0) * 0.055;
            let tread = Vec3::new(0.0,
                0.23 + asymmetry + (0.5 + 0.5 * cycle) * 0.12 * stroke_scale,
                -0.12 + (cycle + 0.18 * (2.0 * warped + 0.4).sin()) * 0.14 * stroke_scale)
                + outward * (0.065 + scull * 0.045 * stroke_scale);
            let flutter = Vec3::new(0.0, 0.075 + asymmetry * 0.4 + (0.5 + 0.5 * cycle) * 0.055,
                -0.10 + cycle * 0.115 * stroke_scale);
            let swim = tread.lerp(flutter, propulsion)
                - horizontal(world_velocity).clamp_length_max(1.0) * (0.025 * (1.0 - streamline));
            let glide = Vec3::new(0.0, 0.045 + asymmetry * 0.5 + cycle * 0.012,
                -0.035 + scull * 0.018 * cruise);
            let offset = flight * self.mode_weights[1] + airborne * self.mode_weights[2]
                + swim * (self.mode_weights[3] + self.mode_weights[5]) + glide * self.mode_weights[4];
            let foot_pitch = 0.35 * self.mode_weights[1] + 0.20 * self.mode_weights[2]
                + (0.45 + propulsion * 0.60 + scull * 0.10) * (self.mode_weights[3] + self.mode_weights[5])
                + 1.15 * self.mode_weights[4];
            self.suspended[side] = SuspendedPose {
                weight: free_weight,
                offset: if air > 1e-6 { offset * (leg.length() / air) } else { Vec3::ZERO },
                foot_pitch: if air > 1e-6 { foot_pitch / air } else { 0.0 },
            };
        }
    }
}

fn limit_rotation(rotation: Quat, max_angle: f32) -> Quat {
    if max_angle <= 0.0 { return Quat::IDENTITY; }
    let rotation = rotation.normalize();
    let angle = Quat::IDENTITY.angle_between(rotation);
    if angle > max_angle { Quat::IDENTITY.slerp(rotation, max_angle / angle).normalize() } else { rotation }
}

fn smooth_range(start: f32, end: f32, value: f32) -> f32 {
    let t = ((value - start) / (end - start)).clamp(0.0, 1.0);
    t * t * (3.0 - 2.0 * t)
}

pub(crate) fn water_view_heading(rotation: Quat) -> Vec3 {
    let gaze = rotation * Vec3::NEG_Z;
    horizontal(gaze).try_normalize().filter(|_| horizontal(gaze).length() > 0.1)
        .or_else(|| horizontal(Vec3::Y.cross(rotation * Vec3::X)).try_normalize())
        .unwrap_or(Vec3::NEG_Z)
}

fn signed_yaw(from: Vec3, to: Vec3) -> f32 { from.cross(to).y.atan2(from.dot(to)) }

fn horizontal(v: Vec3) -> Vec3 { Vec3::new(v.x, 0.0, v.z) }
fn position(bones: &BoneManager, index: usize) -> Vec3 { bones.get_global_transform(index).w_axis.truncate() }

pub(super) fn find_bone(bones: &BoneManager, names: &[&str]) -> Option<usize> {
    names.iter().find_map(|name| bones.find_bone_by_name(name)).or_else(|| {
        bones.links().enumerate().find_map(|(index, bone)| {
            // Mixamo namespaces and case differ, while the anatomical names agree.
            let unqualified = bone.name.rsplit(':').next().unwrap_or(&bone.name);
            names.iter().any(|name| unqualified.eq_ignore_ascii_case(name)).then_some(index)
        })
    })
}

pub(super) fn parent_chain(bones: &BoneManager, from: usize, to: usize) -> Option<Vec<usize>> {
    let mut chain = vec![to];
    let mut cursor = to;
    for _ in 0..bones.bone_count() {
        if cursor == from { chain.reverse(); return (chain.len() >= 2).then_some(chain); }
        cursor = bones.get_bone(cursor)?.parent_id()?;
        chain.push(cursor);
    }
    None
}

pub(super) fn rotate_chain(bones: &mut BoneManager, chain: &[usize], direction: Vec3, weight: f32) {
    let Some(desired) = direction.try_normalize() else { return; };
    for pair in chain.windows(2) {
        let current = position(bones, pair[1]) - position(bones, pair[0]);
        let Some(current) = current.try_normalize() else { continue; };
        let old_rotation = bones.get_global_transform(pair[0]).to_scale_rotation_translation().1;
        let new_rotation = Quat::from_rotation_arc(current, desired) * old_rotation;
        set_world_rotation(bones, pair[0], old_rotation.slerp(new_rotation, weight));
    }
}

pub(super) fn set_world_rotation(bones: &mut BoneManager, index: usize, rotation: Quat) {
    let Some(bone) = bones.get_bone(index) else { return; };
    let parent_rotation = bone.parent_id()
        .map(|i| bones.get_global_transform(i).to_scale_rotation_translation().1)
        .unwrap_or(Quat::IDENTITY);
    let mut local_rotation = parent_rotation.inverse() * rotation;
    if bone.enable_ik() { local_rotation = bone.ik_rotate.inverse() * local_rotation; }
    if bone.is_append_rotate() { local_rotation *= bone.append_rotate.inverse(); }
    let p = bone.parent_rest_rotation;
    let animation = p * local_rotation * bone.rest_rotation.inverse() * p.inverse();
    bones.set_bone_rotation(index, animation.normalize());
    bones.update_single_bone_global(index);
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::skeleton::{AppendConfig, BoneFlags, BoneLink, IkConfig, IkLink};

    fn movement_state() -> VrLocomotion {
        let mut state = VrLocomotion::default();
        state.set_tracking_scale(1.0);
        state.set_head_pose(Some(super::super::VrTrackedPose {
            position: Vec3::ZERO,
            rotation: Quat::from_rotation_y(std::f32::consts::PI),
            valid: true,
        }));
        state
    }

    fn add(bones: &mut BoneManager, name: &str, parent: i32, position: Vec3) -> usize {
        let mut bone = BoneLink::new(name.to_owned());
        bone.parent_index = parent;
        bone.initial_position = position;
        let index = bones.bone_count();
        bones.add_bone(bone);
        index
    }

    // Deliberately includes a nonzero-length helper inside each shin and a
    // separately weighted PMX D chain, plus a torso branch that must not move.
    fn rig(scale: f32, upper_fraction: f32, english: bool) -> BoneManager {
        let mut bones = BoneManager::new();
        add(&mut bones, "全ての親", -1, Vec3::ZERO);
        let hips = add(&mut bones, "下半身", 0, Vec3::new(0.0, 1.08, 0.0) * scale);
        let chest = add(&mut bones, "上半身", hips as i32, Vec3::new(0.0, 1.4, 0.0) * scale);
        add(&mut bones, "頭", chest as i32, Vec3::new(0.0, 1.7, 0.0) * scale);
        add(&mut bones, "skirt", hips as i32, Vec3::new(0.2, 0.7, 0.1) * scale);
        for (left, x) in [(true, 0.12), (false, -0.12)] {
            let names = match (left, english) {
                (true, false) => ["左足", "左ひざ", "左足首", "左つま先"],
                (false, false) => ["右足", "右ひざ", "右足首", "右つま先"],
                (true, true) => ["mixamorig:LeftUpLeg", "mixamorig:LeftLeg", "mixamorig:LeftFoot", "mixamorig:LeftToeBase"],
                (false, true) => ["mixamorig:RightUpLeg", "mixamorig:RightLeg", "mixamorig:RightFoot", "mixamorig:RightToeBase"],
            };
            let thigh_position = Vec3::new(x, 1.08, 0.0) * scale;
            let knee_position = Vec3::new(x, 1.08 - upper_fraction, 0.025) * scale;
            let ankle_position = Vec3::new(x, 0.08, 0.0) * scale;
            let thigh = add(&mut bones, names[0], hips as i32, thigh_position);
            let knee = add(&mut bones, names[1], thigh as i32, knee_position);
            let helper = add(&mut bones, &format!("{}_helper", names[1]), knee as i32,
                knee_position.lerp(ankle_position, 0.2));
            let foot = add(&mut bones, names[2], helper as i32, ankle_position);
            let toe = add(&mut bones, names[3], foot as i32, ankle_position + Vec3::new(0.0, -0.07, 0.16) * scale);
            let mut ik = BoneLink::new(format!("{}_IK", names[0]));
            ik.parent_index = 0;
            ik.initial_position = ankle_position;
            ik.flags |= BoneFlags::IK;
            ik.ik_config = Some(IkConfig {
                target_bone: foot as i32, iterations: 10, limit_angle: 0.5,
                links: vec![IkLink { bone_index: knee as i32, has_limits: false,
                    limit_min: Vec3::ZERO, limit_max: Vec3::ZERO },
                    IkLink { bone_index: thigh as i32, has_limits: false,
                    limit_min: Vec3::ZERO, limit_max: Vec3::ZERO }],
            });
            bones.add_bone(ik);
            let mut toe_ik = BoneLink::new(format!("{}_IK", names[3]));
            toe_ik.parent_index = 0;
            toe_ik.initial_position = bones.get_bone(toe).unwrap().initial_position;
            toe_ik.flags |= BoneFlags::IK;
            toe_ik.ik_config = Some(IkConfig { target_bone: toe as i32,
                iterations: 4, limit_angle: 0.5,
                links: vec![IkLink { bone_index: foot as i32, has_limits: false,
                    limit_min: Vec3::ZERO, limit_max: Vec3::ZERO }] });
            bones.add_bone(toe_ik);
            let mut parent = hips;
            for source in [thigh, knee, helper, foot] {
                let original = bones.get_bone(source).unwrap();
                let mut copy = BoneLink::new(format!("{}D", original.name));
                copy.parent_index = parent as i32;
                copy.initial_position = original.initial_position;
                copy.flags |= BoneFlags::APPEND_ROTATE;
                copy.append_config = Some(AppendConfig { parent: source as i32, rate: 1.0 });
                parent = bones.bone_count();
                bones.add_bone(copy);
            }
        }
        bones.build_hierarchy();
        bones.begin_update();
        bones.update_transforms(false);
        bones
    }

    fn input(id: i64, velocity: Vec3) -> VrLocomotionInput {
        VrLocomotionInput { sample_id: id, velocity, turn_rate: 0.0, allowed: true,
            mode: VrMovementMode::Ground, crouching: false }
    }

    fn step(gait: &mut VrLocomotion, bones: &mut BoneManager, input: VrLocomotionInput,
        elapsed: f32, body_shift: Vec3) {
        gait.set_input(input);
        bones.begin_update();
        bones.reset_all_ik_enabled();
        gait.prepare(bones, elapsed);
        bones.update_transforms(false);
        let hips = bones.find_bone_by_name("下半身").unwrap();
        let old = bones.get_global_transform(hips);
        bones.set_global_transform(hips,
            Mat4::from_rotation_translation(old.to_scale_rotation_translation().1,
                old.w_axis.truncate() + body_shift));
        let head = bones.find_bone_by_name("頭").unwrap();
        let head_before = bones.get_global_transform(head);
        gait.apply(bones);
        assert!(bones.get_global_transform(head).abs_diff_eq(head_before, 2e-5),
            "gait changed the tracked upper-body branch");
    }

    fn assert_segment_lengths(bones: &BoneManager, tolerance: f32) {
        for bone in bones.links() {
            assert!(bone.local_to_world.is_finite(), "{}", bone.name);
            if let Some(parent) = bone.parent_id() {
                if bone.name == "下半身" { continue; }
                let actual = (bone.local_to_world.w_axis.truncate() - position(bones, parent)).length();
                assert!((actual - bone.body_shift.length()).abs() < tolerance,
                    "{} length {} != {}", bone.name, actual, bone.body_shift.length());
            }
        }
    }

    #[test]
    fn vrm_gait_is_independent_of_mesh_inverse_bind_corrections() {
        let mut reference = rig(1.0, 0.5, false);
        let mut corrected = rig(1.0, 0.5, false);
        let basis = Quat::from_rotation_y(std::f32::consts::PI);
        let binding = Mat4::from_scale_rotation_translation(
            Vec3::new(1.3, 0.7, 1.1),
            Quat::from_rotation_y(0.6) * Quat::from_rotation_x(0.4),
            Vec3::new(0.2, 0.15, -0.3),
        );
        for bone in reference.links_mut() {
            bone.vrm_bind_world_rotation = Some(basis);
        }
        for bone in corrected.links_mut() {
            bone.vrm_bind_world_rotation = Some(basis);
            bone.inverse_init = bone.inverse_init * binding;
        }
        let mut reference_gait = movement_state();
        let mut corrected_gait = movement_state();
        for frame in 0..90 {
            let movement = VrLocomotionInput {
                turn_rate: 0.7,
                ..input(frame, Vec3::new(0.4, 0.0, 1.2))
            };
            let body_shift = Vec3::new(0.12, -0.2, -0.04);
            step(&mut reference_gait, &mut reference, movement, 1.0 / 90.0, body_shift);
            step(&mut corrected_gait, &mut corrected, movement, 1.0 / 90.0, body_shift);
            for (expected, actual) in reference.links().zip(corrected.links()) {
                assert!(actual.local_to_world.abs_diff_eq(expected.local_to_world, 1e-5),
                    "mesh binding changed VR gait for {} at frame {}", actual.name, frame);
            }
        }
        assert!(reference_gait.active(), "comparison must exercise active leg animation");
    }

    #[test]
    fn gait_preserves_segments_and_upper_body_for_different_proportions_and_names() {
        for scale in [0.05, 1.0, 12.0] {
            for ratio in [0.25, 0.5, 0.75] {
                for english in [false, true] {
                    let mut bones = rig(scale, ratio, english);
                    let rest_offsets: Vec<_> = bones.links().map(|b| b.body_shift).collect();
                    let mut gait = movement_state();
                    let mut lift = [0.0_f32; 2];
                    for frame in 0..120 {
                        let body = Vec3::new(0.08, -0.20, -0.04) * scale;
                        step(&mut gait, &mut bones, input(frame, Vec3::new(0.3, 0.0, 1.2) * scale), 1.0 / 90.0, body);
                        assert_segment_lengths(&bones, scale * 2e-4);
                        for (side, offset) in gait.offsets.iter().enumerate() { lift[side] = lift[side].max(offset.y); }
                        for (bone, rest) in bones.links().zip(&rest_offsets) { assert_eq!(bone.body_shift, *rest); }
                    }
                    assert!(lift.iter().all(|v| *v > 0.02 * scale), "both feet must alternate lifting");
                }
            }
        }
    }

    #[test]
    fn forward_backward_and_strafe_stance_sweep_opposite_to_travel() {
        for direction in [Vec3::Z, Vec3::NEG_Z, Vec3::X, Vec3::NEG_X] {
            let mut bones = rig(1.0, 0.5, false);
            let mut gait = movement_state();
            for frame in 0..100 { step(&mut gait, &mut bones, input(frame, direction), 0.016, Vec3::new(0.0, -0.2, 0.0)); }
            gait.phase = 0.65;
            step(&mut gait, &mut bones, input(101, direction), 0.001, Vec3::new(0.0, -0.2, 0.0));
            let foot = *gait.legs[0].as_ref().unwrap().lower.last().unwrap();
            let before = position(&bones, foot);
            step(&mut gait, &mut bones, input(102, direction), 0.02, Vec3::new(0.0, -0.2, 0.0));
            let delta = position(&bones, foot) - before;
            assert!(delta.dot(direction) < -0.003, "stance foot must move backward relative to body: {delta:?}");
            assert!(delta.y.abs() < 1e-4, "stance foot must stay planted vertically");
        }
    }

    #[test]
    fn fast_strafing_keeps_feet_on_their_own_side_of_the_posed_body() {
        for scale in [0.05, 1.0, 12.0] {
            for upper_fraction in [0.3, 0.7] {
                for direction in [-1.0, 1.0] {
                    let mut bones = rig(scale, upper_fraction, false);
                    let mut gait = movement_state();
                    let hips = bones.find_bone_by_name("下半身").unwrap();
                    let mut max_outward_distance = [0.0_f32; 2];
                    for frame in 0..300 {
                        // Turn and translate the torso too: a fixed model-X clamp
                        // would pass at yaw=0 but let the feet cross after a turn.
                        let yaw = Quat::from_rotation_y(frame as f32 * 0.011);
                        gait.set_input(input(frame, yaw * Vec3::X * (direction * 10.0 * scale)));
                        bones.begin_update();
                        bones.reset_all_ik_enabled();
                        gait.prepare(&mut bones, 1.0 / 90.0);
                        bones.update_transforms(false);
                        let rest_hip = bones.get_bone(hips).unwrap().initial_position;
                        bones.set_global_transform(hips, Mat4::from_rotation_translation(yaw,
                            rest_hip + Vec3::new(0.3, -0.2, -0.4) * scale));
                        let boundary = gait.foot_boundary(&bones).unwrap();
                        gait.apply(&mut bones);
                        assert_segment_lengths(&bones, 2e-4 * scale);
                        for side in 0..2 {
                            let foot = *gait.legs[side].as_ref().unwrap().lower.last().unwrap();
                            let sign = if side == 0 { 1.0 } else { -1.0 };
                            let distance = (position(&bones, foot) - boundary.center)
                                .dot(boundary.outward_left) * sign;
                            assert!(distance > -1e-4 * scale,
                                "foot crossed center: scale={scale}, ratio={upper_fraction}, frame={frame}, side={side}, distance={distance}");
                            max_outward_distance[side] = max_outward_distance[side].max(distance);
                        }
                    }
                    assert!(max_outward_distance.iter().all(|d| *d > 0.25 * scale),
                        "outward travel must remain available: {max_outward_distance:?}");
                }
            }
        }
    }

    #[test]
    fn in_place_turn_steps_without_translating_torso_and_crouch_reduces_stride() {
        let mut bones = rig(1.0, 0.5, false);
        let mut gait = movement_state();
        let mut extent = [Vec3::ZERO; 2];
        for frame in 0..180 {
            step(&mut gait, &mut bones, VrLocomotionInput { turn_rate: 1.8, ..input(frame, Vec3::ZERO) }, 1.0 / 90.0, Vec3::ZERO);
            for side in 0..2 { extent[side] = extent[side].max(gait.offsets[side].abs()); }
        }
        assert!(extent.iter().all(|v| v.y > 0.03 && v.z > 0.015), "turn requires lift and opposite foot travel: {extent:?}");
        gait.phase = 0.25;
        gait.advance(VrLocomotionInput { turn_rate: 1.8, ..input(200, Vec3::ZERO) }, 0.0);
        let standing = gait.offsets;
        gait.advance(VrLocomotionInput { turn_rate: 1.8, crouching: true, ..input(201, Vec3::ZERO) }, 0.0);
        for side in 0..2 { assert!(gait.offsets[side].abs_diff_eq(standing[side] * 0.65, 1e-5)); }
    }

    #[test]
    fn stop_smoothly_returns_both_feet_to_neutral_and_disallowed_states_release_pose() {
        let mut bones = rig(1.0, 0.5, false);
        let mut gait = movement_state();
        for frame in 0..100 { step(&mut gait, &mut bones, input(frame, Vec3::Z * 1.4), 1.0 / 90.0, Vec3::new(0.0, -0.15, 0.0)); }
        let phase = gait.phase;
        let mut previous = gait.offsets;
        for frame in 100..280 {
            step(&mut gait, &mut bones, input(frame, Vec3::ZERO), 1.0 / 90.0, Vec3::new(0.0, -0.15, 0.0));
            for side in 0..2 { assert!((gait.offsets[side] - previous[side]).length() < 0.05); }
            previous = gait.offsets;
        }
        assert_ne!(phase, 0.0);
        assert_eq!(gait.offsets, [Vec3::ZERO; 2]);
        assert_eq!(gait.phase, 0.0);
        for frame in 280..400 {
            step(&mut gait, &mut bones, VrLocomotionInput { allowed: false, turn_rate: 4.0,
                ..input(frame, Vec3::Z * 100.0) }, 1.0 / 90.0, Vec3::ZERO);
        }
        assert!(!gait.active(), "airborne/swim/fly/ride must not keep walking");
        assert_eq!(gait.phase, 0.0);
        assert!(bones.links().all(|bone| bone.animation_rotate.abs_diff_eq(Quat::IDENTITY, 1e-4)));
    }

    #[test]
    fn duplicate_stereo_sample_reapplies_pose_without_advancing_phase() {
        let mut bones = rig(1.0, 0.5, false);
        let mut gait = movement_state();
        for frame in 0..80 { step(&mut gait, &mut bones, input(frame, Vec3::Z), 1.0 / 90.0, Vec3::ZERO); }
        let phase = gait.phase;
        let offsets = gait.offsets;
        let pose: Vec<_> = bones.links().map(|b| b.local_to_world).collect();
        for _ in 0..5 {
            step(&mut gait, &mut bones, input(79, Vec3::Z), 0.04, Vec3::ZERO);
            assert_eq!(gait.phase, phase);
            assert_eq!(gait.offsets, offsets);
            for (bone, expected) in bones.links().zip(&pose) { assert!(bone.local_to_world.abs_diff_eq(*expected, 1e-5)); }
        }
        step(&mut gait, &mut bones, input(80, Vec3::Z), 0.016, Vec3::ZERO);
        assert_ne!(gait.phase, phase);
        gait.reset();
        assert!(!gait.active());
        assert!(gait.input.is_none());
    }

    #[test]
    fn pmx_append_deform_chain_follows_gait_and_only_leg_related_ik_is_suppressed() {
        let mut bones = rig(12.0, 0.45, false);
        let mut gait = movement_state();
        for frame in 0..100 {
            step(&mut gait, &mut bones, input(frame, Vec3::new(-7.0, 0.0, 12.0)), 1.0 / 90.0, Vec3::new(1.0, -2.5, 0.0));
            for name in ["左足", "左ひざ", "左足首", "右足", "右ひざ", "右足首"] {
                let original = bones.find_bone_by_name(name).unwrap();
                let copy = bones.find_bone_by_name(&format!("{name}D")).unwrap();
                assert!((position(&bones, original) - position(&bones, copy)).length() < 0.003, "{name} D copy did not follow");
                assert!(gait.controls_bone(original) && gait.controls_bone(copy));
            }
            assert!(!gait.controls_bone(bones.find_bone_by_name("skirt").unwrap()));
            assert_eq!(gait.ik_names.len(), 4, "both foot and toe IK must be suppressed");
        }
    }

    #[test]
    fn missing_or_disconnected_legs_and_invalid_input_fail_closed() {
        let mut empty = BoneManager::new();
        add(&mut empty, "root", -1, Vec3::ZERO);
        add(&mut empty, "leftUpperLeg", 0, Vec3::Y);
        add(&mut empty, "leftLowerLeg", 0, Vec3::Y * 0.5);
        add(&mut empty, "leftFoot", 0, Vec3::ZERO);
        empty.build_hierarchy();
        let mut gait = movement_state();
        gait.set_input(input(1, Vec3::Z));
        gait.prepare(&mut empty, 0.016);
        gait.apply(&mut empty);
        assert!(!gait.active());
        let mut bones = rig(1.0, 0.5, false);
        step(&mut gait, &mut bones, input(2, Vec3::splat(f32::NAN)), 0.016, Vec3::ZERO);
        assert!(!gait.active());
        step(&mut gait, &mut bones, input(3, Vec3::Z), f32::NAN, Vec3::ZERO);
        assert!(!gait.active());
        assert_segment_lengths(&bones, 1e-4);
    }

    fn air_input(id: i64, mode: VrMovementMode, velocity: Vec3) -> VrLocomotionInput {
        VrLocomotionInput { mode, ..input(id, velocity) }
    }

    #[test]
    fn suspended_modes_follow_hips_instead_of_floor_and_preserve_every_leg_segment() {
        for mode in [VrMovementMode::Flight, VrMovementMode::Airborne, VrMovementMode::Swim, VrMovementMode::Glide] {
            for scale in [0.05, 1.0, 12.0] {
                let mut bones = rig(scale, 0.35, false);
                let mut gait = movement_state();
                let velocity = Vec3::new(0.4, -1.0, 1.5) * scale;
                for frame in 0..150 {
                    step(&mut gait, &mut bones, air_input(frame, mode, velocity), 1.0 / 90.0, Vec3::ZERO);
                    assert_segment_lengths(&bones, scale * 2e-4);
                }
                let foot = *gait.legs[0].as_ref().unwrap().lower.last().unwrap();
                let old = position(&bones, foot);
                // Re-use the same render sample, shifting the physical HMD/body.
                // A floor-pinned IK target would leave the ankle behind here.
                let shift = Vec3::new(0.2, 0.8, -0.3) * scale;
                step(&mut gait, &mut bones, air_input(149, mode, velocity), 0.02, shift);
                assert!((position(&bones, foot) - old).abs_diff_eq(shift, scale * 3e-4), "{mode:?}");
                assert_segment_lengths(&bones, scale * 2e-4);
            }
        }
    }

    #[test]
    fn flight_hover_jump_fall_and_swim_have_distinct_speed_and_direction_responses() {
        fn settled(mode: VrMovementMode, velocity: Vec3) -> VrLocomotion {
            let mut gait = movement_state();
            gait.set_options(true, true, 1.0);
            let mut bones = rig(1.0, 0.5, false);
            for frame in 0..180 { step(&mut gait, &mut bones, air_input(frame, mode, velocity), 1.0 / 90.0, Vec3::ZERO); }
            gait
        }
        let hover = settled(VrMovementMode::Flight, Vec3::ZERO);
        assert!(hover.body_rotation.abs_diff_eq(Quat::IDENTITY, 1e-5));
        assert_eq!(hover.offsets, [Vec3::ZERO; 2], "hover must not walk");
        assert!(hover.suspended[0].offset.y > 0.05, "hover relaxes the knees");
        for direction in [Vec3::Z, Vec3::NEG_Z, Vec3::X, Vec3::NEG_X] {
            let slow = settled(VrMovementMode::Flight, direction * 0.5);
            let fast = settled(VrMovementMode::Flight, direction * 3.0);
            assert!((fast.body_rotation * Vec3::Y).dot(direction) > (slow.body_rotation * Vec3::Y).dot(direction) + 0.3);
            assert!((fast.body_rotation * Vec3::Y).dot(direction) > 0.5);
        }
        let rising = settled(VrMovementMode::Airborne, Vec3::Y * 2.0);
        let falling = settled(VrMovementMode::Airborne, Vec3::NEG_Y * 4.0);
        assert!(rising.suspended[0].offset.y > falling.suspended[0].offset.y + 0.1,
            "rising jump tucks more than a fall");
        assert!((falling.body_rotation * Vec3::Y).z > 0.08);
        assert!((rising.body_rotation * Vec3::Y).z < -0.04,
            "vertical velocity also changes the airborne torso arch");
        let swimming = settled(VrMovementMode::Swim, Vec3::Z * 4.0);
        let treading = settled(VrMovementMode::Swim, Vec3::ZERO);
        assert!((swimming.body_rotation * Vec3::Y).z > (treading.body_rotation * Vec3::Y).z + 0.6);
        assert!((swimming.suspended[0].offset.z - swimming.suspended[1].offset.z).abs() > 0.01,
            "swim feet must kick in opposite phases");
    }

    #[test]
    fn mode_transitions_are_smooth_and_duplicate_or_disabled_frames_cannot_advance() {
        let mut bones = rig(1.0, 0.5, false);
        let mut gait = movement_state();
        let mut last_rotation = Quat::IDENTITY;
        let mut last_feet = [Vec3::ZERO; 2];
        for frame in 0..600 {
            let mode = [VrMovementMode::Ground, VrMovementMode::Flight, VrMovementMode::Airborne,
                VrMovementMode::Swim, VrMovementMode::Glide, VrMovementMode::Ground][frame as usize / 100];
            let movement = air_input(frame, mode, Vec3::new(0.3, -0.7, 1.5));
            step(&mut gait, &mut bones, movement, 1.0 / 90.0, Vec3::ZERO);
            assert!(gait.body_rotation.angle_between(last_rotation) < 0.13, "body snapped on {frame}");
            last_rotation = gait.body_rotation;
            for (side, leg) in gait.legs.iter().enumerate() {
                let foot = position(&bones, *leg.as_ref().unwrap().lower.last().unwrap());
                if frame > 0 { assert!(foot.distance(last_feet[side]) < 0.12, "ankle snapped on {frame}"); }
                last_feet[side] = foot;
            }
            let pose: Vec<_> = bones.links().map(|b| b.local_to_world).collect();
            let phase = gait.air_phase;
            step(&mut gait, &mut bones, movement, 0.03, Vec3::ZERO);
            assert_eq!(gait.air_phase, phase);
            for (bone, expected) in bones.links().zip(pose) { assert!(bone.local_to_world.abs_diff_eq(expected, 1e-5)); }
        }
        gait.set_input(air_input(599, VrMovementMode::Disabled, Vec3::ZERO));
        gait.prepare(&mut bones, 0.0);
        assert!(!gait.active());
        assert_eq!(gait.body_rotation, Quat::IDENTITY);
        assert_eq!(gait.air_phase, 0.0);
    }

    #[test]
    fn air_response_is_independent_of_refresh_rate_and_zero_delta_freezes_it() {
        fn run(hz: i64) -> VrLocomotion {
            let mut bones = rig(1.0, 0.5, false);
            let mut gait = movement_state();
            for frame in 0..hz * 3 {
                step(&mut gait, &mut bones, air_input(frame, VrMovementMode::Swim, Vec3::new(0.4, -0.2, 1.5)),
                    1.0 / hz as f32, Vec3::ZERO);
            }
            let rotation = gait.body_rotation;
            let phase = gait.air_phase;
            let offset = gait.suspended[0].offset;
            step(&mut gait, &mut bones, air_input(hz * 3, VrMovementMode::Flight, Vec3::NEG_Z), 0.0, Vec3::ZERO);
            assert_eq!(gait.body_rotation, rotation);
            assert_eq!(gait.air_phase, phase);
            assert_eq!(gait.suspended[0].offset, offset);
            gait
        }
        let sixty = run(60);
        let one_twenty = run(120);
        assert!(sixty.body_rotation.angle_between(one_twenty.body_rotation) < 0.002,
            "continuous treading sway must remain within a tenth of a degree across refresh rates");
        assert!((sixty.air_phase - one_twenty.air_phase).abs() < 0.015);
        assert!(sixty.suspended[0].offset.distance(one_twenty.suspended[0].offset) < 0.015);
    }

    #[test]
    fn suspended_torso_cannot_snap_when_horizontal_direction_reverses_near_zero() {
        for mode in [VrMovementMode::Airborne, VrMovementMode::Swim, VrMovementMode::Glide] {
            for speed in [0.001, 2.0] {
                let mut bones = rig(1.0, 0.5, false);
                let mut gait = movement_state();
                let dt = 1.0 / 90.0;
                let mut previous = Quat::IDENTITY;
                for frame in 0..360 {
                    let x = if frame < 180 { speed } else { -speed };
                    step(&mut gait, &mut bones, air_input(frame, mode, Vec3::new(x, -2.0, 0.0)), dt, Vec3::ZERO);
                    assert!(gait.body_rotation.angle_between(previous) <= dt * 4.0 + 1e-4,
                        "{mode:?} reversed abruptly at speed {speed}, frame {frame}");
                    previous = gait.body_rotation;
                }
                if mode == VrMovementMode::Swim {
                    assert!(Quat::IDENTITY.angle_between(gait.body_rotation) <= WATER_PADDLE_TILT + 0.002,
                        "downward/sideways travel opposed to gaze must remain mild");
                } else {
                    assert!((gait.body_rotation * Vec3::Y).x < -0.01, "body must eventually follow reverse travel");
                }
            }
        }
    }

    #[test]
    fn flight_options_default_clamp_complete_rotation_and_keep_legs_at_zero_tilt() {
        let defaults = movement_state();
        assert!(defaults.options.flight_enabled && defaults.options.swim_enabled);
        assert_eq!(defaults.options.flight_max_tilt, 0.25);
        let mut configured = movement_state();
        for (input, expected) in [(-2.0, 0.0), (2.0, 1.0), (f32::NAN, 0.25), (f32::INFINITY, 0.25)] {
            configured.set_options(true, true, input);
            assert_eq!(configured.options.flight_max_tilt, expected);
        }
        for mode in [VrMovementMode::Flight, VrMovementMode::Glide] {
            let mut angles = Vec::new();
            for limit in [0.0, 0.25, 1.0] {
                let mut bones = rig(1.0, 0.5, false);
                let mut gait = movement_state();
                gait.set_options(true, true, limit);
                for frame in 0..360 {
                    let movement = VrLocomotionInput { turn_rate: 6.0,
                        ..air_input(frame, mode, Vec3::new(2.0, -3.0, 6.0)) };
                    step(&mut gait, &mut bones, movement, 1.0 / 90.0, Vec3::ZERO);
                    let angle = Quat::IDENTITY.angle_between(gait.body_rotation);
                    assert!(angle <= FLIGHT_MAX_TILT_RADIANS * limit + 2e-5,
                        "{mode:?} bank/lean exceeded limit {limit}: {angle}");
                }
                assert!(gait.active(), "zero tilt must keep leg animation enabled");
                assert!(gait.suspended[0].offset.length() > 0.05);
                assert_segment_lengths(&bones, 2e-4);
                angles.push(Quat::IDENTITY.angle_between(gait.body_rotation));
            }
            assert_eq!(angles[0], 0.0);
            assert!((angles[1] - angles[2] * 0.25).abs() < 2e-4,
                "default must scale the complete orientation, including bank");
        }
        configured.set_options(false, false, 0.3);
        configured.reset();
        assert!(!configured.options.flight_enabled && !configured.options.swim_enabled);
        assert_eq!(configured.options.flight_max_tilt, 0.3, "VR toggles must preserve configuration");
    }

    #[test]
    fn live_options_release_and_reenable_same_sample_without_disabling_ground_or_fall() {
        for mode in [VrMovementMode::Flight, VrMovementMode::Glide, VrMovementMode::Swim, VrMovementMode::Water] {
            let mut bones = rig(1.0, 0.5, false);
            let mut gait = movement_state();
            gait.set_options(true, true, 1.0);
            for frame in 0..180 {
                step(&mut gait, &mut bones, air_input(frame, mode, Vec3::new(0.0, -1.0, 2.0)), 1.0 / 90.0, Vec3::ZERO);
            }
            let phase = gait.air_phase;
            let water = matches!(mode, VrMovementMode::Swim | VrMovementMode::Water);
            if !water {
                gait.set_options(true, true, 0.1);
                assert!(Quat::IDENTITY.angle_between(gait.body_rotation) <= 0.15 + 2e-5);
                gait.set_options(true, true, 0.0);
                assert_eq!(gait.body_rotation, Quat::IDENTITY);
                assert!(gait.active());
                assert_eq!(gait.air_phase, phase, "slider edits cannot advance time");
            }
            gait.set_options(water, !water, 0.25);
            assert!(!gait.active());
            assert_eq!(gait.body_rotation, Quat::IDENTITY);
            let sample = air_input(179, mode, Vec3::new(0.0, -1.0, 2.0));
            step(&mut gait, &mut bones, sample, 0.0, Vec3::ZERO);
            assert!(!gait.active(), "same sample must remain disabled");
            gait.set_options(true, true, 0.25);
            step(&mut gait, &mut bones, sample, 1.0 / 90.0, Vec3::ZERO);
            assert!(gait.active(), "same-ID re-enable must accept the preserved input");
            let phase = gait.air_phase;
            step(&mut gait, &mut bones, sample, 0.02, Vec3::ZERO);
            assert_eq!(phase, gait.air_phase, "subsequent stereo eye still cannot advance");
        }
        for mode in [VrMovementMode::Ground, VrMovementMode::Airborne] {
            let mut on_bones = rig(1.0, 0.5, false);
            let mut off_bones = rig(1.0, 0.5, false);
            let mut on = movement_state();
            let mut off = movement_state();
            off.set_options(false, false, 0.0);
            for frame in 0..180 {
                let sample = air_input(frame, mode, Vec3::new(0.4, -1.0, 1.0));
                step(&mut on, &mut on_bones, sample, 1.0 / 90.0, Vec3::ZERO);
                step(&mut off, &mut off_bones, sample, 1.0 / 90.0, Vec3::ZERO);
                assert!(on.body_rotation.abs_diff_eq(off.body_rotation, 1e-6));
                for (a, b) in on_bones.links().zip(off_bones.links()) {
                    assert!(a.local_to_world.abs_diff_eq(b.local_to_world, 1e-5), "options changed {mode:?}");
                }
            }
        }
    }

    #[test]
    fn swimming_requires_actual_state_world_speed_and_gaze_instead_of_inverting() {
        for (mode, velocity, gaze, full) in [
            (VrMovementMode::Water, Vec3::Z * 4.0, Vec3::Z, false),
            (VrMovementMode::Swim, Vec3::Z * 0.6, Vec3::Z, false),
            (VrMovementMode::Swim, Vec3::Z * 1.25, Vec3::Z, false),
            (VrMovementMode::Swim, Vec3::Z * 4.0, Vec3::Z, true),
            (VrMovementMode::Swim, Vec3::NEG_Z * 4.0, Vec3::Z, false),
            (VrMovementMode::Swim, Vec3::X * 4.0, Vec3::Z, false),
            (VrMovementMode::Swim, Vec3::NEG_Y * 4.0, Vec3::Z, false),
            (VrMovementMode::Swim, Vec3::NEG_Y * 4.0, Vec3::NEG_Y, false),
            (VrMovementMode::Swim, Vec3::Y * 4.0, Vec3::Y, true),
            (VrMovementMode::Swim, Vec3::new(0.3, 0.5, 1.0).normalize() * 4.0,
                Vec3::new(0.3, 0.5, 1.0).normalize(), true),
        ] {
            let mut gait = movement_state();
            gait.set_head_pose(Some(super::super::VrTrackedPose { valid: true, position: Vec3::ZERO,
                rotation: Quat::from_rotation_arc(Vec3::NEG_Z, gaze) }));
            let mut bones = rig(1.0, 0.5, false);
            for frame in 0..360 {
                step(&mut gait, &mut bones, air_input(frame, mode, velocity), 1.0 / 90.0, Vec3::ZERO);
            }
            let tilt = Quat::IDENTITY.angle_between(gait.body_rotation);
            assert!(tilt <= SWIM_MAX_TILT + 0.002, "swim must never invert the torso");
            if full {
                assert!(gait.swim_streamline > 0.99);
                if gaze.y < 0.1 { assert!(tilt > 70.0_f32.to_radians()); }
                else { assert!((gait.body_rotation * Vec3::Y).dot(gaze) > 0.995); }
            } else {
                assert!(gait.swim_streamline < 0.001, "{mode:?}/{velocity:?}/{gaze:?}");
                assert!(tilt <= WATER_PADDLE_TILT + 0.002);
            }
        }
        for (next_mode, tilt) in [(VrMovementMode::Ground, 0.25), (VrMovementMode::Flight, 0.25),
            (VrMovementMode::Flight, 0.0), (VrMovementMode::Swim, 0.25)] {
            let mut gait = movement_state();
            let mut bones = rig(1.0, 0.5, false);
            gait.set_options(true, true, tilt);
            let dt = 1.0 / 90.0;
            for frame in 0..360 {
                step(&mut gait, &mut bones, air_input(frame, VrMovementMode::Swim, Vec3::Z * 4.0), dt, Vec3::ZERO);
            }
            let mut previous = gait.body_rotation;
            for frame in 360..720 {
                step(&mut gait, &mut bones, air_input(frame, next_mode, Vec3::Y * 2.0), dt, Vec3::ZERO);
                assert!(gait.body_rotation.angle_between(previous) <= dt * 4.0 + 1e-4,
                    "leaving dive for {next_mode:?} at tilt {tilt} bypassed angular smoothing");
                previous = gait.body_rotation;
            }
            assert!(Quat::IDENTITY.angle_between(gait.body_rotation)
                < if next_mode == VrMovementMode::Swim { WATER_PADDLE_TILT } else { 0.01 });
        }
    }

    #[test]
    fn world_swimming_thresholds_do_not_depend_on_avatar_dimensions_or_render_scale() {
        for leg_scale in [0.05, 1.0, 12.0] {
            for units_per_world in [0.05, 1.0, 12.5, 1000.0] {
                for (speed, expected) in [(0.6, 0.0), (2.125, 0.5), (4.0, 1.0)] {
                    let mut gait = movement_state();
                    gait.set_tracking_scale(units_per_world);
                    let mut bones = rig(leg_scale, 0.5, false);
                    for frame in 0..360 {
                        step(&mut gait, &mut bones,
                            air_input(frame, VrMovementMode::Swim, Vec3::Z * speed * units_per_world),
                            1.0 / 90.0, Vec3::ZERO);
                    }
                    assert!((gait.swim_intensity() - expected).abs() < 0.001,
                        "world threshold changed: leg scale={leg_scale}, model units/world={units_per_world}, speed={speed}");
                    assert!((gait.world_velocity.z - speed).abs() < 0.001);
                }
            }
        }
    }

    #[test]
    fn treading_has_variable_cadence_and_hover_has_asymmetric_coordinated_leg_motion() {
        for mode in [VrMovementMode::Swim, VrMovementMode::Water, VrMovementMode::Flight] {
            let mut gait = movement_state();
            let mut bones = rig(1.0, 0.5, false);
            let mut cadence_bounds = [f32::INFINITY, f32::NEG_INFINITY];
            let mut height_bounds = [f32::INFINITY, f32::NEG_INFINITY];
            let mut max_difference = 0.0_f32;
            let mut left_travel = [f32::INFINITY, f32::NEG_INFINITY];
            for frame in 0..900 {
                step(&mut gait, &mut bones, air_input(frame, mode, Vec3::ZERO), 1.0 / 90.0, Vec3::ZERO);
                if frame < 180 { continue; }
                cadence_bounds[0] = cadence_bounds[0].min(gait.air_cadence);
                cadence_bounds[1] = cadence_bounds[1].max(gait.air_cadence);
                let a = gait.suspended[0].offset;
                let b = gait.suspended[1].offset;
                height_bounds[0] = height_bounds[0].min((a.y + b.y) * 0.5);
                height_bounds[1] = height_bounds[1].max((a.y + b.y) * 0.5);
                max_difference = max_difference.max((a.y - b.y).abs());
                left_travel[0] = left_travel[0].min(a.z);
                left_travel[1] = left_travel[1].max(a.z);
                assert_segment_lengths(&bones, 2e-4);
            }
            assert!(cadence_bounds[1] - cadence_bounds[0] > 0.15, "{mode:?} cadence stayed metronomic");
            assert!(height_bounds[1] - height_bounds[0] > 0.015, "{mode:?} legs only mirrored a fixed sine");
            assert!(max_difference > 0.035, "{mode:?} legs must not remain at equal heights");
            assert!(left_travel[1] - left_travel[0] > 0.04, "{mode:?} legs need fore/aft recovery too");
        }
    }
}
