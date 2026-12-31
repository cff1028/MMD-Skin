//! Optional desktop animation. It shares the leg/torso movement solver with VR,
//! but never supplies XR tracking, changes the camera or enables the VR runtime.

use std::collections::HashSet;

use glam::{Mat4, Quat, Vec3};

use crate::skeleton::BoneManager;
use super::locomotion::{find_bone, parent_chain, rotate_chain, set_world_rotation};
use super::{VrLocomotion, VrLocomotionInput, VrMovementMode};

// Frame 0 from the bundled idle.vmd and swim.vmd, in the runtime's quaternion
// convention (VMD rx,ry,-rz,-rw, then choosing the equivalent positive W).
// Missing elbow/wrist tracks in swim.vmd are identity animation deltas. They
// must not be confused with identity WORLD rotations on a posed/restored rig.
const IDLE_ARMS: [[Quat; 3]; 2] = [
    [Quat::from_xyzw(0.072652827, 0.026206274, -0.307893497, 0.948280756),
     Quat::from_xyzw(-0.160182374, -0.143083396, 0.002207134, 0.976659550), Quat::IDENTITY],
    [Quat::from_xyzw(0.072652832, -0.026206272, 0.307893487, 0.948280759),
     Quat::from_xyzw(-0.160182374, 0.143083410, -0.002207130, 0.976659548), Quat::IDENTITY],
];
const SWIM_ARMS: [[Quat; 3]; 2] = [
    [Quat::from_xyzw(-0.002120758, 0.001807629, -0.233428706, 0.972369927), Quat::IDENTITY, Quat::IDENTITY],
    [Quat::from_xyzw(-0.002120758, -0.001807629, 0.233428692, 0.972369930), Quat::IDENTITY, Quat::IDENTITY],
];

#[derive(Clone, Copy, Debug)]
struct Input {
    sample: i64,
    mode: VrMovementMode,
    velocity: Vec3,
    turn: f32,
    view: Quat,
    units_per_world: f32,
    water_surface: Option<f32>,
    arm_weights: [f32; 2],
    dt: f32,
    grounded: bool,
    crouching: bool,
}

impl Input {
    fn from_packet(sample: i64, mode: i32, values: &[f32; 14]) -> Option<Self> {
        if values.iter().enumerate().any(|(i, value)| i != 7 && !value.is_finite())
            || values[6] <= 1e-6 { return None; }
        let mode = VrMovementMode::from_id(mode);
        if mode == VrMovementMode::Disabled { return None; }
        let (yaw, pitch) = (values[4], values[5].clamp(-1.5708, 1.5708));
        Some(Self {
            sample, mode, velocity: Vec3::new(values[0], values[1], values[2]),
            turn: values[3], view: Quat::from_rotation_y(yaw + std::f32::consts::PI)
                * Quat::from_rotation_x(-pitch),
            units_per_world: values[6],
            water_surface: values[7].is_finite().then_some(values[7]),
            arm_weights: [values[8].clamp(0.0, 1.0), values[9].clamp(0.0, 1.0)],
            dt: values[10].clamp(0.0, 0.05), grounded: values[11] > 0.5,
            crouching: values[12] > 0.5,
        })
    }
}

#[derive(Debug)]
struct Arm {
    upper: Vec<usize>,
    lower: Vec<usize>,
    upper_length: f32,
    lower_length: f32,
    outward: Vec3,
    reference_side: usize,
    rest_adjustment: Quat,
}

impl Arm {
    fn resolve(bones: &BoneManager, left: bool) -> Option<Self> {
        let (upper, elbow, wrist): (&[&str], &[&str], &[&str]) = if left {
            (&["左腕", "leftUpperArm", "LeftArm", "left_arm", "upperarm_l"],
             &["左ひじ", "左肘", "leftLowerArm", "LeftForeArm", "left_elbow", "lowerarm_l"],
             &["左手首", "leftHand", "LeftHand", "left_wrist", "hand_l"])
        } else {
            (&["右腕", "rightUpperArm", "RightArm", "right_arm", "upperarm_r"],
             &["右ひじ", "右肘", "rightLowerArm", "RightForeArm", "right_elbow", "lowerarm_r"],
             &["右手首", "rightHand", "RightHand", "right_wrist", "hand_r"])
        };
        let upper_index = find_bone(bones, upper)?;
        let elbow_index = find_bone(bones, elbow)?;
        let wrist_index = find_bone(bones, wrist)?;
        let upper = parent_chain(bones, upper_index, elbow_index)?;
        let lower = parent_chain(bones, elbow_index, wrist_index)?;
        let length = |chain: &[usize]| chain.windows(2).map(|p| {
            bones.get_bone(p[0]).unwrap().initial_position.distance(bones.get_bone(p[1]).unwrap().initial_position)
        }).sum::<f32>();
        let upper_length = length(&upper);
        let lower_length = length(&lower);
        if !upper_length.is_finite() || !lower_length.is_finite()
            || upper_length < 1e-5 || lower_length < 1e-5 { return None; }
        let bind = bones.get_bone(wrist_index)?.initial_position
            - bones.get_bone(upper_index)?.initial_position;
        let sign = if bind.x.abs() > 1e-4 { bind.x.signum() }
            else if left { 1.0 } else { -1.0 };
        let upper_bone = bones.get_bone(upper_index)?;
        let p = upper_bone.parent_rest_rotation;
        let rest_direction = p * upper_bone.rest_rotation
            * (bones.get_bone(elbow_index)?.initial_position - upper_bone.initial_position);
        // Match this project's existing 35-degree reference A-pose convention
        // (vrm_skeleton::ARM_REST_ANGLE_DEG). VRM's importer already supplies
        // this correction; a T-pose/custom bind needs an animation-space one.
        let rest_angle = rest_direction.y.atan2(Vec3::new(rest_direction.x, 0.0, rest_direction.z).length());
        let adjustment = (-35.0_f32.to_radians() - rest_angle).clamp(-1.2, 1.2) * sign;
        Some(Self { upper, lower, upper_length, lower_length, outward: Vec3::X * sign,
            reference_side: if sign > 0.0 { 0 } else { 1 },
            rest_adjustment: Quat::from_rotation_z(adjustment) })
    }

