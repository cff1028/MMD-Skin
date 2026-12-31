use crate::animation::{AnimationLayerManager, VmdAnimation};
use crate::morph::MorphManager;
use crate::physics::MMDPhysics;
use crate::skeleton::BoneManager;
use crate::vr::{DesktopPose, VrDebugState, VrFingers, VrIkSolver, VrLocomotion, VrLocomotionInput, VrMovementMode, VrTrackingFrame};
use crate::vrm_runtime::{
    pmx_controller_hand_tracking_calibration, resolve_java_tracking_frame_for_model,
    resolve_tracking_frame_for_model, vivecraft_body_tracking_calibration,
    vrm_controller_hand_tracking_calibration, ArmIkCalibration, BodyTrackingCalibration,
    HandTrackingCalibration, TrackedPose, VrmModelRuntimeState, VrmRuntimeInput, VrmRuntimeOutput,
    VrmTrackingInput,
};
use glam::{Mat4, Quat, Vec2, Vec3, Vec4};
use rayon::prelude::*;
use std::collections::{HashMap, HashSet};
use std::sync::Arc;
use std::time::{SystemTime, UNIX_EPOCH};

use super::VrmExtensions;
use super::{MmdMaterial, RuntimeVertex, SubMesh, VertexWeight};

thread_local! {
    static PRNG_STATE: std::cell::Cell<u32> = std::cell::Cell::new(0);
}

#[derive(Clone, Copy, Debug, Default)]
pub struct ModelVrDebugSnapshot {
    pub head_local_model: Vec3,
    pub body_anchor_model: Vec3,
    pub left_palm_target_model: Vec3,
    pub right_palm_target_model: Vec3,
    pub left_auto_wrist_offset_model: Vec3,
    pub right_auto_wrist_offset_model: Vec3,
    pub left_wrist_solved_model: Vec3,
    pub right_wrist_solved_model: Vec3,
    pub left_wrist_error_cm: f32,
    pub right_wrist_error_cm: f32,
}

#[derive(Clone, Copy)]
struct HandPose {
    // Mesh skinning blends affine matrices. A point offset from the wrist must
    // follow that same blend, while the item itself keeps a rigid orientation.
    affine: Mat4,
    rotation: Quat,
}

impl HandPose {
    fn solved(affine: Mat4) -> Self {
        Self { affine, rotation: Quat::from_mat4(&affine).normalize() }
    }

    fn blend(self, target: Self, weight: f32) -> Self {
        Self {
            affine: MmdModel::lerp_matrix(self.affine, target.affine, weight),
            rotation: self.rotation.slerp(target.rotation, weight),
        }
    }

    fn grip(self, offset: Vec3) -> Mat4 {
        Mat4::from_rotation_translation(self.rotation, self.affine.transform_point3(offset))
    }
}

fn rand_float() -> f32 {
    PRNG_STATE.with(|cell| {
        let mut s = cell.get();
        if s == 0 {
            s = SystemTime::now()
                .duration_since(UNIX_EPOCH)
                .unwrap_or_default()
                .subsec_nanos()
                | 1;
        }
        s ^= s << 13;
        s ^= s >> 17;
        s ^= s << 5;
        cell.set(s);
        (s as f32) / (u32::MAX as f32)
    })
}

pub struct MmdModel {
    pub name: String,
    pub vertices: Vec<RuntimeVertex>,
    pub indices: Vec<u32>,
    pub weights: Vec<VertexWeight>,
    pub materials: Vec<MmdMaterial>,
    pub submeshes: Vec<SubMesh>,
    pub texture_paths: Vec<String>,
    /// glTF UV1 and vertex colors are independent of Minecraft's light and overlay coordinates.
    pub vrm_uv1: Vec<Vec2>,
    pub vrm_colors: Vec<Vec4>,
    pub(crate) vrm_material_time: f64,
    /// Per-submesh weighted rest positions, grouped by skin bone for cheap sorting.
    pub(crate) vrm_submesh_center_weights: Option<Vec<Vec<(usize, Vec4)>>>,
    pub rigid_bodies: Vec<mmd::pmx::rigid_body::RigidBody>,
    pub joints: Vec<mmd::pmx::joint::Joint>,

    pub update_positions: Vec<Vec3>,
    pub update_normals: Vec<Vec3>,
    pub update_uvs: Vec<Vec2>,
    /// JNI expects tightly packed floats, while vector types can include alignment padding.
    pub update_positions_raw: Vec<f32>,
    pub update_normals_raw: Vec<f32>,
    pub update_uvs_raw: Vec<f32>,

    pub bone_manager: BoneManager,
    pub morph_manager: MorphManager,

    animation_layer_manager: AnimationLayerManager,

    head_angle_x: f32,
    head_angle_y: f32,
    head_angle_z: f32,
    head_bone_cached: Option<usize>,
    head_bone_searched: bool,

    eye_angle_x: f32,
    eye_angle_y: f32,
    eye_tracking_enabled: bool,
    eye_bone_left: Option<usize>,
    eye_bone_right: Option<usize>,
    eye_max_angle: f32,

    auto_blink_enabled: bool,
    blink_timer: f32,
    blink_interval: f32,
    blink_duration: f32,
    blink_phase: f32,                 // The eyes close at 0.5 and are fully open at both endpoints.
    is_blinking: bool,
    blink_morph_index: Option<usize>,

    debug_logged: bool,

    is_vrm: bool,
    vrm_runtime_state: Option<Box<VrmModelRuntimeState>>,

    model_transform: Mat4,

    physics: Option<MMDPhysics>,
    physics_enabled: bool,
    physics_bone_transforms_buf: Vec<Mat4>,

    material_visible: Vec<bool>,
    user_material_visible: Vec<bool>,

    /// Four joint indices and four weights per vertex.
    bone_indices: Vec<i32>,
    bone_weights: Vec<f32>,
    original_positions: Vec<f32>,
    original_normals: Vec<f32>,

    /// Dense XYZ offsets in morph-major order.
    gpu_morph_offsets: Vec<f32>,
    gpu_morph_weights: Vec<f32>,
    /// Map GPU slots back to morph manager indices.
    vertex_morph_indices: Vec<usize>,
    vertex_morph_count: usize,
    gpu_morph_initialized: bool,

    /// Dense UV offsets in morph-major order.
    gpu_uv_morph_offsets: Vec<f32>,
    gpu_uv_morph_weights: Vec<f32>,
    uv_morph_indices: Vec<usize>,
    uv_morph_count: usize,
    gpu_uv_morph_initialized: bool,

    /// Reuse the expanded group and flip weights for both vertex and UV morphs.
    effective_weights_buf: Vec<f32>,

    material_morph_results_flat_cache: Vec<f32>,

    vpd_bone_overrides: HashMap<usize, (Vec3, Quat)>,

    first_person_enabled: bool,
    head_bone_index: Option<usize>,
    head_submesh_flags: Vec<bool>,
    head_detection_initialized: bool,
    eye_bone_index: Option<usize>,
    eye_bone_pair: Option<(usize, usize)>,

    /// Mode 0 draws the full body, 1 the left hand and 2 the right hand.
    vr_hand_mode: u8,
    hand_submesh_flags: Vec<u8>,
    hand_detection_initialized: bool,

    vr_enabled: bool,
    vr_tracking_data: [f32; 21],
    vr_tracking_frame: Option<VrTrackingFrame>,
    vr_ik_strength: f32,
    vr_ik_solver: VrIkSolver,
    vr_debug_state: VrDebugState,
    /// Advance the gait once per Java render sample, including stereo rendering.
    vr_locomotion: VrLocomotion,
    vr_fingers: VrFingers,
    /// Desktop animation leaves VR tracking state untouched.
    desktop_pose: DesktopPose,

    transition_matrices: Vec<Mat4>,
    transition_start_hands: [HandPose; 2],
    blended_hands: Option<[HandPose; 2]>,
    transition_progress: f32,
    transition_duration: f32,
    is_transitioning: bool,
}

/// Empty Rust slices can have nonzero addresses. JNI uses zero for missing or incomplete vertex data.
fn packed_vertex_data_ptr<T>(data: &[T], vertex_count: usize, components: usize) -> *const T {
    match vertex_count.checked_mul(components) {
        Some(expected) if expected > 0 && data.len() == expected => data.as_ptr(),
        _ => std::ptr::null(),
    }
}

fn nullable_slice_ptr<T>(data: &[T]) -> *const T {
    data.first().map_or(std::ptr::null(), |first| first as *const T)
}

impl MmdModel {
    /// Copy the solved pose while preserving the destination's transforms, visibility, clocks and
    /// tracking settings.
    pub fn copy_pose_from(&mut self, source: &Self) -> bool {
        if self.name != source.name || self.is_vrm != source.is_vrm
            || self.vertices.len() != source.vertices.len()
            || self.weights.len() != source.weights.len()
            || self.materials.len() != source.materials.len()
            || self.bone_manager.bone_count() != source.bone_manager.bone_count()
            || self.morph_manager.morph_count() != source.morph_manager.morph_count()
            || !self.bone_manager.links().zip(source.bone_manager.links()).all(|(a, b)|
                a.name == b.name && a.parent_index == b.parent_index
                && a.inverse_init == b.inverse_init && a.rest_rotation == b.rest_rotation)
            || !(0..self.morph_manager.morph_count()).all(|i| {
                let a = self.morph_manager.get_morph(i).unwrap();
                let b = source.morph_manager.get_morph(i).unwrap();
                a.name == b.name && a.morph_type == b.morph_type
            })
        {
            return false;
        }
        self.bone_manager.copy_solved_pose_from(&source.bone_manager);
        self.blended_hands = source.blended_hands;
        self.morph_manager.copy_pose_from(&source.morph_manager);
        self.vrm_material_time = source.vrm_material_time;
        if let (Some(target), Some(source)) = (&mut self.vrm_runtime_state, &source.vrm_runtime_state) {
            target.output.actual_weights.clone_from(&source.output.actual_weights);
            target.output.input_weights.clone_from(&source.output.input_weights);
        }
        self.compute_and_cache_effective_weights();
        self.sync_gpu_morph_weights_from_cache();
        self.sync_gpu_uv_morph_weights_from_cache();

        // Rebuild vertex morphs from the base mesh. CPU data may be stale or already skinned, and the
        // copied skeleton already includes bone morphs.
        self.update_positions.resize(self.vertices.len(), Vec3::ZERO);
        self.update_normals.resize(self.vertices.len(), Vec3::ZERO);
        self.update_uvs.resize(self.vertices.len(), Vec2::ZERO);
        let uv = self.morph_manager.get_uv_morph_deltas();
        for (i, vertex) in self.vertices.iter().enumerate() {
            self.update_positions[i] = vertex.position;
            self.update_uvs[i] = vertex.uv + uv.get(i).copied().unwrap_or(Vec2::ZERO);
        }
        for (i, &weight) in self.effective_weights_buf.iter().enumerate() {
            if weight == 0.0 { continue; }
            if let Some(morph) = self.morph_manager.get_morph(i) {
                for offset in &morph.vertex_offsets {
                    if let Some(position) = self.update_positions.get_mut(offset.vertex_index as usize) {
                        *position += offset.offset * weight;
                    }
                }
            }
        }
        self.update();
        true
    }

    pub fn new() -> Self {
        Self {
            name: String::new(),
            vertices: Vec::new(),
            indices: Vec::new(),
            weights: Vec::new(),
            materials: Vec::new(),
            submeshes: Vec::new(),
            texture_paths: Vec::new(),
            vrm_uv1: Vec::new(),
            vrm_colors: Vec::new(),
            vrm_material_time: 0.0,
            vrm_submesh_center_weights: None,
            rigid_bodies: Vec::new(),
            joints: Vec::new(),
            update_positions: Vec::new(),
            update_normals: Vec::new(),
            update_uvs: Vec::new(),
            update_positions_raw: Vec::new(),
            update_normals_raw: Vec::new(),
            update_uvs_raw: Vec::new(),
            bone_manager: BoneManager::new(),
            morph_manager: MorphManager::new(),
            animation_layer_manager: AnimationLayerManager::new(4),
            head_angle_x: 0.0,
            head_angle_y: 0.0,
            head_angle_z: 0.0,
            head_bone_cached: None,
            head_bone_searched: false,
            eye_angle_x: 0.0,
            eye_angle_y: 0.0,
            eye_tracking_enabled: false,
            eye_bone_left: None,
            eye_bone_right: None,
            eye_max_angle: 0.35,
            auto_blink_enabled: false,
            blink_timer: 0.0,
            blink_interval: 4.0,
            blink_duration: 0.15,
            blink_phase: 0.0,
            is_blinking: false,
            blink_morph_index: None,
            debug_logged: false,
            is_vrm: false,
            vrm_runtime_state: None,
            model_transform: Mat4::IDENTITY,
            physics: None,
            physics_enabled: false,
            physics_bone_transforms_buf: Vec::new(),
            material_visible: Vec::new(),
            user_material_visible: Vec::new(),
            bone_indices: Vec::new(),
            bone_weights: Vec::new(),
            original_positions: Vec::new(),
            original_normals: Vec::new(),
            gpu_morph_offsets: Vec::new(),
            gpu_morph_weights: Vec::new(),
            vertex_morph_indices: Vec::new(),
            vertex_morph_count: 0,
            gpu_morph_initialized: false,
            gpu_uv_morph_offsets: Vec::new(),
            gpu_uv_morph_weights: Vec::new(),
            uv_morph_indices: Vec::new(),
            uv_morph_count: 0,
            gpu_uv_morph_initialized: false,
            effective_weights_buf: Vec::new(),
            material_morph_results_flat_cache: Vec::new(),
            vpd_bone_overrides: HashMap::new(),
            vr_hand_mode: 0,
            hand_submesh_flags: Vec::new(),
            hand_detection_initialized: false,
            vr_enabled: false,
            vr_tracking_data: [0.0; 21],
            vr_tracking_frame: None,
            vr_ik_strength: 1.0,
            vr_ik_solver: VrIkSolver::new(),
            vr_debug_state: VrDebugState::default(),
            vr_locomotion: VrLocomotion::default(),
            vr_fingers: VrFingers::default(),
            desktop_pose: DesktopPose::default(),
            transition_matrices: Vec::new(),
            transition_start_hands: [HandPose::solved(Mat4::IDENTITY); 2],
            blended_hands: None,
            transition_progress: 0.0,
            transition_duration: 0.0,
            is_transitioning: false,
            first_person_enabled: false,
            head_bone_index: None,
            head_submesh_flags: Vec::new(),
            head_detection_initialized: false,
            eye_bone_index: None,
            eye_bone_pair: None,
        }
    }

    pub fn vertex_count(&self) -> usize {
        self.vertices.len()
    }

    pub fn index_count(&self) -> usize {
        self.indices.len()
    }

    pub fn material_count(&self) -> usize {
        self.materials.len()
    }

    pub fn submesh_count(&self) -> usize {
        self.submeshes.len()
    }

    pub(crate) fn tracked_head_bone_index(&self) -> Option<usize> {
        self.head_bone_index
    }

    pub(crate) fn replace_material_visibility(&mut self, visible: Vec<bool>) {
        self.material_visible = visible;
    }

    pub(crate) fn user_material_visibility_snapshot(&self) -> Vec<bool> {
        normalized_material_visibility(&self.user_material_visible, self.material_count())
    }

    fn refresh_effective_material_visibility(&mut self) {
        let user_visible = self.user_material_visibility_snapshot();
        self.replace_material_visibility(user_visible);

        if self.first_person_enabled && !self.has_submesh_view_masks() {
            self.apply_first_person_material_mask();
        }
        if self.vr_hand_mode != 0 {
            self.apply_vr_hand_material_mask();
        }
    }

    fn set_user_material_visibility(&mut self, visible: Vec<bool>) {
        self.user_material_visible =
            normalized_material_visibility(&visible, self.material_count());
        self.refresh_effective_material_visibility();
    }

    pub(crate) fn build_first_person_heuristic_masks(
        &mut self,
        baseline_visible: &[bool],
    ) -> (Vec<bool>, Vec<bool>) {
        let (head_materials, body_materials) = self.classify_head_materials();
        let mut mirror_visible_materials = baseline_visible.to_vec();
        if mirror_visible_materials.len() != self.material_count() {
            mirror_visible_materials = vec![true; self.material_count()];
        }

        let mut hmd_visible_materials = mirror_visible_materials.clone();
        for material_id in head_materials {
            if !body_materials.contains(&material_id) && material_id < hmd_visible_materials.len() {
                hmd_visible_materials[material_id] = false;
            }
        }

        (hmd_visible_materials, mirror_visible_materials)
    }

    fn apply_first_person_material_mask(&mut self) {
        let (head_materials, body_materials) = self.classify_head_materials();
        let mut hidden_count = 0;
        for material_id in head_materials {
            if body_materials.contains(&material_id) || material_id >= self.material_visible.len() {
                continue;
            }
            self.material_visible[material_id] = false;
            hidden_count += 1;
        }
        log::info!(
            "First person material mask applied: hidden_materials={}, head_submeshes={}",
            hidden_count,
            self.head_submesh_flags.iter().filter(|&&x| x).count()
        );
    }

    fn apply_vr_hand_material_mask(&mut self) {
        if self.vr_hand_mode == 0 {
            return;
        }

        if !self.hand_detection_initialized {
            self.init_hand_detection();
        }

        let mut hand_mat_ids = std::collections::HashSet::new();
        for (i, &flag) in self.hand_submesh_flags.iter().enumerate() {
            if flag == self.vr_hand_mode && i < self.submeshes.len() {
                hand_mat_ids.insert(self.submeshes[i].material_id as usize);
            }
        }

        for (i, vis) in self.material_visible.iter_mut().enumerate() {
            *vis = *vis && hand_mat_ids.contains(&i);
        }
    }

    pub(crate) fn classify_head_materials(&mut self) -> (HashSet<usize>, HashSet<usize>) {
        if !self.head_detection_initialized {
            self.init_head_detection();
        }

        let mut head_materials = HashSet::new();
        let mut body_materials = HashSet::new();
        for (index, submesh) in self.submeshes.iter().enumerate() {
            let material_id = submesh.material_id.max(0) as usize;
            if index < self.head_submesh_flags.len() && self.head_submesh_flags[index] {
                head_materials.insert(material_id);
            } else {
                body_materials.insert(material_id);
            }
        }

        (head_materials, body_materials)
    }

    pub fn initialize_vrm_runtime(&mut self, extensions: VrmExtensions) {
        if !self.is_vrm {
            return;
        }

        let mut runtime_state = VrmModelRuntimeState::new(self, extensions);
        runtime_state.initialize_output(self);
        self.vrm_runtime_state = Some(Box::new(runtime_state));
    }

    pub fn set_vrm_runtime_input(&mut self, input: VrmRuntimeInput) {
        self.first_person_enabled = input.first_person;
        if let Some(runtime_state) = self.vrm_runtime_state.as_mut() {
            runtime_state.input = input;
            runtime_state.drives_tracking = true;
        }
    }

    pub fn vrm_runtime_output(&self) -> Option<&VrmRuntimeOutput> {
        self.vrm_runtime_state
            .as_deref()
            .map(|runtime_state| &runtime_state.output)
    }

    fn with_vrm_runtime_state<R>(
        &mut self,
        f: impl FnOnce(&mut Self, &mut VrmModelRuntimeState) -> R,
    ) -> Option<R> {
        let mut runtime_state = self.vrm_runtime_state.take()?;
        let result = f(self, &mut runtime_state);
        self.vrm_runtime_state = Some(runtime_state);
        Some(result)
    }

