//! VMD motion decoding based on mdanceio.

use std::fs::File;
use std::io::{BufReader, Read, Seek};
use std::path::Path;

use byteorder::{LittleEndian, ReadBytesExt};
use glam::{Quat, Vec3};

use crate::morph::MorphManager;
use crate::skeleton::BoneManager;
use crate::{MmdError, Result};

use super::keyframe::{
    BoneKeyframe, CameraInterpolation, CameraKeyframe, IkKeyframe, MorphKeyframe,
};
use super::motion::Motion;
use super::motion_track::{BoneFrameTransform, CameraFrameTransform};

const VMD_HEADER_V1: &[u8] = b"Vocaloid Motion Data file";
const VMD_HEADER_V2: &[u8] = b"Vocaloid Motion Data 0002";

#[derive(Debug, Clone)]
pub struct VmdFile {
    pub model_name: String,
    pub motion: Motion,
}

impl VmdFile {
    pub fn load<P: AsRef<Path>>(path: P) -> Result<Self> {
        let file = File::open(path.as_ref()).map_err(|e| MmdError::Io(e))?;
        let mut reader = BufReader::new(file);
        Self::load_from_reader(&mut reader)
    }

    pub fn load_from_bytes(bytes: &[u8]) -> Result<Self> {
        let mut reader = std::io::Cursor::new(bytes);
        Self::load_from_reader(&mut reader)
    }

    pub fn load_from_reader<R: Read + Seek>(reader: &mut R) -> Result<Self> {
        let mut header = [0u8; 30];
        reader
            .read_exact(&mut header)
            .map_err(|e| MmdError::VmdParse(format!("Failed to read header: {}", e)))?;

        let is_v1 = header[..25] == VMD_HEADER_V1[..];
        let is_v2 = header[..25] == VMD_HEADER_V2[..];

        if !is_v1 && !is_v2 {
            return Err(MmdError::VmdParse("Invalid VMD header".to_string()));
        }

        let mut model_name_bytes = [0u8; 20];
        reader
            .read_exact(&mut model_name_bytes)
            .map_err(|e| MmdError::VmdParse(format!("Failed to read model name: {}", e)))?;
        let model_name = decode_shift_jis(&model_name_bytes);

        let mut motion = Motion::new();

        let bone_keyframe_count = reader.read_u32::<LittleEndian>().map_err(|e| {
            MmdError::VmdParse(format!("Failed to read bone keyframe count: {}", e))
        })?;

        for _ in 0..bone_keyframe_count {
            let (name, keyframe) = read_bone_keyframe(reader)?;
            motion.insert_bone_keyframe(&name, keyframe);
        }

        let morph_keyframe_count = reader.read_u32::<LittleEndian>().map_err(|e| {
            MmdError::VmdParse(format!("Failed to read morph keyframe count: {}", e))
        })?;

        for _ in 0..morph_keyframe_count {
            let (name, keyframe) = read_morph_keyframe(reader)?;
            motion.insert_morph_keyframe(&name, keyframe);
        }

        // Older VMD files can end before the camera, light, shadow or IK sections.
        if let Ok(camera_count) = reader.read_u32::<LittleEndian>() {
            for _ in 0..camera_count {
                if let Ok(keyframe) = read_camera_keyframe(reader) {
                    motion.insert_camera_keyframe(keyframe);
                }
            }

            if let Ok(light_count) = reader.read_u32::<LittleEndian>() {
                // Light records occupy 28 bytes each.
                for _ in 0..light_count {
                    let mut buf = [0u8; 28];
                    let _ = reader.read_exact(&mut buf);
                }

                if let Ok(shadow_count) = reader.read_u32::<LittleEndian>() {
                    // Shadow records occupy 9 bytes each.
                    for _ in 0..shadow_count {
                        let mut buf = [0u8; 9];
                        let _ = reader.read_exact(&mut buf);
                    }

                    if let Ok(ik_count) = reader.read_u32::<LittleEndian>() {
                        for _ in 0..ik_count {
                            if let Ok(ik_keyframes) = read_ik_keyframe(reader) {
                                for keyframe in ik_keyframes {
                                    let ik_name = keyframe.ik_name.clone();
                                    motion.insert_ik_keyframe(&ik_name, keyframe);
                                }
                            }
                        }
                    }
                }
            }
        }

        Ok(Self { model_name, motion })
    }

    pub fn max_frame(&self) -> u32 {
        self.motion.duration()
    }
}

