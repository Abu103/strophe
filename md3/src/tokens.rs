//! MD3 token emission: MD3 role names, shadcn/ui mappings for NSH themes,
//! the 15 type styles, the shape scale and the two spring motion schemes.

use serde_json::{Map, Value, json};

use crate::color::{blue_from_argb, green_from_argb, red_from_argb};
use crate::dynamic::{PaletteKind, Role, Scheme};

pub const UPSTREAM_PACKAGE: &str = "@material/material-color-utilities";
pub const UPSTREAM_VERSION: &str = "0.4.0";
pub const UPSTREAM_COMMIT: &str = "eeaf82b8e11bf20f6d8da7c76336575b69e79e01";
pub const UPSTREAM_TARBALL_SHA256: &str =
    "2f0b759749846357dd2d9ce0e1d5e8071e5b51bda24178b3d24ba75afa7f723d";

pub fn parse_hex(text: &str) -> Result<u32, String> {
    let trimmed = text.trim();
    let hex = trimmed
        .strip_prefix('#')
        .ok_or_else(|| format!("seed must start with #: {text:?}"))?;
    let digits: String;
    let hex = match hex.len() {
        3 => {
            digits = hex.chars().flat_map(|c| [c, c]).collect();
            digits.as_str()
        }
        6 | 8 => hex,
        _ => return Err(format!("seed must be #rgb, #rrggbb or #aarrggbb: {text:?}")),
    };
    let value = u32::from_str_radix(hex, 16)
        .map_err(|_| format!("seed is not hexadecimal: {text:?}"))?;
    if hex.len() == 6 {
        Ok(0xff00_0000 | value)
    } else {
        Ok(value)
    }
}

pub fn hex_from_argb(argb: u32) -> String {
    format!(
        "#{:02x}{:02x}{:02x}",
        red_from_argb(argb),
        green_from_argb(argb),
        blue_from_argb(argb)
    )
}

fn roles_hex(scheme: &Scheme) -> Map<String, Value> {
    let mut map = Map::new();
    for (name, argb) in scheme.roles() {
        map.insert(name, Value::String(hex_from_argb(argb)));
    }
    map
}

const SHADCN_MAP: [(&str, Role); 27] = [
    ("background", Role::Surface),
    ("foreground", Role::OnSurface),
    ("card", Role::SurfaceContainerLow),
    ("card-foreground", Role::OnSurface),
    ("popover", Role::SurfaceContainerHigh),
    ("popover-foreground", Role::OnSurface),
    ("primary", Role::Primary),
    ("primary-foreground", Role::OnPrimary),
    ("secondary", Role::Secondary),
    ("secondary-foreground", Role::OnSecondary),
    ("muted", Role::SurfaceContainerHigh),
    ("muted-foreground", Role::OnSurfaceVariant),
    ("accent", Role::SecondaryContainer),
    ("accent-foreground", Role::OnSecondaryContainer),
    ("destructive", Role::Error),
    ("destructive-foreground", Role::OnError),
    ("border", Role::OutlineVariant),
    ("input", Role::Outline),
    ("ring", Role::Primary),
    ("chart-1", Role::Primary),
    ("chart-2", Role::Secondary),
    ("chart-3", Role::Tertiary),
    ("chart-4", Role::Error),
    ("chart-5", Role::PrimaryContainer),
    ("sidebar", Role::SurfaceContainerLow),
    ("sidebar-foreground", Role::OnSurface),
    ("sidebar-primary", Role::Primary),
];

const SHADCN_MAP_MORE: [(&str, Role); 6] = [
    ("sidebar-primary-foreground", Role::OnPrimary),
    ("sidebar-accent", Role::SecondaryContainer),
    ("sidebar-accent-foreground", Role::OnSecondaryContainer),
    ("sidebar-border", Role::OutlineVariant),
    ("sidebar-ring", Role::Primary),
    ("outline", Role::Outline),
];

fn shadcn_hex(scheme: &Scheme) -> Map<String, Value> {
    let mut map = Map::new();
    for (name, role) in SHADCN_MAP.into_iter().chain(SHADCN_MAP_MORE) {
        map.insert(
            name.to_owned(),
            Value::String(hex_from_argb(scheme.color(role))),
        );
    }
    map
}