    pub fn apply_vr_tracking_input(
        &mut self,
        tracking: Option<VrmTrackingInput>,
        hand_calibration: HandTrackingCalibration,
        arm_ik_calibration: ArmIkCalibration,
        body_calibration: BodyTrackingCalibration,
    ) {
        let Some(frame) = resolve_tracking_frame_for_model(
            self,
            tracking,
            hand_calibration,
            arm_ik_calibration,
            body_calibration,
        ) else {
            self.set_vr_enabled(false);
            self.set_vr_tracking_frame(None);
            return;
        };

        self.set_vr_enabled(true);
        self.set_vr_tracking_frame(Some(frame));
    }

    pub fn apply_java_vr_tracking_input_packet(&mut self, tracking_packet: &[f32]) {
        self.apply_java_vr_tracking_input_packet_with_scale(
            tracking_packet,
            crate::vr::XR_TO_MODEL_SCALE,
        );
    }

    pub fn apply_java_vr_tracking_input_packet_with_scale(
        &mut self,
        tracking_packet: &[f32],
        model_units_per_world_unit: f32,
    ) {
        if tracking_packet.len() != 21
            || !model_units_per_world_unit.is_finite()
            || model_units_per_world_unit <= 0.0
        {
            return;
        }
        self.vr_locomotion.set_tracking_scale(model_units_per_world_unit);

        let mut packet = [0.0f32; 21];
        packet.copy_from_slice(tracking_packet);

        let current_strength = self.vr_ik_strength;
        let hand_calibration = if self.is_vrm {
            vrm_controller_hand_tracking_calibration()
        } else {
            pmx_controller_hand_tracking_calibration()
        };
        let tracking = java_tracking_input_from_packet(&packet);
        let Some(mut frame) = resolve_java_tracking_frame_for_model(
            self,
            Some(tracking),
            hand_calibration,
            ArmIkCalibration::default(),
            BodyTrackingCalibration::default(),
        ) else {
            self.set_vr_enabled(false);
            self.set_vr_tracking_frame(None);
            return;
        };

        // Scale the complete tracked pose, including the controller-to-palm offset,
        // by the inverse of the Java renderer's effective model scale.
        let tracking_scale = model_units_per_world_unit / crate::vr::XR_TO_MODEL_SCALE;
        frame.head.position *= tracking_scale;
        frame.left_palm.position *= tracking_scale;
        frame.right_palm.position *= tracking_scale;

        let defaults = frame.body_calibration;
        // The HMD tracks eye position. Rotate the eye offset in the same model-space frame as the head
        // solver.
        let head_rest_anchor_model = self
            .head_bone_index
            .and_then(|index| self.bone_manager.get_bone(index))
            .filter(|_| frame.head.valid)
            .map(|head| {
                let head_rotation =
                    frame.head.rotation * Quat::from_rotation_y(std::f32::consts::PI);
                head.initial_position
                    + head_rotation * (defaults.head_rest_anchor_model - head.initial_position)
            })
            .unwrap_or(defaults.head_rest_anchor_model);
        let calibration = vivecraft_body_tracking_calibration();
        frame.body_calibration = BodyTrackingCalibration {
            head_rest_anchor_model,
            shoulder_width_model: defaults.shoulder_width_model,
            shoulder_depth_model: defaults.shoulder_depth_model,
            body_yaw_follow_gain: calibration.body_yaw_follow_gain,
            horizontal_translation_follow_gain: calibration.horizontal_translation_follow_gain,
            vertical_translation_follow_gain: calibration.vertical_translation_follow_gain,
            body_translation_clamp_model: calibration.body_translation_clamp_model,
            shoulder_follow_gain: calibration.shoulder_follow_gain,
        };

        self.set_vr_enabled(true);
        self.set_vr_tracking_frame(Some(frame));
        self.set_vr_ik_strength(current_strength);
    }

    pub fn init_material_visibility(&mut self) {
        let visible = vec![true; self.materials.len()];
        self.user_material_visible = visible.clone();
        self.material_visible = visible;
    }

    pub fn is_material_visible(&self, index: usize) -> bool {
        self.material_visible.get(index).copied().unwrap_or(true)
    }

    pub fn set_material_visible(&mut self, index: usize, visible: bool) {
        self.user_material_visible =
            normalized_material_visibility(&self.user_material_visible, self.material_count());
        if index < self.user_material_visible.len() {
            self.user_material_visible[index] = visible;
            self.refresh_effective_material_visibility();
        }
    }

    pub fn set_material_visible_by_name(&mut self, name: &str, visible: bool) -> usize {
        let mut count = 0;
        self.user_material_visible =
            normalized_material_visibility(&self.user_material_visible, self.material_count());
        for (i, mat) in self.materials.iter().enumerate() {
            if mat.name.contains(name) {
                if i < self.user_material_visible.len() {
                    self.user_material_visible[i] = visible;
                    count += 1;
                }
            }
        }
        if count > 0 {
            self.refresh_effective_material_visibility();
        }
        count
    }

    pub fn set_all_materials_visible(&mut self, visible: bool) {
        self.set_user_material_visibility(vec![visible; self.material_count()]);
    }

    pub fn get_material_name(&self, index: usize) -> Option<&str> {
        self.materials.get(index).map(|m| m.name.as_str())
    }

    pub fn get_material_names(&self) -> Vec<String> {
        self.materials.iter().map(|m| m.name.clone()).collect()
    }

    /// Classify head geometry relative to the neck, falling back to the head bone when needed.
    pub fn init_head_detection(&mut self) {
        if self.head_detection_initialized {
            return;
        }
        self.head_detection_initialized = true;

        let head_names = ["頭", "head", "Head", "あたま"];
        self.head_bone_index = None;
        for name in &head_names {
            if let Some(idx) = self.bone_manager.find_bone_by_name(name) {
                self.head_bone_index = Some(idx);
                break;
            }
        }

        let neck_names = ["首", "neck", "Neck"];
        let mut neck_y: Option<f32> = None;
        for name in &neck_names {
            if let Some(idx) = self.bone_manager.find_bone_by_name(name) {
                if let Some(bone) = self.bone_manager.get_bone(idx) {
                    neck_y = Some(bone.initial_position.y);
                    log::info!(
                        "第一人称分界线: 使用颈部骨骼 '{}' Y={:.2}",
                        name,
                        bone.initial_position.y
                    );
                }
                break;
            }
        }
        if neck_y.is_none() {
            if let Some(idx) = self.head_bone_index {
                if let Some(bone) = self.bone_manager.get_bone(idx) {
                    neck_y = Some(bone.initial_position.y);
                    log::info!(
                        "第一人称分界线: 颈部骨骼未找到，fallback 到头部骨骼 Y={:.2}",
                        bone.initial_position.y
                    );
                }
            }
        }

        let cutoff_y = match neck_y {
            Some(y) => y,
            None => {
                log::warn!("颈部/头部骨骼均未找到，第一人称头部隐藏不可用");
                self.head_submesh_flags = vec![false; self.submeshes.len()];
                return;
            }
        };

        self.head_submesh_flags = Vec::with_capacity(self.submeshes.len());

        for submesh in &self.submeshes {
            let begin = submesh.begin_index as usize;
            let count = submesh.index_count as usize;

            if count == 0 {
                self.head_submesh_flags.push(false);
                continue;
            }

            let mut above_count: usize = 0;
            let mut total_count: usize = 0;

            for idx_offset in 0..count {
                let index_pos = begin + idx_offset;
                if index_pos >= self.indices.len() {
                    break;
                }
                let vertex_idx = self.indices[index_pos] as usize;
                if vertex_idx >= self.vertices.len() {
                    continue;
                }

                total_count += 1;
                if self.vertices[vertex_idx].position.y >= cutoff_y {
                    above_count += 1;
                }
            }

            let ratio = if total_count > 0 {
                above_count as f32 / total_count as f32
            } else {
                0.0
            };
            let is_head = ratio > 0.5;
            self.head_submesh_flags.push(is_head);

            let mat_name = self
                .materials
                .get(submesh.material_id as usize)
                .map(|m| m.name.as_str())
                .unwrap_or("?");
            if is_head {
                log::info!(
                    "  [HEAD] submesh={}, material={}, 脖子以上顶点={:.1}%",
                    self.head_submesh_flags.len() - 1,
                    mat_name,
                    ratio * 100.0
                );
            } else if ratio > 0.1 {
                log::info!(
                    "  [BODY] submesh={}, material={}, 脖子以上顶点={:.1}%",
                    self.head_submesh_flags.len() - 1,
                    mat_name,
                    ratio * 100.0
                );
            }
        }

        let single_eye_names = ["両目", "目", "eye", "Eye", "Eyes", "eyes"];
        self.eye_bone_index = None;
        self.eye_bone_pair = None;

        for name in &single_eye_names {
            if let Some(idx) = self.bone_manager.find_bone_by_name(name) {
                self.eye_bone_index = Some(idx);
                log::info!("眼睛骨骼检测: 使用 '{}' (索引={})", name, idx);
                break;
            }
        }

        if self.eye_bone_index.is_none() {
            let left_names = ["左目", "eye_L", "Eye_L", "LeftEye"];
            let right_names = ["右目", "eye_R", "Eye_R", "RightEye"];
            let mut left_idx = None;
            let mut right_idx = None;
            for name in &left_names {
                if let Some(idx) = self.bone_manager.find_bone_by_name(name) {
                    left_idx = Some(idx);
                    break;
                }
            }
            for name in &right_names {
                if let Some(idx) = self.bone_manager.find_bone_by_name(name) {
                    right_idx = Some(idx);
                    break;
                }
            }
            if let (Some(l), Some(r)) = (left_idx, right_idx) {
                self.eye_bone_pair = Some((l, r));
                log::info!("眼睛骨骼检测: 使用左目({})+右目({})中点", l, r);
            } else if let Some(l) = left_idx {
                self.eye_bone_index = Some(l);
                log::info!("眼睛骨骼检测: 仅找到左目({})", l);
            } else if let Some(r) = right_idx {
                self.eye_bone_index = Some(r);
                log::info!("眼睛骨骼检测: 仅找到右目({})", r);
            } else {
                log::info!("眼睛骨骼检测: 未找到可用眼睛骨骼");
            }
        }
    }

    /// Use a temporary visibility mask so switching views preserves the user's material choices.
    pub fn set_first_person_mode(&mut self, enabled: bool) {
        if self.first_person_enabled == enabled {
            return;
        }

        self.first_person_enabled = enabled;
        if let Some(mut runtime_state) = self.vrm_runtime_state.take() {
            runtime_state.input.first_person = enabled;
            runtime_state.refresh_output(self);
            self.vrm_runtime_state = Some(runtime_state);
            return;
        }

        self.refresh_effective_material_visibility();
    }

    pub fn is_first_person_enabled(&self) -> bool {
        self.first_person_enabled
    }

    pub fn has_submesh_view_masks(&self) -> bool {
        self.submeshes.iter().any(|s| s.first_person_type.is_some())
    }

    pub fn is_submesh_visible_in_view(&self, index: usize, first_person: bool) -> bool {
        use super::FirstPersonType;
        let Some(submesh) = self.submeshes.get(index) else { return false };
        let visible = match submesh.first_person_type {
            Some(FirstPersonType::ThirdPersonOnly) => !first_person,
            Some(FirstPersonType::FirstPersonOnly) => first_person,
            _ => true,
        };
        visible && self.is_material_visible(submesh.material_id as usize)
    }

    pub fn is_submesh_visible(&self, index: usize) -> bool {
        self.is_submesh_visible_in_view(index, self.first_person_enabled)
    }

    pub fn get_head_bone_rest_position_y(&mut self) -> f32 {
        if !self.head_detection_initialized {
            self.init_head_detection();
        }

        match self.head_bone_index {
            Some(idx) => {
                if let Some(bone) = self.bone_manager.get_bone(idx) {
                    bone.initial_position.y
                } else {
                    0.0
                }
            }
            None => 0.0,
        }
    }

    /// Calibrate from the bind pose to keep the previous frame's tracking motion out of the reference
    /// point.
    pub(crate) fn get_eye_bone_rest_position(&mut self) -> Vec3 {
        self.init_head_detection();

        // Prefer physical eyes because a PMX eye controller can sit above the head.
        let find_eye = |names: &[&str]| {
            names.iter().find_map(|name| {
                self.bone_manager
                    .find_bone_by_name(name)
                    .and_then(|index| self.bone_manager.get_bone(index))
                    .map(|bone| bone.initial_position)
            })
        };
        let left = find_eye(&["左目", "eye_L", "Eye_L", "LeftEye"]);
        let right = find_eye(&["右目", "eye_R", "Eye_R", "RightEye"]);
        if let (Some(left), Some(right)) = (left, right) {
            return (left + right) * 0.5;
        }
        if let Some(eye) = left.or(right) {
            return eye;
        }

        self.eye_bone_index
            .and_then(|index| self.bone_manager.get_bone(index))
            .map(|bone| bone.initial_position)
            .unwrap_or(Vec3::ZERO)
    }

    pub fn get_eye_bone_animated_position(&mut self) -> Vec3 {
        if !self.head_detection_initialized {
            self.init_head_detection();
        }

        if let Some((left, right)) = self.eye_bone_pair {
            let left_pos = self
                .bone_manager
                .get_bone(left)
                .map(|b| b.position())
                .unwrap_or(Vec3::ZERO);
            let right_pos = self
                .bone_manager
                .get_bone(right)
                .map(|b| b.position())
                .unwrap_or(Vec3::ZERO);
            return (left_pos + right_pos) * 0.5;
        }

        if let Some(idx) = self.eye_bone_index {
            return self
                .bone_manager
                .get_bone(idx)
                .map(|b| b.position())
                .unwrap_or(Vec3::ZERO);
        }

        Vec3::ZERO
    }

    pub fn current_head_rotation(&mut self) -> Quat {
        if !self.head_detection_initialized {
            self.init_head_detection();
        }

        self.head_bone_index
            .map(|index| Quat::from_mat4(&self.bone_manager.get_global_transform(index)))
            .map(|rotation| {
                if rotation.length_squared() > 1e-6 {
                    rotation.normalize()
                } else {
                    Quat::IDENTITY
                }
            })
            .unwrap_or(Quat::IDENTITY)
    }

    pub fn initialize_animation(&mut self) {
        self.bone_manager.reset_all_transforms();
        self.morph_manager.reset_all_weights();
    }

    pub fn begin_animation(&mut self) {
        self.bone_manager.begin_update();
    }

    pub fn end_animation(&mut self) {
        self.bone_manager.end_update();
        self.blended_hands = None;
    }

    pub fn update_morph_animation(&mut self) {
        // Morph offsets accumulate, so each frame must start from the original vertices.
        for (i, vertex) in self.vertices.iter().enumerate() {
            if i < self.update_positions.len() {
                self.update_positions[i] = vertex.position;
            }
        }
        self.morph_manager
            .apply_morphs(&mut self.bone_manager, &mut self.update_positions);

        let uv_deltas = self.morph_manager.get_uv_morph_deltas();
        if !uv_deltas.is_empty() {
            for (i, vertex) in self.vertices.iter().enumerate() {
                if i < self.update_uvs.len() && i < uv_deltas.len() {
                    self.update_uvs[i] = vertex.uv + uv_deltas[i];
                }
            }
        }
    }

    pub fn update_node_animation(&mut self, after_physics: bool) {
        self.bone_manager.update_transforms(after_physics);
    }

    pub fn update(&mut self) {
        let bone_matrices = self.bone_manager.get_skinning_matrices();
        let vertex_count = self.vertices.len();
        let raw_len = vertex_count * 3;

        if self.update_positions_raw.len() != raw_len {
            self.update_positions_raw.resize(raw_len, 0.0);
        }
        if self.update_normals_raw.len() != raw_len {
            self.update_normals_raw.resize(raw_len, 0.0);
        }
        if self.update_uvs_raw.len() != self.update_uvs.len() * 2 {
            self.update_uvs_raw.resize(self.update_uvs.len() * 2, 0.0);
        }

        self.update_uvs_raw
            .par_chunks_mut(2)
            .zip(self.update_uvs.par_iter())
            .for_each(|(chunk, uv)| {
                chunk[0] = uv.x;
                chunk[1] = uv.y;
            });

        let vertices = &self.vertices;
        let weights = &self.weights;

        let pos_raw = &mut self.update_positions_raw;
        let norm_raw = &mut self.update_normals_raw;
        let positions = &mut self.update_positions;
        let normals = &mut self.update_normals;

        positions
            .par_iter_mut()
            .zip(normals.par_iter_mut())
            .zip(pos_raw.par_chunks_mut(3))
            .zip(norm_raw.par_chunks_mut(3))
            .zip(vertices.par_iter())
            .zip(weights.par_iter())
            .for_each(
                |(((((pos_out, norm_out), pos_chunk), norm_chunk), vertex), weight)| {
                    // Skin the morphed positions already in the output buffer.
                    let morph_position = *pos_out;
                    let (pos, norm) = compute_vertex_skinning(
                        morph_position,
                        vertex.normal,
                        weight,
                        &bone_matrices,
                    );

                    *pos_out = pos;
                    *norm_out = norm;

                    pos_chunk[0] = pos.x;
                    pos_chunk[1] = pos.y;
                    pos_chunk[2] = pos.z;
                    norm_chunk[0] = norm.x;
                    norm_chunk[1] = norm.y;
                    norm_chunk[2] = norm.z;
                },
            );

        if !self.debug_logged {
            self.debug_logged = true;
            log::info!(
                "MMD Debug: vertex_count={}, pos_raw_len={}, uv_raw_len={} (rayon并行蒙皮)",
                vertex_count,
                self.update_positions_raw.len(),
                self.update_uvs_raw.len(),
            );
        }
    }

    pub fn update_all_animation(&mut self, vmd: Option<&VmdAnimation>, frame: f32, _elapsed: f32) {
        self.begin_animation();

        if let Some(animation) = vmd {
            animation.evaluate(frame, &mut self.bone_manager, &mut self.morph_manager);
        }

        self.apply_head_rotation();

        self.update_morph_animation();
        self.update_node_animation(false);
        self.update_node_animation(true);

        self.end_animation();
        self.update();
    }

    pub fn set_layer_animation(&mut self, layer_id: usize, animation: Option<Arc<VmdAnimation>>) {
        // Evaluate the base layer immediately to keep a transient T-pose out of the physics step.
        if layer_id == 0 {
            if let Some(ref anim) = animation {
                self.initialize_animation();
                anim.evaluate(0.0, &mut self.bone_manager, &mut self.morph_manager);
                self.begin_animation();
                self.update_node_animation(false);
                self.update_node_animation(true);
                self.end_animation();
            }
        }

        self.animation_layer_manager
            .set_layer_animation(layer_id, animation);
    }

    pub fn play_layer(&mut self, layer_id: usize) {
        self.animation_layer_manager.play_layer(layer_id);
    }

    pub fn stop_layer(&mut self, layer_id: usize) {
        self.animation_layer_manager.stop_layer(layer_id);
    }

    pub fn pause_layer(&mut self, layer_id: usize) {
        self.animation_layer_manager.pause_layer(layer_id);
    }

    pub fn resume_layer(&mut self, layer_id: usize) {
        self.animation_layer_manager.resume_layer(layer_id);
    }

    pub fn set_layer_weight(&mut self, layer_id: usize, weight: f32) {
        self.animation_layer_manager
            .set_layer_weight(layer_id, weight);
    }

    pub fn set_layer_speed(&mut self, layer_id: usize, speed: f32) {
        self.animation_layer_manager
            .set_layer_speed(layer_id, speed);
    }

    pub fn set_layer_loop(&mut self, layer_id: usize, loop_play: bool) {
        self.animation_layer_manager
            .set_layer_loop(layer_id, loop_play);
    }

    pub fn seek_layer(&mut self, layer_id: usize, frame: f32) {
        self.animation_layer_manager.seek_layer(layer_id, frame);
    }