    fn length(&self) -> f32 { self.upper_length + self.lower_length }

    fn pose_reference(&self, bones: &mut BoneManager, water: f32) {
        let idle = IDLE_ARMS[self.reference_side];
        let swim = SWIM_ARMS[self.reference_side];
        let indices = [self.upper[0], self.lower[0], *self.lower.last().unwrap()];
        for (joint, &index) in indices.iter().enumerate() {
            let mut rotation = idle[joint].normalize().slerp(swim[joint].normalize(), water);
            if joint == 0 { rotation *= self.rest_adjustment; }
            bones.set_bone_rotation(index, rotation.normalize());
            bones.update_single_bone_global(index);
        }
    }

    fn reference_bend(&self, bones: &BoneManager) -> Vec3 {
        let shoulder = position(bones, self.upper[0]);
        let elbow = position(bones, self.lower[0]);
        let wrist = position(bones, *self.lower.last().unwrap());
        let axis = (wrist - shoulder).normalize_or_zero();
        (elbow - shoulder - axis * (elbow - shoulder).dot(axis)).normalize_or_zero()
    }

    fn solve(&self, bones: &mut BoneManager, target: Vec3, bend: Vec3, weight: f32) {
        if weight <= 1e-4 { return; }
        let shoulder = position(bones, self.upper[0]);
        let delta = target - shoulder;
        let direction = delta.try_normalize().unwrap_or(Vec3::NEG_Y);
        let margin = self.upper_length.min(self.lower_length) * 0.003;
        let distance = delta.length().clamp((self.upper_length - self.lower_length).abs() + margin,
            self.length() - margin);
        let hint = (bend - direction * bend.dot(direction)).try_normalize()
            .unwrap_or_else(|| direction.any_orthonormal_vector());
        let cosine = ((self.upper_length.powi(2) + distance.powi(2) - self.lower_length.powi(2))
            / (2.0 * self.upper_length * distance)).clamp(-1.0, 1.0);
        let elbow = shoulder + direction * (cosine * self.upper_length)
            + hint * (self.upper_length * (1.0 - cosine.powi(2)).max(0.0).sqrt());
        let wrist = shoulder + direction * distance;
        rotate_chain(bones, &self.upper, elbow - shoulder, weight);
        rotate_chain(bones, &self.lower, wrist - position(bones, self.lower[0]), weight);
    }
}

#[derive(Debug, Default)]
struct Rig {
    count: Option<usize>,
    anchor: Option<usize>,
    head: Option<usize>,
    torso: [Option<usize>; 4],
    arms: [Option<Arm>; 2],
    owned: HashSet<usize>,
    arm_ik: Vec<(String, usize)>,
    floor: f32,
    height: f32,
}

impl Rig {
    fn ensure(&mut self, bones: &BoneManager) {
        if self.count == Some(bones.bone_count()) { return; }
        *self = Self::default();
        self.count = Some(bones.bone_count());
        self.head = find_bone(bones, &["頭", "head", "Head"]);
        self.torso = [
            find_bone(bones, &["下半身", "hips", "Hips", "pelvis"]),
            find_bone(bones, &["上半身", "spine", "Spine"]),
            find_bone(bones, &["上半身2", "chest", "Chest"]),
            find_bone(bones, &["上半身3", "upperChest", "UpperChest"]),
        ];
        self.anchor = [find_bone(bones, &["グルーブ", "groove", "Groove"]),
            find_bone(bones, &["センター", "center", "Center"]), self.torso[0],
            find_bone(bones, &["全ての親", "root", "Root"])]
            .into_iter().flatten().find(|&anchor| self.head.is_some_and(|head| {
                parent_chain(bones, anchor, head).is_some()
                    && self.torso[0].is_none_or(|hips| hips == anchor || parent_chain(bones, anchor, hips).is_some())
            }));
        self.arms = [Arm::resolve(bones, true), Arm::resolve(bones, false)];
        let feet = [find_bone(bones, &["左足首", "leftFoot", "LeftFoot"]),
            find_bone(bones, &["右足首", "rightFoot", "RightFoot"])];
        self.floor = feet.into_iter().flatten().map(|i| bones.get_bone(i).unwrap().initial_position.y)
            .reduce(f32::min).unwrap_or(0.0).min(0.0);
        self.height = self.head.map(|i| bones.get_bone(i).unwrap().initial_position.y - self.floor)
            .unwrap_or(1.0).max(1e-3);
        self.owned.extend(self.anchor);
        self.owned.extend(self.head);
        self.owned.extend(self.torso.into_iter().flatten());
        for (side, arm) in self.arms.iter().enumerate() {
            let Some(arm) = arm else { continue; };
            let chain: HashSet<_> = arm.upper.iter().chain(arm.lower.iter()).copied().collect();
            self.owned.extend(chain.iter().copied());
            self.arm_ik.extend(bones.links().filter(|bone| bone.ik_config.as_ref().is_some_and(|ik| {
                chain.contains(&(ik.target_bone as usize)) || ik.links.iter().any(|link| chain.contains(&(link.bone_index as usize)))
            })).map(|bone| (bone.name.clone(), side)));
        }
        loop {
            let mut added = false;
            for (i, bone) in bones.links().enumerate() {
                if bone.append_config.as_ref().is_some_and(|a| self.owned.contains(&(a.parent as usize))) {
                    added |= self.owned.insert(i);
                }
            }
            if !added { break; }
        }
    }
}

#[derive(Debug)]
pub(crate) struct DesktopPose {
    input: Option<Input>,
    last_sample: Option<i64>,
    locomotion: VrLocomotion,
    rig: Rig,
    weight: f32,
    arm_weights: [f32; 2],
    hand_offsets: [Option<Vec3>; 2],
    arm_rotations: [Vec<Quat>; 2],
    time: f64,
    advance_dt: f32,
    vertical_shift: f32,
    crouch_weight: f32,
    flight_enabled: bool,
    swim_enabled: bool,
}

