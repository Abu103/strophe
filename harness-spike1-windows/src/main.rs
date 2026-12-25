//! Starts the Spike 1 Windows profile isolation harness on the patched NSH
//! Windows backend.

#[cfg(target_os = "windows")]
fn main() -> impl std::process::Termination {
    if let Err(err) = spike1_harness_windows::preflight() {
        eprintln!("spike1 harness config error: {err}");
        std::process::exit(2);
    }
    env_logger::Builder::from_env(
        env_logger::Env::default()
            .default_filter_or("spike1_harness_windows=info,nsh_platform_windows=warn"),
    )
    .init();
    nsh_platform_windows::run_app(
        nsh_platform_windows::AppSource::Rust(nsh_platform_windows::Root::of::<
            spike1_harness_windows::App,
        >()),
        nsh_platform_windows::AppOptions {
            title: "Strophe Spike 1 Profile Isolation Harness".to_owned(),
            app_id: "org.strophe.spike1.windows".to_owned(),
            size: (1100, 760),
            ..Default::default()
        },
    )
}

#[cfg(not(target_os = "windows"))]
fn main() {
    eprintln!("the Spike 1 Windows harness builds and runs on Windows only");
    std::process::exit(2);
}
