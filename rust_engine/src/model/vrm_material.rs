//! The versioned JNI material format uses linear colors and the original glTF UV coordinates.
use super::vrm_extensions::VrmExtensions;
use super::{MmdMaterial, MmdModel};
use glam::{Vec3, Vec4};
use serde_json::{json, Value};

#[derive(Clone, Debug)]
pub struct VrmMaterial {
    pub properties: Value,
    bindings: Vec<MaterialBinding>,
}
#[derive(Clone, Debug)]
struct MaterialBinding {
    expression: String,
    binary: bool,
    property: String,
    target: Vec<f64>,
}
fn number(value: Option<&Value>, default: f64) -> f64 {
    value
        .and_then(Value::as_f64)
        .filter(|x| x.is_finite())
        .unwrap_or(default)
}
fn vector(value: Option<&Value>, defaults: &[f64]) -> Value {
    Value::Array(
        defaults
            .iter()
            .enumerate()
            .map(|(i, fallback)| json!(number(value.and_then(|v| v.get(i)), *fallback)))
            .collect(),
    )
}
fn scalar(object: &Value, name: &str, default: f64) -> f64 {
    number(object.get(name), default)
}
fn linear_channel(srgb: f64) -> f64 {
    if srgb <= 0.04045 {
        srgb / 12.92
    } else {
        ((srgb + 0.055) / 1.055).powf(2.4)
    }
}
fn legacy_color(value: Option<&Value>, defaults: &[f64]) -> Value {
    let mut result = vector(value, defaults);
    for i in 0..3.min(defaults.len()) {
        result[i] = json!(linear_channel(number(result.get(i), 0.0)));
    }
    result
}
fn defaults() -> Value {
    json!({
        "version": 1, "kind": "pbr", "baseColor": [1,1,1,1],
        "emissive": [0,0,0], "emissiveStrength": 1,
        "alphaMode": "OPAQUE", "alphaCutoff": 0.5,
        "doubleSided": false, "cullMode": 2, "transparentWithZWrite": false,
        "renderQueue": 2000, "shadeColor": [0,0,0], "shadingShift": 0,
        "shadeShiftTextureScale": 1, "toony": 0.9, "giEqualization": 0.9,
        "rimColor": [0,0,0], "rimLightingMix": 1, "rimFresnelPower": 5,
        "rimLift": 0, "matcapFactor": [1,1,1], "outlineMode": 0,
        "outlineWidth": 0, "outlineColor": [0,0,0], "outlineLightingMix": 1,
        "uvScroll": [0,0], "uvRotation": 0, "normalScale": 1,
        "metallic": 1, "roughness": 1, "occlusionStrength": 1,
        "uvAnimationMaskChannel": 2, "outlineWidthTextureChannel": 1,
        "shadingShiftMode": 0, "shadingGradeRate": 1,
        "hasExpressions": false, "textures": {}
    })
}
fn texture(root: &Value, info: &Value) -> Option<Value> {
    let index = info.get("index")?.as_u64()? as usize;
    let tex = root.get("textures")?.get(index)?;
    let image = tex.get("source")?.as_u64()? as usize;
    root.get("images")?.get(image)?;
    let sampler = tex
        .get("sampler")
        .and_then(Value::as_u64)
        .and_then(|i| root.get("samplers")?.get(i as usize))
        .unwrap_or(&Value::Null);
    let transform = info
        .pointer("/extensions/KHR_texture_transform")
        .unwrap_or(&Value::Null);
    let tex_coord = transform
        .get("texCoord")
        .or_else(|| info.get("texCoord"))
        .and_then(Value::as_u64)
        .unwrap_or(0);
    Some(json!({
        "image": image, "path": "", "texCoord": tex_coord,
        "offset": vector(transform.get("offset"), &[0.0,0.0]),
        "scale": vector(transform.get("scale"), &[1.0,1.0]),
        "rotation": scalar(transform,"rotation",0.0),
        "wrapS": sampler.get("wrapS").and_then(Value::as_u64).unwrap_or(10497),
        "wrapT": sampler.get("wrapT").and_then(Value::as_u64).unwrap_or(10497),
        "minFilter": sampler.get("minFilter").and_then(Value::as_u64).unwrap_or(9987),
        "magFilter": sampler.get("magFilter").and_then(Value::as_u64).unwrap_or(9729)
    }))
}
fn add_texture(properties: &mut Value, root: &Value, slot: &str, info: Option<&Value>) {
    if let Some(value) = info.and_then(|info| texture(root, info)) {
        properties["textures"][slot] = value;
    }
}
fn normalize(root: &Value, material: &Value, legacy: Option<&Value>) -> Value {
    let mut p = defaults();
    let pbr = material.get("pbrMetallicRoughness").unwrap_or(&Value::Null);
    p["baseColor"] = vector(pbr.get("baseColorFactor"), &[1.0, 1.0, 1.0, 1.0]);
    p["emissive"] = vector(material.get("emissiveFactor"), &[0.0, 0.0, 0.0]);
    p["emissiveStrength"] = json!(number(
        material.pointer("/extensions/KHR_materials_emissive_strength/emissiveStrength"),
        1.0
    )
    .max(0.0));
    p["metallic"] = json!(scalar(pbr, "metallicFactor", 1.0));
    p["roughness"] = json!(scalar(pbr, "roughnessFactor", 1.0));
    p["normalScale"] = json!(number(material.pointer("/normalTexture/scale"), 1.0));
    p["occlusionStrength"] = json!(number(material.pointer("/occlusionTexture/strength"), 1.0));
    p["alphaMode"] = json!(material
        .get("alphaMode")
        .and_then(Value::as_str)
        .unwrap_or("OPAQUE"));
    p["alphaCutoff"] = json!(scalar(material, "alphaCutoff", 0.5));
    let double_sided = material
        .get("doubleSided")
        .and_then(Value::as_bool)
        .unwrap_or(false);
    p["doubleSided"] = json!(double_sided);
    p["cullMode"] = json!(if double_sided { 0 } else { 2 });
    if material
        .pointer("/extensions/KHR_materials_unlit")
        .is_some()
    {
        p["kind"] = json!("unlit");
    }
    for (slot, info) in [
        ("baseColor", pbr.get("baseColorTexture")),
        ("metallicRoughness", pbr.get("metallicRoughnessTexture")),
        ("emissive", material.get("emissiveTexture")),
        ("normal", material.get("normalTexture")),
        ("occlusion", material.get("occlusionTexture")),
    ] {
        add_texture(&mut p, root, slot, info);
    }
    if let Some(mtoon) = material.pointer("/extensions/VRMC_materials_mtoon") {
        p["kind"] = json!("mtoon");
        p["transparentWithZWrite"] = json!(mtoon
            .get("transparentWithZWrite")
            .and_then(Value::as_bool)
            .unwrap_or(false));
        for (target, source, default) in [
            ("shadingShift", "shadingShiftFactor", 0.0),
            ("toony", "shadingToonyFactor", 0.9),
            ("giEqualization", "giEqualizationFactor", 0.9),
            ("rimLightingMix", "rimLightingMixFactor", 1.0),
            ("rimFresnelPower", "parametricRimFresnelPowerFactor", 5.0),
            ("rimLift", "parametricRimLiftFactor", 0.0),
            ("outlineWidth", "outlineWidthFactor", 0.0),
            ("outlineLightingMix", "outlineLightingMixFactor", 1.0),
            ("uvRotation", "uvAnimationRotationSpeedFactor", 0.0),
        ] {
            p[target] = json!(scalar(mtoon, source, default));
        }
        p["shadeShiftTextureScale"] =
            json!(number(mtoon.pointer("/shadingShiftTexture/scale"), 1.0));
        for (target, source, default) in [
            ("shadeColor", "shadeColorFactor", [0.0; 3]),
            ("rimColor", "parametricRimColorFactor", [0.0; 3]),
            ("matcapFactor", "matcapFactor", [1.0; 3]),
            ("outlineColor", "outlineColorFactor", [0.0; 3]),
        ] {
            p[target] = vector(mtoon.get(source), &default);
        }
        p["outlineMode"] = json!(
            match mtoon.get("outlineWidthMode").and_then(Value::as_str) {
                Some("worldCoordinates") => 1,
                Some("screenCoordinates") => 2,
                _ => 0,
            }
        );
        p["uvScroll"] = json!([
            scalar(mtoon, "uvAnimationScrollXSpeedFactor", 0.0),
            scalar(mtoon, "uvAnimationScrollYSpeedFactor", 0.0)
        ]);
        for (slot, field) in [
            ("shade", "shadeMultiplyTexture"),
            ("shadingShift", "shadingShiftTexture"),
            ("rim", "rimMultiplyTexture"),
            ("matcap", "matcapTexture"),
            ("outlineWidth", "outlineWidthMultiplyTexture"),
            ("uvAnimationMask", "uvAnimationMaskTexture"),
        ] {
            add_texture(&mut p, root, slot, mtoon.get(field));
        }
    }
    if let Some(legacy) = legacy {
        normalize_legacy(&mut p, root, legacy);
    }
    let blend = p["alphaMode"] == "BLEND";
    let queue = if blend {
        if p["transparentWithZWrite"] == true {
            2501
        } else {
            3000
        }
    } else if p["alphaMode"] == "MASK" {
        2450
    } else {
        2000
    };
    let offset = if blend {
        material
            .pointer("/extensions/VRMC_materials_mtoon/renderQueueOffsetNumber")
            .and_then(Value::as_i64)
            .unwrap_or(0)
            .clamp(-9, 9)
    } else {
        0
    };
    p["renderQueue"] = json!(queue + offset);
    if let Some(queue) = legacy
        .and_then(|l| l.get("renderQueue"))
        .and_then(Value::as_i64)
        .filter(|v| *v >= 0)
    {
        p["renderQueue"] = json!(queue);
    }
    p
}
fn normalize_legacy(p: &mut Value, root: &Value, legacy: &Value) {
    let shader = legacy.get("shader").and_then(Value::as_str).unwrap_or("");
    if shader == "VRM_USE_GLTFSHADER" || shader.is_empty() {
        return;
    }
    let mtoon = shader.contains("MToon");
    let unlit = shader.contains("Unlit");
    if !mtoon && !unlit {
        return;
    }
    p["kind"] = json!(if mtoon { "mtoon" } else { "unlit" });
    // The glTF material is only a fallback in VRM0. Do not accidentally combine
    // its texture bindings or emissive strength with the authoritative shader.
    p["textures"] = json!({});
    p["emissiveStrength"] = json!(1.0);
    let floats = legacy.get("floatProperties").unwrap_or(&Value::Null);
    let vectors = legacy.get("vectorProperties").unwrap_or(&Value::Null);
    let textures = legacy.get("textureProperties").unwrap_or(&Value::Null);
    // VRM0 Unity color properties are sRGB except _EmissionColor (already linear/HDR).
    for (target, source, default) in [
        ("baseColor", "_Color", vec![1.0, 1.0, 1.0, 1.0]),
        ("shadeColor", "_ShadeColor", vec![0.97, 0.81, 0.86]),
        ("rimColor", "_RimColor", vec![0.0; 3]),
        ("outlineColor", "_OutlineColor", vec![0.0; 3]),
    ] {
        p[target] = legacy_color(vectors.get(source), &default);
    }
    p["emissive"] = vector(vectors.get("_EmissionColor"), &[0.0; 3]);
    if unlit && !shader.contains("TransparentZWrite") {
        p["baseColor"] = json!([1, 1, 1, 1]);
    }
    for (target, source, default) in [
        ("normalScale", "_BumpScale", 1.0),
        ("alphaCutoff", "_Cutoff", 0.5),
        ("rimLightingMix", "_RimLightingMix", 0.0),
        ("rimFresnelPower", "_RimFresnelPower", 1.0),
        ("rimLift", "_RimLift", 0.0),
        ("outlineLightingMix", "_OutlineLightingMix", 1.0),
        ("shadingGradeRate", "_ShadingGradeRate", 1.0),
    ] {
        p[target] = json!(scalar(floats, source, default));
    }
    let minimum = scalar(floats, "_ShadeShift", 0.0);
    let maximum = 1.0 + (minimum - 1.0) * scalar(floats, "_ShadeToony", 0.9);
    p["shadingShift"] = json!((-(maximum + minimum) * 0.5).clamp(-1.0, 1.0));
    p["toony"] = json!(((2.0 - (maximum - minimum)) * 0.5).clamp(0.0, 1.0));
    p["giEqualization"] =
        json!((1.0 - scalar(floats, "_IndirectLightIntensity", 0.1)).clamp(0.0, 1.0));
    p["uvScroll"] = json!([
        scalar(floats, "_UvAnimScrollX", 0.0),
        -scalar(floats, "_UvAnimScrollY", 0.0)
    ]);
    p["uvRotation"] = json!(scalar(floats, "_UvAnimRotation", 0.0) * std::f64::consts::TAU);
    let outline_mode = scalar(floats, "_OutlineWidthMode", 0.0) as i64;
    p["outlineMode"] = json!(outline_mode);
    p["outlineWidth"] =
        json!(scalar(floats, "_OutlineWidth", 0.0) * if outline_mode == 2 { 0.005 } else { 0.01 });
    p["uvAnimationMaskChannel"] = json!(0);
    p["outlineWidthTextureChannel"] = json!(0);
    p["shadingShiftMode"] = json!(1);
    if scalar(floats, "_OutlineColorMode", 1.0) == 0.0 {
        p["outlineLightingMix"] = json!(0);
    }
    let blend_mode = if mtoon {
        scalar(floats, "_BlendMode", 0.0) as i64
    } else if shader.contains("TransparentZWrite") {
        3
    } else if shader.contains("Transparent") {
        2
    } else if shader.contains("Cutout") {
        1
    } else {
        0
    };
    p["alphaMode"] = json!(match blend_mode {
        1 => "MASK",
        2 | 3 => "BLEND",
        _ => "OPAQUE",
    });
    p["transparentWithZWrite"] = json!(blend_mode == 3);
    let cull = scalar(floats, "_CullMode", 2.0) as i64;
    p["cullMode"] = json!(cull.clamp(0, 2));
    p["doubleSided"] = json!(cull == 0);
    for (slot, field) in [
        ("baseColor", "_MainTex"),
        ("emissive", "_EmissionMap"),
        ("normal", "_BumpMap"),
        ("shade", "_ShadeTexture"),
        ("rim", "_RimTexture"),
        ("matcap", "_SphereAdd"),
        ("outlineWidth", "_OutlineWidthTexture"),
        ("uvAnimationMask", "_UvAnimMaskTexture"),
        ("shadingShift", "_ShadingGradeTexture"),
    ] {
        if let Some(index) = textures.get(field).and_then(Value::as_u64) {
            add_texture(p, root, slot, Some(&json!({"index":index})));
        }
    }
    if let Some(st) = vectors
        .get("_MainTex")
        .and_then(Value::as_array)
        .filter(|v| v.len() == 4)
    {
        for (slot, tex) in p["textures"].as_object_mut().unwrap() {
            if slot == "matcap" {
                continue;
            }
            tex["offset"] = json!([
                number(st.first(), 0.0),
                1.0 - number(st.get(1), 0.0) - number(st.get(3), 1.0)
            ]);
            tex["scale"] = json!([number(st.get(2), 1.0), number(st.get(3), 1.0)]);
        }
    }
}
/// All explicit materials plus glTF's implicit default material (index = explicit count).
pub(crate) fn convert_materials(
    document: &gltf::Document,
    _extensions: &VrmExtensions,
) -> (Vec<MmdMaterial>, Vec<String>) {
    let root = serde_json::to_value(document.as_json()).expect("glTF JSON is serializable");
    let mut materials = Vec::new();
    let source_materials = root
        .get("materials")
        .and_then(Value::as_array)
        .cloned()
        .unwrap_or_default();
    for (index, source) in source_materials
        .iter()
        .chain(std::iter::once(&Value::Null))
        .enumerate()
    {
        let legacy = root
            .pointer("/extensions/VRM/materialProperties")
            .and_then(|a| a.get(index));
        let mut properties = normalize(&root, source, legacy);
        let name = source
            .get("name")
            .and_then(Value::as_str)
            .unwrap_or("")
            .to_string();
        let bindings = collect_bindings(&root, index, &name);
        properties["hasExpressions"] = json!(!bindings.is_empty());
        let base = &properties["baseColor"];
        let diffuse = Vec4::new(
            number(base.get(0), 1.0) as f32,
            number(base.get(1), 1.0) as f32,
            number(base.get(2), 1.0) as f32,
            if properties["alphaMode"] == "OPAQUE" {
                1.0
            } else {
                number(base.get(3), 1.0) as f32
            },
        );
        let color = |field: &str| {
            Vec3::new(
                number(properties[field].get(0), 0.0) as f32,
                number(properties[field].get(1), 0.0) as f32,
                number(properties[field].get(2), 0.0) as f32,
            )
        };
        let edge_color = color("outlineColor").extend(1.0);
        let texture_index = properties
            .pointer("/textures/baseColor/image")
            .and_then(Value::as_i64)
            .unwrap_or(-1) as i32;
        let mut draw_flags = if properties["doubleSided"] == true {
            1
        } else {
            0
        };
        if properties["outlineMode"] != 0 && scalar(&properties, "outlineWidth", 0.0) > 0.0 {
            draw_flags |= 0x10;
        }
        materials.push(MmdMaterial {
            name,
            diffuse,
            ambient: color("shadeColor"),
            edge_color,
            edge_scale: scalar(&properties, "outlineWidth", 0.0) as f32,
            texture_index,
            draw_flags,
            vrm: Some(VrmMaterial {
                properties,
                bindings,
            }),
            ..MmdMaterial::default()
        });
    }
    (
        materials,
        document
            .images()
            .map(|image| format!(".vrm_tex_{}.png", image.index()))
            .collect(),
    )
}
pub(crate) fn resolve_texture_paths(materials: &mut [MmdMaterial], paths: &[String]) {
    for material in materials {
        if let Some(vrm) = &mut material.vrm {
            for texture in vrm.properties["textures"]
                .as_object_mut()
                .unwrap()
                .values_mut()
            {
                let path = texture["image"]
                    .as_u64()
                    .and_then(|i| paths.get(i as usize))
                    .cloned()
                    .unwrap_or_default();
                texture["path"] = json!(path);
            }
        }
    }
}
fn collect_bindings(
    root: &Value,
    material_index: usize,
    material_name: &str,
) -> Vec<MaterialBinding> {
    let mut bindings = Vec::new();
    if let Some(expressions) = root.pointer("/extensions/VRMC_vrm/expressions") {
        for group in ["preset", "custom"] {
            if let Some(expressions) = expressions.get(group).and_then(Value::as_object) {
                for (name, expression) in expressions {
                    let binary = expression["isBinary"].as_bool().unwrap_or(false);
                    for (list, uv) in [
                        ("materialColorBinds", false),
                        ("textureTransformBinds", true),
                    ] {
                        if let Some(items) = expression[list].as_array() {
                            for bind in items
                                .iter()
                                .filter(|b| b["material"].as_u64() == Some(material_index as u64))
                            {
                                if uv {
                                    for (property, default) in
                                        [("offset", [0.0, 0.0]), ("scale", [1.0, 1.0])]
                                    {
                                        bindings.push(MaterialBinding {
                                            expression: name.trim().to_ascii_lowercase(),
                                            binary,
                                            property: property.into(),
                                            target: vector(bind.get(property), &default)
                                                .as_array()
                                                .unwrap()
                                                .iter()
                                                .map(|n| number(Some(n), 0.0))
                                                .collect(),
                                        });
                                    }
                                } else if let Some(property) = match bind["type"].as_str() {
                                    Some("color") => Some("baseColor"),
                                    Some("emissionColor") => Some("emissive"),
                                    Some("shadeColor") => Some("shadeColor"),
                                    Some("matcapColor") => Some("matcapFactor"),
                                    Some("rimColor") => Some("rimColor"),
                                    Some("outlineColor") => Some("outlineColor"),
                                    _ => None,
                                } {
                                    let count = if property == "baseColor" { 4 } else { 3 };
                                    bindings.push(MaterialBinding {
                                        expression: name.trim().to_ascii_lowercase(),
                                        binary,
                                        property: property.into(),
                                        target: vector(bind.get("targetValue"), &vec![0.0; count])
                                            .as_array()
                                            .unwrap()
                                            .iter()
                                            .map(|n| number(Some(n), 0.0))
                                            .collect(),
                                    });
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    if let Some(groups) = root
        .pointer("/extensions/VRM/blendShapeMaster/blendShapeGroups")
        .and_then(Value::as_array)
    {
        for group in groups {
            let name = group["presetName"]
                .as_str()
                .filter(|v| !v.is_empty() && !v.eq_ignore_ascii_case("unknown"))
                .or_else(|| group["name"].as_str())
                .unwrap_or("")
                .trim()
                .to_ascii_lowercase();
            let binary = group["isBinary"].as_bool().unwrap_or(false);
            if let Some(values) = group["materialValues"].as_array() {
                for bind in values
                    .iter()
                    .filter(|b| b["materialName"].as_str() == Some(material_name))
                {
                    if let Some(property @ ("_MainTex_ST" | "_MainTex_ST_S" | "_MainTex_ST_T")) =
                        bind["propertyName"].as_str()
                    {
                        // Material _MainTex stores offset before scale. Expression _MainTex_ST reverses
                        // them and needs a flipped V origin.
                        let target = vector(bind.get("targetValue"), &[1.0, 1.0, 0.0, 0.0]);
                        let values: Vec<_> = target
                            .as_array()
                            .unwrap()
                            .iter()
                            .map(|v| number(Some(v), 0.0))
                            .collect();
                        let axes: &[usize] = match property {
                            "_MainTex_ST_S" => &[0],
                            "_MainTex_ST_T" => &[1],
                            _ => &[0, 1],
                        };
                        for &axis in axes {
                            for (property, value) in [
                                (format!("scale{axis}"), values[axis]),
                                (
                                    format!("offset{axis}"),
                                    if axis == 0 {
                                        values[2]
                                    } else {
                                        1.0 - values[3] - values[1]
                                    },
                                ),
                            ] {
                                bindings.push(MaterialBinding {
                                    expression: name.clone(),
                                    binary,
                                    property,
                                    target: vec![value],
                                });
                            }
                        }
                        continue;
                    }
                    let property = match bind["propertyName"].as_str() {
                        Some("_Color") => "baseColor",
                        Some("_EmissionColor") => "emissive",
                        Some("_ShadeColor") => "shadeColor",
                        Some("_RimColor") => "rimColor",
                        Some("_OutlineColor") => "outlineColor",
                        _ => continue,
                    };
                    let count = if property == "baseColor" { 4 } else { 3 };
                    // UniVRM exports linear expression colors. Only material vector properties need
                    // gamma conversion.
                    let target = vector(bind.get("targetValue"), &vec![0.0; count]);
                    bindings.push(MaterialBinding {
                        expression: name.clone(),
                        binary,
                        property: property.into(),
                        target: target
                            .as_array()
                            .unwrap()
                            .iter()
                            .map(|n| number(Some(n), 0.0))
                            .collect(),
                    });
                }
            }
        }
    }
    bindings
}
impl VrmMaterial {
    pub(crate) fn evaluated(&self, weight: impl Fn(&str) -> f32) -> Value {
        let mut value = self.properties.clone();
        for binding in &self.bindings {
            let mut w = weight(&binding.expression).clamp(0.0, 1.0) as f64;
            if !w.is_finite() {
                w = 0.0;
            }
            if binding.binary {
                w = if w > 0.5 { 1.0 } else { 0.0 };
            }
            if w == 0.0 {
                continue;
            }
            let texture_property = binding
                .property
                .strip_suffix('0')
                .or_else(|| binding.property.strip_suffix('1'))
                .unwrap_or(&binding.property);
            if texture_property == "offset" || texture_property == "scale" {
                for (slot, tex) in value["textures"].as_object_mut().unwrap() {
                    if slot == "matcap" {
                        continue;
                    }
                    for (i, target) in binding.target.iter().enumerate() {
                        let i = if binding.property.ends_with('1') {
                            1
                        } else {
                            i
                        };
                        let initial = number(
                            self.properties["textures"][slot][texture_property].get(i),
                            if texture_property == "scale" {
                                1.0
                            } else {
                                0.0
                            },
                        );
                        let current = number(tex[texture_property].get(i), initial);
                        tex[texture_property][i] = json!(current + (target - initial) * w);
                    }
                }
            } else {
                for (i, target) in binding.target.iter().enumerate() {
                    let initial = number(self.properties[&binding.property].get(i), 0.0);
                    let current = number(value[&binding.property].get(i), initial);
                    value[&binding.property][i] = json!(current + (target - initial) * w);
                }
            }
        }
        value
    }
}
impl MmdModel {
    /// Use bone-weighted centers for sorting without GPU readback. The estimate excludes vertex morphs
    /// and triangle intersections.
    pub fn vrm_submesh_centers(&mut self) -> Vec<Vec3> {
        if self.vrm_submesh_center_weights.is_none() {
            let mut groups = Vec::with_capacity(self.submeshes.len());
            for submesh in &self.submeshes {
                let mut bones = std::collections::BTreeMap::<usize, Vec4>::new();
                let begin = submesh.begin_index as usize;
                let end = begin
                    .saturating_add(submesh.index_count as usize)
                    .min(self.indices.len());
                let indices = self.indices.get(begin..end).unwrap_or_default();
                let divisor = indices.len().max(1) as f32;
                for &index in indices {
                    let Some(vertex) = self.vertices.get(index as usize) else {
                        continue;
                    };
                    let Some(weight) = self.weights.get(index as usize) else {
                        continue;
                    };
                    let contributions: Vec<(i32, f32)> = match weight {
                        super::VertexWeight::Bdef1 { bone } => vec![(*bone, 1.0)],
                        super::VertexWeight::Bdef2 { bones, weight } => {
                            vec![(bones[0], *weight), (bones[1], 1.0 - *weight)]
                        }
                        super::VertexWeight::Bdef4 { bones, weights } => {
                            bones.iter().copied().zip(weights.iter().copied()).collect()
                        }
                        _ => Vec::new(),
                    };
                    for (bone, weight) in contributions {
                        if bone < 0 || weight == 0.0 {
                            continue;
                        }
                        *bones.entry(bone as usize).or_insert(Vec4::ZERO) +=
                            vertex.position.extend(1.0) * (weight / divisor);
                    }
                }
                groups.push(bones.into_iter().collect());
            }
            self.vrm_submesh_center_weights = Some(groups);
        }
        let matrices = self.bone_manager.get_skinning_matrices();
        self.vrm_submesh_center_weights
            .as_ref()
            .unwrap()
            .iter()
            .map(|bones| {
                bones
                    .iter()
                    .map(|(index, position)| {
                        matrices
                            .get(*index)
                            .map(|matrix| (*matrix * *position).truncate())
                            .unwrap_or(position.truncate())
                    })
                    .sum()
            })
            .collect()
    }

    /// Empty for PMX/invalid indices. Reading does not advance animation.
    pub fn vrm_material_json(&self, index: usize) -> String {
        let Some(vrm) = self.materials.get(index).and_then(|m| m.vrm.as_ref()) else {
            return String::new();
        };
        let value = vrm.evaluated(|name| {
            let morph = super::vrm_expression_to_mmd(name);
            self.vrm_runtime_output()
                .and_then(|output| {
                    output
                        .actual_weights
                        .get(&crate::vrm_runtime::ExpressionKey::new(name))
                        .copied()
                })
                .or_else(|| {
                    self.morph_manager
                        .find_morph_by_name(morph)
                        .map(|i| self.morph_manager.get_morph_weight(i))
                })
                .unwrap_or(0.0)
        });
        value.to_string()
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    fn fixture(materials: Value, legacy: Option<Value>) -> (Vec<MmdMaterial>, Value) {
        let mut root = json!({"asset":{"version":"2.0"},"materials":materials,
            "images":[{"uri":"x.png"}],"textures":[{"source":0,"sampler":0},{"source":0,"sampler":1}],
            "samplers":[{"wrapS":33071,"wrapT":33648,"minFilter":9728,"magFilter":9728},{"wrapS":10497}],
            "extensions":{"VRMC_vrm":{"humanoid":{"humanBones":{}}}}});
        if let Some(legacy) = legacy {
            root["extensions"] =
                json!({"VRM":{"humanoid":{"humanBones":[]},"materialProperties":legacy}});
        }
        let doc = gltf::Gltf::from_slice(&serde_json::to_vec(&root).unwrap())
            .unwrap()
            .document;
        let ext = crate::model::vrm_extensions::parse_vrm_extensions(&doc).unwrap();
        (convert_materials(&doc, &ext).0, root)
    }
    fn props(material: &MmdMaterial) -> &Value {
        &material.vrm.as_ref().unwrap().properties
    }
    fn close(actual: &Value, expected: f64) {
        assert!(
            (actual.as_f64().unwrap() - expected).abs() < 1e-6,
            "{actual} != {expected}"
        );
    }
    fn vector_close(actual: &Value, expected: &[f64]) {
        assert_eq!(actual.as_array().unwrap().len(), expected.len());
        for (i, v) in expected.iter().enumerate() {
            close(&actual[i], *v);
        }
    }
    #[test]
    fn default_material_is_pbr_and_pmx_stays_separate() {
        let (materials, _) = fixture(json!([]), None);
        assert_eq!(materials.len(), 1);
        assert_eq!(props(&materials[0])["kind"], "pbr");
        close(&props(&materials[0])["metallic"], 1.0);
        assert_eq!(materials[0].texture_index, -1);
        assert!(MmdMaterial::default().vrm.is_none());
        assert_eq!(MmdModel::new().vrm_material_json(0), "");
    }
    #[test]
    fn mask_keeps_factor_for_per_pixel_cutoff_and_opaque_ignores_alpha() {
        let (materials, _) = fixture(
            json!([
                {"alphaMode":"MASK","alphaCutoff":0.7,"pbrMetallicRoughness":{"baseColorFactor":[1,1,1,0.4]}},
                {"alphaMode":"OPAQUE","pbrMetallicRoughness":{"baseColorFactor":[1,1,1,0.1]}},
                {"alphaMode":"BLEND","pbrMetallicRoughness":{"baseColorFactor":[1,1,1,0.25]}}
            ]),
            None,
        );
        assert!((materials[0].diffuse.w - 0.4).abs() < 1e-6);
        close(&props(&materials[0])["alphaCutoff"], 0.7);
        assert_eq!(materials[1].diffuse.w, 1.0);
        assert_eq!(materials[2].diffuse.w, 0.25);
    }
    #[test]
    fn emission_strength_normal_and_pbr_channels_survive_gltf_json() {
        let (materials, _) = fixture(
            json!([{
                "emissiveFactor":[0.1,0.4,1],"emissiveTexture":{"index":1},
                "normalTexture":{"index":0,"scale":0.4},"occlusionTexture":{"index":0,"strength":0.7},
                "pbrMetallicRoughness":{"metallicFactor":0.3,"roughnessFactor":0.6,"metallicRoughnessTexture":{"index":1}},
                "extensions":{"KHR_materials_emissive_strength":{"emissiveStrength":4}}
            }]),
            None,
        );
        let p = props(&materials[0]);
        close(&p["emissiveStrength"], 4.0);
        close(&p["emissive"][1], 0.4);
        close(&p["normalScale"], 0.4);
        close(&p["occlusionStrength"], 0.7);
        close(&p["metallic"], 0.3);
        close(&p["roughness"], 0.6);
        assert_eq!(p["textures"]["emissive"]["image"], 0);
    }
    #[test]
    fn shared_images_retain_independent_samplers_and_transforms() {
        let (mut materials, _) = fixture(
            json!([{
                "pbrMetallicRoughness":{"baseColorTexture":{"index":0,"texCoord":0,"extensions":{"KHR_texture_transform":{
                    "offset":[0.2,0.3],"scale":[2,3],"rotation":0.7,"texCoord":1}}}},
                "emissiveTexture":{"index":1}
            }]),
            None,
        );
        resolve_texture_paths(&mut materials, &["D:/avatar/image.png".into()]);
        let p = props(&materials[0]);
        let base = &p["textures"]["baseColor"];
        let emission = &p["textures"]["emissive"];
        assert_eq!(base["image"], emission["image"]);
        assert_eq!(base["wrapS"], 33071);
        assert_eq!(emission["wrapS"], 10497);
        assert_eq!(base["minFilter"], 9728);
        assert_eq!(base["texCoord"], 1);
        vector_close(&base["scale"], &[2.0, 3.0]);
        close(&base["rotation"], 0.7);
        assert_eq!(base["path"], "D:/avatar/image.png");
        vector_close(&emission["offset"], &[0.0, 0.0]);
    }
    #[test]
    fn mtoon_defaults_and_explicit_unlit_have_distinct_semantics() {
        let (materials, _) = fixture(
            json!([
                {"extensions":{"KHR_materials_unlit":{},"VRMC_materials_mtoon":{"specVersion":"1.0"}}},
                {"extensions":{"KHR_materials_unlit":{}}}
            ]),
            None,
        );
        let p = props(&materials[0]);
        assert_eq!(p["kind"], "mtoon");
        vector_close(&p["shadeColor"], &[0.0, 0.0, 0.0]);
        assert_eq!(p["outlineMode"], 0);
        close(&p["outlineWidth"], 0.0);
        close(&p["toony"], 0.9);
        vector_close(&p["matcapFactor"], &[1.0, 1.0, 1.0]);
        assert!(p["textures"].get("matcap").is_none());
        assert_eq!(props(&materials[1])["kind"], "unlit");
    }
    #[test]
    fn mtoon_parameters_textures_depth_and_queue_are_complete() {
        let mtoon = json!({"specVersion":"1.0","transparentWithZWrite":true,"renderQueueOffsetNumber":-4,
            "shadeColorFactor":[0.3,0.5,0.7],"shadeMultiplyTexture":{"index":0},"shadingShiftFactor":-0.2,
            "shadingShiftTexture":{"index":1,"scale":0.6},"shadingToonyFactor":0.8,"giEqualizationFactor":0.3,
            "matcapFactor":[0.1,0.2,0.3],"matcapTexture":{"index":1},"parametricRimColorFactor":[0.4,0.5,0.6],
            "rimMultiplyTexture":{"index":0},"parametricRimFresnelPowerFactor":3,"parametricRimLiftFactor":0.4,
            "rimLightingMixFactor":0.2,"outlineWidthMode":"screenCoordinates","outlineWidthFactor":0.02,
            "outlineWidthMultiplyTexture":{"index":0},"outlineColorFactor":[0.2,0.3,0.4],"outlineLightingMixFactor":0.7,
            "uvAnimationMaskTexture":{"index":1},"uvAnimationScrollXSpeedFactor":0.3,"uvAnimationScrollYSpeedFactor":-0.4,
            "uvAnimationRotationSpeedFactor":0.6});
        let (materials, _) = fixture(
            json!([{"alphaMode":"BLEND","doubleSided":true,"extensions":{"VRMC_materials_mtoon":mtoon}}]),
            None,
        );
        let p = props(&materials[0]);
        assert_eq!(p["renderQueue"], 2497);
        assert_eq!(p["cullMode"], 0);
        assert_eq!(p["transparentWithZWrite"], true);
        assert_eq!(p["outlineMode"], 2);
        assert!(materials[0].has_edge());
        close(&p["shadeShiftTextureScale"], 0.6);
        assert_eq!(p["textures"].as_object().unwrap().len(), 6);
        close(&p["rimLift"], 0.4);
        assert_eq!(p["uvAnimationMaskChannel"], 2);
        assert_eq!(p["outlineWidthTextureChannel"], 1);
    }
    #[test]
    fn legacy_mtoon_converts_gamma_uv_and_outline_units_but_keeps_linear_emission() {
        let legacy = json!([{"shader":"VRM/MToon","renderQueue":3010,
            "vectorProperties":{"_Color":[0.5,0.5,0.5,0.4],"_EmissionColor":[0.5,2,0.1],"_MainTex":[0.2,0.3,2,0.5]},
            "floatProperties":{"_BlendMode":3,"_CullMode":1,"_OutlineWidthMode":2,"_OutlineWidth":2,
                "_UvAnimScrollY":0.3,"_UvAnimRotation":1,"_ShadeShift":0,"_ShadeToony":0.9},
            "textureProperties":{"_MainTex":0,"_EmissionMap":1,"_SphereAdd":1,"_ShadingGradeTexture":0}}]);
        let (materials, _) = fixture(json!([{}]), Some(legacy));
        let p = props(&materials[0]);
        close(&p["baseColor"][0], 0.21404114048223255);
        close(&p["baseColor"][3], 0.4);
        vector_close(&p["emissive"], &[0.5, 2.0, 0.1]);
        assert_eq!(p["alphaMode"], "BLEND");
        assert_eq!(p["renderQueue"], 3010);
        assert_eq!(p["cullMode"], 1);
        close(&p["outlineWidth"], 0.01);
        close(&p["uvRotation"], std::f64::consts::TAU);
        close(&p["uvScroll"][1], -0.3);
        close(&p["textures"]["baseColor"]["offset"][1], 0.2);
        vector_close(&p["textures"]["matcap"]["scale"], &[1.0, 1.0]);
        close(&p["toony"], 0.95);
        close(&p["shadingShift"], -0.05);
        assert_eq!(p["uvAnimationMaskChannel"], 0);
        assert_eq!(p["outlineWidthTextureChannel"], 0);
    }
    #[test]
    fn legacy_unlit_modes_and_missing_invalid_extension_textures_are_safe() {
        for (shader, mode, zwrite) in [
            ("VRM/UnlitTexture", "OPAQUE", false),
            ("VRM/UnlitCutout", "MASK", false),
            ("VRM/UnlitTransparent", "BLEND", false),
            ("VRM/UnlitTransparentZWrite", "BLEND", true),
        ] {
            let (materials, _) = fixture(
                json!([{}]),
                Some(json!([{"shader":shader,
                "vectorProperties":{"_Color":[0.5,0.5,0.5,0.25]},"textureProperties":{"_MainTex":99}}])),
            );
            let p = props(&materials[0]);
            assert_eq!(p["alphaMode"], mode);
            assert_eq!(p["transparentWithZWrite"], zwrite);
            assert!(p["textures"].get("baseColor").is_none());
            if !zwrite {
                vector_close(&p["baseColor"], &[1.0, 1.0, 1.0, 1.0]);
            }
        }
    }
    #[test]
    fn material_expression_weights_are_additive_from_rest_and_do_not_accumulate() {
        let (_, mut root) = fixture(
            json!([{ "pbrMetallicRoughness":{"baseColorFactor":[0.2,0.4,0.6,1],"baseColorTexture":{"index":0}}}]),
            None,
        );
        root["extensions"]["VRMC_vrm"]["expressions"] = json!({"custom":{
            "red":{"materialColorBinds":[{"material":0,"type":"color","targetValue":[1,0.4,0.6,0.5]}]},
            "blue":{"materialColorBinds":[{"material":0,"type":"color","targetValue":[0.2,0.4,1,1]}]},
            "uv":{"isBinary":true,"textureTransformBinds":[{"material":0,"offset":[0.5,0.25],"scale":[2,3]}]}
        }});
        let doc = gltf::Gltf::from_slice(&serde_json::to_vec(&root).unwrap())
            .unwrap()
            .document;
        let ext = crate::model::vrm_extensions::parse_vrm_extensions(&doc).unwrap();
        let materials = convert_materials(&doc, &ext).0;
        let vrm = materials[0].vrm.as_ref().unwrap();
        assert_eq!(vrm.properties["hasExpressions"], true);
        let evaluate = || vrm.evaluated(|name| if name == "uv" { 0.49 } else { 0.5 });
        let p = evaluate();
        close(&p["baseColor"][0], 0.6);
        close(&p["baseColor"][2], 0.8);
        close(&p["baseColor"][3], 0.75);
        vector_close(&p["textures"]["baseColor"]["scale"], &[1.0, 1.0]);
        assert_eq!(evaluate(), p);
        let uv = vrm.evaluated(|_| 1.0);
        vector_close(&uv["textures"]["baseColor"]["scale"], &[2.0, 3.0]);
        let manager = super::super::vrm_morph::convert_morph_targets(
            &[],
            &ext.expressions,
            0,
            materials.len(),
        );
        assert_eq!(
            manager.morph_count(),
            3,
            "material-only expressions must remain selectable"
        );
    }
    #[test]
    fn nonblend_queue_offsets_are_ignored_and_disabled_outlines_do_not_draw() {
        for mode in ["OPAQUE", "MASK"] {
            let (materials, _) = fixture(
                json!([{"alphaMode":mode,"extensions":{"VRMC_materials_mtoon":{
                "renderQueueOffsetNumber":9,"outlineWidthFactor":0.5,"outlineWidthMode":"none"}}}]),
                None,
            );
            assert_eq!(
                props(&materials[0])["renderQueue"],
                if mode == "MASK" { 2450 } else { 2000 }
            );
            assert!(!materials[0].has_edge());
        }
    }
    #[test]
    fn legacy_uv_expression_axes_and_linear_color_targets_follow_migration_contract() {
        let (_, mut root) = fixture(
            json!([{"name":"face"}]),
            Some(json!([{"shader":"VRM/MToon",
            "vectorProperties":{"_Color":[1,1,1,1],"_MainTex":[0.1,0.2,1,0.5]},"textureProperties":{"_MainTex":0}}])),
        );
        root["extensions"]["VRM"]["blendShapeMaster"] = json!({"blendShapeGroups":[
            {"name":"uv_s","materialValues":[{"materialName":"face","propertyName":"_MainTex_ST_S","targetValue":[2,3,0.4,0.6]}]},
            {"name":"uv_t","materialValues":[{"materialName":"face","propertyName":"_MainTex_ST_T","targetValue":[2,3,0.4,0.6]}]},
            {"name":"color","materialValues":[{"materialName":"face","propertyName":"_Color","targetValue":[0.5,0.25,0.75,0.5]}]}
        ]});
        let doc = gltf::Gltf::from_slice(&serde_json::to_vec(&root).unwrap())
            .unwrap()
            .document;
        let ext = crate::model::vrm_extensions::parse_vrm_extensions(&doc).unwrap();
        let materials = convert_materials(&doc, &ext).0;
        let material = materials[0].vrm.as_ref().unwrap();
        let s = material.evaluated(|name| if name == "uv_s" { 1.0 } else { 0.0 });
        vector_close(&s["textures"]["baseColor"]["scale"], &[2.0, 0.5]);
        vector_close(&s["textures"]["baseColor"]["offset"], &[0.4, 0.3]);
        let t = material.evaluated(|name| if name == "uv_t" { 1.0 } else { 0.0 });
        vector_close(&t["textures"]["baseColor"]["scale"], &[1.0, 3.0]);
        vector_close(&t["textures"]["baseColor"]["offset"], &[0.1, -2.6]);
        let color = material.evaluated(|name| if name == "color" { 1.0 } else { 0.0 });
        vector_close(&color["baseColor"], &[0.5, 0.25, 0.75, 0.5]);
    }

    #[test]
    fn cached_submesh_centers_follow_bones_and_match_linear_skinning() {
        use crate::model::{RuntimeVertex, SubMesh, VertexWeight};
        use crate::skeleton::BoneLink;
        use glam::{Quat, Vec2};
        let mut model = MmdModel::new();
        model.set_vrm(true);
        for name in ["one", "two"] {
            model.bone_manager.add_bone(BoneLink::new(name.into()));
        }
        model.bone_manager.build_hierarchy();
        model.vertices = vec![Vec3::X, Vec3::Y, Vec3::Z]
            .into_iter()
            .map(|position| RuntimeVertex {
                position,
                normal: Vec3::Y,
                uv: Vec2::ZERO,
            })
            .collect();
        model.weights = vec![
            VertexWeight::Bdef1 { bone: 0 },
            VertexWeight::Bdef4 {
                bones: [0, 1, 0, 0],
                weights: [0.25, 0.75, 0.0, 0.0],
            },
            VertexWeight::Bdef1 { bone: 1 },
        ];
        model.indices = vec![0, 1, 2];
        model.submeshes = vec![SubMesh::new(0, 3, 0)];
        for angle in [0.0, 0.7, -1.2] {
            model
                .bone_manager
                .set_bone_rotation(0, Quat::from_rotation_y(angle));
            model
                .bone_manager
                .set_bone_translation(1, Vec3::new(angle, 2.0, -angle));
            model.bone_manager.update_transforms(false);
            model.bone_manager.end_update();
            let m = model.bone_manager.get_skinning_matrices();
            let reference = (m[0].transform_point3(Vec3::X)
                + m[0].transform_point3(Vec3::Y) * 0.25
                + m[1].transform_point3(Vec3::Y) * 0.75
                + m[1].transform_point3(Vec3::Z))
                / 3.0;
            assert!(model.vrm_submesh_centers()[0].distance(reference) < 1e-6);
            assert!(model.vrm_submesh_center_weights.is_some());
        }
    }
}