    pub fn set_layer_fade_times(&mut self, layer_id: usize, fade_in: f32, fade_out: f32) {
        self.animation_layer_manager
            .set_layer_fade_times(layer_id, fade_in, fade_out);
    }

    /// Blend from the current skinning matrices over `transition_time` seconds.
    pub fn transition_layer_to(
        &mut self,
        layer_id: usize,
        animation: Option<Arc<VmdAnimation>>,
        transition_time: f32,
    ) {
        if transition_time > 0.0 {
            self.transition_matrices = self.bone_manager.get_skinning_matrices().to_vec();
            self.transition_start_hands = self.blended_hands.unwrap_or_else(|| self.solved_hands());
            self.transition_duration = transition_time;
            self.transition_progress = 0.0;
            self.is_transitioning = true;
        }

        self.animation_layer_manager
            .set_layer_animation(layer_id, animation);
        self.animation_layer_manager.play_layer(layer_id);
    }

    pub fn get_layer_max_frame(&self, layer_id: usize) -> u32 {
        self.animation_layer_manager
            .get_layer(layer_id)
            .map(|l| l.max_frame())
            .unwrap_or(0)
    }

    pub fn is_layer_finished(&self, layer_id: usize) -> bool {
        self.animation_layer_manager.is_layer_finished(layer_id)
    }

    pub fn set_layer_bone_mask_by_name(
        &mut self,
        layer_id: usize,
        root_bone_name: Option<&str>,
    ) -> bool {
        let mask = match root_bone_name {
            Some(name) => {
                if let Some(idx) = self.bone_manager.find_bone_by_name(name) {
                    Some(self.bone_manager.collect_descendants(idx))
                } else {
                    return false;
                }
            }
            None => None,
        };
        if let Some(layer) = self.animation_layer_manager.get_layer_mut(layer_id) {
            layer.set_bone_mask(mask);
            true
        } else {
            false
        }
    }

    pub fn set_layer_bone_exclude_by_name(
        &mut self,
        layer_id: usize,
        root_bone_name: Option<&str>,
    ) -> bool {
        let exclude = match root_bone_name {
            Some(name) => {
                if let Some(idx) = self.bone_manager.find_bone_by_name(name) {
                    Some(self.bone_manager.collect_descendants(idx))
                } else {
                    return false;
                }
            }
            None => None,
        };
        if let Some(layer) = self.animation_layer_manager.get_layer_mut(layer_id) {
            layer.set_bone_exclude(exclude);
            true
        } else {
            false
        }
    }

    pub fn get_max_frame(&self) -> u32 {
        (0..self.animation_layer_manager.layer_count())
            .map(|i| self.get_layer_max_frame(i))
            .max()
            .unwrap_or(0)
    }

    #[allow(unreachable_code)]
    pub fn tick_animation(&mut self, elapsed: f32) {
        self.tick_animation_internal(elapsed, true);
        return;
        self.animation_layer_manager.update(elapsed);

        self.begin_animation();

        self.animation_layer_manager
            .evaluate_normalized(&mut self.bone_manager, &mut self.morph_manager);

        self.apply_vpd_bone_overrides();

        self.update_auto_blink(elapsed);

        // VR IK owns head rotation while tracking is active.
        if !self.vr_enabled {
            self.apply_head_rotation();
        }
        self.update_morph_animation();

        self.update_node_animation(false);

        // Solve against this frame's global transforms before stepping physics.
        if self.vr_enabled {
            let strength = self.vr_ik_strength;
            if let Some(frame) = self.vr_tracking_frame {
                self.vr_debug_state = self.vr_ik_solver.solve_tracking_frame(
                    &mut self.bone_manager,
                    &frame,
                    strength,
                );
            } else {
                let tracking = self.vr_tracking_data;
                self.vr_ik_solver
                    .solve(&mut self.bone_manager, &tracking, strength);
                self.vr_debug_state = VrDebugState::default();
            }
        }

        self.update_physics(elapsed);

        self.update_node_animation(true);

        self.end_physics_update();

        self.end_animation();

        self.apply_transition_blend(elapsed);

        self.update();
    }

    fn apply_transition_blend(&mut self, elapsed: f32) {
        if !self.is_transitioning {
            return;
        }

        if self.transition_matrices.is_empty() {
            self.is_transitioning = false;
            return;
        }

        if self.transition_duration <= 0.0 {
            self.is_transitioning = false;
            self.transition_matrices.clear();
            return;
        }

        self.transition_progress += elapsed / self.transition_duration;

        if self.transition_progress >= 1.0 {
            self.transition_progress = 1.0;
            self.is_transitioning = false;
            self.transition_matrices.clear();
            return;
        }

        let t = self.transition_progress;
        let smooth_t = t * t * (3.0 - 2.0 * t);

        // Each wrist's inverse bind is constant. Blending the solved transforms keeps the grip aligned
        // with the skinned mesh.
        let [left, right] = self.solved_hands();
        self.blended_hands = Some([
            self.transition_start_hands[0].blend(left, smooth_t),
            self.transition_start_hands[1].blend(right, smooth_t),
        ]);

        let new_matrices: Vec<Mat4> = self.bone_manager.get_skinning_matrices().to_vec();
        let bone_count = self.transition_matrices.len().min(new_matrices.len());

        for i in 0..bone_count {
            let old_mat = self.transition_matrices[i];
            let new_mat = new_matrices[i];

            // Blend matrix components directly to avoid unstable decomposition of scaled bind
            // transforms.
            let blended_mat = Self::lerp_matrix(old_mat, new_mat, smooth_t);
            self.bone_manager.set_skinning_matrix(i, blended_mat);
        }
    }

    fn lerp_matrix(a: Mat4, b: Mat4, t: f32) -> Mat4 {
        let cols_a = a.to_cols_array();
        let cols_b = b.to_cols_array();
        let mut result = [0.0f32; 16];
        for i in 0..16 {
            result[i] = cols_a[i] * (1.0 - t) + cols_b[i] * t;
        }
        Mat4::from_cols_array(&result)
    }

    pub fn set_head_angle(&mut self, x: f32, y: f32, z: f32) {
        self.head_angle_x = x;
        self.head_angle_y = y;
        self.head_angle_z = z;
    }

    fn apply_head_rotation(&mut self) {
        if !self.head_bone_searched {
            self.head_bone_searched = true;
            let head_names = ["頭", "head", "Head", "あたま"];
            for name in &head_names {
                if let Some(idx) = self.bone_manager.find_bone_by_name(name) {
                    self.head_bone_cached = Some(idx);
                    break;
                }
            }
        }

        if let Some(bone_idx) = self.head_bone_cached {
            let rotation = glam::Quat::from_euler(
                glam::EulerRot::XYZ,
                self.head_angle_x,
                self.head_angle_y,
                self.head_angle_z,
            );
            self.bone_manager.add_bone_rotation(bone_idx, rotation);
        }

        self.apply_eye_rotation();
    }

    pub fn set_eye_angle(&mut self, x: f32, y: f32) {
        self.eye_angle_x = x.clamp(-self.eye_max_angle, self.eye_max_angle);
        self.eye_angle_y = y.clamp(-self.eye_max_angle, self.eye_max_angle);
    }

    pub fn set_eye_max_angle(&mut self, max_angle: f32) {
        self.eye_max_angle = max_angle.clamp(0.1, 1.0);
    }

    pub fn set_eye_tracking_enabled(&mut self, enabled: bool) {
        self.eye_tracking_enabled = enabled;
        if enabled && self.eye_bone_left.is_none() {
            self.find_eye_bones();
        }
    }

    pub fn is_eye_tracking_enabled(&self) -> bool {
        self.eye_tracking_enabled
    }

    fn find_eye_bones(&mut self) {
        let left_eye_names = [
            "左目", "eye_L", "Eye_L", "LeftEye", "left_eye", "Left_Eye", "eyeL", "EyeL", "左眼",
            "L_Eye", "eye.L", "Eye.L",
        ];
        let right_eye_names = [
            "右目",
            "eye_R",
            "Eye_R",
            "RightEye",
            "right_eye",
            "Right_Eye",
            "eyeR",
            "EyeR",
            "右眼",
            "R_Eye",
            "eye.R",
            "Eye.R",
        ];

        self.eye_bone_left = None;
        for name in &left_eye_names {
            if let Some(idx) = self.bone_manager.find_bone_by_name(name) {
                self.eye_bone_left = Some(idx);
                break;
            }
        }

        self.eye_bone_right = None;
        for name in &right_eye_names {
            if let Some(idx) = self.bone_manager.find_bone_by_name(name) {
                self.eye_bone_right = Some(idx);
                break;
            }
        }
    }

    fn apply_eye_rotation(&mut self) {
        if !self.eye_tracking_enabled {
            return;
        }

        let left_idx = self.eye_bone_left;
        let right_idx = self.eye_bone_right;

        if left_idx.is_none() && right_idx.is_none() {
            return;
        }

        let rotation =
            glam::Quat::from_euler(glam::EulerRot::XYZ, self.eye_angle_x, self.eye_angle_y, 0.0);

        if let Some(idx) = left_idx {
            self.bone_manager.add_bone_rotation(idx, rotation);
        }

        if let Some(idx) = right_idx {
            self.bone_manager.add_bone_rotation(idx, rotation);
        }
    }

    pub fn set_auto_blink_enabled(&mut self, enabled: bool) {
        self.auto_blink_enabled = enabled;
        if enabled {
            self.find_blink_morph();
            // Stagger the first blink across model instances.
            self.blink_timer = rand_float() * self.blink_interval;
        }
    }

    pub fn is_auto_blink_enabled(&self) -> bool {
        self.auto_blink_enabled
    }

    pub fn set_blink_params(&mut self, interval: f32, duration: f32) {
        self.blink_interval = interval.max(0.5);
        self.blink_duration = duration.clamp(0.05, 0.5);
    }

    fn find_blink_morph(&mut self) {
        let blink_names = [
            "まばたき",
            "眨眼",
            "blink",
            "Blink",
            "まばたき両目",
            "ウィンク",
            "wink",
        ];

        for name in &blink_names {
            if let Some(idx) = self.morph_manager.find_morph_by_name(name) {
                self.blink_morph_index = Some(idx);
                return;
            }
        }
        self.blink_morph_index = None;
    }

    /// Return whether the GPU morph weights need to be synchronized.
    fn update_auto_blink(&mut self, delta_time: f32) -> bool {
        if !self.auto_blink_enabled {
            return false;
        }

        let morph_idx = match self.blink_morph_index {
            Some(idx) => idx,
            None => return false,
        };

        let mut needs_sync = false;

        if self.is_blinking {
            self.blink_phase += delta_time / self.blink_duration;

            if self.blink_phase >= 1.0 {
                self.is_blinking = false;
                self.blink_phase = 0.0;
                self.morph_manager.set_morph_weight(morph_idx, 0.0);
                self.blink_timer = self.blink_interval * (0.7 + rand_float() * 0.6);
                needs_sync = true;
            } else {
                let weight = (self.blink_phase * std::f32::consts::PI).sin();
                self.morph_manager.set_morph_weight(morph_idx, weight);
                needs_sync = true;
            }
        } else {
            self.blink_timer -= delta_time;

            if self.blink_timer <= 0.0 {
                self.is_blinking = true;
                self.blink_phase = 0.0;
            }
        }

        needs_sync
    }

    pub fn set_model_transform(&mut self, transform: Mat4) {
        self.model_transform = transform;
    }

    pub fn set_model_position_and_yaw(&mut self, x: f32, y: f32, z: f32, yaw: f32) {
        let cos_y = yaw.cos();
        let sin_y = yaw.sin();
        self.model_transform = Mat4::from_cols(
            Vec4::new(cos_y, 0.0, sin_y, 0.0),
            Vec4::new(0.0, 1.0, 0.0, 0.0),
            Vec4::new(-sin_y, 0.0, cos_y, 0.0),
            Vec4::new(x, y, z, 1.0),
        );
    }

    pub fn model_transform(&self) -> Mat4 {
        self.model_transform
    }

    pub fn set_vrm(&mut self, is_vrm: bool) {
        self.is_vrm = is_vrm;
    }

    pub fn is_vrm(&self) -> bool {
        self.is_vrm
    }

    fn solved_wrist(&self, right: bool) -> Mat4 {
        let names = if right {
            ["右手首", "right_hand", "RightHand", "rightHand", "right_wrist", "RightWrist", "hand_r", "右腕"]
        } else {
            ["左手首", "left_hand", "LeftHand", "leftHand", "left_wrist", "LeftWrist", "hand_l", "左腕"]
        };
        names.iter().find_map(|name| self.bone_manager.find_bone_by_name(name))
            .map_or(Mat4::IDENTITY, |index| self.bone_manager.get_global_transform(index))
    }

    fn solved_hands(&self) -> [HandPose; 2] {
        [false, true].map(|right| HandPose::solved(self.solved_wrist(right)))
    }

    pub fn hand_grip_matrix(&self, right: bool, offset: Vec3) -> Mat4 {
        match self.blended_hands {
            Some(hands) => hands[right as usize].grip(offset),
            None => self.solved_wrist(right) * Mat4::from_translation(offset),
        }
    }

    pub fn get_right_hand_matrix(&self) -> Mat4 {
        self.hand_grip_matrix(true, Vec3::ZERO)
    }

    pub fn get_left_hand_matrix(&self) -> Mat4 {
        self.hand_grip_matrix(false, Vec3::ZERO)
    }

    pub fn get_positions_ptr(&self) -> *const f32 {
        packed_vertex_data_ptr(&self.update_positions_raw, self.vertices.len(), 3)
    }

    pub fn get_normals_ptr(&self) -> *const f32 {
        packed_vertex_data_ptr(&self.update_normals_raw, self.vertices.len(), 3)
    }

    pub fn get_uvs_ptr(&self) -> *const f32 {
        packed_vertex_data_ptr(&self.update_uvs_raw, self.vertices.len(), 2)
    }

    pub fn get_indices_ptr(&self) -> *const u32 {
        nullable_slice_ptr(&self.indices)
    }

    /// Write one 20-byte record per submesh and return the number written.
    /// The first 12 bytes hold the material ID, start index and vertex count as i32 values.
    /// Base alpha occupies bytes 12 to 15. Java applies material morphs separately.
    /// Bytes 16 and 17 encode visibility and double-sided rendering. The last two bytes are padding.
    pub fn batch_get_sub_mesh_data(&self, output: &mut [u8]) -> usize {
        const STRIDE: usize = 20;
        let count = self.submeshes.len();
        if output.len() < count * STRIDE {
            return 0;
        }

        for (i, submesh) in self.submeshes.iter().enumerate() {
            let mat_id = submesh.material_id as i32;
            let begin = submesh.begin_index as i32;
            let vert_count = submesh.index_count as i32;
            let alpha = self
                .materials
                .get(submesh.material_id as usize)
                .map(|m| m.diffuse.w)
                .unwrap_or(1.0f32);
            let visible: u8 = if self.is_submesh_visible(i) {
                1
            } else {
                0
            };
            let both_face: u8 = self
                .materials
                .get(submesh.material_id as usize)
                .map(|m| if m.is_double_sided() { 1u8 } else { 0u8 })
                .unwrap_or(0u8);

            unsafe {
                let p = output.as_mut_ptr().add(i * STRIDE);
                (p as *mut i32).write_unaligned(mat_id);
                (p.add(4) as *mut i32).write_unaligned(begin);
                (p.add(8) as *mut i32).write_unaligned(vert_count);
                (p.add(12) as *mut f32).write_unaligned(alpha);
                *p.add(16) = visible;
                *p.add(17) = both_face;
            }
        }

        count
    }

    pub fn init_gpu_skinning_data(&mut self) {
        let vertex_count = self.vertices.len();

        self.bone_indices = vec![-1; vertex_count * 4];
        self.bone_weights = vec![0.0; vertex_count * 4];

        for (i, weight) in self.weights.iter().enumerate() {
            let base = i * 4;
            match weight {
                VertexWeight::Bdef1 { bone } => {
                    self.bone_indices[base] = *bone;
                    self.bone_weights[base] = 1.0;
                }
                VertexWeight::Bdef2 { bones, weight } => {
                    self.bone_indices[base] = bones[0];
                    self.bone_indices[base + 1] = bones[1];
                    self.bone_weights[base] = *weight;
                    self.bone_weights[base + 1] = 1.0 - *weight;
                }
                VertexWeight::Bdef4 { bones, weights } => {
                    for j in 0..4 {
                        self.bone_indices[base + j] = bones[j];
                        self.bone_weights[base + j] = weights[j];
                    }
                }
                VertexWeight::Sdef { bones, weight, .. } => {
                    // The GPU path approximates SDEF using two linear bone weights.
                    self.bone_indices[base] = bones[0];
                    self.bone_indices[base + 1] = bones[1];
                    self.bone_weights[base] = *weight;
                    self.bone_weights[base + 1] = 1.0 - *weight;
                }
                VertexWeight::Qdef { bones, weights } => {
                    for j in 0..4 {
                        self.bone_indices[base + j] = bones[j];
                        self.bone_weights[base + j] = weights[j];
                    }
                }
            }
        }

        self.original_positions = Vec::with_capacity(vertex_count * 3);
        self.original_normals = Vec::with_capacity(vertex_count * 3);

        for vertex in &self.vertices {
            self.original_positions.push(vertex.position.x);
            self.original_positions.push(vertex.position.y);
            self.original_positions.push(vertex.position.z);
            self.original_normals.push(vertex.normal.x);
            self.original_normals.push(vertex.normal.y);
            self.original_normals.push(vertex.normal.z);
        }

        let bone_count = self.bone_manager.bone_count();
        let mut max_bone_idx = -1i32;
        let mut invalid_idx_count = 0usize;
        let mut zero_weight_count = 0usize;

        for i in 0..vertex_count {
            let base = i * 4;
            let mut total_weight = 0.0f32;
            let mut valid_bones = 0;

            for j in 0..4 {
                let idx = self.bone_indices[base + j];
                let weight = self.bone_weights[base + j];

                if idx > max_bone_idx {
                    max_bone_idx = idx;
                }
                if idx >= 0 && idx < bone_count as i32 {
                    valid_bones += 1;
                    total_weight += weight;
                } else if idx >= bone_count as i32 {
                    invalid_idx_count += 1;
                }
            }

            if valid_bones > 0 && total_weight < 0.001 {
                zero_weight_count += 1;
            }
        }

        if invalid_idx_count > 0 {
            log::warn!(
                "GPU 蒙皮: 发现 {} 个无效骨骼索引 (>= {})",
                invalid_idx_count,
                bone_count
            );
        }
        if zero_weight_count > 0 {
            log::warn!("GPU 蒙皮: 发现 {} 个顶点权重为0", zero_weight_count);
        }

        log::info!(
            "GPU 蒙皮数据初始化完成: {} 顶点, {} 骨骼, 最大骨骼索引: {}",
            vertex_count,
            bone_count,
            max_bone_idx
        );
    }

    pub fn get_bone_indices_ptr(&self) -> *const i32 {
        packed_vertex_data_ptr(&self.bone_indices, self.vertices.len(), 4)
    }

    pub fn get_bone_indices(&self) -> &[i32] {
        &self.bone_indices
    }

    pub fn get_bone_weights_ptr(&self) -> *const f32 {
        packed_vertex_data_ptr(&self.bone_weights, self.vertices.len(), 4)
    }

    pub fn get_bone_weights(&self) -> &[f32] {
        &self.bone_weights
    }

    pub fn get_dynamic_bone_count(&self) -> usize {
        if let Some(ref physics) = self.physics {
            physics.get_dynamic_bone_indices().len()
        } else {
            0
        }
    }

    pub fn get_original_positions_ptr(&self) -> *const f32 {
        packed_vertex_data_ptr(&self.original_positions, self.vertices.len(), 3)
    }

