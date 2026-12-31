//! A contiguous bone hierarchy modeled on nphysics multibodies.

use glam::{Mat4, Quat, Vec3};
use std::collections::{HashMap, HashSet};

use super::{BoneLink, IkSolver};

pub struct BoneSet {
    links: Vec<BoneLink>,

    name_to_index: HashMap<String, usize>,

    /// Traverse parents before children without changing external bone indices.
    sorted_indices: Vec<usize>,

    ik_solvers: Vec<IkSolver>,

    skinning_matrices: Vec<Mat4>,

    physics_bone_indices: HashSet<usize>,

    children_cache: Vec<Vec<usize>>,

    needs_hierarchy_update: bool,

    is_vrm: bool,
}

impl BoneSet {
    /// Copy the solved pose between identical bind layouts without applying IK, inherited transforms or
    /// physics again.
    pub(crate) fn copy_solved_pose_from(&mut self, source: &Self) {
        for (dst, src) in self.links.iter_mut().zip(&source.links) {
            dst.animation_translate = src.animation_translate;
            dst.animation_rotate = src.animation_rotate;
            dst.ik_rotate = src.ik_rotate;
            dst.append_translate = src.append_translate;
            dst.append_rotate = src.append_rotate;
            dst.local_to_parent = src.local_to_parent;
            dst.local_to_world = src.local_to_world;
            dst.parent_to_world = src.parent_to_world;
        }
        // These include the source's final transition blend, if one is active.
        self.skinning_matrices.clone_from(&source.skinning_matrices);
    }

    pub fn new() -> Self {
        Self {
            links: Vec::new(),
            name_to_index: HashMap::new(),
            sorted_indices: Vec::new(),
            ik_solvers: Vec::new(),
            skinning_matrices: Vec::new(),
            physics_bone_indices: HashSet::new(),
            children_cache: Vec::new(),
            needs_hierarchy_update: true,
            is_vrm: false,
        }
    }

    pub fn add_bone(&mut self, mut bone: BoneLink) {
        let index = self.links.len();
        bone.internal_id = index;
        self.name_to_index.insert(bone.name.clone(), index);
        self.links.push(bone);
        self.needs_hierarchy_update = true;
    }

    #[inline]
    pub fn add_link(&mut self, bone: BoneLink) {
        self.add_bone(bone);
    }

    /// Build the hierarchy, bind transforms and IK caches after all bones have been added.
    pub fn build_hierarchy(&mut self) {
        let bone_count = self.links.len();
        if bone_count == 0 {
            return;
        }

        self.sorted_indices = (0..bone_count).collect();
        self.sorted_indices.sort_by(|&a, &b| {
            self.links[a]
                .transform_level
                .cmp(&self.links[b].transform_level)
        });

        for i in 0..bone_count {
            let pos = self.links[i].initial_position;
            let parent_idx = self.links[i].parent_index;

            let body_shift = if parent_idx >= 0 && (parent_idx as usize) < bone_count {
                let parent_pos = self.links[parent_idx as usize].initial_position;
                pos - parent_pos
            } else {
                pos
            };
            self.links[i].body_shift = body_shift;

            let init_global = Mat4::from_translation(pos);
            self.links[i].local_to_world = init_global;

            self.links[i].inverse_init = init_global.inverse();

            self.links[i].local_to_parent = Mat4::from_translation(body_shift);
        }

        self.build_children_cache();

        self.ik_solvers.clear();
        for (i, bone) in self.links.iter().enumerate() {
            if let Some(ref ik_config) = bone.ik_config {
                self.ik_solvers.push(IkSolver::new(i, ik_config.clone()));
            }
        }

        self.skinning_matrices = vec![Mat4::IDENTITY; bone_count];

        for i in 0..bone_count {
            self.skinning_matrices[i] = self.links[i].get_skinning_matrix();
        }

        self.needs_hierarchy_update = false;
    }

    fn build_children_cache(&mut self) {
        let bone_count = self.links.len();
        self.children_cache = vec![Vec::new(); bone_count];

        for i in 0..bone_count {
            let parent_idx = self.links[i].parent_index;
            if parent_idx >= 0 && (parent_idx as usize) < bone_count {
                self.children_cache[parent_idx as usize].push(i);
                self.links[parent_idx as usize].is_leaf = false;
            }
        }
    }

    #[inline]
    pub fn num_links(&self) -> usize {
        self.links.len()
    }

    #[inline]
    pub fn bone_count(&self) -> usize {
        self.links.len()
    }

    #[inline]
    pub fn link(&self, id: usize) -> Option<&BoneLink> {
        self.links.get(id)
    }

    #[inline]
    pub fn link_mut(&mut self, id: usize) -> Option<&mut BoneLink> {
        self.links.get_mut(id)
    }

