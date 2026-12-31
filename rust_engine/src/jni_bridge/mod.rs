mod animation_handle;
mod model_handle;
mod native_func;
mod vr_keyboard;

pub use animation_handle::AnimationHandle;
pub use model_handle::ModelHandle;
pub use native_func::*;

use once_cell::sync::Lazy;
use std::collections::HashMap;
use std::sync::{Arc, Mutex, RwLock};

use crate::animation::fbx_loader::FbxCache;
use crate::animation::VmdAnimation;
use crate::model::MmdModel;
use crate::texture::Texture;

pub static FBX_CACHE: Lazy<RwLock<HashMap<String, Arc<FbxCache>>>> =
    Lazy::new(|| RwLock::new(HashMap::new()));

pub static MODELS: Lazy<RwLock<HashMap<i64, Arc<Mutex<MmdModel>>>>> =
    Lazy::new(|| RwLock::new(HashMap::new()));

pub static ANIMATIONS: Lazy<RwLock<HashMap<i64, Arc<VmdAnimation>>>> =
    Lazy::new(|| RwLock::new(HashMap::new()));

static TEXTURES: Lazy<RwLock<TextureHandles>> = Lazy::new(Default::default);

#[derive(Default)]
struct TextureHandles {
    paths: HashMap<String, i64>,
    entries: HashMap<i64, TextureEntry>,
}

struct TextureEntry {
    path: String,
    texture: Texture,
    readers: usize,
}

impl TextureHandles {
    fn retain(&mut self, path: &str) -> Option<i64> {
        let id = *self.paths.get(path)?;
        self.entries.get_mut(&id)?.readers += 1;
        Some(id)
    }

    fn insert(&mut self, path: String, texture: Texture) -> i64 {
        let id = next_handle_id();
        self.paths.insert(path.clone(), id);
        self.entries.insert(id, TextureEntry { path, texture, readers: 1 });
        id
    }

    fn get(&self, id: &i64) -> Option<&Texture> {
        self.entries.get(id).map(|entry| &entry.texture)
    }

    fn release(&mut self, id: i64) -> Option<Texture> {
        let entry = self.entries.get_mut(&id)?;
        entry.readers -= 1;
        if entry.readers > 0 { return None; }
        let entry = self.entries.remove(&id)?;
        self.paths.remove(&entry.path);
        Some(entry.texture)
    }
}

fn next_handle_id() -> i64 {
    use std::sync::atomic::{AtomicI64, Ordering};
    static COUNTER: AtomicI64 = AtomicI64::new(1);
    COUNTER.fetch_add(1, Ordering::SeqCst)
}

pub fn register_model(model: MmdModel) -> i64 {
    let id = next_handle_id();
    let mut models = MODELS.write().unwrap();
    models.insert(id, Arc::new(Mutex::new(model)));
    id
}

pub fn register_animation(animation: VmdAnimation) -> i64 {
    let id = next_handle_id();
    let mut animations = ANIMATIONS.write().unwrap();
    animations.insert(id, Arc::new(animation));
    id
}

#[cfg(test)]
mod texture_handle_tests {
    use super::*;

    #[test]
    fn overlapping_preview_and_world_reads_keep_pixels_until_both_release() {
        let mut registry = TextureHandles::default();
        let id = registry.insert("shared".into(), Texture::new(1, 1, vec![7; 4], true));
        let pointer = registry.get(&id).unwrap().data.as_ptr();
        assert_eq!(registry.retain("shared"), Some(id));
        assert!(registry.release(id).is_none());
        assert_eq!(registry.get(&id).unwrap().data.as_ptr(), pointer);
        assert!(registry.release(id).is_some());
        assert!(registry.get(&id).is_none());
        assert!(registry.retain("shared").is_none());
    }
}
