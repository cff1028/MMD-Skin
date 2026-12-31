mod loader;

pub use loader::load_texture;

#[derive(Clone)]
pub struct Texture {
    pub width: u32,
    pub height: u32,
    pub data: Vec<u8>,
    pub has_alpha: bool,
}

impl Texture {
    pub fn new(width: u32, height: u32, data: Vec<u8>, has_alpha: bool) -> Self {
        Self {
            width,
            height,
            data,
            has_alpha,
        }
    }

    pub fn byte_count(&self) -> usize {
        self.data.len()
    }

    pub fn has_transparency(&self) -> bool {
        self.has_alpha
    }
}