fn read_bone_keyframe<R: Read>(reader: &mut R) -> Result<(String, BoneKeyframe)> {
    let mut name_bytes = [0u8; 15];
    reader
        .read_exact(&mut name_bytes)
        .map_err(|e| MmdError::VmdParse(format!("Failed to read bone name: {}", e)))?;
    let name = decode_shift_jis(&name_bytes);

    let frame_index = reader
        .read_u32::<LittleEndian>()
        .map_err(|e| MmdError::VmdParse(format!("Failed to read frame index: {}", e)))?;

    let tx = reader
        .read_f32::<LittleEndian>()
        .map_err(|e| MmdError::VmdParse(format!("Failed to read translation: {}", e)))?;
    let ty = reader
        .read_f32::<LittleEndian>()
        .map_err(|e| MmdError::VmdParse(format!("Failed to read translation: {}", e)))?;
    let tz = reader
        .read_f32::<LittleEndian>()
        .map_err(|e| MmdError::VmdParse(format!("Failed to read translation: {}", e)))?;

    let rx = reader
        .read_f32::<LittleEndian>()
        .map_err(|e| MmdError::VmdParse(format!("Failed to read rotation: {}", e)))?;
    let ry = reader
        .read_f32::<LittleEndian>()
        .map_err(|e| MmdError::VmdParse(format!("Failed to read rotation: {}", e)))?;
    let rz = reader
        .read_f32::<LittleEndian>()
        .map_err(|e| MmdError::VmdParse(format!("Failed to read rotation: {}", e)))?;
    let rw = reader
        .read_f32::<LittleEndian>()
        .map_err(|e| MmdError::VmdParse(format!("Failed to read rotation: {}", e)))?;

    let mut interpolation = [0u8; 64];
    reader
        .read_exact(&mut interpolation)
        .map_err(|e| MmdError::VmdParse(format!("Failed to read interpolation: {}", e)))?;

    // The first 16 bytes interleave X, Y, Z and rotation for each control point coordinate.
    let interpolation_x = [
        interpolation[0],
        interpolation[4],
        interpolation[8],
        interpolation[12],
    ];
    let interpolation_y = [
        interpolation[1],
        interpolation[5],
        interpolation[9],
        interpolation[13],
    ];
    let interpolation_z = [
        interpolation[2],
        interpolation[6],
        interpolation[10],
        interpolation[14],
    ];
    let interpolation_r = [
        interpolation[3],
        interpolation[7],
        interpolation[11],
        interpolation[15],
    ];

    // Mirror Z for the runtime basis and negate the quaternion's Z and W components.
    let translation = Vec3::new(tx, ty, -tz);
    let orientation = Quat::from_xyzw(rx, ry, -rz, -rw).normalize();

    let keyframe = BoneKeyframe {
        frame_index,
        translation,
        orientation,
        interpolation_x,
        interpolation_y,
        interpolation_z,
        interpolation_r,
        is_physics_simulation_enabled: true,
    };

    Ok((name, keyframe))
}

fn read_morph_keyframe<R: Read>(reader: &mut R) -> Result<(String, MorphKeyframe)> {
    let mut name_bytes = [0u8; 15];
    reader
        .read_exact(&mut name_bytes)
        .map_err(|e| MmdError::VmdParse(format!("Failed to read morph name: {}", e)))?;
    let name = decode_shift_jis(&name_bytes);

    let frame_index = reader
        .read_u32::<LittleEndian>()
        .map_err(|e| MmdError::VmdParse(format!("Failed to read frame index: {}", e)))?;

    let weight = reader
        .read_f32::<LittleEndian>()
        .map_err(|e| MmdError::VmdParse(format!("Failed to read weight: {}", e)))?;

    let keyframe = MorphKeyframe {
        frame_index,
        weight,
    };

    Ok((name, keyframe))
}

fn read_ik_keyframe<R: Read>(reader: &mut R) -> Result<Vec<IkKeyframe>> {
    let frame_index = reader
        .read_u32::<LittleEndian>()
        .map_err(|e| MmdError::VmdParse(format!("Failed to read IK frame index: {}", e)))?;

    let _show = reader
        .read_u8()
        .map_err(|e| MmdError::VmdParse(format!("Failed to read IK show flag: {}", e)))?;

    let ik_info_count = reader
        .read_u32::<LittleEndian>()
        .map_err(|e| MmdError::VmdParse(format!("Failed to read IK info count: {}", e)))?;

    let mut keyframes = Vec::with_capacity(ik_info_count as usize);

    for _ in 0..ik_info_count {
        let mut name_bytes = [0u8; 20];
        reader
            .read_exact(&mut name_bytes)
            .map_err(|e| MmdError::VmdParse(format!("Failed to read IK name: {}", e)))?;
        let ik_name = decode_shift_jis(&name_bytes);

        let enabled = reader
            .read_u8()
            .map_err(|e| MmdError::VmdParse(format!("Failed to read IK enable flag: {}", e)))?
            != 0;

        keyframes.push(IkKeyframe::new(frame_index, ik_name, enabled));
    }

    Ok(keyframes)
}