    pub fn get_original_normals_ptr(&self) -> *const f32 {
        packed_vertex_data_ptr(&self.original_normals, self.vertices.len(), 3)
    }

    pub fn get_original_positions(&self) -> &[f32] {
        &self.original_positions
    }

    pub fn get_original_normals(&self) -> &[f32] {
        &self.original_normals
    }

    pub fn init_gpu_morph_data(&mut self) {
        if self.gpu_morph_initialized {
            return;
        }

        let vertex_count = self.vertices.len();

        self.vertex_morph_indices = (0..self.morph_manager.morph_count())
            .filter_map(|i| {
                let morph = self.morph_manager.get_morph(i)?;
                if morph.morph_type == crate::morph::MorphType::Vertex
                    && !morph.vertex_offsets.is_empty()
                {
                    Some(i)
                } else {
                    None
                }
            })
            .collect();

        self.vertex_morph_count = self.vertex_morph_indices.len();

        if self.vertex_morph_count == 0 {
            log::info!("模型没有顶点 Morph，跳过 GPU Morph 初始化");
            self.gpu_morph_initialized = true;
            return;
        }

        let total_floats = self.vertex_morph_count * vertex_count * 3;
        self.gpu_morph_offsets = vec![0.0f32; total_floats];
        self.gpu_morph_weights = vec![0.0f32; self.vertex_morph_count];

        for (morph_idx, &global_morph_idx) in self.vertex_morph_indices.iter().enumerate() {
            if let Some(morph) = self.morph_manager.get_morph(global_morph_idx) {
                let base_offset = morph_idx * vertex_count * 3;
                for offset in &morph.vertex_offsets {
                    let vid = offset.vertex_index as usize;
                    if vid < vertex_count {
                        let idx = base_offset + vid * 3;
                        self.gpu_morph_offsets[idx] = offset.offset.x;
                        self.gpu_morph_offsets[idx + 1] = offset.offset.y;
                        self.gpu_morph_offsets[idx + 2] = offset.offset.z;
                    }
                }
            }
        }

        self.gpu_morph_initialized = true;
        log::info!(
            "GPU Morph 数据初始化完成: {} 个顶点 Morph, 数据大小 {:.2} MB",
            self.vertex_morph_count,
            (total_floats * 4) as f64 / 1024.0 / 1024.0
        );
    }

    /// Expand group and flip morphs once for all GPU buffers.
    fn compute_and_cache_effective_weights(&mut self) {
        let morph_count = self.morph_manager.morph_count();
        if morph_count == 0 {
            return;
        }
        self.effective_weights_buf.resize(morph_count, 0.0);
        for w in self.effective_weights_buf.iter_mut() {
            *w = 0.0;
        }
        self.morph_manager
            .compute_effective_weights_into(&mut self.effective_weights_buf);
    }

    pub fn sync_gpu_morph_weights(&mut self) {
        self.compute_and_cache_effective_weights();
        self.sync_gpu_morph_weights_from_cache();
        self.sync_gpu_uv_morph_weights_from_cache();
    }

    fn sync_gpu_morph_weights_from_cache(&mut self) {
        if !self.gpu_morph_initialized || self.vertex_morph_count == 0 {
            return;
        }
        for (gpu_idx, &morph_idx) in self.vertex_morph_indices.iter().enumerate() {
            if gpu_idx < self.gpu_morph_weights.len()
                && morph_idx < self.effective_weights_buf.len()
            {
                self.gpu_morph_weights[gpu_idx] = self.effective_weights_buf[morph_idx];
            }
        }
    }

    pub fn get_vertex_morph_count(&self) -> usize {
        self.vertex_morph_count
    }

    pub fn get_gpu_morph_offsets_ptr(&self) -> *const f32 {
        nullable_slice_ptr(&self.gpu_morph_offsets)
    }

    pub fn get_gpu_morph_offsets_size(&self) -> usize {
        self.gpu_morph_offsets.len() * 4
    }

    pub fn get_gpu_morph_weights_ptr(&self) -> *const f32 {
        nullable_slice_ptr(&self.gpu_morph_weights)
    }

    pub fn is_gpu_morph_initialized(&self) -> bool {
        self.gpu_morph_initialized
    }

    pub fn init_gpu_uv_morph_data(&mut self) {
        if self.gpu_uv_morph_initialized {
            return;
        }

        let vertex_count = self.vertices.len();

        self.uv_morph_indices = (0..self.morph_manager.morph_count())
            .filter_map(|i| {
                let morph = self.morph_manager.get_morph(i)?;
                if (morph.morph_type == crate::morph::MorphType::Uv
                    || morph.morph_type == crate::morph::MorphType::AdditionalUv1)
                    && !morph.uv_offsets.is_empty()
                {
                    Some(i)
                } else {
                    None
                }
            })
            .collect();

        self.uv_morph_count = self.uv_morph_indices.len();

        if self.uv_morph_count == 0 {
            log::info!("模型没有 UV Morph，跳过 GPU UV Morph 初始化");
            self.gpu_uv_morph_initialized = true;
            return;
        }

        let total_floats = self.uv_morph_count * vertex_count * 2;
        self.gpu_uv_morph_offsets = vec![0.0f32; total_floats];
        self.gpu_uv_morph_weights = vec![0.0f32; self.uv_morph_count];

        for (morph_idx, &global_morph_idx) in self.uv_morph_indices.iter().enumerate() {
            if let Some(morph) = self.morph_manager.get_morph(global_morph_idx) {
                let base_offset = morph_idx * vertex_count * 2;
                for offset in &morph.uv_offsets {
                    let vid = offset.vertex_index as usize;
                    if vid < vertex_count {
                        let idx = base_offset + vid * 2;
                        self.gpu_uv_morph_offsets[idx] = offset.offset.x;
                        self.gpu_uv_morph_offsets[idx + 1] = offset.offset.y;
                    }
                }
            }
        }

        self.gpu_uv_morph_initialized = true;
        log::info!(
            "GPU UV Morph 数据初始化完成: {} 个 UV Morph, 数据大小 {:.2} KB",
            self.uv_morph_count,
            (total_floats * 4) as f64 / 1024.0
        );
    }

    fn sync_gpu_uv_morph_weights_from_cache(&mut self) {
        if !self.gpu_uv_morph_initialized || self.uv_morph_count == 0 {
            return;
        }
        for (gpu_idx, &morph_idx) in self.uv_morph_indices.iter().enumerate() {
            if gpu_idx < self.gpu_uv_morph_weights.len()
                && morph_idx < self.effective_weights_buf.len()
            {
                self.gpu_uv_morph_weights[gpu_idx] = self.effective_weights_buf[morph_idx];
            }
        }
    }

    pub fn get_uv_morph_count(&self) -> usize {
        self.uv_morph_count
    }

    pub fn get_gpu_uv_morph_offsets_ptr(&self) -> *const f32 {
        nullable_slice_ptr(&self.gpu_uv_morph_offsets)
    }

    pub fn get_gpu_uv_morph_offsets_size(&self) -> usize {
        self.gpu_uv_morph_offsets.len() * 4
    }

    pub fn get_gpu_uv_morph_weights_ptr(&self) -> *const f32 {
        nullable_slice_ptr(&self.gpu_uv_morph_weights)
    }

    pub fn is_gpu_uv_morph_initialized(&self) -> bool {
        self.gpu_uv_morph_initialized
    }

    pub fn get_material_morph_result_count(&self) -> usize {
        self.morph_manager.get_material_morph_results().len()
    }

    /// Pack the multiplier and additive offset in identical 28-float blocks.
    /// Each block contains diffuse (4), specular (3), strength (1), ambient (3), edge color (4), edge
    /// size (1) and texture, environment and toon tints (4 each).
    pub fn get_material_morph_results_flat(&mut self) -> &[f32] {
        let results = self.morph_manager.get_material_morph_results();
        let expected_len = results.len() * 56;
        self.material_morph_results_flat_cache.clear();
        self.material_morph_results_flat_cache.reserve(expected_len);
        for r in results {
            self.material_morph_results_flat_cache.extend_from_slice(&[
                r.mul.diffuse.x,
                r.mul.diffuse.y,
                r.mul.diffuse.z,
                r.mul.diffuse.w,
            ]);
            self.material_morph_results_flat_cache.extend_from_slice(&[
                r.mul.specular.x,
                r.mul.specular.y,
                r.mul.specular.z,
            ]);
            self.material_morph_results_flat_cache
                .push(r.mul.specular_strength);
            self.material_morph_results_flat_cache.extend_from_slice(&[
                r.mul.ambient.x,
                r.mul.ambient.y,
                r.mul.ambient.z,
            ]);
            self.material_morph_results_flat_cache.extend_from_slice(&[
                r.mul.edge_color.x,
                r.mul.edge_color.y,
                r.mul.edge_color.z,
                r.mul.edge_color.w,
            ]);
            self.material_morph_results_flat_cache.push(r.mul.edge_size);
            self.material_morph_results_flat_cache.extend_from_slice(&[
                r.mul.texture_tint.x,
                r.mul.texture_tint.y,
                r.mul.texture_tint.z,
                r.mul.texture_tint.w,
            ]);
            self.material_morph_results_flat_cache.extend_from_slice(&[
                r.mul.environment_tint.x,
                r.mul.environment_tint.y,
                r.mul.environment_tint.z,
                r.mul.environment_tint.w,
            ]);
            self.material_morph_results_flat_cache.extend_from_slice(&[
                r.mul.toon_tint.x,
                r.mul.toon_tint.y,
                r.mul.toon_tint.z,
                r.mul.toon_tint.w,
            ]);
            self.material_morph_results_flat_cache.extend_from_slice(&[
                r.add.diffuse.x,
                r.add.diffuse.y,
                r.add.diffuse.z,
                r.add.diffuse.w,
            ]);
            self.material_morph_results_flat_cache.extend_from_slice(&[
                r.add.specular.x,
                r.add.specular.y,
                r.add.specular.z,
            ]);
            self.material_morph_results_flat_cache
                .push(r.add.specular_strength);
            self.material_morph_results_flat_cache.extend_from_slice(&[
                r.add.ambient.x,
                r.add.ambient.y,
                r.add.ambient.z,
            ]);
            self.material_morph_results_flat_cache.extend_from_slice(&[
                r.add.edge_color.x,
                r.add.edge_color.y,
                r.add.edge_color.z,
                r.add.edge_color.w,
            ]);
            self.material_morph_results_flat_cache.push(r.add.edge_size);
            self.material_morph_results_flat_cache.extend_from_slice(&[
                r.add.texture_tint.x,
                r.add.texture_tint.y,
                r.add.texture_tint.z,
                r.add.texture_tint.w,
            ]);
            self.material_morph_results_flat_cache.extend_from_slice(&[
                r.add.environment_tint.x,
                r.add.environment_tint.y,
                r.add.environment_tint.z,
                r.add.environment_tint.w,
            ]);
            self.material_morph_results_flat_cache.extend_from_slice(&[
                r.add.toon_tint.x,
                r.add.toon_tint.y,
                r.add.toon_tint.z,
                r.add.toon_tint.w,
            ]);
        }
        &self.material_morph_results_flat_cache
    }

    pub fn set_vpd_bone_override(&mut self, bone_index: usize, translation: Vec3, rotation: Quat) {
        self.vpd_bone_overrides
            .insert(bone_index, (translation, rotation));
    }

    pub fn clear_vpd_bone_overrides(&mut self) {
        self.vpd_bone_overrides.clear();
    }

    fn apply_vpd_bone_overrides(&mut self) {
        for (&bone_index, &(translation, rotation)) in &self.vpd_bone_overrides {
            let t = self.bone_manager.convert_vmd_translation(translation);
            let r = self.bone_manager.convert_vmd_rotation(rotation);
            self.bone_manager.set_bone_translation(bone_index, t);
            self.bone_manager.set_bone_rotation(bone_index, r);
        }
    }

    /// Update the pose and morph buffers while leaving vertex skinning to the GPU.
    #[allow(unreachable_code)]
    pub fn tick_animation_no_skinning(&mut self, elapsed: f32) {
        self.tick_animation_internal(elapsed, false);
        return;
        self.animation_layer_manager.update(elapsed);
        self.begin_animation();

        self.animation_layer_manager
            .evaluate_normalized(&mut self.bone_manager, &mut self.morph_manager);

        self.apply_vpd_bone_overrides();

        self.update_auto_blink(elapsed);

        if !self.vr_enabled {
            self.apply_head_rotation();
        }
        self.update_morph_animation();

        // Share the expanded weights between vertex and UV uploads.
        self.compute_and_cache_effective_weights();
        self.sync_gpu_morph_weights_from_cache();
        self.sync_gpu_uv_morph_weights_from_cache();

        self.update_node_animation(false);

        if self.vr_enabled {
            let strength = self.vr_ik_strength;
            if let Some(frame) = self.vr_tracking_frame {
                self.vr_debug_state = self.vr_ik_solver.solve_tracking_frame(
                    &mut self.bone_manager,
                    &frame,
                    strength,
                );
            } else {
                let tracking = self.vr_tracking_data;
                self.vr_ik_solver
                    .solve(&mut self.bone_manager, &tracking, strength);
                self.vr_debug_state = VrDebugState::default();
            }
        } else {
            self.vr_debug_state = VrDebugState::default();
        }

        let physics_enabled = self.physics_enabled && self.physics.is_some();

        self.update_physics(elapsed);
        self.update_node_animation(true);
        self.end_physics_update();
        self.end_animation();

        self.apply_transition_blend(elapsed);

        if !self.debug_logged && physics_enabled {
            self.debug_logged = true;
            if let Some(ref physics) = self.physics {
                let dynamic_count = physics.get_dynamic_bone_indices().len();
                log::info!("GPU蒙皮物理调试: 物理已启用, {} 个动态骨骼", dynamic_count);
            }
        }
    }

    fn tick_animation_internal(&mut self, elapsed: f32, cpu_skinning: bool) {
        if self.is_vrm && elapsed.is_finite() && elapsed > 0.0 {
            self.vrm_material_time += elapsed as f64;
        }
        self.with_vrm_runtime_state(|model, runtime_state| {
            runtime_state.apply_inputs(model);
        });

        self.animation_layer_manager.update(elapsed);
        self.begin_animation();
        self.bone_manager.reset_all_ik_enabled();

        self.animation_layer_manager
            .evaluate_normalized(&mut self.bone_manager, &mut self.morph_manager);

        self.apply_vpd_bone_overrides();
        self.update_auto_blink(elapsed);

        if !self.vr_enabled {
            self.apply_head_rotation();
        }

        self.with_vrm_runtime_state(|model, runtime_state| {
            runtime_state.process_expressions(model);
        });

        self.update_morph_animation();

        if !cpu_skinning {
            self.compute_and_cache_effective_weights();
            self.sync_gpu_morph_weights_from_cache();
            self.sync_gpu_uv_morph_weights_from_cache();
        }

        if self.vr_enabled {
            self.vr_locomotion.set_head_pose(self.vr_tracking_frame.map(|frame| frame.head));
            self.vr_locomotion.prepare(&mut self.bone_manager, elapsed);
            self.vr_ik_solver.set_body_movement_rotation(self.vr_locomotion.body_rotation());
            self.vr_ik_solver.set_water_pose_limit(self.vr_locomotion.water_pose_limit());
        } else {
            self.desktop_pose.prepare(&mut self.bone_manager);
        }
        self.update_node_animation(false);

        if self.vr_enabled {
            let strength = self.vr_ik_strength;
            if let Some(frame) = self.vr_tracking_frame {
                self.vr_debug_state = self.vr_ik_solver.solve_tracking_frame(
                    &mut self.bone_manager,
                    &frame,
                    strength,
                );
            } else {
                let tracking = self.vr_tracking_data;
                self.vr_ik_solver
                    .solve(&mut self.bone_manager, &tracking, strength);
                self.vr_debug_state = VrDebugState::default();
            }
        } else {
            self.vr_debug_state = VrDebugState::default();
        }

        if self.vr_enabled {
            if let Some((projection, visible_tilt, neutral_tilt)) = self.vr_ik_solver.take_water_projection() {
                // Keep the last feasible pose so a quick turn cannot restore an earlier, excessive
                // tilt.
                self.vr_locomotion.accept_water_projection(projection, visible_tilt, neutral_tilt);
            }
            self.vr_locomotion.apply(&mut self.bone_manager);
            self.vr_fingers.apply(&mut self.bone_manager);
        } else {
            self.desktop_pose.apply(&mut self.bone_manager);
        }
        self.with_vrm_runtime_state(|model, runtime_state| {
            runtime_state.process_post_ik(model, elapsed);
        });

        let physics_enabled = !self.is_vrm && self.physics_enabled && self.physics.is_some();
        if physics_enabled {
            self.update_physics(elapsed);
            self.update_node_animation(true);
            self.end_physics_update();
        }

        self.end_animation();

        self.with_vrm_runtime_state(|model, runtime_state| {
            runtime_state.refresh_output(model);
        });

        self.apply_transition_blend(elapsed);

        if cpu_skinning {
            self.update();
        } else if !self.debug_logged && physics_enabled {
            self.debug_logged = true;
            if let Some(ref physics) = self.physics {
                let dynamic_count = physics.get_dynamic_bone_indices().len();
                log::info!(
                    "GPU skinning physics debug: {} dynamic bones",
                    dynamic_count
                );
            }
        }
    }

    pub fn init_physics(&mut self) -> bool {
        if self.rigid_bodies.is_empty() {
            log::debug!("模型没有刚体数据，跳过物理初始化");
            return false;
        }

        let mut physics = match MMDPhysics::new() {
            Some(p) => p,
            None => {
                log::error!("[Bullet3] 物理世界创建失败，跳过物理初始化");
                return false;
            }
        };

        let bone_count = self.bone_manager.bone_count();
        self.physics_bone_transforms_buf
            .resize(bone_count, Mat4::IDENTITY);
        for i in 0..bone_count {
            self.physics_bone_transforms_buf[i] = self.bone_manager.get_global_transform(i);
        }

        physics.build_physics(
            &self.rigid_bodies,
            &self.joints,
            &self.physics_bone_transforms_buf,
        );
        physics.initialize(&self.physics_bone_transforms_buf);

        self.physics = Some(physics);
        self.physics_enabled = true;
        true
    }

    pub fn reset_physics(&mut self) {
        if let Some(ref mut physics) = self.physics {
            physics.reset();
        }
    }

    pub fn set_physics_enabled(&mut self, enabled: bool) {
        self.physics_enabled = enabled;
    }

    pub fn is_physics_enabled(&self) -> bool {
        self.physics_enabled && self.physics.is_some()
    }

    pub fn has_physics(&self) -> bool {
        self.physics.is_some()
    }

    /// Sync kinematic bodies, step Bullet, then copy dynamic transforms back to the skeleton.
    pub fn update_physics(&mut self, delta_time: f32) {
        let config = crate::physics::config::get_config();

        if !config.enabled || !self.physics_enabled || self.physics.is_none() {
            return;
        }

        let bone_count = self.bone_manager.bone_count();
        self.physics_bone_transforms_buf
            .resize(bone_count, Mat4::IDENTITY);
        for i in 0..bone_count {
            self.physics_bone_transforms_buf[i] = self.bone_manager.get_global_transform(i);
        }

        let model_transform = self.model_transform;

        let mut physics = self.physics.take().unwrap();

        physics.sync_bodies_with_model_velocity(
            &self.physics_bone_transforms_buf,
            delta_time,
            model_transform,
            &config,
        );

        physics.step_simulation(delta_time, &config);

        let dynamic_bone_transforms =
            physics.get_dynamic_bone_transforms(&self.physics_bone_transforms_buf);

        for &(bone_idx, transform) in dynamic_bone_transforms {
            if self.vr_enabled && (self.vr_locomotion.controls_bone(bone_idx)
                || self.vr_fingers.controls_bone(bone_idx))
                || (!self.vr_enabled && self.desktop_pose.controls_bone(bone_idx)) {
                continue;
            }
            self.bone_manager
                .set_global_transform_physics(bone_idx, transform);
        }

        // Leg IK owns its chains and append copies. Hair and clothing still collide with the animated
        // legs.
        let filtered_indices;
        let physics_bone_indices = if self.vr_enabled {
            filtered_indices = physics.get_dynamic_bone_indices().iter().copied()
                .filter(|&index| !self.vr_locomotion.controls_bone(index)
                    && !self.vr_fingers.controls_bone(index)).collect();
            &filtered_indices
        } else if self.desktop_pose.is_active() {
            filtered_indices = physics.get_dynamic_bone_indices().iter().copied()
                .filter(|&index| !self.desktop_pose.controls_bone(index)).collect();
            &filtered_indices
        } else {
            physics.get_dynamic_bone_indices()
        };
        self.bone_manager
            .set_physics_bone_indices(physics_bone_indices);
        self.bone_manager
            .update_non_physics_children(physics_bone_indices);

        self.physics = Some(physics);
    }

