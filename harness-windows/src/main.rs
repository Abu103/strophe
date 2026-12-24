//! Starts the Spike 0 Windows bare harness on NSH's Windows backend.

#[cfg(target_os = "windows")]
fn main() -> impl std::process::Termination {
    env_logger::Builder::from_env(
        env_logger::Env::default().default_filter_or("spike0_harness_windows=info"),
    )
    .init();
    nsh_platform_windows::run_app(
        nsh_platform_windows::AppSource::Rust(nsh_platform_windows::Root::of::<
            spike0_harness_windows::App,
        >()),
        nsh_platform_windows::AppOptions {
            title: "One Ring Spike 0 Harness".to_owned(),
            app_id: "org.onering.spike0.windows".to_owned(),
            size: (480, 720),
            ..Default::default()
        },
    )
}

#[cfg(not(target_os = "windows"))]
fn main() {
    eprintln!("the Spike 0 Windows harness builds and runs on Windows only");
    std::process::exit(2);
}