fn typography() -> Value {
    let styles = [
        ("display-large", 57.0, 64.0, 400, -0.25),
        ("display-medium", 45.0, 52.0, 400, 0.0),
        ("display-small", 36.0, 44.0, 400, 0.0),
        ("headline-large", 32.0, 40.0, 400, 0.0),
        ("headline-medium", 28.0, 36.0, 400, 0.0),
        ("headline-small", 24.0, 32.0, 400, 0.0),
        ("title-large", 22.0, 28.0, 400, 0.0),
        ("title-medium", 16.0, 24.0, 500, 0.15),
        ("title-small", 14.0, 20.0, 500, 0.1),
        ("body-large", 16.0, 24.0, 400, 0.5),
        ("body-medium", 14.0, 20.0, 400, 0.25),
        ("body-small", 12.0, 16.0, 400, 0.4),
        ("label-large", 14.0, 20.0, 500, 0.1),
        ("label-medium", 12.0, 16.0, 500, 0.5),
        ("label-small", 11.0, 16.0, 500, 0.5),
    ];
    let mut map = Map::new();
    for (name, size, line_height, weight, tracking) in styles {
        map.insert(
            name.to_owned(),
            json!({
                "font_size": size,
                "line_height": line_height,
                "font_weight": weight,
                "letter_spacing": tracking,
                "font_family": "font-sans",
            }),
        );
    }
    Value::Object(map)
}

fn shape() -> Value {
    json!({
        "none": 0.0,
        "extra-small": 4.0,
        "small": 8.0,
        "medium": 12.0,
        "large": 16.0,
        "extra-large": 28.0,
        "full": 9999.0
    })
}

fn motion() -> Value {
    let standard = json!({
        "fast_spatial": {"kind": "spring", "damping_ratio": 0.9, "stiffness": 1400.0},
        "default_spatial": {"kind": "spring", "damping_ratio": 0.9, "stiffness": 700.0},
        "slow_spatial": {"kind": "spring", "damping_ratio": 0.9, "stiffness": 300.0},
        "fast_effects": {"kind": "spring", "damping_ratio": 1.0, "stiffness": 3800.0},
        "default_effects": {"kind": "spring", "damping_ratio": 1.0, "stiffness": 1600.0},
        "slow_effects": {"kind": "spring", "damping_ratio": 1.0, "stiffness": 800.0}
    });
    let expressive = json!({
        "fast_spatial": {"kind": "spring", "damping_ratio": 0.6, "stiffness": 800.0},
        "default_spatial": {"kind": "spring", "damping_ratio": 0.8, "stiffness": 380.0},
        "slow_spatial": {"kind": "spring", "damping_ratio": 0.8, "stiffness": 200.0},
        "fast_effects": {"kind": "spring", "damping_ratio": 1.0, "stiffness": 3800.0},
        "default_effects": {"kind": "spring", "damping_ratio": 1.0, "stiffness": 1600.0},
        "slow_effects": {"kind": "spring", "damping_ratio": 1.0, "stiffness": 800.0}
    });
    json!({"standard": standard, "expressive": expressive})
}

fn theme_value(seed: u32) -> Value {
    let light_scheme = Scheme::tonal_spot(seed, false);
    let dark_scheme = Scheme::tonal_spot(seed, true);
    let mut light = roles_hex(&light_scheme);
    for (name, role) in SHADCN_MAP.into_iter().chain(SHADCN_MAP_MORE) {
        if !light.contains_key(name) {
            light.insert(
                name.to_owned(),
                Value::String(hex_from_argb(light_scheme.color(role))),
            );
        }
    }
    let mut dark = roles_hex(&dark_scheme);
    for (name, role) in SHADCN_MAP.into_iter().chain(SHADCN_MAP_MORE) {
        if !dark.contains_key(name) {
            dark.insert(
                name.to_owned(),
                Value::String(hex_from_argb(dark_scheme.color(role))),
            );
        }
    }
    let mut theme = Map::new();
    theme.insert("radius".to_owned(), Value::String("0.75rem".to_owned()));
    theme.insert("radius-sm".to_owned(), Value::String("0.5rem".to_owned()));
    theme.insert("radius-md".to_owned(), Value::String("0.75rem".to_owned()));
    theme.insert("radius-lg".to_owned(), Value::String("1rem".to_owned()));
    theme.insert("radius-xl".to_owned(), Value::String("1.75rem".to_owned()));
    theme.insert("radius-full".to_owned(), Value::String("9999px".to_owned()));
    json!({
        "cssVars": {
            "theme": Value::Object(theme),
            "light": Value::Object(light),
            "dark": Value::Object(dark)
        }
    })
}

