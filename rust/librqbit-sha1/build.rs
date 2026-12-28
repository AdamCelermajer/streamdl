fn main() {
    println!("cargo::rerun-if-changed=src/armv8.c");
    if std::env::var("TARGET").is_ok_and(|t| t == "armv7-linux-androideabi") {
        let flags = ["-march=armv8-a+crypto", "-mfpu=crypto-neon-fp-armv8"];
        cc::Build::new().file("src/armv8.c").opt_level(3).flags(flags).compile("streamdl_sha1_armv8");
    }
}
