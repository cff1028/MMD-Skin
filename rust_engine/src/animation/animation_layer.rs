//! Layered playback and pose transitions based on mdanceio.

use std::collections::{HashMap, HashSet};
use std::sync::Arc;

use glam::{Quat, Vec3};

use crate::morph::MorphManager;
use crate::skeleton::BoneManager;

use super::VmdAnimation;

#[derive(Clone, Debug)]
pub struct BonePose {
    pub translation: Vec3,
    pub rotation: Quat,
}

impl Default for BonePose {
    fn default() -> Self {
        Self {
            translation: Vec3::ZERO,
            rotation: Quat::IDENTITY,
        }
    }
}

/// Captures bone poses and morph weights at the start of a transition.
#[derive(Clone, Debug, Default)]
pub struct PoseSnapshot {
    pub bone_poses: HashMap<usize, BonePose>,
    pub morph_weights: HashMap<usize, f32>,
}

impl PoseSnapshot {
    pub fn capture(bone_manager: &BoneManager, morph_manager: &MorphManager) -> Self {
        let mut bone_poses = HashMap::new();
        let mut morph_weights = HashMap::new();

        for i in 0..bone_manager.bone_count() {
            if let Some(bone) = bone_manager.get_bone(i) {
                bone_poses.insert(
                    i,
                    BonePose {
                        translation: bone.animation_translate,
                        rotation: bone.animation_rotate,
                    },
                );
            }
        }

        for i in 0..morph_manager.morph_count() {
            let weight = morph_manager.get_morph_weight(i);
            if weight.abs() > 0.001 {
                morph_weights.insert(i, weight);
            }
        }

        Self {
            bone_poses,
            morph_weights,
        }
    }

