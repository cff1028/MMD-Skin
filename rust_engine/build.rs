use std::path::{Path, PathBuf};

fn collect_cpp_files(dir: &Path, cpp_files: &mut Vec<PathBuf>) -> Result<(), String> {
    let entries = std::fs::read_dir(dir).map_err(|err| {
        format!(
            "Cannot read Bullet3 source directory {}: {err}",
            dir.display()
        )
    })?;
    for entry in entries {
        let path = entry
            .map_err(|err| format!("Cannot read entry in {}: {err}", dir.display()))?
            .path();
        if path.extension().map_or(false, |e| e == "cpp") {
            cpp_files.push(path);
        }
    }
    Ok(())
}

fn main() -> Result<(), Box<dyn std::error::Error>> {
    let manifest_dir = PathBuf::from(std::env::var("CARGO_MANIFEST_DIR")?);
    let bullet3_dir = manifest_dir.join("deps/bullet3/src");
    let wrapper_dir = manifest_dir.join("bullet_wrapper");

    if !bullet3_dir.join("LinearMath").is_dir() {
        return Err(format!(
            "Bullet3 sources are missing at {}. From a Git checkout, run \
             `git submodule update --init --recursive` in the project root. \
             For a source ZIP without .git, follow the Bullet3 setup instructions in README.md.",
            bullet3_dir.display()
        )
        .into());
    }

    let mut cpp_files: Vec<PathBuf> = Vec::new();

    collect_cpp_files(&bullet3_dir.join("LinearMath"), &mut cpp_files)?;

    let collision_subdirs = [
        "BroadphaseCollision",
        "CollisionDispatch",
        "CollisionShapes",
        "NarrowPhaseCollision",
        "Gimpact",
    ];
    for subdir in &collision_subdirs {
        let dir = bullet3_dir.join("BulletCollision").join(subdir);
        collect_cpp_files(&dir, &mut cpp_files)?;
    }

    let dynamics_subdirs = [
        "Character",
        "ConstraintSolver",
        "Dynamics",
        "Featherstone",
        "MLCPSolvers",
        "Vehicle",
    ];
    for subdir in &dynamics_subdirs {
        let dir = bullet3_dir.join("BulletDynamics").join(subdir);
        collect_cpp_files(&dir, &mut cpp_files)?;
    }

    // Skip optional import and serialization units that require headers outside the bundled subset.
    let exclude_files: &[&str] = &[
        "btCollisionWorldImporter",
        "btSerializer64",
    ];
    cpp_files.retain(|f| {
        !exclude_files
            .iter()
            .any(|ex| f.to_string_lossy().contains(ex))
    });
    cpp_files.sort();

    cpp_files.push(wrapper_dir.join("bw_api.cpp"));

    let mut build = cc::Build::new();
    build
        .cpp(true)
        .include(&bullet3_dir)
        .include(&wrapper_dir)
        .warnings(false)
        .opt_level(2);

    let target = std::env::var("TARGET").unwrap_or_default();
    if target.contains("msvc") {
        build.flag("/EHsc");
        build.flag("/std:c++17");
    } else {
        build.flag("-std=c++17");
        build.flag("-fno-exceptions");
        build.flag("-fno-rtti");
    }
    if target.contains("android") {
        // Link libc++ privately so the engine can coexist with the launcher's C++ runtime.
        build.cpp_link_stdlib(None);
        build.flag("-fvisibility=hidden");
        build.flag("-fvisibility-inlines-hidden");
    }

    for file in &cpp_files {
        build.file(file);
    }

    build.compile("bullet3");

    println!("cargo:rustc-link-lib=static=bullet3");

    if target.contains("msvc") {
        // The cc crate already links the MSVC runtime.
    } else if target.contains("android") {
        println!("cargo:rustc-link-lib=static=c++_static");
        println!("cargo:rustc-link-lib=static=c++abi");
        // Do not interpose C++/Bullet symbols on other JNI libraries in the JVM.
        println!("cargo:rustc-link-arg=-Wl,--exclude-libs,ALL");
        println!("cargo:rustc-link-arg=-Wl,--no-undefined");
        println!("cargo:rustc-link-arg=-Wl,-z,max-page-size=16384");
    } else if target.contains("apple") {
        println!("cargo:rustc-link-lib=c++");
    } else {
        println!("cargo:rustc-link-lib=stdc++");
    }

    println!("cargo:rerun-if-changed={}", wrapper_dir.display());
    println!("cargo:rerun-if-changed={}", bullet3_dir.display());
    Ok(())
}
