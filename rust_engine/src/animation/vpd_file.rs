use std::fs::File;
use std::io::{BufRead, BufReader};
use std::path::Path;

use glam::{Quat, Vec3};

use crate::{MmdError, Result};

#[derive(Debug, Clone)]
pub struct VpdBone {
    pub name: String,
    pub translation: Vec3,
    pub rotation: Quat,
}

#[derive(Debug, Clone)]
pub struct VpdMorph {
    pub name: String,
    pub weight: f32,
}

#[derive(Debug, Clone)]
pub struct VpdFile {
    pub model_name: String,
    pub bones: Vec<VpdBone>,
    pub morphs: Vec<VpdMorph>,
}

impl VpdFile {
    pub fn load<P: AsRef<Path>>(path: P) -> Result<Self> {
        let file = File::open(path.as_ref()).map_err(|e| MmdError::Io(e))?;
        let reader = BufReader::new(file);
        Self::load_from_reader(reader)
    }

    pub fn load_from_bytes(bytes: &[u8]) -> Result<Self> {
        let reader = BufReader::new(bytes);
        Self::load_from_reader(reader)
    }

    fn load_from_reader<R: BufRead>(reader: R) -> Result<Self> {
        let mut model_name = String::new();
        let mut bones = Vec::new();
        let mut morphs = Vec::new();

        let mut lines = reader.lines();

        let header = lines
            .next()
            .ok_or_else(|| MmdError::VpdParse("Empty file".to_string()))?
            .map_err(|e| MmdError::VpdParse(format!("Failed to read header: {}", e)))?;

        if !header.contains("Vocaloid Pose Data file") {
            return Err(MmdError::VpdParse("Invalid VPD header".to_string()));
        }

        if let Some(Ok(line)) = lines.next() {
            if let Some(name) = line.strip_suffix(';') {
                model_name = name.trim().to_string();
            }
        }

        lines.next();

        let mut current_bone_name: Option<String> = None;
        let mut current_values: Vec<f32> = Vec::new();
        let mut current_morph_index: Option<usize> = None;

        for line_result in lines {
            let line = match line_result {
                Ok(l) => l,
                Err(_) => continue,
            };

            let line = line.trim();
            if line.is_empty() || line.starts_with("//") {
                continue;
            }

            if line.starts_with("Bone") && line.contains('{') {
                if let Some(start) = line.find('{') {
                    let name = &line[start + 1..];
                    current_bone_name = Some(name.to_string());
                    current_morph_index = None;
                    current_values.clear();
                }
            }
            else if line.starts_with("Morph") && line.contains('{') {
                if let Some(start) = line.find('{') {
                    let name = &line[start + 1..];
                    current_bone_name = None;
                    morphs.push(VpdMorph {
                        name: name.to_string(),
                        weight: 0.0,
                    });
                    current_morph_index = Some(morphs.len() - 1);
                }
            }
            else if let Some(ref _name) = current_bone_name {
                let clean = line.trim_end_matches(';').trim_end_matches('}');
                for part in clean.split(',') {
                    if let Ok(val) = part.trim().parse::<f32>() {
                        current_values.push(val);
                    }
                }

                // A bone block holds three translation components followed by a quaternion.
                if current_values.len() >= 7 {
                    if let Some(name) = current_bone_name.take() {
                        // Use the same handedness conversion as the VMD reader.
                        let translation =
                            Vec3::new(current_values[0], current_values[1], -current_values[2]);
                        let rotation = Quat::from_xyzw(
                            current_values[3],
                            current_values[4],
                            -current_values[5],
                            -current_values[6],
                        )
                        .normalize();

                        bones.push(VpdBone {
                            name,
                            translation,
                            rotation,
                        });
                    }
                    current_values.clear();
                }
            }
            else if let Some(morph_idx) = current_morph_index {
                let clean = line.trim_end_matches(';').trim_end_matches('}');
                if let Ok(weight) = clean.trim().parse::<f32>() {
                    if let Some(morph) = morphs.get_mut(morph_idx) {
                        morph.weight = weight;
                    }
                }
                current_morph_index = None;
            }
            else if line.contains('}') {
                current_bone_name = None;
                current_morph_index = None;
                current_values.clear();
            }
        }

        Ok(Self {
            model_name,
            bones,
            morphs,
        })
    }
}
