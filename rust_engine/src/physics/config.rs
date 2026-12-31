use once_cell::sync::Lazy;
use std::sync::RwLock;

#[derive(Debug, Clone)]
pub struct PhysicsConfig {
    pub enabled: bool,
    /// Gravity acts along Y. Negative values pull the model down.
    pub gravity_y: f32,
    /// Bullet advances in fixed steps of `1 / physics_fps` seconds.
    pub physics_fps: f32,
    pub max_substep_count: i32,
    /// Zero disables inertial forces and one applies the full movement response.
    pub inertia_strength: f32,
    pub max_linear_velocity: f32,
    pub max_angular_velocity: f32,
    pub joints_enabled: bool,
    /// Filter kinematic contacts to suppress jitter when dynamic hair intersects the body.
    pub kinematic_filter: bool,
    pub debug_log: bool,
}

impl Default for PhysicsConfig {
    fn default() -> Self {
        Self {
            enabled: true,
            gravity_y: -98.0,
            physics_fps: 60.0,
            max_substep_count: 5,
            inertia_strength: 0.5,
            max_linear_velocity: 20.0,
            max_angular_velocity: 20.0,
            joints_enabled: true,
            kinematic_filter: true,
            debug_log: false,
        }
    }
}

static PHYSICS_CONFIG: Lazy<RwLock<PhysicsConfig>> =
    Lazy::new(|| RwLock::new(PhysicsConfig::default()));

pub fn get_config() -> PhysicsConfig {
    PHYSICS_CONFIG
        .read()
        .unwrap_or_else(|e| e.into_inner())
        .clone()
}

pub fn set_config(config: PhysicsConfig) {
    *PHYSICS_CONFIG.write().unwrap_or_else(|e| e.into_inner()) = config;
}

pub fn reset_config() {
    *PHYSICS_CONFIG.write().unwrap_or_else(|e| e.into_inner()) = PhysicsConfig::default();
}