    pub fn is_empty(&self) -> bool {
        self.bone_poses.is_empty() && self.morph_weights.is_empty()
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub enum AnimationLayerState {
    Stopped,
    Playing,
    Paused,
    FadingIn,
    FadingOut,
    Transitioning,
}

#[derive(Clone, Debug)]
pub struct AnimationLayerConfig {
    pub weight: f32,
    pub speed: f32,
    pub loop_playback: bool,
    pub fade_in_time: f32,
    pub fade_out_time: f32,
}

impl Default for AnimationLayerConfig {
    fn default() -> Self {
        Self {
            weight: 1.0,
            speed: 1.0,
            loop_playback: true,
            fade_in_time: 0.0,
            fade_out_time: 0.0,
        }
    }
}

pub struct AnimationLayer {
    pub id: usize,
    pub name: String,
    animation: Option<Arc<VmdAnimation>>,
    current_frame: f32,
    state: AnimationLayerState,
    config: AnimationLayerConfig,
    effective_weight: f32,
    fade_progress: f32,
    enabled: bool,

    transition_snapshot: Option<PoseSnapshot>,
    transition_duration: f32,
    transition_progress: f32,
    bone_mask: Option<HashSet<usize>>,
    bone_exclude: Option<HashSet<usize>>,
}

impl AnimationLayer {
    pub fn new(id: usize, name: impl Into<String>) -> Self {
        Self {
            id,
            name: name.into(),
            animation: None,
            current_frame: 0.0,
            state: AnimationLayerState::Stopped,
            config: AnimationLayerConfig::default(),
            effective_weight: 0.0,
            fade_progress: 0.0,
            enabled: true,
            transition_snapshot: None,
            transition_duration: 0.0,
            transition_progress: 0.0,
            bone_mask: None,
            bone_exclude: None,
        }
    }

    pub fn set_animation(&mut self, animation: Option<Arc<VmdAnimation>>) {
        self.animation = animation;
        self.current_frame = 0.0;
        self.state = AnimationLayerState::Stopped;
        self.effective_weight = 0.0;
        self.fade_progress = 0.0;
        self.transition_snapshot = None;
        self.transition_progress = 0.0;
    }

    pub fn transition_to(
        &mut self,
        animation: Option<Arc<VmdAnimation>>,
        transition_time: f32,
        bone_manager: &BoneManager,
        morph_manager: &MorphManager,
    ) {
        let snapshot = PoseSnapshot::capture(bone_manager, morph_manager);

        self.animation = animation;
        self.current_frame = 0.0;

        if transition_time > 0.0 && !snapshot.is_empty() {
            self.transition_snapshot = Some(snapshot);
            self.transition_duration = transition_time;
            self.transition_progress = 0.0;
            self.state = AnimationLayerState::Transitioning;
            self.effective_weight = self.config.weight;
        } else {
            self.transition_snapshot = None;
            self.state = AnimationLayerState::Playing;
            self.effective_weight = self.config.weight;
        }
    }

    pub fn play(&mut self) {
        if self.animation.is_some() {
            if self.config.fade_in_time > 0.0 {
                self.state = AnimationLayerState::FadingIn;
                self.fade_progress = 0.0;
            } else {
                self.state = AnimationLayerState::Playing;
                self.effective_weight = self.config.weight;
            }
        }
    }

    pub fn pause(&mut self) {
        if self.state == AnimationLayerState::Playing || self.state == AnimationLayerState::FadingIn
        {
            self.state = AnimationLayerState::Paused;
        }
    }

    pub fn resume(&mut self) {
        if self.state == AnimationLayerState::Paused {
            self.state = AnimationLayerState::Playing;
        }
    }

    pub fn stop(&mut self) {
        if self.config.fade_out_time > 0.0 && self.effective_weight > 0.0 {
            self.state = AnimationLayerState::FadingOut;
            self.fade_progress = 1.0;
        } else {
            self.state = AnimationLayerState::Stopped;
            self.effective_weight = 0.0;
            self.current_frame = 0.0;
        }
    }

    pub fn reset(&mut self) {
        self.current_frame = 0.0;
        self.state = AnimationLayerState::Stopped;
        self.effective_weight = 0.0;
        self.fade_progress = 0.0;
        self.transition_snapshot = None;
        self.transition_progress = 0.0;
    }

    pub fn seek_to(&mut self, frame: f32) {
        self.current_frame = frame.max(0.0);
    }

    pub fn set_weight(&mut self, weight: f32) {
        self.config.weight = weight.clamp(0.0, 1.0);
        if self.state != AnimationLayerState::FadingIn
            && self.state != AnimationLayerState::FadingOut
        {
            self.effective_weight = self.config.weight;
        }
    }

    pub fn set_speed(&mut self, speed: f32) {
        self.config.speed = speed.max(0.0);
    }

    pub fn set_loop_playback(&mut self, loop_play: bool) {
        self.config.loop_playback = loop_play;
    }

    pub fn update(&mut self, delta_time: f32) -> bool {
        if !self.enabled || self.animation.is_none() {
            return false;
        }

        let dt = delta_time * self.config.speed;

        match self.state {
            AnimationLayerState::Playing => {
                self.update_frame(dt);
                true
            }
            AnimationLayerState::FadingIn => {
                self.update_fade_in(dt);
                self.update_frame(dt);
                true
            }
            AnimationLayerState::FadingOut => {
                self.update_fade_out(dt);
                self.update_frame(dt);
                true
            }
            AnimationLayerState::Transitioning => {
                self.update_transition(delta_time); // Fades and transitions run in real time, independent of playback speed.
                self.update_frame(dt);
                true
            }
            AnimationLayerState::Paused => true,
            AnimationLayerState::Stopped => false,
        }
    }

    fn update_frame(&mut self, dt: f32) {
        if let Some(ref anim) = self.animation {
            let max_frame = anim.max_frame() as f32;

            if max_frame > 0.0 {
                self.current_frame += dt * 30.0; // 30 FPS

                if self.current_frame > max_frame {
                    if self.config.loop_playback {
                        self.current_frame = self.current_frame % max_frame;
                    } else {
                        self.current_frame = max_frame;
                        self.state = AnimationLayerState::Stopped;
                    }
                }
            }
        }
    }

    fn update_fade_in(&mut self, dt: f32) {
        if self.config.fade_in_time > 0.0 {
            self.fade_progress += dt / self.config.fade_in_time;
            if self.fade_progress >= 1.0 {
                self.fade_progress = 1.0;
                self.state = AnimationLayerState::Playing;
            }
        } else {
            self.fade_progress = 1.0;
            self.state = AnimationLayerState::Playing;
        }
        self.effective_weight = self.config.weight * self.fade_progress;
    }

    fn update_fade_out(&mut self, dt: f32) {
        if self.config.fade_out_time > 0.0 {
            self.fade_progress -= dt / self.config.fade_out_time;
            if self.fade_progress <= 0.0 {
                self.fade_progress = 0.0;
                self.state = AnimationLayerState::Stopped;
                self.current_frame = 0.0;
            }
        } else {
            self.fade_progress = 0.0;
            self.state = AnimationLayerState::Stopped;
            self.current_frame = 0.0;
        }
        self.effective_weight = self.config.weight * self.fade_progress;
    }

    fn update_transition(&mut self, dt: f32) {
        if self.transition_duration > 0.0 {
            self.transition_progress += dt / self.transition_duration;
            if self.transition_progress >= 1.0 {
                self.transition_progress = 1.0;
                self.state = AnimationLayerState::Playing;
                self.transition_snapshot = None;
            }
        } else {
            self.transition_progress = 1.0;
            self.state = AnimationLayerState::Playing;
            self.transition_snapshot = None;
        }
    }

    pub fn evaluate(&self, bone_manager: &mut BoneManager, morph_manager: &mut MorphManager) {
        if !self.enabled {
            return;
        }

        // Preserve excluded bones when evaluating a track that writes the full pose.
        let saved = {
            let need_save = |i: &usize| -> bool {
                if let Some(ref mask) = self.bone_mask {
                    if !mask.contains(i) {
                        return true;
                    }
                }
                if let Some(ref excl) = self.bone_exclude {
                    if excl.contains(i) {
                        return true;
                    }
                }
                false
            };
            if self.bone_mask.is_some() || self.bone_exclude.is_some() {
                Some(
                    (0..bone_manager.bone_count())
                        .filter(|i| need_save(i))
                        .filter_map(|i| {
                            bone_manager
                                .get_bone(i)
                                .map(|b| (i, b.animation_translate, b.animation_rotate))
                        })
                        .collect::<Vec<_>>(),
                )
            } else {
                None
            }
        };

        if self.state == AnimationLayerState::Transitioning {
            self.evaluate_transition(bone_manager, morph_manager);
        } else if let Some(ref animation) = self.animation {
            if self.effective_weight > 0.001 {
                animation.evaluate_with_weight(
                    self.current_frame,
                    self.effective_weight,
                    bone_manager,
                    morph_manager,
                );
            }
        }

        if let Some(saved_bones) = saved {
            for (idx, trans, rot) in saved_bones {
                bone_manager.set_bone_translation(idx, trans);
                bone_manager.set_bone_rotation(idx, rot);
            }
        }
    }

    fn evaluate_transition(
        &self,
        bone_manager: &mut BoneManager,
        morph_manager: &mut MorphManager,
    ) {
        let t = self.transition_progress;

        let smooth_t = t * t * (3.0 - 2.0 * t);

        // Sample at full weight before blending with the outgoing snapshot.
        if let Some(ref animation) = self.animation {
            animation.evaluate_with_weight(
                self.current_frame,
                self.effective_weight,
                bone_manager,
                morph_manager,
            );
        }

        if let Some(ref snapshot) = self.transition_snapshot {
            let snapshot_weight = 1.0 - smooth_t;

            for (&bone_idx, pose) in &snapshot.bone_poses {
                if let Some(bone) = bone_manager.get_bone(bone_idx) {
                    let blended_translation = bone
                        .animation_translate
                        .lerp(pose.translation, snapshot_weight);
                    let blended_rotation =
                        bone.animation_rotate.slerp(pose.rotation, snapshot_weight);
                    bone_manager.set_bone_translation(bone_idx, blended_translation);
                    bone_manager.set_bone_rotation(bone_idx, blended_rotation);
                }
            }

            for (&morph_idx, &snapshot_morph_weight) in &snapshot.morph_weights {
                let new_anim_weight = morph_manager.get_morph_weight(morph_idx);
                let blended =
                    new_anim_weight + (snapshot_morph_weight - new_anim_weight) * snapshot_weight;
                morph_manager.set_morph_weight(morph_idx, blended);
            }
        }
    }

    pub fn set_bone_mask(&mut self, mask: Option<HashSet<usize>>) {
        self.bone_mask = mask;
    }

    pub fn set_bone_exclude(&mut self, exclude: Option<HashSet<usize>>) {
        self.bone_exclude = exclude;
    }

    pub fn state(&self) -> AnimationLayerState {
        self.state.clone()
    }

    pub fn current_frame(&self) -> f32 {
        self.current_frame
    }

    pub fn effective_weight(&self) -> f32 {
        self.effective_weight
    }

    pub fn weight(&self) -> f32 {
        self.config.weight
    }

    pub fn is_enabled(&self) -> bool {
        self.enabled
    }

    pub fn set_enabled(&mut self, enabled: bool) {
        self.enabled = enabled;
    }

    pub fn max_frame(&self) -> u32 {
        self.animation.as_ref().map(|a| a.max_frame()).unwrap_or(0)
    }

    pub fn is_playing(&self) -> bool {
        matches!(
            self.state,
            AnimationLayerState::Playing | AnimationLayerState::FadingIn
        )
    }
}

pub struct AnimationLayerManager {
    layers: Vec<AnimationLayer>,
}

impl AnimationLayerManager {
    pub fn new(max_layers: usize) -> Self {
        let mut layers = Vec::with_capacity(max_layers);
        for i in 0..max_layers {
            layers.push(AnimationLayer::new(i, format!("Layer_{}", i)));
        }

        Self { layers }
    }

    pub fn get_layer_mut(&mut self, layer_id: usize) -> Option<&mut AnimationLayer> {
        self.layers.get_mut(layer_id)
    }

    pub fn get_layer(&self, layer_id: usize) -> Option<&AnimationLayer> {
        self.layers.get(layer_id)
    }

    pub fn set_layer_animation(&mut self, layer_id: usize, animation: Option<Arc<VmdAnimation>>) {
        if let Some(layer) = self.layers.get_mut(layer_id) {
            layer.set_animation(animation);
        }
    }

    pub fn play_layer(&mut self, layer_id: usize) {
        if let Some(layer) = self.layers.get_mut(layer_id) {
            layer.play();
        }
    }

    pub fn stop_layer(&mut self, layer_id: usize) {
        if let Some(layer) = self.layers.get_mut(layer_id) {
            layer.stop();
        }
    }

    pub fn pause_layer(&mut self, layer_id: usize) {
        if let Some(layer) = self.layers.get_mut(layer_id) {
            layer.pause();
        }
    }

    pub fn resume_layer(&mut self, layer_id: usize) {
        if let Some(layer) = self.layers.get_mut(layer_id) {
            layer.resume();
        }
    }

    pub fn set_layer_weight(&mut self, layer_id: usize, weight: f32) {
        if let Some(layer) = self.layers.get_mut(layer_id) {
            layer.set_weight(weight);
        }
    }

    pub fn set_layer_speed(&mut self, layer_id: usize, speed: f32) {
        if let Some(layer) = self.layers.get_mut(layer_id) {
            layer.set_speed(speed);
        }
    }

    pub fn set_layer_loop(&mut self, layer_id: usize, loop_play: bool) {
        if let Some(layer) = self.layers.get_mut(layer_id) {
            layer.set_loop_playback(loop_play);
        }
    }

    pub fn seek_layer(&mut self, layer_id: usize, frame: f32) {
        if let Some(layer) = self.layers.get_mut(layer_id) {
            layer.seek_to(frame);
        }
    }

    pub fn set_layer_fade_times(&mut self, layer_id: usize, fade_in: f32, fade_out: f32) {
        if let Some(layer) = self.layers.get_mut(layer_id) {
            layer.config.fade_in_time = fade_in.max(0.0);
            layer.config.fade_out_time = fade_out.max(0.0);
        }
    }

    /// Blend from the current pose over `transition_time` seconds.
    pub fn transition_layer_to(
        &mut self,
        layer_id: usize,
        animation: Option<Arc<VmdAnimation>>,
        transition_time: f32,
        bone_manager: &BoneManager,
        morph_manager: &MorphManager,
    ) {
        if let Some(layer) = self.layers.get_mut(layer_id) {
            layer.transition_to(animation, transition_time, bone_manager, morph_manager);
        }
    }

    pub fn update(&mut self, delta_time: f32) {
        for layer in &mut self.layers {
            layer.update(delta_time);
        }
    }

    pub fn evaluate_normalized(
        &self,
        bone_manager: &mut BoneManager,
        morph_manager: &mut MorphManager,
    ) {
        let active_layers: Vec<usize> = self
            .layers
            .iter()
            .enumerate()
            .filter(|(_, l)| {
                l.is_enabled()
                    && l.animation.is_some()
                    && (l.effective_weight() > 0.001
                        || l.state() == AnimationLayerState::Transitioning)
            })
            .map(|(i, _)| i)
            .collect();

        if active_layers.is_empty() {
            return;
        }

        for layer_idx in active_layers {
            if let Some(layer) = self.layers.get(layer_idx) {
                layer.evaluate(bone_manager, morph_manager);
            }
        }
    }

    pub fn layer_count(&self) -> usize {
        self.layers.len()
    }

    pub fn stop_all(&mut self) {
        for layer in &mut self.layers {
            layer.stop();
        }
    }

    pub fn reset_all(&mut self) {
        for layer in &mut self.layers {
            layer.reset();
        }
    }

    /// A stopped, non-looping layer counts as finished.
    pub fn is_layer_finished(&self, layer_id: usize) -> bool {
        match self.layers.get(layer_id) {
            Some(layer) => {
                if layer.animation.is_none() {
                    return true;
                }
                !layer.config.loop_playback
                    && layer.state == AnimationLayerState::Stopped
                    && layer.current_frame > 0.0
            }
            None => true,
        }
    }

    pub fn active_layer_count(&self) -> usize {
        self.layers
            .iter()
            .filter(|l| l.is_enabled() && l.is_playing())
            .count()
    }
}

impl Default for AnimationLayerManager {
    fn default() -> Self {
        Self::new(4)
    }
}
