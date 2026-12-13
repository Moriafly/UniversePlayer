use std::{env, path::PathBuf};

fn main() {
    if env::var("CARGO_CFG_TARGET_OS").as_deref() != Ok("android") {
        return;
    }

    println!("cargo:rerun-if-env-changed=FFMPEG_LIB_DIR");
    println!("cargo:rerun-if-changed=src/decoder.c");
    println!("cargo:rerun-if-changed=src/tempo.c");
    println!("cargo:rerun-if-changed=src/video_lyrics.c");
    let directory = PathBuf::from(env::var_os("FFMPEG_LIB_DIR").expect("Set FFMPEG_LIB_DIR"));
    cc::Build::new()
        .file("src/decoder.c")
        .file("src/tempo.c")
        .file("src/video_lyrics.c")
        .include(directory.join("include"))
        .compile("player_decoder");
    println!("cargo:rustc-link-search=native={}", directory.display());
    for library in ["avfilter", "avformat", "avcodec", "swresample", "avutil"] {
        println!(
            "cargo:rerun-if-changed={}",
            directory.join(format!("lib{library}.a")).display()
        );
        println!("cargo:rustc-link-lib=static={library}");
    }
    println!("cargo:rerun-if-env-changed=WIMLIB_LIB_DIR");
    println!("cargo:rerun-if-changed=src/wim_lyrics.c");
    let wimlib = PathBuf::from(env::var_os("WIMLIB_LIB_DIR").expect("Set WIMLIB_LIB_DIR"));
    cc::Build::new()
        .file("src/wim_lyrics.c")
        .include(wimlib.join("include"))
        .compile("wim_lyrics_bridge");
    println!("cargo:rerun-if-changed={}", wimlib.join("libwim.so").display());
    println!("cargo:rustc-link-search=native={}", wimlib.display());
    println!("cargo:rustc-link-lib=dylib=wim");
    println!("cargo:rustc-link-lib=m");
}
