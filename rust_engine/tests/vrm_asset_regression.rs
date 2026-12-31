//! Optional real-asset regression. MMD_TEST_VRM must point at a disposable copy:
//! loading a VRM caches decoded textures alongside it.
use mmd_engine::model::{load_vrm, FirstPersonType};
use glam::Vec3;

#[test]
#[ignore = "requires MMD_TEST_VRM pointing at a copied humanoid VRM"]
fn real_vrm_palms_follow_controller_grip_in_all_rotation_axes() {
    use glam::Quat;
    let mut model = load_vrm(&std::env::var("MMD_TEST_VRM").unwrap()).unwrap();
    let mut hands = Vec::new();
    for side in ["左", "右"] {
        let point = |suffix: &str| {
            let i = model.bone_manager.find_bone_by_name(&format!("{side}{suffix}")).unwrap();
            (i, model.bone_manager.get_bone(i).unwrap().initial_position)
        };
        let (wrist, origin) = point("手首");
        let center = ["人指１", "中指１", "薬指１", "小指１"].map(|n| point(n).1).into_iter().sum::<Vec3>() / 4.0;
        let forward = (center - origin).normalize();
        let across = point("親指０").1 - point("小指１").1;
        let thumb = (across - forward * across.dot(forward)).normalize();
        hands.push((wrist, forward, thumb));
    }
    let eye_y = model.vr_calibration_dimensions()[0] / 12.5;
    model.set_vr_ik_strength(1.0);
    for rotation in [Quat::IDENTITY, Quat::from_rotation_x(0.7), Quat::from_rotation_y(-0.8), Quat::from_rotation_z(0.6), Quat::from_euler(glam::EulerRot::XYZ, -0.4, 0.6, -0.9)] {
        let mut packet = [0.0,eye_y,0.0,0.0,0.0,0.0,1.0, 0.25,eye_y-0.45,-0.35,0.0,0.0,0.0,1.0, -0.25,eye_y-0.45,-0.35,0.0,0.0,0.0,1.0];
        packet[10..14].copy_from_slice(&rotation.to_array());
        packet[17..21].copy_from_slice(&rotation.to_array());
        model.apply_java_vr_tracking_input_packet(&packet);
        model.tick_animation_no_skinning(1.0/90.0);
        for &(wrist, forward, thumb) in &hands {
            let matrix = model.bone_manager.get_global_transform(wrist);
            let actual_forward = matrix.transform_vector3(forward).normalize();
            let actual_thumb = matrix.transform_vector3(thumb).normalize();
            assert!(actual_forward.dot(rotation * Vec3::NEG_Z) > 0.999, "wrist {wrist}: fingers {actual_forward:?}, expected {:?}", rotation * Vec3::NEG_Z);
            assert!(actual_thumb.dot(rotation * Vec3::Y) > 0.999, "wrist {wrist}: thumb {actual_thumb:?}, expected {:?}", rotation * Vec3::Y);
        }
    }
    println!("PASS actual VRM: both palms retain controller-relative orientation under pitch, yaw, roll and combined rotation");
}

#[test]
#[ignore = "requires MMD_TEST_VRM pointing at a copied humanoid VRM"]
fn real_vrm_tracks_preserves_body_and_reuses_generated_textures() {
    let path = std::env::var("MMD_TEST_VRM").expect("MMD_TEST_VRM fixture path");
    let mut model = load_vrm(&path).unwrap();
    let names = ["頭", "左腕", "右腕", "左手首", "右手首", "左人指１", "左親指０", "左親指１", "左親指２", "左足首"];
    let bones: Vec<usize> = names.iter().map(|name| model.bone_manager.find_bone_by_name(name).expect(name)).collect();
    let initial: Vec<_> = bones.iter().map(|&b| model.bone_manager.get_global_transform(b)).collect();
    let textures: Vec<_> = model.texture_paths.iter().map(|p| (p.clone(),std::fs::metadata(p).unwrap().modified().unwrap())).collect();
    let second = load_vrm(&path).unwrap();
    assert_eq!(model.texture_paths, second.texture_paths);
    for (path,time) in textures { assert_eq!(time, std::fs::metadata(path).unwrap().modified().unwrap()); }
    drop(second);

    let dimensions = model.vr_calibration_dimensions();
    let eye_y = dimensions[0] / 12.5;
    let packet = [0.1,eye_y-0.25,-0.1,0.0,0.0,0.0,1.0,
        0.25,eye_y-0.5,-0.4,0.0,0.0,0.0,1.0, -0.25,eye_y-0.4,-0.35,0.0,0.0,0.0,1.0];
    model.apply_java_vr_tracking_input_packet(&packet);
    model.set_vr_ik_strength(1.0);
    model.tick_animation(1.0/90.0);
    assert!(model.is_vr_enabled(), "VRM runtime cleared JNI tracking");
    for &i in &[0,1,2,3,4] {
        let now = model.bone_manager.get_global_transform(bones[i]);
        assert!(now.is_finite());
        assert!(!now.abs_diff_eq(initial[i], 1e-4), "{} stayed in bind pose", names[i]);
    }
    assert!(model.get_eye_bone_animated_position().distance(Vec3::new(packet[0],packet[1],packet[2])*12.5)<0.05);
    assert!(model.update_positions.iter().all(|v| v.is_finite()));
    let before_fingers: Vec<_> = bones.iter().map(|&b| model.bone_manager.get_global_transform(b)).collect();
    let mut angles = [0.0;40]; angles[..15].fill(0.7);
    model.set_vr_finger_tracking(&angles, 1);
    model.tick_animation_no_skinning(1.0/90.0);
    for &i in &[5,6,7,8] {
        assert!(!model.bone_manager.get_global_transform(bones[i]).abs_diff_eq(before_fingers[i],1e-4), "{} did not curl", names[i]);
    }
    let leg = model.bone_manager.get_global_transform(bones[9]);
    let mut leg_moved = false;
    for i in 0..45 {
        model.set_vr_locomotion(i,2.0,10.0,0.2,true,false);
        model.tick_animation_no_skinning(1.0/90.0);
        leg_moved |= !model.bone_manager.get_global_transform(bones[9]).abs_diff_eq(leg,0.01);
    }
    assert!(leg_moved, "VR locomotion did not move legs");
    let total: u32 = model.submeshes.iter().map(|s|s.index_count).sum();
    let hidden: u32 = model.submeshes.iter().filter(|s|s.first_person_type==Some(FirstPersonType::ThirdPersonOnly)).map(|s|s.index_count).sum();
    assert!(hidden>0 && hidden<total);
    for first_person in [true,false,true,false] {
        model.set_first_person_mode(first_person);
        let mut buffer = vec![0;model.submeshes.len()*20];
        model.batch_get_sub_mesh_data(&mut buffer);
        let drawn: u32 = model.submeshes.iter().enumerate().filter(|(i,_)|buffer[i*20+16]!=0).map(|(_,s)|s.index_count).sum();
        assert_eq!(drawn,if first_person {total-hidden} else {total});
    }
    println!("PASS actual VRM: {} vertices, {} triangles, {} head triangles hidden, {} materials unchanged, {} draw groups; tracked eyes/arms/fingers/thumbs/legs finite; texture cache stable",
        model.vertex_count(),total/3,hidden/3,model.material_count(),model.submeshes.len());
}
