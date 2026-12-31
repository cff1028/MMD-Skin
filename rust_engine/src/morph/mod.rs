mod manager;
mod morph;

pub use manager::{MaterialMorphResult, MorphManager};
pub use morph::Morph;

use glam::{Vec3, Vec4};

#[derive(Clone, Debug, PartialEq, Eq)]
pub enum MorphType {
    Group,
    Vertex,
    Bone,
    Uv,
    AdditionalUv1,
    AdditionalUv2,
    AdditionalUv3,
    AdditionalUv4,
    Material,
    Flip,
    Impulse,
}

#[derive(Clone, Debug)]
pub struct VertexMorphOffset {
    pub vertex_index: u32,
    pub offset: Vec3,
}

#[derive(Clone, Debug)]
pub struct BoneMorphOffset {
    pub bone_index: u32,
    pub translation: Vec3,
    pub rotation: Vec4,
}

#[derive(Clone, Debug)]
pub struct MaterialMorphOffset {
    pub material_index: i32,
    /// Operation 0 multiplies the property and operation 1 adds to it.
    pub operation: u8,
    pub diffuse: Vec4,
    pub specular: Vec3,
    pub specular_strength: f32,
    pub ambient: Vec3,
    pub edge_color: Vec4,
    pub edge_size: f32,
    pub texture_tint: Vec4,
    pub environment_tint: Vec4,
    pub toon_tint: Vec4,
}

#[derive(Clone, Debug)]
pub struct UvMorphOffset {
    pub vertex_index: u32,
    /// X and Y offset the primary UV coordinates. Z and W are reserved.
    pub offset: Vec4,
}

#[derive(Clone, Debug)]
pub struct GroupMorphOffset {
    pub morph_index: u32,
    pub influence: f32,
}
