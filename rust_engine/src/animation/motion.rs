//! Motion tracks follow mdanceio's naming and timing conventions.

use std::collections::HashMap;

use super::bezier_curve::BezierCurveCache;
use super::keyframe::{BoneKeyframe, CameraKeyframe, IkKeyframe, MorphKeyframe};
use super::motion_track::{
    BoneFrameTransform, BoneMotionTrack, CameraFrameTransform, CameraMotionTrack, IkMotionTrack,
    MorphMotionTrack, MotionTrack,
};

#[derive(Debug, Clone)]
pub struct Motion {
    pub bone_tracks: HashMap<String, BoneMotionTrack>,
    pub morph_tracks: HashMap<String, MorphMotionTrack>,
    pub ik_tracks: HashMap<String, IkMotionTrack>,
    pub camera_track: CameraMotionTrack,
    bezier_cache: BezierCurveCache,
    pub dirty: bool,
}

impl Motion {
    pub const MAX_KEYFRAME_INDEX: u32 = u32::MAX;

    pub fn new() -> Self {
        Self {
            bone_tracks: HashMap::new(),
            morph_tracks: HashMap::new(),
            ik_tracks: HashMap::new(),
            camera_track: CameraMotionTrack::new(),
            bezier_cache: BezierCurveCache::new(),
            dirty: false,
        }
    }

    pub fn duration(&self) -> u32 {
        let bone_max = self
            .bone_tracks
            .values()
            .map(|t| t.max_frame_index())
            .max()
            .unwrap_or(0);

        let morph_max = self
            .morph_tracks
            .values()
            .map(|t| t.max_frame_index())
            .max()
            .unwrap_or(0);

        let camera_max = if self.camera_track.is_empty() {
            0
        } else {
            self.camera_track.max_frame_index()
        };

        bone_max.max(morph_max).max(camera_max)
    }

    pub fn insert_bone_keyframe(&mut self, name: &str, keyframe: BoneKeyframe) {
        self.bone_tracks
            .entry(name.to_string())
            .or_insert_with(BoneMotionTrack::new)
            .insert_keyframe(keyframe);
        self.dirty = true;
    }

    pub fn insert_morph_keyframe(&mut self, name: &str, keyframe: MorphKeyframe) {
        self.morph_tracks
            .entry(name.to_string())
            .or_insert_with(MorphMotionTrack::new)
            .insert_keyframe(keyframe);
        self.dirty = true;
    }

    pub fn insert_camera_keyframe(&mut self, keyframe: CameraKeyframe) {
        self.camera_track.insert_keyframe(keyframe);
        self.dirty = true;
    }

    pub fn has_camera_data(&self) -> bool {
        !self.camera_track.is_empty()
    }

    pub fn camera_keyframe_count(&self) -> u32 {
        self.camera_track.len() as u32
    }

    pub fn find_camera_transform(&self, frame_index: u32, amount: f32) -> CameraFrameTransform {
        self.camera_track
            .seek_precisely(frame_index, amount, &self.bezier_cache)
    }

    pub fn insert_ik_keyframe(&mut self, name: &str, keyframe: IkKeyframe) {
        self.ik_tracks
            .entry(name.to_string())
            .or_insert_with(IkMotionTrack::new)
            .insert_keyframe(keyframe);
        self.dirty = true;
    }

    /// IK defaults to enabled until a keyframe overrides it.
    pub fn is_ik_enabled(&self, name: &str, frame_index: u32) -> bool {
        if let Some(track) = self.ik_tracks.get(name) {
            track.is_enabled_at(frame_index)
        } else {
            true
        }
    }

    pub fn ik_track_names(&self) -> impl Iterator<Item = &String> {
        self.ik_tracks.keys()
    }

    pub fn find_bone_keyframe(&self, name: &str, frame_index: u32) -> Option<&BoneKeyframe> {
        self.bone_tracks
            .get(name)
            .and_then(|track| track.keyframes.get(&frame_index))
    }

    pub fn find_morph_keyframe(&self, name: &str, frame_index: u32) -> Option<&MorphKeyframe> {
        self.morph_tracks
            .get(name)
            .and_then(|track| track.keyframes.get(&frame_index))
    }

    /// Sample a bone at `frame_index + amount`, where `amount` is a fraction in `[0, 1)`.
    pub fn find_bone_transform(
        &self,
        name: &str,
        frame_index: u32,
        amount: f32,
    ) -> BoneFrameTransform {
        if let Some(track) = self.bone_tracks.get(name) {
            track.seek_precisely(frame_index, amount, &self.bezier_cache)
        } else {
            BoneFrameTransform::default()
        }
    }

    pub fn find_morph_weight(&self, name: &str, frame_index: u32, amount: f32) -> f32 {
        if let Some(track) = self.morph_tracks.get(name) {
            track.seek_precisely(frame_index, amount, &self.bezier_cache)
        } else {
            0.0
        }
    }

    pub fn bone_track_names(&self) -> impl Iterator<Item = &String> {
        self.bone_tracks.keys()
    }

    pub fn morph_track_names(&self) -> impl Iterator<Item = &String> {
        self.morph_tracks.keys()
    }

    pub fn contains_bone_track(&self, name: &str) -> bool {
        self.bone_tracks.contains_key(name)
    }

    pub fn contains_morph_track(&self, name: &str) -> bool {
        self.morph_tracks.contains_key(name)
    }

    pub fn get_bone_track(&self, name: &str) -> Option<&BoneMotionTrack> {
        self.bone_tracks.get(name)
    }

    pub fn get_morph_track(&self, name: &str) -> Option<&MorphMotionTrack> {
        self.morph_tracks.get(name)
    }

    pub fn clear(&mut self) {
        self.bone_tracks.clear();
        self.morph_tracks.clear();
        self.camera_track = CameraMotionTrack::new();
        self.dirty = true;
    }

    pub fn set_dirty(&mut self, dirty: bool) {
        self.dirty = dirty;
    }

    pub fn is_dirty(&self) -> bool {
        self.dirty
    }

    pub fn merge(&mut self, other: &Motion) {
        for (name, track) in &other.bone_tracks {
            let entry = self
                .bone_tracks
                .entry(name.clone())
                .or_insert_with(BoneMotionTrack::new);

            for (_, keyframe) in &track.keyframes {
                entry.insert_keyframe(keyframe.clone());
            }
        }

        for (name, track) in &other.morph_tracks {
            let entry = self
                .morph_tracks
                .entry(name.clone())
                .or_insert_with(MorphMotionTrack::new);

            for (_, keyframe) in &track.keyframes {
                entry.insert_keyframe(keyframe.clone());
            }
        }

        self.dirty = true;
    }
}

impl Default for Motion {
    fn default() -> Self {
        Self::new()
    }
}