    fn end_physics_update(&mut self) {
        self.bone_manager.clear_physics_bone_indices();
    }

    pub fn get_physics_debug_info(&self) -> String {
        use crate::physics::PhysicsMode;

        if let Some(ref physics) = self.physics {
            let mut info = String::from("{\n");

            info.push_str("  \"rigid_bodies\": [\n");
            for (i, rb) in physics.rigid_bodies.iter().enumerate() {
                let type_str = match rb.physics_mode {
                    PhysicsMode::FollowBone => "FollowBone",
                    PhysicsMode::Physics => "Physics",
                    PhysicsMode::PhysicsWithBone => "PhysicsWithBone",
                };
                let escaped_name = rb.name.replace('\\', "\\\\").replace('"', "\\\"");
                info.push_str(&format!(
                    "    {{\"index\": {}, \"name\": \"{}\", \"type\": \"{}\", \"bone\": {}, \"mass\": {:.3}}}",
                    i, escaped_name, type_str, rb.bone_index, rb.mass
                ));
                if i < physics.rigid_bodies.len() - 1 {
                    info.push_str(",\n");
                } else {
                    info.push_str("\n");
                }
            }
            info.push_str("  ],\n");

            let kinematic_count = physics
                .rigid_bodies
                .iter()
                .filter(|rb| rb.physics_mode == PhysicsMode::FollowBone)
                .count();
            let dynamic_count = physics
                .rigid_bodies
                .iter()
                .filter(|rb| rb.physics_mode == PhysicsMode::Physics)
                .count();
            let dynamic_bone_count = physics
                .rigid_bodies
                .iter()
                .filter(|rb| rb.physics_mode == PhysicsMode::PhysicsWithBone)
                .count();

            info.push_str(&format!(
                "  \"stats\": {{\"total_rb\": {}, \"kinematic\": {}, \"dynamic\": {}, \"dynamic_bone\": {}, \"joints\": {}}}\n",
                physics.rigid_bodies.len(), kinematic_count, dynamic_count, dynamic_bone_count, physics.joint_count()
            ));

            info.push_str("}");
            info
        } else {
            String::from("{\"error\": \"no physics\"}")
        }
    }

    pub fn set_vr_enabled(&mut self, enabled: bool) {
        if let Some(runtime_state) = self.vrm_runtime_state.as_mut() {
            runtime_state.drives_tracking = false;
        }
        self.vr_enabled = enabled;
        if enabled { self.desktop_pose.reset(); }
        if !enabled {
            self.vr_locomotion.reset();
            self.vr_ik_solver.set_body_movement_rotation(Quat::IDENTITY);
            self.vr_ik_solver.set_water_pose_limit(None);
            self.vr_fingers.reset();
        }
    }

    pub fn set_vr_finger_tracking(&mut self, angles: &[f32; 40], valid_hands: u8) {
        self.vr_fingers.set_input(angles, valid_hands);
    }

    pub fn set_vr_thumb_calibration(&mut self, left_twist_radians: f32, right_twist_radians: f32) {
        self.vr_fingers.set_thumb_calibration(left_twist_radians, right_twist_radians);
    }

    pub fn set_vr_locomotion(&mut self, sample_id: i64, velocity_x: f32, velocity_z: f32,
        turn_rate: f32, allowed: bool, crouching: bool) {
        self.set_vr_movement(sample_id, velocity_x, 0.0, velocity_z, turn_rate,
            if allowed { VrMovementMode::Ground as i32 } else { VrMovementMode::Disabled as i32 }, crouching);
    }

    pub fn set_vr_movement(&mut self, sample_id: i64, velocity_x: f32, velocity_y: f32,
        velocity_z: f32, turn_rate: f32, mode: i32, crouching: bool) {
        let mode = VrMovementMode::from_id(mode);
        self.vr_locomotion.set_input(VrLocomotionInput {
            sample_id, velocity: Vec3::new(velocity_x, velocity_y, velocity_z),
            turn_rate, allowed: mode != VrMovementMode::Disabled, mode, crouching,
        });
    }

    pub fn set_vr_movement_options(&mut self, flight_enabled: bool, swim_enabled: bool, flight_max_tilt: f32) {
        self.vr_locomotion.set_options(flight_enabled, swim_enabled, flight_max_tilt);
        self.desktop_pose.set_options(flight_enabled, swim_enabled, flight_max_tilt);
        self.vr_ik_solver.set_body_movement_rotation(self.vr_locomotion.body_rotation());
        self.vr_ik_solver.set_water_pose_limit(self.vr_locomotion.water_pose_limit());
    }

    /// Independent desktop movement input. A real VR runtime always wins.
    pub fn set_desktop_pose(&mut self, sample: i64, enabled: bool, mode: i32, values: &[f32; 14]) {
        self.desktop_pose.set_input(sample, enabled && !self.vr_enabled, mode, values);
    }

    pub fn set_vr_arm_length_scale(&mut self, scale: f32) {
        self.vr_ik_solver.set_arm_length_scale(scale);
    }

    /// Unscaled bind-pose dimensions: eye Y, L/R arm lengths, L/R shoulder xyz.
    pub fn vr_calibration_dimensions(&mut self) -> [f32; 9] {
        let eyes = self.get_eye_bone_rest_position();
        let eye_height = if eyes.y.is_finite() && eyes.y > 0.0 {
            eyes.y
        } else {
            self.get_head_bone_rest_position_y()
        };
        let arms = self.vr_ik_solver.arm_calibration_dimensions(&self.bone_manager);
        let mut dimensions = [0.0; 9];
        dimensions[0] = eye_height;
        dimensions[1..].copy_from_slice(&arms);
        dimensions
    }

    pub fn is_vr_enabled(&self) -> bool {
        self.vr_enabled
    }

    pub(crate) fn set_vr_tracking_frame(&mut self, frame: Option<VrTrackingFrame>) {
        self.vr_tracking_frame = frame;
        if let Some(frame) = frame {
            self.vr_tracking_data = frame.to_tracking_packet();
        } else {
            self.vr_tracking_data = [0.0; 21];
        }
    }

    pub fn set_vr_tracking_data(&mut self, data: &[f32]) {
        if data.len() == 21 {
            self.vr_tracking_data.copy_from_slice(data);
            let arm_ik_calibration = self
                .vr_tracking_frame
                .map(|frame| frame.arm_ik_calibration)
                .unwrap_or_else(ArmIkCalibration::default);
            let body_calibration = self
                .vr_tracking_frame
                .map(|frame| frame.body_calibration)
                .unwrap_or_default();
            self.vr_tracking_frame = Some(VrTrackingFrame::from_tracking_packet(
                &self.vr_tracking_data,
                arm_ik_calibration,
                body_calibration,
            ));
        }
    }

    pub fn set_vr_ik_strength(&mut self, strength: f32) {
        self.vr_ik_strength = strength.clamp(0.0, 1.0);
    }

    pub fn vr_tracking_data(&self) -> &[f32; 21] {
        &self.vr_tracking_data
    }

    pub fn vr_ik_strength(&self) -> f32 {
        self.vr_ik_strength
    }

    pub fn vr_debug_snapshot(&self) -> ModelVrDebugSnapshot {
        ModelVrDebugSnapshot {
            head_local_model: self.vr_debug_state.head_local_model,
            body_anchor_model: self.vr_debug_state.body_anchor_model,
            left_palm_target_model: self.vr_debug_state.left_palm_target_model,
            right_palm_target_model: self.vr_debug_state.right_palm_target_model,
            left_auto_wrist_offset_model: self.vr_debug_state.left_auto_wrist_offset_model,
            right_auto_wrist_offset_model: self.vr_debug_state.right_auto_wrist_offset_model,
            left_wrist_solved_model: self.vr_debug_state.left_wrist_solved_model,
            right_wrist_solved_model: self.vr_debug_state.right_wrist_solved_model,
            left_wrist_error_cm: self.vr_debug_state.left_wrist_error_cm,
            right_wrist_error_cm: self.vr_debug_state.right_wrist_error_cm,
        }
    }

    pub(crate) fn vr_debug_state(&self) -> VrDebugState {
        self.vr_debug_state
    }

    fn init_hand_detection(&mut self) {
        if self.hand_detection_initialized {
            return;
        }
        self.hand_detection_initialized = true;

        let left_names = [
            "左腕",
            "左手首",
            "左親指０",
            "左親指１",
            "左親指２",
            "左人指１",
            "左人指２",
            "左人指３",
            "左中指１",
            "左中指２",
            "左中指３",
            "左薬指１",
            "左薬指２",
            "左薬指３",
            "左小指１",
            "左小指２",
            "左小指３",
        ];
        let right_names = [
            "右腕",
            "右手首",
            "右親指０",
            "右親指１",
            "右親指２",
            "右人指１",
            "右人指２",
            "右人指３",
            "右中指１",
            "右中指２",
            "右中指３",
            "右薬指１",
            "右薬指２",
            "右薬指３",
            "右小指１",
            "右小指２",
            "右小指３",
        ];

        let mut left_bones = std::collections::HashSet::new();
        let mut right_bones = std::collections::HashSet::new();

        for name in &left_names {
            if let Some(idx) = self.bone_manager.find_bone_by_name(name) {
                left_bones.insert(idx as i32);
            }
        }
        for name in &right_names {
            if let Some(idx) = self.bone_manager.find_bone_by_name(name) {
                right_bones.insert(idx as i32);
            }
        }

        log::info!(
            "VR 手部检测: 左手骨骼={}, 右手骨骼={}",
            left_bones.len(),
            right_bones.len()
        );

        if left_bones.is_empty() && right_bones.is_empty() {
            self.hand_submesh_flags = vec![0u8; self.submeshes.len()];
            log::warn!("未找到手部骨骼，手部模式不可用");
            return;
        }

        self.hand_submesh_flags = Vec::with_capacity(self.submeshes.len());

        for submesh in &self.submeshes {
            let begin = submesh.begin_index as usize;
            let count = submesh.index_count as usize;
            let mut left_weight_sum = 0.0f32;
            let mut right_weight_sum = 0.0f32;
            let mut total_weight_sum = 0.0f32;

            for idx_offset in 0..count {
                let index_pos = begin + idx_offset;
                if index_pos >= self.indices.len() {
                    break;
                }
                let vi = self.indices[index_pos] as usize;
                if vi >= self.weights.len() {
                    continue;
                }

                let pairs: Vec<(i32, f32)> = match &self.weights[vi] {
                    VertexWeight::Bdef1 { bone } => vec![(*bone, 1.0)],
                    VertexWeight::Bdef2 { bones, weight } => {
                        vec![(bones[0], *weight), (bones[1], 1.0 - *weight)]
                    }
                    VertexWeight::Bdef4 { bones, weights } => {
                        (0..4).map(|j| (bones[j], weights[j])).collect()
                    }
                    VertexWeight::Sdef { bones, weight, .. } => {
                        vec![(bones[0], *weight), (bones[1], 1.0 - *weight)]
                    }
                    VertexWeight::Qdef { bones, weights } => {
                        (0..4).map(|j| (bones[j], weights[j])).collect()
                    }
                };

                for (bone_id, w) in &pairs {
                    total_weight_sum += w;
                    if left_bones.contains(bone_id) {
                        left_weight_sum += w;
                    }
                    if right_bones.contains(bone_id) {
                        right_weight_sum += w;
                    }
                }
            }

            // Only assign a submesh to a hand when that hand accounts for over 60% of the weight.
            let flag = if total_weight_sum > 0.0 {
                let left_ratio = left_weight_sum / total_weight_sum;
                let right_ratio = right_weight_sum / total_weight_sum;
                if left_ratio > 0.6 {
                    1u8
                } else if right_ratio > 0.6 {
                    2u8
                } else {
                    0u8
                }
            } else {
                0u8
            };

            self.hand_submesh_flags.push(flag);

            if flag != 0 {
                let mat_name = self
                    .materials
                    .get(submesh.material_id as usize)
                    .map(|m| m.name.as_str())
                    .unwrap_or("?");
                let side = if flag == 1 { "左手" } else { "右手" };
                log::info!(
                    "  [{}] submesh={}, material={}",
                    side,
                    self.hand_submesh_flags.len() - 1,
                    mat_name
                );
            }
        }
    }

    pub fn set_vr_hand_mode(&mut self, mode: u8) {
        if !self.hand_detection_initialized {
            self.init_hand_detection();
        }

        let old_mode = self.vr_hand_mode;
        self.vr_hand_mode = mode;

        if mode == old_mode {
            return;
        }

        self.refresh_effective_material_visibility();
    }

    pub fn memory_usage(&self) -> u64 {
        use std::mem::size_of;
        let mut total: u64 = 0;

        total += (self.vertices.capacity() * size_of::<RuntimeVertex>()) as u64;
        total += (self.indices.capacity() * size_of::<u32>()) as u64;
        total += (self.weights.capacity() * size_of::<VertexWeight>()) as u64;
        total += (self.materials.capacity() * size_of::<MmdMaterial>()) as u64;
        total += (self.submeshes.capacity() * size_of::<SubMesh>()) as u64;
        for s in &self.texture_paths {
            total += s.capacity() as u64;
        }
        total += (self.texture_paths.capacity() * size_of::<String>()) as u64;

        total +=
            (self.rigid_bodies.capacity() * size_of::<mmd::pmx::rigid_body::RigidBody>()) as u64;
        total += (self.joints.capacity() * size_of::<mmd::pmx::joint::Joint>()) as u64;

        total += (self.update_positions.capacity() * size_of::<Vec3>()) as u64;
        total += (self.update_normals.capacity() * size_of::<Vec3>()) as u64;
        total += (self.update_uvs.capacity() * size_of::<Vec2>()) as u64;
        total += (self.vrm_uv1.capacity() * size_of::<Vec2>()) as u64;
        total += (self.vrm_colors.capacity() * size_of::<Vec4>()) as u64;
        if let Some(groups) = &self.vrm_submesh_center_weights {
            total += (groups.capacity() * size_of::<Vec<(usize,Vec4)>>()) as u64;
            total += groups.iter().map(|bones|(bones.capacity()*size_of::<(usize,Vec4)>()) as u64).sum::<u64>();
        }
        total += (self.update_positions_raw.capacity() * size_of::<f32>()) as u64;
        total += (self.update_normals_raw.capacity() * size_of::<f32>()) as u64;
        total += (self.update_uvs_raw.capacity() * size_of::<f32>()) as u64;

        total += (self.bone_indices.capacity() * size_of::<i32>()) as u64;
        total += (self.bone_weights.capacity() * size_of::<f32>()) as u64;
        total += (self.original_positions.capacity() * size_of::<f32>()) as u64;
        total += (self.original_normals.capacity() * size_of::<f32>()) as u64;

        total += (self.gpu_morph_offsets.capacity() * size_of::<f32>()) as u64;
        total += (self.gpu_morph_weights.capacity() * size_of::<f32>()) as u64;
        total += (self.vertex_morph_indices.capacity() * size_of::<usize>()) as u64;

        total += (self.gpu_uv_morph_offsets.capacity() * size_of::<f32>()) as u64;
        total += (self.gpu_uv_morph_weights.capacity() * size_of::<f32>()) as u64;
        total += (self.uv_morph_indices.capacity() * size_of::<usize>()) as u64;

        total += (self.material_morph_results_flat_cache.capacity() * size_of::<f32>()) as u64;

        total += (self.physics_bone_transforms_buf.capacity() * size_of::<Mat4>()) as u64;
        total += (self.transition_matrices.capacity() * size_of::<Mat4>()) as u64;

        total += (self.material_visible.capacity() * size_of::<bool>()) as u64;
        total += (self.head_submesh_flags.capacity() * size_of::<bool>()) as u64;

        total += self.bone_manager.memory_usage();
        total += self.morph_manager.memory_usage();

        total += (self.vpd_bone_overrides.capacity()
            * (size_of::<usize>() + size_of::<(Vec3, Quat)>())) as u64;

        total
    }
}

fn java_tracking_input_from_packet(packet: &[f32; 21]) -> VrmTrackingInput {
    VrmTrackingInput {
        head: java_tracked_pose_from_slice(&packet[0..7]),
        right_hand: java_tracked_pose_from_slice(&packet[7..14]),
        left_hand: java_tracked_pose_from_slice(&packet[14..21]),
    }
}

fn java_tracked_pose_from_slice(values: &[f32]) -> TrackedPose {
    let rotation = Quat::from_xyzw(values[3], values[4], values[5], values[6]);
    let valid = rotation.length_squared() > 1e-6;

    TrackedPose {
        position: Vec3::new(values[0], values[1], values[2]),
        orientation: if valid {
            rotation.normalize()
        } else {
            Quat::IDENTITY
        },
        valid,
    }
}

impl Default for MmdModel {
    fn default() -> Self {
        Self::new()
    }
}

