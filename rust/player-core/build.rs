use std::{env, path::PathBuf};

fn main() {
    if env::var("CARGO_CFG_TARGET_OS").as_deref() != Ok("android") {
        return;
    }

    println!("cargo:rerun-if-env-changed=FFMPEG_LIB_DIR");
    let directory = PathBuf::from(env::var_os("FFMPEG_LIB_DIR").expect("Set FFMPEG_LIB_DIR"));
    println!("cargo:rustc-link-search=native={}", directory.display());
    for library in ["libavformat.a", "libavcodec.a", "libavutil.a"] {
        println!(
            "cargo:rerun-if-changed={}",
            directory.join(library).display()
        );
    }
}