impl Default for DesktopPose {
    fn default() -> Self {
        let mut locomotion = VrLocomotion::default();
        locomotion.set_desktop_water();
        Self { input: None, last_sample: None, locomotion, rig: Rig::default(),
            weight: 0.0, arm_weights: [0.0; 2], hand_offsets: [None; 2], time: 0.0,
            arm_rotations: [Vec::new(), Vec::new()],
            advance_dt: 0.0, vertical_shift: 0.0, crouch_weight: 0.0, flight_enabled: true, swim_enabled: true }
    }
}

impl DesktopPose {
    pub fn set_input(&mut self, sample: i64, enabled: bool, mode: i32, values: &[f32; 14]) {
        let input = enabled.then(|| Input::from_packet(sample, mode, values)).flatten();
        if input.is_none() { self.reset(); }
        self.input = input;
    }

    pub fn set_options(&mut self, flight: bool, swim: bool, tilt: f32) {
        self.flight_enabled = flight;
        self.swim_enabled = swim;
        self.locomotion.set_options(flight, swim, tilt);
    }

    pub fn reset(&mut self) {
        self.input = None;
        self.last_sample = None;
        self.locomotion.reset();
        self.weight = 0.0;
        self.arm_weights = [0.0; 2];
        self.hand_offsets = [None; 2];
        self.arm_rotations.iter_mut().for_each(Vec::clear);
        self.time = 0.0;
        self.advance_dt = 0.0;
        self.vertical_shift = 0.0;
        self.crouch_weight = 0.0;
    }

    pub fn controls_bone(&self, index: usize) -> bool {
        self.is_active()
            && (self.rig.owned.contains(&index) || self.locomotion.controls_bone(index))
    }

    pub fn is_active(&self) -> bool { self.input.is_some() && self.weight > 1e-4 }

    pub fn prepare(&mut self, bones: &mut BoneManager) {
        let Some(input) = self.input else { return; };
        self.rig.ensure(bones);
        self.advance_dt = if self.last_sample == Some(input.sample) { 0.0 } else { input.dt };
        self.last_sample = Some(input.sample);
        let blend = 1.0 - (-self.advance_dt / 0.12).exp();
        self.weight += (1.0 - self.weight) * blend;
        self.time += f64::from(self.advance_dt);
        let crouch_target = if input.crouching && input.grounded { 1.0 } else { 0.0 };
        self.crouch_weight += (crouch_target - self.crouch_weight) * blend;
        for side in 0..2 {
            // Necessary item actions take precedence immediately; returning to
            // the procedural arm eases in instead of snapping back on release.
            if input.arm_weights[side] < self.arm_weights[side] {
                self.arm_weights[side] = input.arm_weights[side];
            } else {
                self.arm_weights[side] += (input.arm_weights[side] - self.arm_weights[side]) * blend;
            }
        }
        let mut mode = input.mode;
        let mut velocity = input.velocity;
        let water = matches!(mode, VrMovementMode::Swim | VrMovementMode::Water);
        let shallow = input.water_surface.is_none_or(|surface| surface < self.rig.height * 0.65);
        if (mode == VrMovementMode::Water && input.grounded && shallow)
            || (water && input.water_surface.is_none()) { mode = VrMovementMode::Ground; }
        if (!self.flight_enabled && matches!(mode, VrMovementMode::Flight | VrMovementMode::Glide))
            || (!self.swim_enabled && water) {
            mode = VrMovementMode::Ground;
            velocity = Vec3::ZERO;
        }
        self.locomotion.set_tracking_scale(input.units_per_world);
        self.locomotion.set_view_rotation(Some(input.view));
        self.locomotion.set_input(VrLocomotionInput { sample_id: input.sample, velocity,
            turn_rate: input.turn, allowed: true, mode, crouching: input.crouching });
        self.locomotion.prepare(bones, self.advance_dt);
        for (name, side) in &self.rig.arm_ik {
            if self.arm_weights[*side] > 1e-4 { bones.set_ik_enabled_by_name(name, false); }
        }
    }