fn normalized_material_visibility(source: &[bool], material_count: usize) -> Vec<bool> {
    if source.len() == material_count {
        return source.to_vec();
    }

    let mut visible = vec![true; material_count];
    for (index, value) in source.iter().copied().enumerate().take(material_count) {
        visible[index] = value;
    }
    visible
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::skeleton::BoneLink;
    use crate::vr::{VrTrackedPose, XR_TO_MODEL_SCALE};
    use crate::vrm_runtime::{ArmIkHandCalibration, BodyTrackingCalibration};

    fn vrm_test_extensions() -> VrmExtensions {
        VrmExtensions {
            version: crate::model::VrmVersion::V0x,
            humanoid: Default::default(), expressions: Default::default(),
            mtoon_materials: vec![], spring_bones: Default::default(),
            first_person: Default::default(), look_at: None, node_constraints: vec![],
        }
    }

    fn pose_copy_model() -> MmdModel {
        use crate::morph::{Morph, MorphType, VertexMorphOffset, BoneMorphOffset,
            UvMorphOffset, GroupMorphOffset, MaterialMorphOffset};
        let mut m = make_material_visibility_test_model();
        m.name = "pose-copy-fixture".to_owned();
        let mut wrist = BoneLink::new("左手首".to_owned());
        wrist.parent_index = 0;
        wrist.initial_position = Vec3::new(2.0, 1.0, 0.0);
        m.bone_manager.add_bone(wrist);
        m.bone_manager.build_hierarchy();
        m.vertices = vec![RuntimeVertex { position: Vec3::new(3.0, 1.0, 0.0), normal: Vec3::Y, uv: Vec2::new(0.2, 0.3) }];
        m.weights = vec![VertexWeight::Bdef1 { bone: 1 }];
        m.update_positions = vec![Vec3::ZERO];
        m.update_normals = vec![Vec3::ZERO];
        m.update_uvs = vec![Vec2::ZERO];
        m.morph_manager.set_vertex_count(1);
        m.morph_manager.set_material_count(3);
        let mut vertex = Morph::new("smile".into(), MorphType::Vertex);
        vertex.vertex_offsets.push(VertexMorphOffset { vertex_index: 0, offset: Vec3::Z });
        m.morph_manager.add_morph(vertex);
        let mut bone = Morph::new("finger-expression".into(), MorphType::Bone);
        bone.bone_offsets.push(BoneMorphOffset { bone_index: 1, translation: Vec3::Y, rotation: Quat::from_rotation_x(0.2).into() });
        m.morph_manager.add_morph(bone);
        let mut uv = Morph::new("uv".into(), MorphType::Uv);
        uv.uv_offsets.push(UvMorphOffset { vertex_index: 0, offset: Vec4::new(0.1, 0.2, 0.0, 0.0) });
        m.morph_manager.add_morph(uv);
        let mut material = Morph::new("blush".into(), MorphType::Material);
        material.material_offsets.push(MaterialMorphOffset { material_index: 0, operation: 1,
            diffuse: Vec4::new(0.2, 0.0, 0.0, -0.2), specular: Vec3::ZERO, specular_strength: 0.0,
            ambient: Vec3::ZERO, edge_color: Vec4::ZERO, edge_size: 0.0, texture_tint: Vec4::ZERO,
            environment_tint: Vec4::ZERO, toon_tint: Vec4::ZERO });
        m.morph_manager.add_morph(material);
        let mut group = Morph::new("expression".into(), MorphType::Group);
        for index in 0..4 { group.group_offsets.push(GroupMorphOffset { morph_index: index, influence: 1.0 }); }
        m.morph_manager.add_morph(group);
        m.init_gpu_skinning_data();
        m.init_gpu_morph_data();
        m.init_gpu_uv_morph_data();
        m
    }

    #[test]
    fn native_vertex_pointers_reject_empty_uninitialized_and_incomplete_arrays() {
        let mut model=MmdModel::new();
        assert!(model.get_positions_ptr().is_null());
        assert!(model.get_normals_ptr().is_null());
        assert!(model.get_uvs_ptr().is_null());
        assert!(model.get_indices_ptr().is_null());
        assert!(model.get_bone_indices_ptr().is_null());
        assert!(model.get_bone_weights_ptr().is_null());
        assert!(model.get_original_positions_ptr().is_null());
        assert!(model.get_original_normals_ptr().is_null());
        assert!(model.get_gpu_morph_offsets_ptr().is_null());
        assert!(model.get_gpu_morph_weights_ptr().is_null());
        assert!(model.get_gpu_uv_morph_offsets_ptr().is_null());
        assert!(model.get_gpu_uv_morph_weights_ptr().is_null());
        model.vertices.push(RuntimeVertex{position:Vec3::new(1.0,2.0,3.0),normal:Vec3::Y,uv:Vec2::ZERO});
        model.weights.push(VertexWeight::Bdef1{bone:0});
        assert!(model.get_original_positions_ptr().is_null(),"CPU models do not initialize GPU source arrays");
        assert!(model.get_original_normals_ptr().is_null());
        model.init_gpu_skinning_data();
        assert_eq!(model.get_original_positions(),&[1.0,2.0,3.0]);
        assert_eq!(model.get_original_normals(),&[0.0,1.0,0.0]);
        assert!(!model.get_original_positions_ptr().is_null());
        assert!(!model.get_original_normals_ptr().is_null());
        assert!(!model.get_bone_indices_ptr().is_null());
        assert!(!model.get_bone_weights_ptr().is_null());
        model.original_positions.pop();model.original_normals.pop();
        model.bone_indices.pop();model.bone_weights.pop();
        assert!(model.get_original_positions_ptr().is_null());
        assert!(model.get_original_normals_ptr().is_null());
        assert!(model.get_bone_indices_ptr().is_null());
        assert!(model.get_bone_weights_ptr().is_null());
        model.update_positions_raw=vec![0.0;2];model.update_normals_raw=vec![0.0;2];model.update_uvs_raw=vec![0.0];
        assert!(model.get_positions_ptr().is_null());assert!(model.get_normals_ptr().is_null());assert!(model.get_uvs_ptr().is_null());
        model.update_positions_raw.push(0.0);model.update_normals_raw.push(0.0);model.update_uvs_raw.push(0.0);
        assert!(!model.get_positions_ptr().is_null());assert!(!model.get_normals_ptr().is_null());assert!(!model.get_uvs_ptr().is_null());
    }

    #[test]
    fn pose_copy_rebuilds_cpu_from_gpu_pose_and_copies_expression_without_world_flags() {
        let mut source = pose_copy_model();
        let mut target = pose_copy_model();
        source.set_first_person_mode(true);
        source.set_vr_enabled(true);
        source.physics_enabled = true;
        source.model_transform = Mat4::from_translation(Vec3::splat(100.0));
        source.morph_manager.set_morph_weight(4, 0.5);
        source.vrm_material_time = 4.25;
        source.begin_animation();
        source.bone_manager.set_bone_rotation(0, Quat::from_rotation_y(0.7));
        source.update_morph_animation();
        source.update_node_animation(false);
        source.end_animation();
        // Emulate GPU source: raw CPU output has never been skinned this frame.
        source.update_positions_raw = vec![1000.0; 3];
        let source_hand = source.get_left_hand_matrix();
        let matrices = source.bone_manager.get_skinning_matrices().to_vec();
        let expected = matrices[1].transform_point3(source.vertices[0].position + Vec3::Z * 0.5);
        target.physics_enabled = false;
        target.set_material_visible(2, false);
        target.model_transform = Mat4::from_translation(Vec3::new(4.0, 5.0, 6.0));
        for _ in 0..3 {
            assert!(target.copy_pose_from(&source));
            assert_eq!(target.vrm_material_time,4.25);
            assert!(target.update_positions[0].distance(expected) < 1e-5);
            assert_eq!(target.update_positions_raw, expected.to_array());
            assert_eq!(target.bone_manager.get_skinning_matrices(), matrices);
            assert_eq!(target.get_left_hand_matrix(), source_hand);
            assert!((target.update_uvs[0] - Vec2::new(0.25, 0.4)).length() < 1e-6);
            assert_eq!(target.gpu_morph_weights, vec![0.5]);
            assert_eq!(target.gpu_uv_morph_weights, vec![0.5]);
            assert_eq!(target.get_material_morph_results_flat(), source.get_material_morph_results_flat());
            assert!(!target.vr_enabled && !target.first_person_enabled && !target.physics_enabled);
            assert!(target.is_material_visible(1));
            assert!(!target.is_material_visible(2));
            assert_eq!(target.model_transform.w_axis.truncate(), Vec3::new(4.0, 5.0, 6.0));
            assert_eq!(source.update_positions_raw, vec![1000.0; 3]);
            assert_eq!(source.get_left_hand_matrix(), source_hand);
        }
        // Already-skinned CPU source must produce the same output, not skin twice.
        source.update();
        assert!(target.copy_pose_from(&source));
        assert!(target.update_positions[0].distance(source.update_positions[0]) < 1e-5);
    }

    #[test]
    fn pose_copy_rejects_incompatible_skeleton_without_partial_changes() {
        let source = pose_copy_model();
        let mut target = pose_copy_model();
        target.bone_manager.get_bone_mut(1).unwrap().name = "different_joint".to_owned();
        target.update_positions_raw = vec![7.0; 3];
        target.morph_manager.set_morph_weight(4, 0.75);
        assert!(!target.copy_pose_from(&source));
        assert_eq!(target.update_positions_raw, vec![7.0; 3]);
        assert_eq!(target.morph_manager.get_morph_weight(4), 0.75);
    }

    #[test]
    fn set_first_person_mode_should_restore_user_material_visibility() {
        let mut model = make_material_visibility_test_model();
        model.set_material_visible(2, false);

        model.set_first_person_mode(true);

        assert!(model.is_material_visible(0));
        assert!(!model.is_material_visible(1));
        assert!(!model.is_material_visible(2));
        assert_eq!(
            model.user_material_visibility_snapshot(),
            vec![true, true, false]
        );

        model.set_first_person_mode(false);

        assert!(model.is_material_visible(0));
        assert!(model.is_material_visible(1));
        assert!(!model.is_material_visible(2));
        assert_eq!(
            model.user_material_visibility_snapshot(),
            vec![true, true, false]
        );
    }

    #[test]
    fn set_vr_tracking_data_should_preserve_arm_and_body_calibration() {
        let mut model = MmdModel::new();
        let arm_ik_calibration = ArmIkCalibration {
            left: ArmIkHandCalibration {
                wrist_offset_model: Vec3::new(1.0, 2.0, 3.0),
                wrist_rotation_offset_model: Quat::from_rotation_z(0.1),
            },
            right: ArmIkHandCalibration {
                wrist_offset_model: Vec3::new(-1.0, -2.0, -3.0),
                wrist_rotation_offset_model: Quat::from_rotation_z(-0.2),
            },
            forearm_twist_ratio: 0.75,
            hand_face_flip: false,
        };
        let body_calibration = BodyTrackingCalibration {
            head_rest_anchor_model: Vec3::new(0.0, 17.0, 0.0),
            shoulder_width_model: XR_TO_MODEL_SCALE * 0.3,
            shoulder_depth_model: XR_TO_MODEL_SCALE * 0.08,
            body_yaw_follow_gain: 0.65,
            horizontal_translation_follow_gain: 0.9,
            vertical_translation_follow_gain: 0.95,
            body_translation_clamp_model: 2.0,
            shoulder_follow_gain: 0.45,
        };
        model.set_vr_tracking_frame(Some(VrTrackingFrame {
            head: VrTrackedPose::default(),
            right_palm: VrTrackedPose::default(),
            left_palm: VrTrackedPose::default(),
            arm_ik_calibration,
            body_calibration,
        }));

        model.set_vr_tracking_data(&[0.0; 21]);

        let frame = model
            .vr_tracking_frame
            .expect("tracking frame should exist");
        assert_eq!(
            frame.arm_ik_calibration.left.wrist_offset_model,
            arm_ik_calibration.left.wrist_offset_model
        );
        assert_eq!(
            frame.arm_ik_calibration.right.wrist_offset_model,
            arm_ik_calibration.right.wrist_offset_model
        );
        let left_similarity = frame
            .arm_ik_calibration
            .left
            .wrist_rotation_offset_model
            .dot(arm_ik_calibration.left.wrist_rotation_offset_model)
            .abs();
        assert!(left_similarity > 1.0 - 1e-6);
        let right_similarity = frame
            .arm_ik_calibration
            .right
            .wrist_rotation_offset_model
            .dot(arm_ik_calibration.right.wrist_rotation_offset_model)
            .abs();
        assert!(right_similarity > 1.0 - 1e-6);
        assert_eq!(
            frame.arm_ik_calibration.forearm_twist_ratio,
            arm_ik_calibration.forearm_twist_ratio
        );
        assert_eq!(
            frame.body_calibration.head_rest_anchor_model,
            body_calibration.head_rest_anchor_model
        );
        assert_eq!(
            frame.body_calibration.shoulder_width_model,
            body_calibration.shoulder_width_model
        );
    }

    #[test]
    fn enabling_vr_before_first_tracking_packet_should_keep_animation_finite() {
        let mut model = make_vr_tracking_test_model();
        model.set_vr_enabled(true);

        // Enabling the option can precede the first tracking callback. This uses
        // VrIkSolver::solve(), whose default body limit has not been resolved yet.
        model.tick_animation_no_skinning(1.0 / 90.0);
        assert_vr_model_transforms_finite(&model);
        assert_eq!(model.bone_manager.get_global_transform(0), Mat4::IDENTITY);

        // The legacy model-space packet entry point also permits default calibration.
        let mut packet = [0.0; 21];
        packet[1] = 17.0;
        packet[6] = 1.0;
        model.set_vr_tracking_data(&packet);
        model.tick_animation_no_skinning(1.0 / 90.0);
        assert_vr_model_transforms_finite(&model);
        assert_eq!(model.vr_debug_state.head_local_model, Vec3::new(0.0, 17.0, 0.0));
    }

    #[test]
    fn java_vr_tracking_packet_should_resolve_calibration_before_animation_update() {
        let mut model = make_vr_tracking_test_model();
        model.set_vr_ik_strength(0.4);
        let head_meters = Vec3::new(0.1, 1.6, -0.2);
        let packet = [
            head_meters.x, head_meters.y, head_meters.z, 0.0, 0.0, 0.0, 1.0,
            0.3, 1.2, -0.3, 0.0, 0.0, 0.0, 1.0,
            -0.3, 1.2, -0.3, 0.0, 0.0, 0.0, 1.0,
        ];

        model.apply_java_vr_tracking_input_packet(&packet);

        let frame = model.vr_tracking_frame.expect("resolved Java tracking frame");
        assert!(model.is_vr_enabled());
        assert_eq!(model.vr_ik_strength(), 0.4);
        assert_eq!(frame.head.position, head_meters * XR_TO_MODEL_SCALE);
        assert!(frame.body_calibration.head_rest_anchor_model.is_finite());
        assert!(frame.body_calibration.shoulder_width_model > 0.0);
        assert_eq!(frame.body_calibration.body_translation_clamp_model, 0.0);
        assert_eq!(frame.body_calibration.horizontal_translation_follow_gain, 1.0);
        assert_eq!(frame.body_calibration.vertical_translation_follow_gain, 1.0);

        model.tick_animation_no_skinning(1.0 / 90.0);
        assert_vr_model_transforms_finite(&model);
        assert_eq!(model.vr_debug_state.head_local_model, frame.head.position);
    }

    #[test]
    fn vrm_runtime_must_not_clear_java_tracking_or_finger_input_each_frame() {
        let mut model = make_vr_tracking_test_model();
        model.set_vrm(true);
        model.initialize_vrm_runtime(vrm_test_extensions());
        let packet = [0.0,1.6,0.0,0.0,0.0,0.0,1.0,
            0.3,1.2,-0.3,0.0,0.0,0.0,1.0, -0.3,1.2,-0.3,0.0,0.0,0.0,1.0];
        model.apply_java_vr_tracking_input_packet(&packet);
        for _ in 0..3 {
            model.tick_animation_no_skinning(1.0 / 90.0);
            assert!(model.is_vr_enabled());
            assert!(model.vr_tracking_frame.is_some());
            assert_eq!(model.vr_debug_state.head_local_model, Vec3::new(0.0,20.0,0.0));
            assert_vr_model_transforms_finite(&model);
        }
        // An explicit standalone-runtime tracking loss must still disable IK.
        model.set_vrm_runtime_input(VrmRuntimeInput::default());
        model.tick_animation_no_skinning(1.0 / 90.0);
        assert!(!model.is_vr_enabled());
        model.apply_java_vr_tracking_input_packet(&packet);
        model.tick_animation_no_skinning(1.0 / 90.0);
        assert!(model.is_vr_enabled());
        model.set_vr_enabled(false);
        model.tick_animation_no_skinning(1.0 / 90.0);
        assert!(!model.is_vr_enabled());
    }

    #[test]
    fn shared_vrm_material_visibility_is_resolved_per_submesh_and_restored_for_mirrors() {
        use super::super::FirstPersonType;
        let mut model = make_material_visibility_test_model();
        model.set_vrm(true);
        model.submeshes = vec![SubMesh::new(0,3,0), SubMesh::new(3,3,0), SubMesh::new(6,3,1)];
        model.submeshes[0].first_person_type = Some(FirstPersonType::Both);
        model.submeshes[1].first_person_type = Some(FirstPersonType::ThirdPersonOnly);
        model.submeshes[2].first_person_type = Some(FirstPersonType::FirstPersonOnly);
        model.initialize_vrm_runtime(vrm_test_extensions());
        let mut packed = vec![0;60];
        for _ in 0..3 {
            model.set_first_person_mode(true);
            model.batch_get_sub_mesh_data(&mut packed);
            assert_eq!([packed[16],packed[36],packed[56]], [1,0,1]);
            model.set_first_person_mode(false);
            model.batch_get_sub_mesh_data(&mut packed);
            assert_eq!([packed[16],packed[36],packed[56]], [1,1,0]);
        }
        model.set_material_visible(0, false);
        model.set_first_person_mode(true);
        assert!(!model.is_submesh_visible(0) && !model.is_submesh_visible(1));
        model.set_first_person_mode(false);
        assert!(!model.is_submesh_visible(0) && !model.is_submesh_visible(1));
    }

    #[test]
    fn java_vr_tracking_should_align_physical_eyes_across_scale_rotation_and_crouching() {
        for world_units_per_model_unit in [0.045_f32, 0.09, 0.18] {
            let mut model = make_vr_eye_tracking_test_model();
            let left_eye = model.bone_manager.find_bone_by_name("左目").unwrap();
            let right_eye = model.bone_manager.find_bone_by_name("右目").unwrap();
            for (head_world, rotation) in [
                (Vec3::new(0.0, 1.616, 0.0), Quat::IDENTITY),
                (Vec3::new(0.15, 1.616, -0.2), Quat::from_rotation_x(0.6)),
                (Vec3::new(-0.2, 0.85, 0.1), Quat::from_rotation_z(-0.4)),
                (Vec3::new(0.0, 1.616, 0.0), Quat::IDENTITY),
            ] {
                let mut packet = [0.0; 21];
                packet[..3].copy_from_slice(&head_world.to_array());
                packet[3..7].copy_from_slice(&rotation.to_array());
                // Reusing the same input must preserve calibration across animated frames.
                for _ in 0..30 {
                    model.apply_java_vr_tracking_input_packet_with_scale(
                        &packet,
                        world_units_per_model_unit.recip(),
                    );
                    model.tick_animation_no_skinning(1.0 / 90.0);
                    let eyes = (model.bone_manager.get_bone(left_eye).unwrap().position()
                        + model.bone_manager.get_bone(right_eye).unwrap().position())
                        * 0.5
                        * world_units_per_model_unit;
                    assert!(
                        eyes.distance(head_world) < 1e-5,
                        "eyes={eyes:?}, HMD={head_world:?}, scale={world_units_per_model_unit}"
                    );
                }
            }
        }
    }

    #[test]
    fn java_vr_scaled_tracking_should_scale_controller_palm_offset_with_rendered_model() {
        let mut model = make_vr_eye_tracking_test_model();
        let packet = [
            0.0, 1.6, 0.0, 0.0, 0.0, 0.0, 1.0,
            0.3, 1.2, -0.3, 0.0, 0.0, 0.0, 1.0,
            -0.3, 1.2, -0.3, 0.0, 0.0, 0.0, 1.0,
        ];
        let units_per_world_unit = 1.0 / 0.18;
        model.apply_java_vr_tracking_input_packet_with_scale(&packet, units_per_world_unit);

        let frame = model.vr_tracking_frame.unwrap();
        let expected_palm_world = Vec3::new(0.3, 1.188, -0.318);
        assert!((frame.right_palm.position / units_per_world_unit)
            .distance(expected_palm_world) < 1e-6);
    }

    #[test]
    fn vr_calibration_should_keep_original_bone_lengths_before_tracking_and_across_toggles() {
        let mut model = make_vr_eye_tracking_test_model();
        for (side, sign) in [("左", -1.0), ("右", 1.0)] {
            let mut parent = 1;
            for (name, x) in [("腕", 2.0), ("ひじ", 4.0), ("手首", 6.0)] {
                let mut bone = BoneLink::new(format!("{side}{name}"));
                bone.parent_index = parent;
                bone.initial_position = Vec3::new(x * sign, 12.0, 0.0);
                model.bone_manager.add_bone(bone);
                parent = model.bone_manager.bone_count() as i32 - 1;
            }
        }
        model.bone_manager.build_hierarchy();
        let expected = [17.72, 4.0, 4.0, -2.0, 12.0, 0.0, 2.0, 12.0, 0.0];
        assert_eq!(model.vr_calibration_dimensions(), expected);
        model.set_vr_enabled(true);
        model.set_vr_arm_length_scale(1.25);
        // Calibration must not deform an avatar even before the controllers arrive.
        model.tick_animation_no_skinning(1.0 / 90.0);
        let elbow = model.bone_manager.find_bone_by_name("右ひじ").unwrap();
        assert!((model.bone_manager.get_bone(elbow).unwrap().body_shift.length() - 2.0).abs() < 1e-6);
        assert_eq!(model.vr_calibration_dimensions(), expected);

        model.set_vr_enabled(false);
        model.tick_animation_no_skinning(1.0 / 90.0);
        assert!((model.bone_manager.get_bone(elbow).unwrap().body_shift.length() - 2.0).abs() < 1e-6);
        assert_eq!(model.vr_calibration_dimensions(), expected);
        assert_vr_model_transforms_finite(&model);
    }

    fn make_vr_eye_tracking_test_model() -> MmdModel {
        let mut model = make_vr_tracking_test_model();
        for (name, position) in [
            ("左目", Vec3::new(-0.3, 17.72, 0.48)),
            ("右目", Vec3::new(0.3, 17.72, 0.48)),
            ("両目", Vec3::new(0.0, 22.3, 0.2)),
        ] {
            let mut bone = BoneLink::new(name.to_string());
            bone.parent_index = 3;
            bone.initial_position = position;
            model.bone_manager.add_bone(bone);
        }
        model.bone_manager.build_hierarchy();
        model.set_vr_ik_strength(1.0);
        model
    }

    #[test]
    fn vr_locomotion_runtime_should_preserve_tracked_head_and_hands_and_reset_on_disable() {
        fn make_model() -> MmdModel {
            let mut model = make_vr_eye_tracking_test_model();
            for (side, sign) in [("左", -1.0), ("右", 1.0)] {
                let mut parent = 1;
                for (name, x) in [("腕", 2.0), ("ひじ", 4.0), ("手首", 6.0)] {
                    let mut bone = BoneLink::new(format!("{side}{name}"));
                    bone.parent_index = parent;
                    bone.initial_position = Vec3::new(x * sign, 12.0, 0.0);
                    model.bone_manager.add_bone(bone);
                    parent = model.bone_manager.bone_count() as i32 - 1;
                }
                parent = 0;
                for (name, y, z) in [("足", 9.0, 0.0), ("ひざ", 5.0, 0.2), ("足首", 1.0, 0.0)] {
                    let mut bone = BoneLink::new(format!("{side}{name}"));
                    bone.parent_index = parent;
                    bone.initial_position = Vec3::new(sign, y, z);
                    model.bone_manager.add_bone(bone);
                    parent = model.bone_manager.bone_count() as i32 - 1;
                }
            }
            model.bone_manager.build_hierarchy();
            model
        }
        let mut walking = make_model();
        let mut tracking_only = make_model();
        let foot = walking.bone_manager.find_bone_by_name("左足首").unwrap();
        let mut max_foot_difference = 0.0_f32;
        for sample in 0..160 {
            let phase = sample as f32 * 0.04;
            let packet = [
                phase.sin() * 0.08, 1.40 - phase.sin().abs() * 0.15, 0.0, 0.0, 0.0, 0.0, 1.0,
                0.32, 0.92, 0.12 + phase.sin() * 0.02, 0.0, 0.0, 0.0, 1.0,
                -0.32, 0.92, 0.12, 0.0, 0.0, 0.0, 1.0,
            ];
            for model in [&mut walking, &mut tracking_only] {
                model.apply_java_vr_tracking_input_packet_with_scale(&packet, 12.5);
            }
            walking.set_vr_locomotion(sample, 3.0, 10.0, 0.4, true, false);
            walking.tick_animation_no_skinning(1.0 / 90.0);
            tracking_only.tick_animation_no_skinning(1.0 / 90.0);
            assert_vr_model_transforms_finite(&walking);
            for name in ["頭", "左目", "右目", "左腕", "右腕", "左手首", "右手首"] {
                let index = walking.bone_manager.find_bone_by_name(name).unwrap();
                assert!(walking.bone_manager.get_global_transform(index).abs_diff_eq(
                    tracking_only.bone_manager.get_global_transform(index), 1e-4),
                    "locomotion must not disturb {name}");
            }
            max_foot_difference = max_foot_difference.max(
                walking.bone_manager.get_bone(foot).unwrap().position()
                    .distance(tracking_only.bone_manager.get_bone(foot).unwrap().position()));
            let pose: Vec<_> = walking.bone_manager.links().map(|b| b.local_to_world).collect();
            // A duplicate eye sample has no gait time advance despite a nonzero delta.
            walking.set_vr_locomotion(sample, 3.0, 10.0, 0.4, true, false);
            walking.tick_animation_no_skinning(0.02);
            for (bone, expected) in walking.bone_manager.links().zip(&pose) {
                assert!(bone.local_to_world.abs_diff_eq(*expected, 1e-4));
            }
        }
        assert!(max_foot_difference > 0.4, "walking must affect the legs");
        walking.set_vr_enabled(false);
        walking.tick_animation_no_skinning(1.0 / 90.0);
        for name in ["左足", "左ひざ", "左足首", "右足", "右ひざ", "右足首"] {
            let bone = walking.bone_manager.get_bone(walking.bone_manager.find_bone_by_name(name).unwrap()).unwrap();
            assert!(bone.position().abs_diff_eq(bone.initial_position, 1e-5));
        }
    }

    fn make_vr_tracking_test_model() -> MmdModel {
        let mut model = MmdModel::new();
        for (name, parent, height) in [
            ("root", -1, 0.0),
            ("上半身", 0, 10.0),
            ("首", 1, 15.0),
            ("頭", 2, 17.0),
        ] {
            let mut bone = BoneLink::new(name.to_string());
            bone.parent_index = parent;
            bone.initial_position = Vec3::new(0.0, height, 0.0);
            model.bone_manager.add_bone(bone);
        }
        model.bone_manager.build_hierarchy();
        model
    }

    fn make_vr_movement_test_model(sibling_hips: bool, unnamed_neck: bool) -> MmdModel {
        let mut model = MmdModel::new();
        for (name, parent, height) in [
            ("root", -1, 0.0), ("上半身", 0, 10.0),
            (if unnamed_neck { "head_helper" } else { "首" }, 1, 15.0), ("頭", 2, 17.0),
        ] {
            let mut bone = BoneLink::new(name.to_owned());
            bone.parent_index = parent;
            bone.initial_position = Vec3::new(0.0, height, 0.0);
            model.bone_manager.add_bone(bone);
        }
        for (name, x) in [("左目", -0.3), ("右目", 0.3)] {
            let mut bone = BoneLink::new(name.to_owned());
            bone.parent_index = 3;
            bone.initial_position = Vec3::new(x, 17.72, 0.48);
            model.bone_manager.add_bone(bone);
        }
        model.set_vr_ik_strength(1.0);
        let leg_parent = if sibling_hips {
            let mut hips = BoneLink::new("下半身".to_owned());
            hips.parent_index = 0;
            hips.initial_position = Vec3::new(0.0, 9.0, 0.0);
            let index = model.bone_manager.bone_count() as i32;
            model.bone_manager.add_bone(hips);
            index
        } else { 0 };
        for (side, sign) in [("左", -1.0), ("右", 1.0)] {
            let mut parent = 1;
            for (name, x) in [("腕", 2.0), ("ひじ", 4.5), ("手首", 7.0)] {
                let mut bone = BoneLink::new(format!("{side}{name}"));
                bone.parent_index = parent;
                bone.initial_position = Vec3::new(x * sign, 15.0, 0.0);
                model.bone_manager.add_bone(bone);
                parent = model.bone_manager.bone_count() as i32 - 1;
            }
            parent = leg_parent;
            for (name, y, z) in [("足", 9.0, 0.0), ("ひざ", 5.0, 0.2), ("足首", 1.0, 0.0)] {
                let mut bone = BoneLink::new(format!("{side}{name}"));
                bone.parent_index = parent;
                bone.initial_position = Vec3::new(sign, y, z);
                model.bone_manager.add_bone(bone);
                parent = model.bone_manager.bone_count() as i32 - 1;
            }
        }
        model.bone_manager.build_hierarchy();
        model
    }

    #[test]
    fn held_items_follow_visible_wrists_during_interrupted_swings() {
        let motions = std::path::Path::new(env!("CARGO_MANIFEST_DIR"))
            .join("../common/src/main/resources/assets/mmdskin/default_anim");
        let motion = |name: &str| Arc::new(VmdAnimation::load(motions.join(name)).unwrap());
        for cpu_skinning in [false, true] {
            let mut model = make_vr_movement_test_model(true, false);
            let offset = Vec3::new(0.4, -1.1, 0.25);
            let wrists = ["左手首", "右手首"].map(|name| model.bone_manager.find_bone_by_name(name).unwrap());
            for wrist in wrists {
                // A VRM joint may have a rotated, nonuniformly scaled inverse bind.
                let bind = model.bone_manager.get_bone(wrist).unwrap().inverse_init
                    * Mat4::from_scale_rotation_translation(Vec3::new(1.2, 0.7, 1.3),
                        Quat::from_rotation_y(0.9), Vec3::Z);
                model.bone_manager.set_inverse_init(wrist, bind);
                model.vertices.push(RuntimeVertex {
                    position: bind.inverse().transform_point3(offset), normal: Vec3::Y, uv: Vec2::ZERO,
                });
                model.weights.push(VertexWeight::Bdef1 { bone: wrist as i32 });
            }
            model.update_positions.resize(2, Vec3::ZERO);
            model.update_normals.resize(2, Vec3::ZERO);
            model.update_uvs.resize(2, Vec2::ZERO);
            model.set_layer_animation(0, Some(motion("idle.vmd")));
            model.play_layer(0);
            model.tick_animation_no_skinning(1.0 / 60.0);
            for (clip, frames) in [(Some("swingRight.vmd"), 5), (None, 3),
                (Some("swingLeft.vmd"), 6), (Some("itemActive_minecraft.iron_sword_Right_swinging.vmd"), 20),
                (None, 20)] {
                model.transition_layer_to(1, clip.map(motion), 0.25);
                for _ in 0..frames {
                    if cpu_skinning {
                        model.tick_animation(1.0 / 60.0);
                    } else {
                        model.tick_animation_no_skinning(1.0 / 60.0);
                    }
                    for (side, wrist) in wrists.into_iter().enumerate() {
                        let grip = model.hand_grip_matrix(side == 1, offset);
                        let visible = model.bone_manager.get_skinning_matrices()[wrist]
                            .transform_point3(model.vertices[side].position);
                        assert!(visible.abs_diff_eq(grip.w_axis.truncate(), 1e-4),
                            "{clip:?} wrist {wrist}: visible grip {visible:?}, held item {:?}", grip.w_axis.truncate());
                        if cpu_skinning {
                            assert!(model.update_positions[side].abs_diff_eq(visible, 1e-4));
                        }
                    }
                }
            }
        }
    }

    #[test]
    fn held_item_remains_rigid_at_half_turn_and_pose_copy_retains_the_grip() {
        let mut model = pose_copy_model();
        let mut preview = pose_copy_model();
        let offset = Vec3::new(1.0, 0.5, 0.0);
        let start = model.hand_grip_matrix(false, offset);
        model.transition_layer_to(1, None, 0.25);
        model.bone_manager.set_bone_rotation(1, Quat::from_rotation_y(std::f32::consts::PI));
        model.update_node_animation(false);
        model.end_animation();
        let end = model.hand_grip_matrix(false, offset);
        model.apply_transition_blend(0.125);
        let grip = model.hand_grip_matrix(false, offset);
        assert!(grip.w_axis.abs_diff_eq(start.w_axis.lerp(end.w_axis, 0.5), 1e-5));
        assert!(grip.x_axis.dot(start.x_axis).abs() < 1e-4);
        assert!(grip.y_axis.abs_diff_eq(Vec4::Y, 1e-5));
        assert!((grip.determinant() - 1.0).abs() < 1e-5);
        assert!(preview.copy_pose_from(&model));
        assert_eq!(preview.hand_grip_matrix(false, offset), grip);
        model.transition_layer_to(1, None, 0.25);
        model.tick_animation_no_skinning(0.0);
        assert!(model.hand_grip_matrix(false, offset).abs_diff_eq(grip, 1e-5));
    }

    #[test]
    fn desktop_pose_cpu_gpu_agree_and_real_vr_cannot_inherit_desktop_state() {
        let mut cpu = make_vr_movement_test_model(true, false);
        let mut gpu = make_vr_movement_test_model(true, false);
        let mut expected_vr = make_vr_movement_test_model(true, false);
        let values = [3.0, 0.0, 28.0, 0.2, 0.1, 0.0, 12.5, f32::NAN,
            1.0, 1.0, 1.0 / 90.0, 0.0, 0.0, 0.0];
        for sample in 0..150 {
            cpu.set_desktop_pose(sample, true, 2, &values);
            gpu.set_desktop_pose(sample, true, 2, &values);
            cpu.tick_animation(1.0 / 90.0);
            gpu.tick_animation_no_skinning(1.0 / 90.0);
            assert!(!cpu.vr_enabled && cpu.vr_tracking_frame.is_none());
            assert!(!gpu.vr_enabled && gpu.vr_tracking_frame.is_none());
            for (a, b) in cpu.bone_manager.links().zip(gpu.bone_manager.links()) {
                assert!(a.local_to_world.abs_diff_eq(b.local_to_world, 1e-4), "CPU/GPU mismatch {}", a.name);
            }
        }
        let foot = cpu.bone_manager.find_bone_by_name("左足首").unwrap();
        assert!(cpu.desktop_pose.controls_bone(foot));
        let tracking = [
            0.0, 1.42, 0.0, 0.0, 1.0, 0.0, 0.0,
            0.30, 1.15, 0.10, 0.0, 0.0, 0.0, 1.0,
            -0.30, 1.15, 0.10, 0.0, 0.0, 0.0, 1.0,
        ];
        for model in [&mut cpu, &mut expected_vr] {
            model.apply_java_vr_tracking_input_packet_with_scale(&tracking, 12.5);
        }
        // Even a late/out-of-order desktop sample must not alter real tracking.
        cpu.set_desktop_pose(151, true, 4, &values);
        cpu.tick_animation_no_skinning(1.0 / 90.0);
        expected_vr.tick_animation_no_skinning(1.0 / 90.0);
        assert!(cpu.vr_enabled);
        assert!(!cpu.desktop_pose.controls_bone(foot));
        for (actual, expected) in cpu.bone_manager.links().zip(expected_vr.bone_manager.links()) {
            assert!(actual.local_to_world.abs_diff_eq(expected.local_to_world, 1e-4), "VR inherited desktop {}", actual.name);
        }
        cpu.set_vr_enabled(false);
        expected_vr.set_vr_enabled(false);
        cpu.tick_animation_no_skinning(1.0 / 90.0);
        expected_vr.tick_animation_no_skinning(1.0 / 90.0);
        for (actual, expected) in cpu.bone_manager.links().zip(expected_vr.bone_manager.links()) {
            assert!(actual.local_to_world.abs_diff_eq(expected.local_to_world, 1e-4), "desktop resumed without input {}", actual.name);
        }
        gpu.set_desktop_pose(150, false, 0, &[0.0; 14]);
        gpu.tick_animation_no_skinning(1.0 / 90.0);
        assert!(!gpu.desktop_pose.controls_bone(foot));
        let bone = gpu.bone_manager.get_bone(foot).unwrap();
        assert!(bone.position().abs_diff_eq(bone.initial_position, 1e-4));
    }

    #[test]
    fn vr_air_movement_preserves_tracked_eyes_and_reachable_hands_for_body_hierarchies() {
        for (sibling_hips, unnamed_neck) in [(false, false), (true, false), (false, true)] {
            let mut moving = make_vr_movement_test_model(sibling_hips, unnamed_neck);
            let mut tracking = make_vr_movement_test_model(sibling_hips, unnamed_neck);
            let packet = [
                // Rotate the OpenXR forward axis (-Z) by half a turn to face model +Z.
                0.0, 1.42, 0.0, 0.0, 1.0, 0.0, 0.0,
                0.30, 1.15, 0.10, 0.0, 0.0, 0.0, 1.0,
                -0.30, 1.15, 0.10, 0.0, 0.0, 0.0, 1.0,
            ];
            for current in [&mut moving, &mut tracking] {
                current.apply_java_vr_tracking_input_packet_with_scale(&packet, 12.5);
            }
            let mut max_torso_difference = 0.0_f32;
            for sample in 0..810 {
                let vertical_swim = sample >= 450;
                let mode = if vertical_swim { 4 } else { [2, 3, 4, 5, 1][sample as usize / 90] };
                let velocity = if vertical_swim { Vec3::Y * if sample < 630 { 25.0 } else { -25.0 } }
                    else { Vec3::new(3.0, -4.0, 50.0) };
                moving.set_vr_movement(sample, velocity.x, velocity.y, velocity.z, 0.3, mode, false);
                moving.tick_animation_no_skinning(1.0 / 90.0);
                tracking.tick_animation_no_skinning(1.0 / 90.0);
                assert_vr_model_transforms_finite(&moving);
                for name in ["頭", "左目", "右目", "左手首", "右手首"] {
                    // Preserve unreachable controller targets and clamp the arm's reach without
                    // stretching the bones.
                    if vertical_swim && name.ends_with("手首") { continue; }
                    let index = moving.bone_manager.find_bone_by_name(name).unwrap();
                    // Rotation-only arm IK has a larger numerical tolerance than the head and eye
                    // anchors.
                    let tolerance = if name.ends_with("手首") { 0.003 } else { 2e-4 };
                    assert!(moving.bone_manager.get_global_transform(index).abs_diff_eq(
                        tracking.bone_manager.get_global_transform(index), tolerance),
                        "mode {mode} sample {sample} changed {name}; sibling hips={sibling_hips}, unnamed neck={unnamed_neck}, moving={:?}, tracking={:?}",
                        moving.bone_manager.get_global_transform(index), tracking.bone_manager.get_global_transform(index));
                }
                assert_eq!(moving.vr_debug_state.left_palm_target_model, tracking.vr_debug_state.left_palm_target_model);
                assert_eq!(moving.vr_debug_state.right_palm_target_model, tracking.vr_debug_state.right_palm_target_model);
                for name in ["左ひざ", "左足首", "右ひざ", "右足首", "左ひじ", "左手首", "右ひじ", "右手首"] {
                    let index = moving.bone_manager.find_bone_by_name(name).unwrap();
                    let bone = moving.bone_manager.get_bone(index).unwrap();
                    let parent = moving.bone_manager.get_bone(bone.parent_id().unwrap()).unwrap();
                    assert!((bone.position().distance(parent.position()) - bone.body_shift.length()).abs() < 2e-4,
                        "mode {mode} stretched {name}");
                }
                let torso = moving.bone_manager.find_bone_by_name("上半身").unwrap();
                max_torso_difference = max_torso_difference.max(
                    moving.bone_manager.get_bone(torso).unwrap().position()
                        .distance(tracking.bone_manager.get_bone(torso).unwrap().position()));
                let pose: Vec<_> = moving.bone_manager.links().map(|b| b.local_to_world).collect();
                moving.tick_animation_no_skinning(0.02);
                for (bone, expected) in moving.bone_manager.links().zip(&pose) {
                    assert!(bone.local_to_world.abs_diff_eq(*expected, 2e-4), "duplicate eye changed {}", bone.name);
                }
            }
            assert!(max_torso_difference > 3.0, "torso animation must actually lean");
            // Turn swimming off while keeping the final movement sample and all
            // tracking inputs. The same stereo ID must release only simulation.
            moving.set_vr_movement_options(true, false, 0.25);
            moving.tick_animation_no_skinning(0.0);
            for name in ["頭", "上半身", "左足首", "右足首", "左手首", "右手首"] {
                let index = moving.bone_manager.find_bone_by_name(name).unwrap();
                assert!(moving.bone_manager.get_global_transform(index).abs_diff_eq(
                    tracking.bone_manager.get_global_transform(index), 2e-4), "disabled swim option retained {name}");
            }
            moving.set_vr_movement_options(true, true, 0.25);
            moving.tick_animation_no_skinning(1.0 / 90.0);
            assert_vr_model_transforms_finite(&moving);
            let foot = moving.bone_manager.find_bone_by_name("左足首").unwrap();
            assert!(!moving.bone_manager.get_global_transform(foot).abs_diff_eq(
                tracking.bone_manager.get_global_transform(foot), 1e-4), "same-frame re-enable did not restore swimming");
            moving.set_vr_movement(809, 0.0, 0.0, 0.0, 0.0, 0, false);
            moving.tick_animation_no_skinning(0.0);
            assert!(moving.bone_manager.get_global_transform(foot).abs_diff_eq(
                tracking.bone_manager.get_global_transform(foot), 2e-4));
        }
    }

    fn assert_vr_model_transforms_finite(model: &MmdModel) {
        for index in 0..model.bone_manager.bone_count() {
            assert!(
                model.bone_manager.get_global_transform(index).is_finite(),
                "non-finite bone {index} after VR animation update"
            );
        }
    }

    fn make_water_view_test_model(sibling_hips: bool, scale: f32) -> MmdModel {
        let mut model = make_vr_movement_test_model(sibling_hips, false);
        // A distinct chest and nonzero eye depth ensure constraints evaluate
        // actual posed torso branches, rather than only the root quaternion.
        let chest_index = model.bone_manager.bone_count() as i32;
        let mut chest = BoneLink::new("上半身2".to_owned());
        chest.parent_index = 1;
        chest.initial_position = Vec3::new(0.0, 14.0, 0.12);
        model.bone_manager.add_bone(chest);
        for name in ["首", "左腕", "右腕"] {
            let index = model.bone_manager.find_bone_by_name(name).unwrap();
            model.bone_manager.get_bone_mut(index).unwrap().parent_index = chest_index;
        }
        for bone in model.bone_manager.links_mut() { bone.initial_position *= scale; }
        model.bone_manager.build_hierarchy();
        model
    }

    fn water_test_packet(gaze: Vec3) -> [f32; 21] {
        let rotation = Quat::from_rotation_arc(Vec3::NEG_Z, gaze.normalize());
        let mut packet = [
            0.0, 1.42, 0.0, 0.0, 0.0, 0.0, 1.0,
            0.30, 1.15, 0.10, 0.0, 0.0, 0.0, 1.0,
            -0.30, 1.15, 0.10, 0.0, 0.0, 0.0, 1.0,
        ];
        packet[3..7].copy_from_slice(&rotation.to_array());
        packet
    }

    fn assert_water_view_envelope(moving: &MmdModel, neutral: &MmdModel, limit: f32, scale: f32) -> Vec3 {
        let frame = moving.vr_tracking_frame.unwrap();
        let gaze = frame.head.rotation * Vec3::NEG_Z;
        let heading = crate::vr::locomotion::water_view_heading(frame.head.rotation);
        let head_index = moving.bone_manager.find_bone_by_name("頭").unwrap();
        let pivot = moving.bone_manager.get_bone(head_index).unwrap().position();
        let neutral_pivot = neutral.bone_manager.get_bone(head_index).unwrap().position();
        for name in ["下半身", "上半身", "上半身2"] {
            let Some(index) = moving.bone_manager.find_bone_by_name(name) else { continue; };
            let posed = moving.bone_manager.get_bone(index).unwrap().position();
            let rest = neutral.bone_manager.get_bone(index).unwrap().position();
            let epsilon = rest.distance(neutral_pivot) * 0.002 + 3e-4 * scale;
            let front_limit = (rest - frame.head.position).dot(gaze).max(0.0) + epsilon;
            assert!((posed - frame.head.position).dot(gaze) <= front_limit,
                "{name} entered view foreground: posed={posed:?}, neutral={rest:?}, gaze={gaze:?}");
            assert!(posed.y <= rest.y.max(pivot.y) + epsilon, "{name} inverted above the head");
            let axis = (pivot - posed).normalize();
            let rest_axis = (neutral_pivot - rest).normalize();
            let tilt = axis.y.clamp(-1.0, 1.0).acos();
            let rest_tilt = rest_axis.y.clamp(-1.0, 1.0).acos();
            assert!(tilt <= limit.max(rest_tilt) + 3e-4, "{name} exceeded final tilt {limit}: {tilt}");
            if tilt > crate::vr::locomotion::WATER_PADDLE_TILT + 0.001 && rest_tilt < 0.3 {
                let lean = Vec3::new(axis.x, 0.0, axis.z).normalize();
                assert!(lean.dot(heading) >= 35.0_f32.to_radians().cos() - 0.001,
                    "{name} leaned too far from current head heading");
            }
        }
        for name in ["頭", "左目", "右目"] {
            let index = moving.bone_manager.find_bone_by_name(name).unwrap();
            assert!(moving.bone_manager.get_global_transform(index).abs_diff_eq(
                neutral.bone_manager.get_global_transform(index), 2e-4 * scale.max(1.0)),
                "water simulation moved physical {name}");
        }
        for name in ["左ひざ", "右ひざ", "左足首", "右足首", "左ひじ", "右ひじ", "左手首", "右手首"] {
            let index = moving.bone_manager.find_bone_by_name(name).unwrap();
            let bone = moving.bone_manager.get_bone(index).unwrap();
            let parent = moving.bone_manager.get_bone(bone.parent_id().unwrap()).unwrap();
            assert!((bone.position().distance(parent.position()) - bone.body_shift.length()).abs() < 3e-4 * scale);
        }
        assert_eq!(moving.vr_debug_state.left_palm_target_model, neutral.vr_debug_state.left_palm_target_model);
        assert_eq!(moving.vr_debug_state.right_palm_target_model, neutral.vr_debug_state.right_palm_target_model);
        assert_vr_model_transforms_finite(moving);
        let waist = moving.bone_manager.find_bone_by_name("上半身").unwrap();
        (pivot - moving.bone_manager.get_bone(waist).unwrap().position()).normalize()
    }

    #[test]
    fn water_runtime_limits_real_torso_against_gaze_state_and_speed_at_multiple_scales() {
        let gentle = crate::vr::locomotion::WATER_PADDLE_TILT;
        let full = crate::vr::locomotion::SWIM_MAX_TILT;
        for sibling_hips in [false, true] {
            for scale in [0.1, 1.0, 5.0] {
                for (mode, velocity, gaze, limit) in [
                    (6, Vec3::ZERO, Vec3::Z, gentle),
                    (6, Vec3::Z * 4.0, Vec3::Z, gentle),
                    (4, Vec3::Z * 0.8, Vec3::Z, gentle),
                    (4, Vec3::Z * 4.0, Vec3::Z, full),
                    (4, Vec3::NEG_Z * 4.0, Vec3::Z, gentle),
                    (4, Vec3::X * 4.0, Vec3::Z, gentle),
                    (4, Vec3::NEG_Y * 4.0, Vec3::Z, gentle),
                    (4, Vec3::NEG_Y * 4.0, Vec3::NEG_Y, gentle),
                    (4, Vec3::Y * 4.0, Vec3::Y, full),
                    (4, Vec3::new(1.0, 2.0, 3.0), Vec3::new(1.0, 2.0, 3.0).normalize(), full),
                ] {
                    let mut moving = make_water_view_test_model(sibling_hips, scale);
                    let mut neutral = make_water_view_test_model(sibling_hips, scale);
                    let units = 12.5 * scale;
                    let packet = water_test_packet(gaze);
                    for model in [&mut moving, &mut neutral] {
                        model.apply_java_vr_tracking_input_packet_with_scale(&packet, units);
                    }
                    for sample in 0..240 {
                        moving.set_vr_movement(sample, velocity.x * units, velocity.y * units, velocity.z * units,
                            0.0, mode, false);
                        moving.tick_animation_no_skinning(1.0 / 90.0);
                        neutral.tick_animation_no_skinning(1.0 / 90.0);
                        assert_water_view_envelope(&moving, &neutral, limit, scale);
                    }
                    if mode == 4 && velocity == Vec3::Z * 4.0 {
                        let axis = assert_water_view_envelope(&moving, &neutral, full, scale);
                        assert!(axis.y.acos() > 65.0_f32.to_radians(), "aligned fast swimming must actually lean");
                    }
                    let pose: Vec<_> = moving.bone_manager.links().map(|bone| bone.local_to_world).collect();
                    moving.tick_animation_no_skinning(0.02);
                    for (bone, expected) in moving.bone_manager.links().zip(pose) {
                        assert!(bone.local_to_world.abs_diff_eq(expected, 2e-4 * scale.max(1.0)),
                            "water final projection changed on duplicate eye: {}", bone.name);
                    }
                }
            }
        }
    }

    #[test]
    fn water_runtime_projects_fast_head_turns_and_recovers_from_the_actual_safe_pose() {
        let gentle = crate::vr::locomotion::WATER_PADDLE_TILT;
        let full = crate::vr::locomotion::SWIM_MAX_TILT;
        for look_away in [Vec3::X, Vec3::NEG_Z, Vec3::NEG_Y] {
            let mut moving = make_water_view_test_model(true, 1.0);
            let mut neutral = make_water_view_test_model(true, 1.0);
            let dt = 1.0 / 90.0;
            for model in [&mut moving, &mut neutral] {
                model.apply_java_vr_tracking_input_packet_with_scale(&water_test_packet(Vec3::Z), 12.5);
            }
            for sample in 0..240 {
                moving.set_vr_movement(sample, 0.0, 0.0, 50.0, 0.0, 4, false);
                moving.tick_animation_no_skinning(dt);
                neutral.tick_animation_no_skinning(dt);
            }
            let before = assert_water_view_envelope(&moving, &neutral, full, 1.0);
            assert!(before.y.acos() > 65.0_f32.to_radians());
            // Head-only changes deliberately reuse the same render ID, exercising
            // final geometry checks independently of locomotion time advancement.
            for model in [&mut moving, &mut neutral] {
                model.apply_java_vr_tracking_input_packet_with_scale(&water_test_packet(look_away), 12.5);
                model.tick_animation_no_skinning(0.0);
            }
            let away = assert_water_view_envelope(&moving, &neutral, gentle, 1.0);
            for model in [&mut moving, &mut neutral] {
                model.apply_java_vr_tracking_input_packet_with_scale(&water_test_packet(Vec3::Z), 12.5);
                model.tick_animation_no_skinning(0.0);
            }
            let mut previous = assert_water_view_envelope(&moving, &neutral, full, 1.0);
            assert!(previous.angle_between(away) < 0.002, "look-back released a stale hidden prone pose");
            for sample in 240..420 {
                moving.set_vr_movement(sample, 0.0, 0.0, 50.0, 0.0, 4, false);
                moving.tick_animation_no_skinning(dt);
                neutral.tick_animation_no_skinning(dt);
                let axis = assert_water_view_envelope(&moving, &neutral, full, 1.0);
                assert!(axis.angle_between(previous) <= dt * 4.0 + 0.002, "safe recovery snapped");
                previous = axis;
            }
            assert!(previous.y.acos() > 65.0_f32.to_radians());
            for sample in 420..540 {
                moving.set_vr_movement(sample, 0.0, 0.0, 50.0, 0.0, 6, false);
                moving.tick_animation_no_skinning(dt);
                let axis = assert_water_view_envelope(&moving, &neutral, full, 1.0);
                assert!(axis.angle_between(previous) <= dt * 4.0 + 0.002,
                    "clearing the swimming flag snapped the visible torso");
                previous = axis;
            }
            assert_water_view_envelope(&moving, &neutral, gentle, 1.0);
        }
    }

    #[test]
    fn water_runtime_slows_and_exits_swimming_without_bypassing_angular_damping() {
        let gentle = crate::vr::locomotion::WATER_PADDLE_TILT;
        let full = crate::vr::locomotion::SWIM_MAX_TILT;
        for hz in [60, 90, 120] {
            for next_mode in [4, 6] {
                let mut moving = make_water_view_test_model(true, 1.0);
                let mut neutral = make_water_view_test_model(true, 1.0);
                let dt = 1.0 / hz as f32;
                for model in [&mut moving, &mut neutral] {
                    model.apply_java_vr_tracking_input_packet_with_scale(&water_test_packet(Vec3::Z), 12.5);
                }
                for sample in 0..hz * 3 {
                    moving.set_vr_movement(sample, 0.0, 0.0, 50.0, 0.0, 4, false);
                    moving.tick_animation_no_skinning(dt);
                    neutral.tick_animation_no_skinning(dt);
                }
                let mut previous = assert_water_view_envelope(&moving, &neutral, full, 1.0);
                assert!(previous.y.acos() > 65.0_f32.to_radians());
                for sample in hz * 3..hz * 5 {
                    // Test both exits by disabling swimming at speed and stopping while the swimming
                    // flag is set.
                    let velocity = if next_mode == 6 { 50.0 } else { 0.0 };
                    moving.set_vr_movement(sample, 0.0, 0.0, velocity, 0.0, next_mode, false);
                    moving.tick_animation_no_skinning(dt);
                    let axis = assert_water_view_envelope(&moving, &neutral, full, 1.0);
                    assert!(axis.angle_between(previous) <= dt * 4.0 + 0.002,
                        "{hz} Hz speed/state exit bypassed damping at {sample}");
                    previous = axis;
                    let pose: Vec<_> = moving.bone_manager.links().map(|bone| bone.local_to_world).collect();
                    moving.tick_animation_no_skinning(0.02);
                    for (bone, expected) in moving.bone_manager.links().zip(pose) {
                        assert!(bone.local_to_world.abs_diff_eq(expected, 2e-4),
                            "exit advanced in the other eye: hz={hz} mode={next_mode} sample={sample} bone={} expected={expected:?} actual={:?}",
                            bone.name, bone.local_to_world);
                    }
                }
                assert_water_view_envelope(&moving, &neutral, gentle, 1.0);
            }
        }
    }

    #[test]
    fn water_recovery_is_idempotent_at_intermediate_head_yaw_and_pitch() {
        let full = crate::vr::locomotion::SWIM_MAX_TILT;
        for gaze in [Vec3::new(0.5, 0.0, 0.8660254), Vec3::new(0.0, -0.5, 0.8660254),
            Vec3::new(0.4330127, -0.5, 0.75)] {
            for next_mode in [4, 6] {
                let mut moving = make_water_view_test_model(true, 1.0);
                let mut neutral = make_water_view_test_model(true, 1.0);
                for model in [&mut moving, &mut neutral] {
                    model.apply_java_vr_tracking_input_packet_with_scale(&water_test_packet(Vec3::Z), 12.5);
                }
                for sample in 0..240 {
                    moving.set_vr_movement(sample, 0.0, 0.0, 50.0, 0.0, 4, false);
                    moving.tick_animation_no_skinning(1.0 / 90.0);
                    neutral.tick_animation_no_skinning(1.0 / 90.0);
                }
                for model in [&mut moving, &mut neutral] {
                    model.apply_java_vr_tracking_input_packet_with_scale(&water_test_packet(gaze), 12.5);
                }
                moving.set_vr_movement(240, 0.0, 0.0, 50.0, 0.0, next_mode, false);
                moving.tick_animation_no_skinning(1.0 / 90.0);
                neutral.tick_animation_no_skinning(1.0 / 90.0);
                assert_water_view_envelope(&moving, &neutral, full, 1.0);
                let pose: Vec<_> = moving.bone_manager.links().map(|bone| bone.local_to_world).collect();
                for _ in 0..5 {
                    moving.tick_animation_no_skinning(0.02);
                    assert_water_view_envelope(&moving, &neutral, full, 1.0);
                    for (bone, expected) in moving.bone_manager.links().zip(&pose) {
                        assert!(bone.local_to_world.abs_diff_eq(*expected, 2e-4),
                            "same-ID recovery applied gaze comfort repeatedly: mode={next_mode}, gaze={gaze:?}, bone={}", bone.name);
                    }
                }
            }
        }
    }

    fn make_material_visibility_test_model() -> MmdModel {
        let mut model = MmdModel::new();
        model.materials = vec![
            MmdMaterial::default(),
            MmdMaterial::default(),
            MmdMaterial::default(),
        ];
        model.submeshes = vec![
            SubMesh::new(0, 3, 0),
            SubMesh::new(3, 3, 1),
            SubMesh::new(6, 3, 2),
        ];
        model.head_submesh_flags = vec![false, true, false];
        model.head_detection_initialized = true;
        model
            .bone_manager
            .add_bone(BoneLink::new("Head".to_string()));
        model.init_material_visibility();
        model
    }
}