/// The NSH theme file object (`{ cssVars: { theme, light, dark } }`) for a
/// seed, with MD3 role names and the shadcn/ui names mapped onto them.
pub fn theme_json_value(seed: &str) -> Result<Value, String> {
    let argb = parse_hex(seed)?;
    Ok(theme_value(argb))
}

/// The NSH theme file as JSON text.
pub fn theme_json(seed: &str) -> Result<String, String> {
    let value = theme_json_value(seed)?;
    serde_json::to_string(&value).map_err(|e| format!("theme JSON encode failed: {e}"))
}

/// MD3 role maps only, light and dark, under their hyphenated MD3 names.
pub fn scheme_json(seed: &str) -> Result<Value, String> {
    let argb = parse_hex(seed)?;
    let light = Scheme::tonal_spot(argb, false);
    let dark = Scheme::tonal_spot(argb, true);
    let mut light_map = roles_hex(&light);
    let mut dark_map = roles_hex(&dark);
    for (name, role) in SHADCN_MAP.into_iter().chain(SHADCN_MAP_MORE) {
        if !light_map.contains_key(name) {
            light_map.insert(
                name.to_owned(),
                Value::String(hex_from_argb(light.color(role))),
            );
        }
        if !dark_map.contains_key(name) {
            dark_map.insert(
                name.to_owned(),
                Value::String(hex_from_argb(dark.color(role))),
            );
        }
    }
    Ok(json!({
        "seed": hex_from_argb(argb),
        "upstream": {
            "package": UPSTREAM_PACKAGE,
            "version": UPSTREAM_VERSION,
            "commit": UPSTREAM_COMMIT,
            "tarball_sha256": UPSTREAM_TARBALL_SHA256,
        },
        "light": Value::Object(light_map),
        "dark": Value::Object(dark_map)
    }))
}

/// The complete token document: light/dark roles, shadcn mappings, NSH theme
/// file, typography, shape and motion.
pub fn full_tokens_json(seed: &str) -> Result<Value, String> {
    let argb = parse_hex(seed)?;
    let light = Scheme::tonal_spot(argb, false);
    let dark = Scheme::tonal_spot(argb, true);
    let light_roles = roles_hex(&light);
    let dark_roles = roles_hex(&dark);
    let light_shadcn = shadcn_hex(&light);
    let dark_shadcn = shadcn_hex(&dark);
    Ok(json!({
        "seed": hex_from_argb(argb),
        "upstream": {
            "package": UPSTREAM_PACKAGE,
            "version": UPSTREAM_VERSION,
            "commit": UPSTREAM_COMMIT,
            "tarball_sha256": UPSTREAM_TARBALL_SHA256,
        },
        "md3": {"light": Value::Object(light_roles), "dark": Value::Object(dark_roles)},
        "shadcn": {"light": Value::Object(light_shadcn), "dark": Value::Object(dark_shadcn)},
        "theme": theme_value(argb),
        "typography": typography(),
        "shape": shape(),
        "motion": motion()
    }))
}

/// The MD3 and shadcn role values for one appearance, for read-back tests.
pub fn role_map(seed: &str, dark: bool) -> Result<std::collections::BTreeMap<String, String>, String> {
    let argb = parse_hex(seed)?;
    let scheme = Scheme::tonal_spot(argb, dark);
    let mut out = std::collections::BTreeMap::new();
    for (name, value) in scheme.roles() {
        out.insert(name, hex_from_argb(value));
    }
    for (name, role) in SHADCN_MAP.into_iter().chain(SHADCN_MAP_MORE) {
        out.entry(name.to_owned())
            .or_insert_with(|| hex_from_argb(scheme.color(role)));
    }
    Ok(out)
}

/// Palette kind helper for tests and tools that inspect palette key colors.
pub fn palette_key_color(seed: &str, kind: &str, dark: bool) -> Result<String, String> {
    let argb = parse_hex(seed)?;
    let scheme = Scheme::tonal_spot(argb, dark);
    let kind = match kind {
        "primary" => PaletteKind::Primary,
        "secondary" => PaletteKind::Secondary,
        "tertiary" => PaletteKind::Tertiary,
        "neutral" => PaletteKind::Neutral,
        "neutral-variant" => PaletteKind::NeutralVariant,
        "error" => PaletteKind::Error,
        other => return Err(format!("unknown palette {other:?}")),
    };
    Ok(hex_from_argb(scheme.key_color(kind)))
}