    pub fn apply(&mut self, bones: &mut BoneManager) {
        let Some(input) = self.input else { return; };
        if self.weight <= 1e-4 { return; }
        let body_rotation = self.locomotion.body_rotation()
            * Quat::from_rotation_x(self.crouch_weight * 0.14);
        if let (Some(anchor), Some(head)) = (self.rig.anchor, self.rig.head) {
            let head_rotation = bones.get_global_transform(head).to_scale_rotation_translation().1;
            let pivot = position(bones, head);
            let tilt = Quat::IDENTITY.angle_between(body_rotation);
            let prone = smooth_range(20.0_f32.to_radians(), 60.0_f32.to_radians(), tilt);
            let sink = if self.swim_enabled && matches!(input.mode, VrMovementMode::Swim | VrMovementMode::Water) {
                let surface_sink = input.water_surface.map(|surface| {
                    let top = self.rig.torso.into_iter().flatten().map(|index| {
                        (pivot + body_rotation * (position(bones, index) - pivot)).y
                    }).fold(pivot.y, f32::max);
                    let diving = (-input.velocity.y / input.units_per_world).clamp(0.0, 1.0);
                    // The head JOINT lies below the visible crown/eyes. Keeping
                    // that joint just beneath the surface also keeps a prone
                    // chest/hip line immersed instead of hovering above water.
                    -(top - (surface + self.rig.floor - self.rig.height * (0.02 + 0.08 * diving))).max(0.0)
                        * prone
                }).unwrap_or(0.0);
                // Fully submerged swimmers also use the game's low, prone
                // silhouette. A high water surface must not leave the whole
                // horizontal body pivoting at standing head height.
                let prone_sink = if input.mode == VrMovementMode::Swim {
                    -self.rig.height * 0.72 * prone
                } else { 0.0 };
                surface_sink.min(prone_sink)
            } else { 0.0 };
            let shift = sink - self.crouch_weight * self.rig.height * 0.15;
            self.vertical_shift += (shift - self.vertical_shift) * (1.0 - (-self.advance_dt / 0.16).exp());
            let transform = bones.get_global_transform(anchor);
            let (_, rotation, translation) = transform.to_scale_rotation_translation();
            bones.set_global_transform(anchor, Mat4::from_rotation_translation(
                body_rotation * rotation,
                pivot + body_rotation * (translation - pivot) + Vec3::Y * self.vertical_shift));
            // Preserve the ordinary head-look animation. No desktop camera or
            // tracked head translation is involved in this branch.
            set_world_rotation(bones, head, head_rotation);
        }
        self.locomotion.apply(bones);
        let (phase, air_phase, moving, velocity, modes) = self.locomotion.arm_motion();
        let water_weight = if self.swim_enabled { modes[3] + modes[5] } else { 0.0 };
        for side in 0..2 {
            let Some(arm) = &self.rig.arms[side] else { continue; };
            let strength = self.weight * self.arm_weights[side];
            if strength <= 1e-4 {
                self.hand_offsets[side] = None;
                self.arm_rotations[side].clear();
                continue;
            }
            let original: Vec<_> = arm.upper.iter().chain(arm.lower.iter().skip(1))
                .map(|&index| (index, bones.get_bone(index).unwrap().animation_rotate)).collect();
            // Solve from an authored arm frame, not the arbitrary shortest arc
            // out of a T-pose. In idle.vmd the elbow pole is behind the wrist
            // axis, with the FOREARM curling forwards. The previous +forward
            // pole put the elbow in front and made the forearm bend backwards.
            arm.pose_reference(bones, 0.0);
            let bend = arm.reference_bend(bones);
            arm.pose_reference(bones, water_weight.clamp(0.0, 1.0));
            let origin = position(bones, arm.upper[0]);
            let length = arm.length();
            let upper = bones.get_bone(arm.upper[0]).unwrap();
            let parent_rotation = upper.parent_id()
                .map(|parent| bones.get_global_transform(parent).to_scale_rotation_translation().1)
                .unwrap_or(Quat::IDENTITY);
            let basis = parent_rotation * upper.parent_rest_rotation.inverse();
            let outward = basis * arm.outward;
            let down = basis * Vec3::NEG_Y;
            let forward = basis * Vec3::Z;
            let neutral = (position(bones, *arm.lower.last().unwrap()) - origin) / length;
            let theta = std::f32::consts::TAU * (phase + side as f32 * 0.5);
            let air_theta = std::f32::consts::TAU * (air_phase + if side == 0 { 0.0 } else { 0.47 });
            let speed = Vec3::new(velocity.x, 0.0, velocity.z).length() / self.rig.height;
            let breathing = ((self.time * 1.41 + side as f64 * 0.7).sin() * 0.002) as f32;
            let travel = Vec3::new(velocity.x, 0.0, velocity.z).try_normalize().unwrap_or(Vec3::Z);
            let walk = neutral + down * breathing + (basis * travel * theta.cos()
                + outward * (theta.sin() * 0.05)) * (speed * 0.22).min(0.30) * moving;
            let flight = neutral * 0.97 + outward * (0.045 + air_theta.sin() * 0.012)
                - forward * (0.07 + air_theta.cos() * 0.015);
            let falling = neutral * 0.95 + outward * 0.10 + forward * 0.12;
            let glide = neutral * 0.85 + outward * 0.20 + forward * 0.04;
            let mut offset = walk * (1.0 - modes[1] - modes[2] - modes[4]).clamp(0.0, 1.0)
                + flight * modes[1] + falling * modes[2] + glide * modes[4];
            let surface = input.water_surface.map(|surface| surface + self.rig.floor);
            let wet_top = position(bones, arm.lower[0]).y
                .max(position(bones, *arm.lower.last().unwrap()).y);
            let access = surface.map(|surface| smooth_range(length * 0.025,
                length * 0.15, surface - wet_top)).unwrap_or(0.0) * water_weight;
            if access > 1e-4 {
                // swim.vmd keeps the upper arms at the sides for the whole
                // loop. Preserve that silhouette, including while suspended;
                // only immersed forearms/hands make a slow, shallow scull.
                let theta = (std::f64::consts::TAU * (self.time * 0.36 + side as f64 * 0.43)
                    + (self.time * 0.67).sin() * 0.12) as f32;
                let amplitude = 0.016 + (speed / (1.0 + speed)) * 0.010;
                let scull = neutral * 0.994
                    + outward * (theta.sin() * amplitude + (2.0 * theta + 0.4).sin() * 0.003)
                    + forward * (theta.cos() * amplitude);
                offset = offset.lerp(scull, access);
            }
            let desired = offset * length;
            let current = self.hand_offsets[side].unwrap_or(desired);
            // Walking must stay opposite the stepping leg instead of lagging
            // half a stride. Slow water sculling permits a softer response.
            let hand_damping = 0.04 + water_weight * 0.10;
            let smoothed = current.lerp(desired, 1.0 - (-self.advance_dt / hand_damping).exp());
            self.hand_offsets[side] = Some(smoothed);
            let mut target = origin + smoothed;
            if access > 1e-4 {
                if let Some(constrained) = surface.and_then(|surface| submerged_target(origin, target, surface, length)) {
                    target = constrained;
                }
            }
            // Keep the idle reference pole even as the swimming arm straightens,
            // so a degenerate straight chain cannot flip its elbow or hand roll.
            arm.solve(bones, target, bend, 1.0);
            let rotations = &mut self.arm_rotations[side];
            if rotations.len() != original.len() {
                *rotations = original.iter().map(|(index, _)| bones.get_bone(*index).unwrap().animation_rotate).collect();
            }
            for (joint, (index, before)) in original.into_iter().enumerate() {
                let after = bones.get_bone(index).unwrap().animation_rotate;
                // Near a straight elbow, tiny target distances can produce
                // large angular changes. Bound the actual joint result as well
                // as the hand path, once per sample, before action blending.
                let angle = rotations[joint].angle_between(after);
                let damping = 0.02 + water_weight * 0.05;
                let angular_speed = 6.0 - water_weight * 2.0;
                let blend = (1.0 - (-self.advance_dt / damping).exp())
                    .min(if angle > 1e-5 { self.advance_dt * angular_speed / angle } else { 1.0 });
                rotations[joint] = rotations[joint].slerp(after, blend).normalize();
                bones.set_bone_rotation(index, before.slerp(rotations[joint], strength).normalize());
                bones.update_single_bone_global(index);
            }
        }
        bones.update_transforms(false);
        self.advance_dt = 0.0;
    }
}