fn compute_vertex_skinning(
    position: Vec3,
    normal: Vec3,
    weight: &VertexWeight,
    matrices: &[Mat4],
) -> (Vec3, Vec3) {
    match weight {
        VertexWeight::Bdef1 { bone } => {
            let m = matrices
                .get(*bone as usize)
                .copied()
                .unwrap_or(Mat4::IDENTITY);
            let pos = m.transform_point3(position);
            let norm = m.transform_vector3(normal).normalize_or_zero();
            (pos, norm)
        }
        VertexWeight::Bdef2 { bones, weight } => {
            let m0 = matrices
                .get(bones[0] as usize)
                .copied()
                .unwrap_or(Mat4::IDENTITY);
            let m1 = matrices
                .get(bones[1] as usize)
                .copied()
                .unwrap_or(Mat4::IDENTITY);
            let w0 = *weight;
            let w1 = 1.0 - w0;

            let pos = m0.transform_point3(position) * w0 + m1.transform_point3(position) * w1;
            let norm = (m0.transform_vector3(normal) * w0 + m1.transform_vector3(normal) * w1)
                .normalize_or_zero();
            (pos, norm)
        }
        VertexWeight::Bdef4 { bones, weights } => {
            let mut pos = Vec3::ZERO;
            let mut norm = Vec3::ZERO;

            for i in 0..4 {
                let m = matrices
                    .get(bones[i] as usize)
                    .copied()
                    .unwrap_or(Mat4::IDENTITY);
                let w = weights[i];
                pos += m.transform_point3(position) * w;
                norm += m.transform_vector3(normal) * w;
            }

            (pos, norm.normalize_or_zero())
        }
        VertexWeight::Sdef {
            bones,
            weight,
            c: _,
            r0: _,
            r1: _,
        } => {
            let m0 = matrices
                .get(bones[0] as usize)
                .copied()
                .unwrap_or(Mat4::IDENTITY);
            let m1 = matrices
                .get(bones[1] as usize)
                .copied()
                .unwrap_or(Mat4::IDENTITY);
            let w0 = *weight;
            let w1 = 1.0 - w0;

            // Approximate SDEF with the two-bone linear blend on this path.
            let pos = m0.transform_point3(position) * w0 + m1.transform_point3(position) * w1;
            let norm = (m0.transform_vector3(normal) * w0 + m1.transform_vector3(normal) * w1)
                .normalize_or_zero();
            (pos, norm)
        }
        VertexWeight::Qdef { bones, weights } => {
            // QDEF falls back to the four-bone linear blend.
            let mut pos = Vec3::ZERO;
            let mut norm = Vec3::ZERO;

            for i in 0..4 {
                let m = matrices
                    .get(bones[i] as usize)
                    .copied()
                    .unwrap_or(Mat4::IDENTITY);
                let w = weights[i];
                pos += m.transform_point3(position) * w;
                norm += m.transform_vector3(normal) * w;
            }

            (pos, norm.normalize_or_zero())
        }
    }
}