fn read_camera_keyframe<R: Read>(reader: &mut R) -> Result<CameraKeyframe> {
    let frame_index = reader
        .read_u32::<LittleEndian>()
        .map_err(|e| MmdError::VmdParse(format!("Failed to read camera frame index: {}", e)))?;

    let distance = reader
        .read_f32::<LittleEndian>()
        .map_err(|e| MmdError::VmdParse(format!("Failed to read camera distance: {}", e)))?;

    let lx = reader
        .read_f32::<LittleEndian>()
        .map_err(|e| MmdError::VmdParse(format!("Failed to read camera look_at: {}", e)))?;
    let ly = reader
        .read_f32::<LittleEndian>()
        .map_err(|e| MmdError::VmdParse(format!("Failed to read camera look_at: {}", e)))?;
    let lz = reader
        .read_f32::<LittleEndian>()
        .map_err(|e| MmdError::VmdParse(format!("Failed to read camera look_at: {}", e)))?;

    let ax = reader
        .read_f32::<LittleEndian>()
        .map_err(|e| MmdError::VmdParse(format!("Failed to read camera angle: {}", e)))?;
    let ay = reader
        .read_f32::<LittleEndian>()
        .map_err(|e| MmdError::VmdParse(format!("Failed to read camera angle: {}", e)))?;
    let az = reader
        .read_f32::<LittleEndian>()
        .map_err(|e| MmdError::VmdParse(format!("Failed to read camera angle: {}", e)))?;

    // Six four-byte curves control X, Y, Z, rotation, distance and field of view, in that order.
    let mut interp_raw = [0u8; 24];
    reader
        .read_exact(&mut interp_raw)
        .map_err(|e| MmdError::VmdParse(format!("Failed to read camera interpolation: {}", e)))?;

    let interpolation = CameraInterpolation {
        lookat_x: [interp_raw[0], interp_raw[1], interp_raw[2], interp_raw[3]],
        lookat_y: [interp_raw[4], interp_raw[5], interp_raw[6], interp_raw[7]],
        lookat_z: [interp_raw[8], interp_raw[9], interp_raw[10], interp_raw[11]],
        angle: [
            interp_raw[12],
            interp_raw[13],
            interp_raw[14],
            interp_raw[15],
        ],
        distance: [
            interp_raw[16],
            interp_raw[17],
            interp_raw[18],
            interp_raw[19],
        ],
        fov: [
            interp_raw[20],
            interp_raw[21],
            interp_raw[22],
            interp_raw[23],
        ],
    };

    let fov = reader
        .read_u32::<LittleEndian>()
        .map_err(|e| MmdError::VmdParse(format!("Failed to read camera fov: {}", e)))?
        as f32;

    let is_perspective = reader.read_u8().map_err(|e| {
        MmdError::VmdParse(format!("Failed to read camera perspective flag: {}", e))
    })? == 0;

    // Keep camera values in VMD space until the final view transform.
    let look_at = Vec3::new(lx, ly, lz);
    let angle = Vec3::new(ax, ay, az);

    Ok(CameraKeyframe {
        frame_index,
        look_at,
        angle,
        distance,
        fov,
        is_perspective,
        interpolation,
    })
}

fn decode_shift_jis(bytes: &[u8]) -> String {
    let end = bytes.iter().position(|&b| b == 0).unwrap_or(bytes.len());
    let bytes = &bytes[..end];

    let (decoded, _, _) = encoding_rs::SHIFT_JIS.decode(bytes);
    decoded.into_owned()
}

#[derive(Debug, Clone)]
pub struct VmdAnimation {
    motion: Motion,
}

impl VmdAnimation {
    pub fn from_vmd_file(vmd: VmdFile) -> Self {
        Self { motion: vmd.motion }
    }

    pub fn from_motion(motion: Motion) -> Self {
        Self { motion }
    }

    pub fn motion_mut(&mut self) -> &mut Motion {
        &mut self.motion
    }

    pub fn has_camera(&self) -> bool {
        self.motion.has_camera_data()
    }