fn position(bones: &BoneManager, index: usize) -> Vec3 {
    bones.get_global_transform(index).w_axis.truncate()
}

fn smooth_range(low: f32, high: f32, value: f32) -> f32 {
    let t = ((value - low) / (high - low)).clamp(0.0, 1.0);
    t * t * (3.0 - 2.0 * t)
}

fn submerged_target(origin: Vec3, mut target: Vec3, surface: f32, length: f32) -> Option<Vec3> {
    let ceiling = surface - length * 0.06;
    let reach = length * 0.975;
    if origin.y - ceiling > reach { return None; }
    target.y = target.y.min(ceiling).max(origin.y - reach);
    let dy = target.y - origin.y;
    let planar = Vec3::new(target.x - origin.x, 0.0, target.z - origin.z)
        .clamp_length_max((reach * reach - dy * dy).max(0.0).sqrt());
    Some(origin + planar + Vec3::Y * dy)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::skeleton::{BoneLink, BoneFlags, IkConfig, IkLink};

    fn add(bones: &mut BoneManager, name: &str, parent: usize, point: Vec3) -> usize {
        let mut bone = BoneLink::new(name.into());
        bone.parent_index = if parent == usize::MAX { -1 } else { parent as i32 };
        bone.initial_position = point;
        let index = bones.bone_count();
        bones.add_bone(bone);
        index
    }

    fn skeleton(scale: f32) -> BoneManager {
        let mut bones = BoneManager::new();
        let root = add(&mut bones, "root", usize::MAX, Vec3::ZERO);
        let center = add(&mut bones, "center", root, Vec3::Y * scale);
        let hips = add(&mut bones, "hips", center, Vec3::Y * scale);
        let chest = add(&mut bones, "spine", hips, Vec3::new(0.0, 1.3, 0.0) * scale);
        let neck = add(&mut bones, "neck", chest, Vec3::new(0.0, 1.56, 0.0) * scale);
        add(&mut bones, "head", neck, Vec3::Y * 1.7 * scale);
        for (side, sign) in [("left", 1.0), ("right", -1.0)] {
            let socket = add(&mut bones, &format!("{side}Shoulder"), chest, Vec3::new(sign * 0.20, 1.45, 0.0) * scale);
            let shoulder = add(&mut bones, &format!("{side}UpperArm"), socket, Vec3::new(sign * 0.20, 1.45, 0.0) * scale);
            let elbow = add(&mut bones, &format!("{side}LowerArm"), shoulder, Vec3::new(sign * 0.50, 1.45, 0.0) * scale);
            let helper = add(&mut bones, &format!("{side}_twist"), elbow, Vec3::new(sign * 0.60, 1.45, 0.0) * scale);
            let hand = add(&mut bones, &format!("{side}Hand"), helper, Vec3::new(sign * 0.80, 1.45, 0.0) * scale);
            add(&mut bones, &format!("{side}Index"), hand, Vec3::new(sign * 0.88, 1.45, 0.0) * scale);
            let thigh = add(&mut bones, &format!("{side}UpperLeg"), hips, Vec3::new(sign * 0.12, 1.0, 0.0) * scale);
            let knee = add(&mut bones, &format!("{side}LowerLeg"), thigh, Vec3::new(sign * 0.12, 0.55, 0.03) * scale);
            let foot = add(&mut bones, &format!("{side}Foot"), knee, Vec3::new(sign * 0.12, 0.08, 0.0) * scale);
            add(&mut bones, &format!("{side}Toes"), foot, Vec3::new(sign * 0.12, 0.01, 0.14) * scale);
            let mut ik = BoneLink::new(format!("{side}ArmIK"));
            ik.parent_index = root as i32;
            ik.initial_position = Vec3::new(sign * 0.80, 1.45, 0.0) * scale;
            ik.flags |= BoneFlags::IK;
            ik.ik_config = Some(IkConfig { target_bone: hand as i32, iterations: 5,
                limit_angle: 0.5, links: vec![IkLink { bone_index: elbow as i32,
                    has_limits: false, limit_min: Vec3::ZERO, limit_max: Vec3::ZERO }] });
            bones.add_bone(ik);
        }
        bones.build_hierarchy();
        bones.begin_update();
        bones.update_transforms(false);
        bones
    }

    fn packet(velocity: Vec3) -> [f32; 14] {
        [velocity.x, velocity.y, velocity.z, 0.0, 0.0, 0.0, 1.0, f32::NAN,
            1.0, 1.0, 1.0 / 90.0, 1.0, 0.0, 0.0]
    }

    fn frame(state: &mut DesktopPose, bones: &mut BoneManager, id: i64, mode: VrMovementMode, p: &[f32; 14]) {
        bones.begin_update();
        bones.reset_all_ik_enabled();
        let head = bones.find_bone_by_name("head").unwrap();
        // A nonzero authored look and nontrivial parent rotation exercise the
        // global-to-local conversion, rather than testing identity-only IK.
        bones.set_bone_rotation(head, Quat::from_rotation_y(0.24) * Quat::from_rotation_x(-0.16));
        bones.set_bone_rotation(0, Quat::from_rotation_y(0.12));
        state.set_input(id, true, mode as i32, p);
        state.prepare(bones);
        bones.update_transforms(false);
        state.apply(bones);
    }

    fn point(bones: &BoneManager, name: &str) -> Vec3 {
        position(bones, bones.find_bone_by_name(name).unwrap())
    }

    fn assert_segments(bones: &BoneManager, tolerance: f32) {
        for (index, bone) in bones.links().enumerate() {
            if bone.name == "center" || bone.name.ends_with("IK") { continue; }
            let Some(parent) = bone.parent_id() else { continue; };
            let rest = bone.initial_position.distance(bones.get_bone(parent).unwrap().initial_position);
            let actual = position(bones, index).distance(position(bones, parent));
            assert!((actual - rest).abs() < tolerance, "{} length {actual} != {rest}", bone.name);
            assert!(bones.get_global_transform(index).is_finite(), "{} has nonfinite matrix", bone.name);
        }
    }

    #[test]
    fn standing_desktop_arms_relax_from_t_pose_without_stretching_helpers() {
        for scale in [0.3, 1.0, 12.5] {
            let mut bones = skeleton(scale);
            let mut state = DesktopPose::default();
            let p = packet(Vec3::ZERO);
            for id in 0..180 { frame(&mut state, &mut bones, id, VrMovementMode::Ground, &p); }
            for side in ["left", "right"] {
                let hand = point(&bones, &format!("{side}Hand"));
                let shoulder = point(&bones, &format!("{side}UpperArm"));
                assert!(shoulder.y - hand.y > scale * 0.47);
                assert!((hand.x - shoulder.x).abs() < scale * 0.23);
                let elbow = point(&bones, &format!("{side}LowerArm"));
                let inverse_body = Quat::from_rotation_y(-0.12);
                assert!((inverse_body * (elbow - shoulder)).z < -scale * 0.025,
                    "idle.vmd places the elbow behind the shoulder, not in front");
                assert!((inverse_body * (hand - elbow)).z > scale * 0.025,
                    "idle.vmd forearm should flex forwards, not backwards: {:?} at scale {scale}", inverse_body * (hand - elbow));
            }
            assert_segments(&bones, scale * 2e-4);
        }
    }

    #[test]
    fn wading_does_not_swim_in_air_but_deep_water_strokes_stay_submerged() {
        let mut shallow = DesktopPose::default();
        let mut deep = DesktopPose::default();
        let mut shallow_bones = skeleton(1.0);
        let mut deep_bones = skeleton(1.0);
        let mut p = packet(Vec3::ZERO);
        p[7] = 0.85;
        let mut deep_p = p;
        deep_p[7] = 1.58;
        deep_p[11] = 0.0;
        let mut shallow_max = f32::NEG_INFINITY;
        let mut shallow_min = f32::INFINITY;
        let mut deep_extent = (f32::INFINITY, f32::NEG_INFINITY);
        for id in 0..540 {
            frame(&mut shallow, &mut shallow_bones, id, VrMovementMode::Water, &p);
            frame(&mut deep, &mut deep_bones, id, VrMovementMode::Water, &deep_p);
            if id > 180 {
                let hand = point(&shallow_bones, "leftHand");
                shallow_min = shallow_min.min(hand.y); shallow_max = shallow_max.max(hand.y);
                for side in ["left", "right"] {
                    let hand = point(&deep_bones, &format!("{side}Hand"));
                    assert!(hand.y < deep_p[7] - 0.025, "wet stroke escaped surface: {hand:?}");
                    let elbow = point(&deep_bones, &format!("{side}LowerArm"));
                    assert!(elbow.y <= deep_p[7] + 1e-3, "wet elbow escaped surface: {elbow:?}");
                }
                let hand = point(&deep_bones, "leftHand");
                deep_extent.0 = deep_extent.0.min(hand.z); deep_extent.1 = deep_extent.1.max(hand.z);
                assert_segments(&deep_bones, 2e-4);
            }
        }
        assert!(shallow_max - shallow_min < 0.02, "waist-deep idle must not make airborne circles");
        let movement = deep_extent.1 - deep_extent.0;
        assert!(movement > 0.006 && movement < 0.08,
            "deep-water arms must make a small side scull, measured {movement}");
    }

    #[test]
    fn duplicate_samples_and_paused_frames_do_not_advance_pose() {
        let mut state = DesktopPose::default();
        let mut bones = skeleton(1.0);
        let mut p = packet(Vec3::new(0.2, 0.0, 2.0));
        p[7] = 2.0; p[11] = 0.0;
        for id in 0..160 { frame(&mut state, &mut bones, id, VrMovementMode::Swim, &p); }
        let transforms: Vec<_> = bones.links().map(|b| b.local_to_world).collect();
        let time = state.time;
        for _ in 0..6 { frame(&mut state, &mut bones, 159, VrMovementMode::Swim, &p); }
        assert_eq!(state.time, time);
        for (i, previous) in transforms.iter().enumerate() {
            assert!(bones.get_global_transform(i).abs_diff_eq(*previous, 2e-5), "duplicate moved bone {i}");
        }
        p[10] = 0.0;
        for id in 160..180 { frame(&mut state, &mut bones, id, VrMovementMode::Swim, &p); }
        assert_eq!(state.time, time);
        for (i, previous) in transforms.iter().enumerate() {
            assert!(bones.get_global_transform(i).abs_diff_eq(*previous, 2e-5), "pause moved bone {i}");
        }
    }

    #[test]
    fn descend_and_ascend_follow_gaze_without_changing_vr_limits() {
        let mut rotations = Vec::new();
        for y in [-2.0, 2.0] {
            let mut bones = skeleton(1.0);
            let mut state = DesktopPose::default();
            let velocity = Vec3::new(0.0, y, 2.5);
            let mut p = packet(velocity);
            p[5] = (-y).atan2(2.5); p[7] = 4.0; p[11] = 0.0;
            for id in 0..360 { frame(&mut state, &mut bones, id, VrMovementMode::Swim, &p); }
            rotations.push(state.locomotion.body_rotation() * Vec3::Y);
            assert_segments(&bones, 2e-4);
            let look = bones.get_global_transform(bones.find_bone_by_name("head").unwrap()).to_scale_rotation_translation().1;
            let expected = Quat::from_rotation_y(0.12) * Quat::from_rotation_y(0.24) * Quat::from_rotation_x(-0.16);
            assert!(look.abs_diff_eq(expected, 2e-4), "body tilt changed desktop look");
        }
        assert!(rotations[0].y < -0.2, "descent must pitch below horizontal: {:?}", rotations[0]);
        assert!(rotations[1].y > 0.2, "ascent must pitch above horizontal: {:?}", rotations[1]);
        let mut vr = VrLocomotion::default();
        let mut vr_bones = skeleton(1.0);
        vr.set_tracking_scale(1.0);
        vr.set_view_rotation(Some(Quat::from_rotation_y(std::f32::consts::PI)
            * Quat::from_rotation_x(-0.675)));
        for id in 0..360 {
            vr.set_input(VrLocomotionInput { sample_id: id, velocity: Vec3::new(0.0, -2.0, 2.5),
                turn_rate: 0.0, allowed: true, mode: VrMovementMode::Swim, crouching: false });
            vr.prepare(&mut vr_bones, 1.0 / 90.0);
        }
        assert!((vr.body_rotation() * Vec3::Y).y > 0.0, "real VR comfort limit changed");
    }

    #[test]
    fn crouching_lowers_body_while_feet_remain_planted() {
        let mut bones = skeleton(1.0);
        let mut state = DesktopPose::default();
        let mut p = packet(Vec3::ZERO);
        for id in 0..180 { frame(&mut state, &mut bones, id, VrMovementMode::Ground, &p); }
        let height = point(&bones, "head").y;
        p[12] = 1.0;
        let mut previous = height;
        for id in 180..360 {
            frame(&mut state, &mut bones, id, VrMovementMode::Ground, &p);
            let now = point(&bones, "head").y;
            assert!((now - previous).abs() < 0.025, "crouch snapped");
            previous = now;
        }
        assert!(height - point(&bones, "head").y > 0.23);
        assert!((point(&bones, "leftFoot").y - 0.08).abs() < 0.01);
        assert!((point(&bones, "rightFoot").y - 0.08).abs() < 0.01);
        assert_segments(&bones, 2e-4);
    }

    #[test]
    fn item_action_releases_only_requested_arm_and_invalid_input_resets() {
        let mut bones = skeleton(1.0);
        let mut state = DesktopPose::default();
        let mut p = packet(Vec3::ZERO);
        for id in 0..180 { frame(&mut state, &mut bones, id, VrMovementMode::Ground, &p); }
        p[8] = 0.0;
        frame(&mut state, &mut bones, 180, VrMovementMode::Ground, &p);
        assert_eq!(state.arm_weights[0], 0.0);
        assert!(state.arm_weights[1] > 0.99);
        let left = bones.find_bone_by_name("leftUpperArm").unwrap();
        assert!(bones.get_bone(left).unwrap().animation_rotate.abs_diff_eq(Quat::IDENTITY, 1e-5));
        p[1] = f32::NAN;
        state.set_input(181, true, VrMovementMode::Ground as i32, &p);
        assert!(state.input.is_none());
        assert_eq!(state.weight, 0.0);
        assert!(!state.controls_bone(left));
    }

    #[test]
    fn underwater_projection_never_pulls_to_an_unreachable_surface() {
        let origin = Vec3::new(0.0, 1.5, 0.0);
        assert!(submerged_target(origin, origin + Vec3::X, 0.2, 0.6).is_none());
        for surface in [1.0, 1.3, 1.7] {
            let target = submerged_target(origin, origin + Vec3::new(2.0, 0.4, 1.0), surface, 0.6).unwrap();
            assert!(target.y < surface);
            assert!(target.distance(origin) <= 0.6 * 0.975 + 1e-5);
        }
    }

    #[test]
    fn arms_counter_swing_legs_forward_backward_and_strafing() {
        for direction in [Vec3::Z, Vec3::NEG_Z, Vec3::X, Vec3::NEG_X] {
            let mut state = DesktopPose::default();
            let mut bones = skeleton(1.0);
            let p = packet(direction * 2.0);
            let mut samples = Vec::new();
            for id in 0..540 {
                frame(&mut state, &mut bones, id, VrMovementMode::Ground, &p);
                if id > 180 {
                    let arm = (point(&bones, "leftHand") - point(&bones, "leftUpperArm")).dot(direction);
                    let foot = (point(&bones, "leftFoot") - point(&bones, "leftUpperLeg")).dot(direction);
                    samples.push((arm, foot));
                    assert_segments(&bones, 2e-4);
                }
            }
            let count = samples.len() as f32;
            let mean_arm = samples.iter().map(|s| s.0).sum::<f32>() / count;
            let mean_leg = samples.iter().map(|s| s.1).sum::<f32>() / count;
            let covariance = samples.iter().map(|s| (s.0 - mean_arm) * (s.1 - mean_leg)).sum::<f32>() / count;
            assert!(covariance < -0.001, "same-side arm/leg synchronize for {direction:?}: {covariance}");
        }
    }

    #[test]
    fn surface_swimming_drops_the_torso_to_water_instead_of_floating_above_it() {
        for surface in [0.6, 4.0] {
            let mut state = DesktopPose::default();
            let mut bones = skeleton(1.0);
            let mut p = packet(Vec3::Z * 3.5);
            p[7] = surface; p[11] = 0.0;
            for id in 0..540 { frame(&mut state, &mut bones, id, VrMovementMode::Swim, &p); }
            assert!(point(&bones, "head").y <= 0.52, "prone head kept standing height: {:?}", point(&bones, "head"));
            assert!(point(&bones, "hips").y < p[7]);
            assert!(point(&bones, "leftHand").y < p[7]);
            assert!(point(&bones, "rightHand").y < p[7]);
            assert_segments(&bones, 2e-4);
        }
    }

    fn reference_animation(name: &str) -> crate::VmdAnimation {
        crate::VmdAnimation::load(std::path::Path::new(env!("CARGO_MANIFEST_DIR"))
            .join("../common/src/main/resources/assets/mmdskin/default_anim").join(name)).unwrap()
    }

    fn arm_rest(bones: &mut BoneManager, shoulder_degrees: f32, upper_degrees: f32) {
        for (side, sign) in [("left", 1.0), ("right", -1.0)] {
            for (suffix, degrees) in [("Shoulder", shoulder_degrees), ("UpperArm", upper_degrees)] {
                let i = bones.find_bone_by_name(&format!("{side}{suffix}")).unwrap();
                bones.get_bone_mut(i).unwrap().rest_rotation = Quat::from_rotation_z(degrees.to_radians() * sign);
            }
        }
        for i in 0..bones.bone_count() {
            if let Some(parent) = bones.get_bone(i).unwrap().parent_id() {
                let parent = bones.get_bone(parent).unwrap();
                let inherited = parent.parent_rest_rotation * parent.rest_rotation;
                bones.get_bone_mut(i).unwrap().parent_rest_rotation = inherited;
            }
        }
    }

    #[test]
    fn reference_quaternions_match_real_bundled_vmd_and_fk_preserves_its_arm_plane() {
        let idle = reference_animation("idle.vmd");
        let swim = reference_animation("swim.vmd");
        for (reference, animation) in [(IDLE_ARMS, &idle), (SWIM_ARMS, &swim)] {
            for (side, prefix) in ["左", "右"].into_iter().enumerate() {
                for (joint, suffix) in ["腕", "ひじ", "手首"].into_iter().enumerate() {
                    let actual = animation.get_bone_transform(&format!("{prefix}{suffix}"), 0, 0.0).orientation;
                    assert!(reference[side][joint].normalize().dot(actual).abs() > 1.0 - 1e-6);
                }
            }
        }
        // A 35-degree rest may live on the upper arm, or be distributed across
        // a shoulder/helper parent. Use the actual loader FK in both cases.
        for (shoulder, upper) in [(0.0, -35.0), (-10.0, -25.0), (10.0, -45.0)] {
            let mut actual = skeleton(1.0);
            let mut expected = skeleton(1.0);
            arm_rest(&mut actual, shoulder, upper);
            arm_rest(&mut expected, shoulder, upper);
            let mut state = DesktopPose::default();
            let p = packet(Vec3::ZERO);
            for id in 0..360 { frame(&mut state, &mut actual, id, VrMovementMode::Ground, &p); }
            expected.begin_update();
            expected.set_bone_rotation(0, Quat::from_rotation_y(0.12));
            for (side, prefix) in [("left", "左"), ("right", "右")] {
                for (suffix, track) in [("UpperArm", "腕"), ("LowerArm", "ひじ"), ("Hand", "手首")] {
                    let i = expected.find_bone_by_name(&format!("{side}{suffix}")).unwrap();
                    expected.set_bone_rotation(i, idle.get_bone_transform(&format!("{prefix}{track}"), 0, 0.0).orientation);
                }
            }
            // Arm IK targets intentionally describe the original bind, so the
            // authored comparison must leave those optional IK solvers off.
            expected.set_ik_enabled_by_name("leftArmIK", false);
            expected.set_ik_enabled_by_name("rightArmIK", false);
            expected.update_transforms(false);
            for side in ["left", "right"] {
                let resolved = Arm::resolve(&actual, side == "left").unwrap();
                assert!(resolved.rest_adjustment.abs_diff_eq(Quat::IDENTITY, 1e-5), "parent rest was applied twice");
                for suffix in ["LowerArm", "Hand"] {
                    let name = format!("{side}{suffix}");
                    assert!(point(&actual, &name).distance(point(&expected, &name)) < 0.005,
                        "procedural idle must agree with actual VMD FK: {name}, shoulder={shoulder}");
                    let i = actual.find_bone_by_name(&name).unwrap();
                    let a = actual.get_global_transform(i).to_scale_rotation_translation().1;
                    let b = expected.get_global_transform(i).to_scale_rotation_translation().1;
                    assert!(a.dot(b).abs() > 0.999, "reference wrist/forearm roll changed: {name}");
                }
            }
            assert_segments(&actual, 2e-4);
        }
    }

    #[test]
    fn partial_arm_weight_blends_each_joint_once_and_preserves_authored_roll() {
        let mut full = DesktopPose::default();
        let mut partial = DesktopPose::default();
        let mut a = skeleton(1.0);
        let mut b = skeleton(1.0);
        let p = packet(Vec3::ZERO);
        let mut reduced = p;
        reduced[8] = 0.35;
        for id in 0..360 {
            frame(&mut full, &mut a, id, VrMovementMode::Ground, &p);
            frame(&mut partial, &mut b, id, VrMovementMode::Ground, &reduced);
        }
        for name in ["leftUpperArm", "leftLowerArm", "left_twist", "leftHand"] {
            let index = a.find_bone_by_name(name).unwrap();
            let expected = Quat::IDENTITY.slerp(a.get_bone(index).unwrap().animation_rotate, 0.35);
            let actual = b.get_bone(index).unwrap().animation_rotate;
            assert!(expected.abs_diff_eq(actual, 2e-5), "joint blended twice: {name}");
        }
    }

    #[test]
    fn side_sculling_is_small_continuous_and_does_not_flip_elbows_across_waterline() {
        for scale in [0.35, 1.0, 12.5] {
            for (shoulder, upper) in [(0.0, 0.0), (-10.0, -25.0), (5.0, -45.0)] {
                let mut bones = skeleton(scale);
                arm_rest(&mut bones, shoulder, upper);
                let mut state = DesktopPose::default();
                let mut p = packet(Vec3::ZERO);
                p[6] = scale; p[11] = 0.0;
                let mut previous: Option<[Quat; 4]> = None;
                for id in 0..720 {
                    p[7] = (1.22 + 0.36 * (id as f32 * 0.008).sin()) * scale;
                    frame(&mut state, &mut bones, id, VrMovementMode::Water, &p);
                    let names = ["leftUpperArm", "leftLowerArm", "rightUpperArm", "rightLowerArm"];
                    let rotations = names.map(|name| bones.get_bone(bones.find_bone_by_name(name).unwrap()).unwrap().animation_rotate);
                    if id > 180 {
                        if let Some(old) = previous {
                            for joint in 0..4 {
                                assert!(old[joint].dot(rotations[joint]).abs() > 0.998,
                                    "elbow/arm snapped near waterline: {} frame={id} scale={scale} rest={shoulder}/{upper} angle={} old={:?} new={:?}",
                                    names[joint], old[joint].angle_between(rotations[joint]), old[joint], rotations[joint]);
                            }
                        }
                        for side in ["left", "right"] {
                            let shoulder = point(&bones, &format!("{side}UpperArm"));
                            let hand = point(&bones, &format!("{side}Hand"));
                            let down = state.locomotion.body_rotation() * Vec3::NEG_Y;
                            assert!((hand - shoulder).dot(down) > scale * 0.45, "arm left body side");
                        }
                        assert_segments(&bones, scale * 2e-4);
                    }
                    previous = Some(rotations);
                }
            }
        }
    }
}
