use serde_json::Value;

const VECTORS: &str = include_str!("reference_vectors.json");

#[test]
fn pinned_upstream_version_is_recorded() {
    assert_eq!(md3::UPSTREAM_PACKAGE, "@material/material-color-utilities");
    assert_eq!(md3::UPSTREAM_VERSION, "0.4.0");
    assert_eq!(
        md3::UPSTREAM_COMMIT,
        "eeaf82b8e11bf20f6d8da7c76336575b69e79e01"
    );
    assert_eq!(
        md3::UPSTREAM_TARBALL_SHA256,
        "2f0b759749846357dd2d9ce0e1d5e8071e5b51bda24178b3d24ba75afa7f723d"
    );
}

#[test]
fn matches_official_reference_vectors_for_every_seed() {
    let vectors: Value = serde_json::from_str(VECTORS).expect("reference vectors JSON");
    let seeds = vectors["seeds"].as_object().expect("seeds object");
    assert!(seeds.len() >= 5);
    for (seed, expected) in seeds {
        let actual = md3::scheme_json(seed).expect("scheme JSON");
        for mode in ["light", "dark"] {
            let expected_map = expected[mode].as_object().expect("expected mode");
            let actual_map = actual[mode].as_object().expect("actual mode");
            assert_eq!(
                actual_map.len(),
                expected_map.len(),
                "role count mismatch for {seed} {mode}"
            );
            for (name, value) in expected_map {
                assert_eq!(
                    actual_map.get(name),
                    Some(value),
                    "mismatch for seed {seed} {mode} role {name}: expected {value}"
                );
            }
        }
    }
}

#[test]
fn seed_6750a4_matches_documented_material_values() {
    let roles = md3::role_map("#6750A4", false).expect("light roles");
    assert_eq!(roles.get("primary").map(String::as_str), Some("#65558f"));
    assert_eq!(
        roles.get("primary-container").map(String::as_str),
        Some("#e9ddff")
    );
    assert_eq!(
        roles.get("surface-container-high").map(String::as_str),
        Some("#ece6ee")
    );
    assert_eq!(roles.get("on-surface").map(String::as_str), Some("#1d1b20"));
    let dark = md3::role_map("#6750A4", true).expect("dark roles");
    assert_eq!(dark.get("primary").map(String::as_str), Some("#cfbdfe"));
    assert_eq!(dark.get("on-primary").map(String::as_str), Some("#36275d"));
}

#[test]
fn shadcn_names_are_mapped_onto_md3_roles() {
    let tokens = md3::full_tokens_json("#6750A4").expect("tokens");
    let light = &tokens["shadcn"]["light"];
    let md3_light = &tokens["md3"]["light"];
    for (shadcn, md3_role) in [
        ("background", "surface"),
        ("foreground", "on-surface"),
        ("primary", "primary"),
        ("primary-foreground", "on-primary"),
        ("secondary", "secondary"),
        ("secondary-foreground", "on-secondary"),
        ("muted", "surface-container-high"),
        ("muted-foreground", "on-surface-variant"),
        ("accent", "secondary-container"),
        ("accent-foreground", "on-secondary-container"),
        ("destructive", "error"),
        ("border", "outline-variant"),
        ("input", "outline"),
        ("ring", "primary"),
        ("chart-1", "primary"),
        ("sidebar", "surface-container-low"),
        ("sidebar-ring", "primary"),
    ] {
        assert_eq!(
            light.get(shadcn),
            md3_light.get(md3_role),
            "shadcn {shadcn} should map to MD3 {md3_role}"
        );
    }
    let theme = md3::theme_json_value("#6750A4").expect("theme value");
    let light_theme = theme["cssVars"]["light"].as_object().expect("light vars");
    for key in [
        "primary",
        "on-primary",
        "primary-container",
        "surface-container-high",
        "outline-variant",
        "inverse-primary",
        "scrim",
        "shadow",
        "foreground",
        "primary-foreground",
        "destructive",
        "sidebar-ring",
        "chart-5",
    ] {
        assert!(
            light_theme.contains_key(key),
            "NSH theme light is missing {key}"
        );
    }
    assert!(theme["cssVars"]["dark"].get("primary").is_some());
    assert_eq!(theme["cssVars"]["theme"]["radius"], "0.75rem");
}

#[test]
fn emits_type_shape_and_motion_tokens() {
    let tokens = md3::full_tokens_json("#6750A4").expect("tokens");
    let typography = tokens["typography"].as_object().expect("typography");
    assert_eq!(typography.len(), 15);
    for name in [
        "display-large",
        "display-medium",
        "display-small",
        "headline-large",
        "headline-medium",
        "headline-small",
        "title-large",
        "title-medium",
        "title-small",
        "body-large",
        "body-medium",
        "body-small",
        "label-large",
        "label-medium",
        "label-small",
    ] {
        let style = typography.get(name).unwrap_or_else(|| panic!("missing {name}"));
        assert!(style["font_size"].is_number());
        assert!(style["line_height"].is_number());
        assert!(style["font_weight"].is_number());
        assert!(style["letter_spacing"].is_number());
    }
    assert_eq!(
        tokens["typography"]["display-large"]["font_size"],
        serde_json::json!(57.0)
    );
    let shape = tokens["shape"].as_object().expect("shape");
    assert_eq!(shape.len(), 7);
    assert_eq!(shape["medium"], serde_json::json!(12.0));
    assert_eq!(shape["extra-large"], serde_json::json!(28.0));
    let motion = &tokens["motion"];
    for scheme in ["standard", "expressive"] {
        for spec in [
            "fast_spatial",
            "default_spatial",
            "slow_spatial",
            "fast_effects",
            "default_effects",
            "slow_effects",
        ] {
            assert_eq!(motion[scheme][spec]["kind"], "spring");
            assert!(motion[scheme][spec]["damping_ratio"].is_number());
            assert!(motion[scheme][spec]["stiffness"].is_number());
        }
    }
    assert_eq!(
        motion["expressive"]["fast_spatial"]["damping_ratio"],
        serde_json::json!(0.6)
    );
    assert_eq!(
        motion["standard"]["default_spatial"]["stiffness"],
        serde_json::json!(700.0)
    );
    assert_eq!(
        motion["standard"]["default_effects"]["damping_ratio"],
        serde_json::json!(1.0)
    );
}

#[test]
fn parses_hex_seeds_and_rejects_bad_input() {
    assert_eq!(md3::parse_hex("#6750A4").unwrap(), 0xff6750a4);
    assert_eq!(md3::parse_hex("#fff").unwrap(), 0xffffffff);
    assert_eq!(md3::parse_hex(" #6750a4 ").unwrap(), 0xff6750a4);
    assert!(md3::parse_hex("6750A4").is_err());
    assert!(md3::parse_hex("#12").is_err());
    assert!(md3::parse_hex("#zzzzzz").is_err());
    assert_eq!(md3::hex_from_argb(0xff6750a4), "#6750a4");
}

#[test]
fn different_seeds_change_the_theme() {
    let a = md3::theme_json("#6750A4").expect("theme a");
    let b = md3::theme_json("#006A6A").expect("theme b");
    assert_ne!(a, b);
    let a: Value = serde_json::from_str(&a).unwrap();
    let b: Value = serde_json::from_str(&b).unwrap();
    assert_ne!(a["cssVars"]["light"]["primary"], b["cssVars"]["light"]["primary"]);
}