    pub fn has_bones(&self) -> bool {
        !self.motion.bone_tracks.is_empty()
    }

    pub fn has_morphs(&self) -> bool {
        !self.motion.morph_tracks.is_empty()
    }

    pub fn merge(&mut self, other: &VmdAnimation) {
        self.motion.merge(&other.motion);
    }

    pub fn get_camera_transform(&self, frame: f32) -> CameraFrameTransform {
        let frame = frame.max(0.0);
        let frame_index = frame.floor() as u32;
        let amount = frame.fract();
        self.motion.find_camera_transform(frame_index, amount)
    }

    pub fn camera_keyframe_count(&self) -> u32 {
        self.motion.camera_keyframe_count()
    }

    pub fn load<P: AsRef<Path>>(path: P) -> Result<Self> {
        let vmd = VmdFile::load(path)?;
        Ok(Self::from_vmd_file(vmd))
    }

    pub fn load_from_bytes(bytes: &[u8]) -> Result<Self> {
        let vmd = VmdFile::load_from_bytes(bytes)?;
        Ok(Self::from_vmd_file(vmd))
    }

    pub fn max_frame(&self) -> u32 {
        self.motion.duration()
    }

    pub fn get_bone_transform(
        &self,
        name: &str,
        frame_index: u32,
        amount: f32,
    ) -> BoneFrameTransform {
        self.motion.find_bone_transform(name, frame_index, amount)
    }

    pub fn get_morph_weight(&self, name: &str, frame_index: u32, amount: f32) -> f32 {
        self.motion.find_morph_weight(name, frame_index, amount)
    }

    pub fn evaluate(
        &self,
        frame: f32,
        bone_manager: &mut BoneManager,
        morph_manager: &mut MorphManager,
    ) {
        self.evaluate_with_weight(frame, 1.0, bone_manager, morph_manager);
    }

    /// Sample a fractional frame and blend it into the current pose with a weight in `[0, 1]`.
    pub fn evaluate_with_weight(
        &self,
        frame: f32,
        weight: f32,
        bone_manager: &mut BoneManager,
        morph_manager: &mut MorphManager,
    ) {
        let frame = frame.max(0.0);
        let frame_index = frame.floor() as u32;
        let amount = frame.fract();

        for bone_name in self.motion.bone_track_names() {
            if let Some(bone_idx) = bone_manager.find_bone_by_name(bone_name) {
                let raw = self
                    .motion
                    .find_bone_transform(bone_name, frame_index, amount);
                let translation = bone_manager.convert_vmd_translation(raw.translation);
                let orientation = bone_manager.convert_vmd_rotation(raw.orientation);

                if weight >= 1.0 {
                    bone_manager.set_bone_translation(bone_idx, translation);
                    bone_manager.set_bone_rotation(bone_idx, orientation);
                } else if weight > 0.0 {
                    if let Some(bone) = bone_manager.get_bone(bone_idx) {
                        let blended_translation =
                            bone.animation_translate.lerp(translation, weight);
                        let blended_rotation = bone.animation_rotate.slerp(orientation, weight);
                        bone_manager.set_bone_translation(bone_idx, blended_translation);
                        bone_manager.set_bone_rotation(bone_idx, blended_rotation);
                    }
                }
            }
        }

        for morph_name in self.motion.morph_track_names() {
            if let Some(morph_idx) = morph_manager.find_morph_by_name(morph_name) {
                let morph_weight = self
                    .motion
                    .find_morph_weight(morph_name, frame_index, amount);

                if weight >= 1.0 {
                    morph_manager.set_morph_weight(morph_idx, morph_weight);
                } else if weight > 0.0 {
                    let current = morph_manager.get_morph_weight(morph_idx);
                    let blended = current + (morph_weight - current) * weight;
                    morph_manager.set_morph_weight(morph_idx, blended);
                }
            }
        }

        for ik_name in self.motion.ik_track_names() {
            let enabled = self.motion.is_ik_enabled(ik_name, frame_index);
            if weight >= 1.0 {
                bone_manager.set_ik_enabled_by_name(ik_name, enabled);
            }
        }
    }

    pub fn contains_bone_track(&self, name: &str) -> bool {
        self.motion.contains_bone_track(name)
    }

    pub fn contains_morph_track(&self, name: &str) -> bool {
        self.motion.contains_morph_track(name)
    }

    pub fn bone_track_names(&self) -> Vec<String> {
        self.motion.bone_track_names().cloned().collect()
    }

    pub fn morph_track_names(&self) -> Vec<String> {
        self.motion.morph_track_names().cloned().collect()
    }
}
