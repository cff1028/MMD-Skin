//! Real-asset inventory snapshot regression. Fixtures must be disposable copies:
//! the VRM loader caches decoded textures next to the asset.
use glam::{Quat, Vec3};
use mmd_engine::model::{load_vrm, MmdModel};

fn morph_layout(model: &MmdModel) -> Vec<String> {
    (0..model.morph_manager.morph_count())
        .map(|index| model.morph_manager.get_morph(index).unwrap().name.clone())
        .collect()
}

fn check_inventory_snapshot(path: &str) {
    let mut world = load_vrm(path).unwrap();
    world.set_auto_blink_enabled(false);
    world.set_first_person_mode(true);
    world.set_vr_ik_strength(1.0);
    let eye_height = world.vr_calibration_dimensions()[0] / 12.5;
    let mut previous_pose = Vec::new();
    // Reloads reproduce independently randomized expression maps, as in the
    // world's asynchronous load and the inventory's separate native instance.
    for reload in 0..3 {
        let mut preview = load_vrm(path).unwrap();
        preview.set_auto_blink_enabled(false);
        preview.set_first_person_mode(false);
        for frame in 0..6 {
            let t = (reload * 6 + frame) as f32 / 17.0;
            let mut packet = [
                0.12 * t,
                eye_height - 0.25 * t,
                -0.08 * t,
                0.0,
                0.0,
                0.0,
                1.0,
                0.25,
                eye_height - 0.4 - 0.1 * t,
                -0.35,
                0.0,
                0.0,
                0.0,
                1.0,
                -0.25,
                eye_height - 0.45 + 0.2 * t,
                -0.35 - 0.1 * t,
                0.0,
                0.0,
                0.0,
                1.0,
            ];
            packet[10..14].copy_from_slice(&Quat::from_rotation_y(0.7 * t).to_array());
            packet[17..21].copy_from_slice(&Quat::from_rotation_x(-0.8 * t).to_array());
            world.apply_java_vr_tracking_input_packet(&packet);
            world.set_vr_finger_tracking(&[0.6 * t; 40], 3);
            world.set_vr_locomotion(reload * 6 + frame, 1.0, 1.2, 0.2, true, t > 0.5);
            // Some VRM0 exports omit named expressions; their raw blend shapes
            // must still copy by the same stable indices.
            assert!(world.morph_manager.morph_count() > 0);
            let expression = world.morph_manager.find_morph_by_name("あ").unwrap_or(0);
            world.morph_manager.set_morph_weight(expression, t);
            // Alternate CPU/GPU source paths. Copying must not advance or skin
            // the source, and the preview must receive fresh CPU vertex output.
            if frame % 2 == 0 {
                world.tick_animation_no_skinning(1.0 / 90.0);
            } else {
                world.tick_animation(1.0 / 90.0);
            }
            let source_positions = world.update_positions.clone();
            let source_matrices = world.bone_manager.get_skinning_matrices().to_vec();
            assert!(
                preview.copy_pose_from(&world),
                "same VRM rejected for inventory snapshot; source morphs {:?}; preview morphs {:?}",
                morph_layout(&world),
                morph_layout(&preview)
            );
            assert_eq!(
                world.update_positions, source_positions,
                "copy mutated world geometry"
            );
            assert_eq!(world.bone_manager.get_skinning_matrices(), source_matrices);
            assert_eq!(
                preview.bone_manager.get_skinning_matrices(),
                source_matrices
            );
            assert!(world.is_vr_enabled() && world.is_first_person_enabled());
            assert!(!preview.is_vr_enabled() && !preview.is_first_person_enabled());
            assert!(
                (0..preview.submesh_count())
                    .all(|index| preview.is_submesh_visible_in_view(index, false)),
                "inventory lost the head due to the world's first-person visibility mask"
            );
            assert!(preview.update_positions.iter().all(|p| p.is_finite()));
            assert_ne!(
                preview.update_positions, previous_pose,
                "inventory pose stopped updating"
            );
            previous_pose = preview.update_positions.clone();
            for index in 0..world.morph_manager.morph_count() {
                assert_eq!(
                    preview.morph_manager.get_morph_weight(index),
                    world.morph_manager.get_morph_weight(index)
                );
            }
            // Complete skinning only for the GPU path to obtain the independent
            // expected CPU output. Already-skinned sources must not be skinned twice.
            if frame % 2 == 0 {
                world.update();
            }
            for (actual, expected) in preview.update_positions.iter().zip(&world.update_positions) {
                assert!(
                    actual.distance(*expected) < 1.0e-4,
                    "snapshot geometry differs: {actual:?} != {expected:?}"
                );
            }
            assert!(
                world
                    .get_eye_bone_animated_position()
                    .distance(Vec3::new(packet[0], packet[1], packet[2]) * 12.5)
                    < 0.1
            );
        }
    }
    println!("PASS VRM inventory: {} vertices, three independent preview loads, CPU/GPU sources, tracked head/hands/fingers/gait and expressions; world flags preserved", world.vertex_count());
}

#[test]
#[ignore = "requires MMD_TEST_VRM pointing to a disposable VRM0 fixture"]
fn vrm0_inventory_follows_live_vr_pose_after_independent_loads() {
    check_inventory_snapshot(&std::env::var("MMD_TEST_VRM").unwrap());
}

#[test]
#[ignore = "requires MMD_TEST_VRM_SAMPLE pointing to a disposable VRM1 twist fixture"]
fn vrm1_inventory_follows_live_vr_pose_after_independent_loads() {
    check_inventory_snapshot(&std::env::var("MMD_TEST_VRM_SAMPLE").unwrap());
}