    #[inline]
    pub fn get_bone(&self, index: usize) -> Option<&BoneLink> {
        self.links.get(index)
    }

    #[inline]
    pub fn children_of(&self, index: usize) -> &[usize] {
        self.children_cache
            .get(index)
            .map(Vec::as_slice)
            .unwrap_or(&[])
    }

    #[inline]
    pub fn get_bone_mut(&mut self, index: usize) -> Option<&mut BoneLink> {
        self.links.get_mut(index)
    }

    #[inline]
    pub fn find_bone_by_name(&self, name: &str) -> Option<usize> {
        self.name_to_index.get(name).copied()
    }

    pub fn links_with_name<'a>(
        &'a self,
        name: &'a str,
    ) -> impl Iterator<Item = (usize, &'a BoneLink)> {
        self.links
            .iter()
            .enumerate()
            .filter(move |(_, l)| l.name == name)
    }

    #[inline]
    pub fn links(&self) -> impl Iterator<Item = &BoneLink> {
        self.links.iter()
    }

    #[inline]
    pub fn links_mut(&mut self) -> impl Iterator<Item = &mut BoneLink> {
        self.links.iter_mut()
    }

    #[inline]
    pub fn root(&self) -> Option<&BoneLink> {
        self.links.first()
    }

    #[inline]
    pub fn sorted_indices(&self) -> &[usize] {
        &self.sorted_indices
    }

    pub fn set_physics_bone_indices(&mut self, indices: &HashSet<usize>) {
        self.physics_bone_indices.clone_from(indices);
    }

    pub fn clear_physics_bone_indices(&mut self) {
        self.physics_bone_indices.clear();
    }

    #[inline]
    pub fn is_physics_bone(&self, index: usize) -> bool {
        self.physics_bone_indices.contains(&index)
    }

    pub fn begin_update(&mut self) {
        for bone in &mut self.links {
            bone.reset_animation();
        }
    }

    pub fn end_update(&mut self) {
        for i in 0..self.links.len() {
            self.skinning_matrices[i] = self.links[i].get_skinning_matrix();
        }
    }

    pub fn reset_all_transforms(&mut self) {
        for bone in &mut self.links {
            bone.reset_animation();
        }
    }

    pub fn reset_all_ik_enabled(&mut self) {
        for solver in &mut self.ik_solvers {
            solver.enabled = true;
        }
    }

    pub fn update_transforms(&mut self, after_physics: bool) {
        for &idx in &self.sorted_indices.clone() {
            if self.links[idx].deform_after_physics() != after_physics {
                continue;
            }
            if self.physics_bone_indices.contains(&idx) {
                continue;
            }
            self.links[idx].compute_local_transform();
        }

        for &idx in &self.sorted_indices.clone() {
            if self.links[idx].deform_after_physics() != after_physics {
                continue;
            }
            if self.links[idx].is_root() {
                self.update_global_transform_recursive(idx);
            }
        }

        for &idx in &self.sorted_indices.clone() {
            if self.links[idx].deform_after_physics() != after_physics {
                continue;
            }

            let needs_append =
                self.links[idx].is_append_rotate() || self.links[idx].is_append_translate();
            let is_ik = self.links[idx].is_ik();

            if needs_append {
                self.apply_append_transform(idx);
                self.update_global_transform_recursive(idx);
            }

            if is_ik {
                self.solve_ik(idx);
            }
        }

        for &idx in &self.sorted_indices.clone() {
            if self.links[idx].deform_after_physics() != after_physics {
                continue;
            }
            if self.links[idx].is_root() {
                self.update_global_transform_recursive(idx);
            }
        }
    }

    fn update_global_transform_recursive(&mut self, index: usize) {
        // Keep physics-owned world transforms but propagate them to animated descendants.
        if self.physics_bone_indices.contains(&index) {
            let children = self.children_cache[index].clone();
            for child_idx in children {
                self.update_global_transform_recursive(child_idx);
            }
            return;
        }

        let parent_idx = self.links[index].parent_index;
        if parent_idx >= 0 && (parent_idx as usize) < self.links.len() {
            let parent_global = self.links[parent_idx as usize].local_to_world;
            self.links[index].parent_to_world = parent_global;
            self.links[index].local_to_world = parent_global * self.links[index].local_to_parent;
        } else {
            self.links[index].parent_to_world = Mat4::IDENTITY;
            self.links[index].local_to_world = self.links[index].local_to_parent;
        }

        let children = self.children_cache[index].clone();
        for child_idx in children {
            self.update_global_transform_recursive(child_idx);
        }
    }

    fn apply_append_transform(&mut self, index: usize) {
        let append_config = match &self.links[index].append_config {
            Some(config) => config.clone(),
            None => return,
        };

        let parent_idx = append_config.parent as usize;
        if parent_idx >= self.links.len() {
            return;
        }

        let rate = append_config.rate;
        let is_append_local = self.links[index].is_append_local();

        if self.links[index].is_append_rotate() {
            let parent_has_append = self.links[parent_idx].append_config.is_some();

            let append_rotate = if is_append_local {
                self.links[parent_idx].animation_rotate
            } else if parent_has_append {
                self.links[parent_idx].append_rotate
            } else {
                self.links[parent_idx].animation_rotate
            };

            let append_rotate = if self.links[parent_idx].enable_ik() {
                self.links[parent_idx].ik_rotate * append_rotate
            } else {
                append_rotate
            };

            self.links[index].append_rotate = Quat::IDENTITY.slerp(append_rotate, rate);
        }

        if self.links[index].is_append_translate() {
            let parent_has_append = self.links[parent_idx].append_config.is_some();

            let append_translate = if is_append_local {
                self.links[parent_idx].animation_translate
            } else if parent_has_append {
                self.links[parent_idx].append_translate
            } else {
                self.links[parent_idx].animation_translate
            };

            self.links[index].append_translate = append_translate * rate;
        }

        self.links[index].compute_local_transform();
    }

    fn solve_ik(&mut self, bone_index: usize) {
        let solver_idx = self
            .ik_solvers
            .iter()
            .position(|s| s.bone_index == bone_index);
        if let Some(idx) = solver_idx {
            let solver = self.ik_solvers[idx].clone();
            solver.solve(&mut self.links, &self.children_cache);
            self.update_global_transform_recursive(bone_index);
        }
    }

    pub fn set_bone_translation(&mut self, index: usize, translation: Vec3) {
        if let Some(bone) = self.links.get_mut(index) {
            bone.animation_translate = translation;
        }
    }

    pub fn set_bone_rotation(&mut self, index: usize, rotation: Quat) {
        if let Some(bone) = self.links.get_mut(index) {
            bone.animation_rotate = rotation;
        }
    }

    /// Apply tracking rotations in model space without VMD conversion.
    pub fn add_bone_rotation(&mut self, index: usize, rotation: Quat) {
        if let Some(bone) = self.links.get_mut(index) {
            bone.animation_rotate = bone.animation_rotate * rotation;
        }
    }

    pub fn set_ik_enabled_by_name(&mut self, ik_name: &str, enabled: bool) {
        let solver_idx = self.ik_solvers.iter().position(|solver| {
            self.links
                .get(solver.bone_index)
                .map(|bone| bone.name == ik_name)
                .unwrap_or(false)
        });

        if let Some(idx) = solver_idx {
            self.ik_solvers[idx].enabled = enabled;
        }
    }

    pub fn set_ik_enabled(&mut self, solver_index: usize, enabled: bool) {
        if let Some(solver) = self.ik_solvers.get_mut(solver_index) {
            solver.enabled = enabled;
        }
    }

    #[inline]
    pub fn get_global_transform(&self, index: usize) -> Mat4 {
        self.links
            .get(index)
            .map(|b| b.local_to_world)
            .unwrap_or(Mat4::IDENTITY)
    }

    pub fn set_global_transform(&mut self, index: usize, transform: Mat4) {
        if index >= self.links.len() {
            return;
        }

        self.links[index].local_to_world = transform;

        let parent_idx = self.links[index].parent_index;
        let local_transform = if parent_idx >= 0 && (parent_idx as usize) < self.links.len() {
            let parent_global = self.links[parent_idx as usize].local_to_world;
            parent_global.inverse() * transform
        } else {
            transform
        };
        self.links[index].local_to_parent = local_transform;

        let (_, rotation, translation) = local_transform.to_scale_rotation_translation();
        let p = self.links[index].parent_rest_rotation;
        self.links[index].animation_rotate =
            p * rotation * self.links[index].rest_rotation.inverse() * p.inverse();
        self.links[index].animation_translate = translation - self.links[index].body_shift;

        self.update_children_global_transform(index);
    }

    /// Defer propagation until all physics-driven bones have been updated.
    pub fn set_global_transform_physics(&mut self, index: usize, transform: Mat4) {
        if index >= self.links.len() {
            return;
        }

        self.links[index].local_to_world = transform;

        let parent_idx = self.links[index].parent_index;
        let local_transform = if parent_idx >= 0 && (parent_idx as usize) < self.links.len() {
            let parent_global = self.links[parent_idx as usize].local_to_world;
            parent_global.inverse() * transform
        } else {
            transform
        };
        self.links[index].local_to_parent = local_transform;

        let (_, rotation, translation) = local_transform.to_scale_rotation_translation();
        let p = self.links[index].parent_rest_rotation;
        self.links[index].animation_rotate =
            p * rotation * self.links[index].rest_rotation.inverse() * p.inverse();
        self.links[index].animation_translate = translation - self.links[index].body_shift;
    }

    pub fn update_single_bone_global(&mut self, index: usize) {
        if index >= self.links.len() {
            return;
        }
        self.links[index].compute_local_transform();
        let parent_idx = self.links[index].parent_index;
        if parent_idx >= 0 && (parent_idx as usize) < self.links.len() {
            self.links[index].local_to_world =
                self.links[parent_idx as usize].local_to_world * self.links[index].local_to_parent;
        } else {
            self.links[index].local_to_world = self.links[index].local_to_parent;
        }
        self.update_children_global_transform(index);
    }

    fn update_children_global_transform(&mut self, parent_index: usize) {
        let parent_global = self.links[parent_index].local_to_world;
        let children = self.children_cache[parent_index].clone();

        for child_idx in children {
            self.links[child_idx].local_to_world =
                parent_global * self.links[child_idx].local_to_parent;
            self.update_children_global_transform(child_idx);
        }
    }

    pub fn collect_descendants(&self, root_index: usize) -> HashSet<usize> {
        let mut result = HashSet::new();
        self.collect_descendants_recursive(root_index, &mut result);
        result
    }

    fn collect_descendants_recursive(&self, index: usize, result: &mut HashSet<usize>) {
        result.insert(index);
        if index < self.children_cache.len() {
            for &child in &self.children_cache[index] {
                self.collect_descendants_recursive(child, result);
            }
        }
    }

    pub fn update_non_physics_children(&mut self, physics_bone_indices: &HashSet<usize>) {
        for &idx in &self.sorted_indices {
            if physics_bone_indices.contains(&idx) {
                continue;
            }

            let parent_idx = self.links[idx].parent_index;
            if parent_idx >= 0 {
                let parent_global = self.links[parent_idx as usize].local_to_world;
                self.links[idx].local_to_world = parent_global * self.links[idx].local_to_parent;
            }
        }
    }

    pub fn set_bone_physics_transform(&mut self, index: usize, position: Vec3, rotation: Quat) {
        if index >= self.links.len() {
            return;
        }
        let transform = Mat4::from_rotation_translation(rotation, position);
        self.set_global_transform(index, transform);
    }

    #[inline]
    pub fn get_skinning_matrices(&self) -> &[Mat4] {
        &self.skinning_matrices
    }

    #[inline]
    pub fn set_skinning_matrix(&mut self, index: usize, matrix: Mat4) {
        if index < self.skinning_matrices.len() {
            self.skinning_matrices[index] = matrix;
        }
    }

    /// Preserve the full glTF inverse bind matrix when replacing a translation-only PMX bind.
    #[inline]
    pub fn set_inverse_init(&mut self, index: usize, matrix: Mat4) {
        if let Some(bone) = self.links.get_mut(index) {
            bone.inverse_init = matrix;
        }
    }

    #[inline]
    pub fn set_vrm(&mut self, is_vrm: bool) {
        self.is_vrm = is_vrm;
    }

    #[inline]
    pub fn is_vrm(&self) -> bool {
        self.is_vrm
    }

    /// VRM import already normalizes the skeleton to PMX space. Applying another rotation here would
    /// mirror the motion.
    #[inline]
    pub fn convert_vmd_rotation(&self, q: Quat) -> Quat {
        q
    }

    #[inline]
    pub fn convert_vmd_translation(&self, v: Vec3) -> Vec3 {
        v
    }

    pub fn update_skinning_matrices(&mut self) {
        for i in 0..self.links.len() {
            self.skinning_matrices[i] = self.links[i].get_skinning_matrix();
        }
    }

    pub fn memory_usage(&self) -> u64 {
        use std::mem::size_of;
        let mut total: u64 = 0;
        total += (self.links.capacity() * size_of::<BoneLink>()) as u64;
        total +=
            (self.name_to_index.capacity() * (size_of::<String>() + size_of::<usize>())) as u64;
        total += (self.sorted_indices.capacity() * size_of::<usize>()) as u64;
        total += (self.ik_solvers.capacity() * size_of::<IkSolver>()) as u64;
        total += (self.skinning_matrices.capacity() * size_of::<Mat4>()) as u64;
        total += (self.physics_bone_indices.capacity() * size_of::<usize>()) as u64;
        for children in &self.children_cache {
            total += (children.capacity() * size_of::<usize>()) as u64;
        }
        total += (self.children_cache.capacity() * size_of::<Vec<usize>>()) as u64;
        total
    }
}

impl Default for BoneSet {
    fn default() -> Self {
        Self::new()
    }
}

