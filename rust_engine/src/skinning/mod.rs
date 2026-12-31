mod skinning;

pub use skinning::{compute_skinning, SkinningContext};

use crate::model::VertexWeight;
use glam::{Mat4, Vec3};

pub struct SkinningInput<'a> {
    pub positions: &'a [Vec3],
    pub normals: &'a [Vec3],
    pub weights: &'a [VertexWeight],
    /// Each matrix already includes the inverse bind transform.
    pub bone_matrices: &'a [Mat4],
}

pub struct SkinningOutput {
    pub positions: Vec<Vec3>,
    pub normals: Vec<Vec3>,
}
