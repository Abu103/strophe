//! Material Dynamic Colors for the TonalSpot variant, 2021 spec, standard
//! contrast (contrast level 0), ported from material-color-utilities 0.4.0
//! (dynamiccolor/dynamic_scheme.ts, color_spec_2021.ts, color_spec.ts).

use std::collections::BTreeMap;

use crate::color::{
    clamp_double, contrast_darker_safe, contrast_darker_unsafe, contrast_lighter_safe,
    contrast_lighter_unsafe, ratio_of_tones,
};
use crate::hct::{fix_if_disliked, Hct};
use crate::palette::TonalPalette;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(crate) enum PaletteKind {
    Primary,
    Secondary,
    Tertiary,
    Neutral,
    NeutralVariant,
    Error,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(crate) enum Role {
    Background,
    OnBackground,
    Surface,
    SurfaceDim,
    SurfaceBright,
    SurfaceContainerLowest,
    SurfaceContainerLow,
    SurfaceContainer,
    SurfaceContainerHigh,
    SurfaceContainerHighest,
    OnSurface,
    SurfaceVariant,
    OnSurfaceVariant,
    InverseSurface,
    InverseOnSurface,
    Outline,
    OutlineVariant,
    Shadow,
    Scrim,
    SurfaceTint,
    Primary,
    OnPrimary,
    PrimaryContainer,
    OnPrimaryContainer,
    InversePrimary,
    PrimaryFixed,
    PrimaryFixedDim,
    OnPrimaryFixed,
    OnPrimaryFixedVariant,
    Secondary,
    OnSecondary,
    SecondaryContainer,
    OnSecondaryContainer,
    SecondaryFixed,
    SecondaryFixedDim,
    OnSecondaryFixed,
    OnSecondaryFixedVariant,
    Tertiary,
    OnTertiary,
    TertiaryContainer,
    OnTertiaryContainer,
    TertiaryFixed,
    TertiaryFixedDim,
    OnTertiaryFixed,
    OnTertiaryFixedVariant,
    Error,
    OnError,
    ErrorContainer,
    OnErrorContainer,
}

impl Role {
    pub(crate) fn as_str(self) -> &'static str {
        match self {
            Role::Background => "background",
            Role::OnBackground => "on-background",
            Role::Surface => "surface",
            Role::SurfaceDim => "surface-dim",
            Role::SurfaceBright => "surface-bright",
            Role::SurfaceContainerLowest => "surface-container-lowest",
            Role::SurfaceContainerLow => "surface-container-low",
            Role::SurfaceContainer => "surface-container",
            Role::SurfaceContainerHigh => "surface-container-high",
            Role::SurfaceContainerHighest => "surface-container-highest",
            Role::OnSurface => "on-surface",
            Role::SurfaceVariant => "surface-variant",
            Role::OnSurfaceVariant => "on-surface-variant",
            Role::InverseSurface => "inverse-surface",
            Role::InverseOnSurface => "inverse-on-surface",
            Role::Outline => "outline",
            Role::OutlineVariant => "outline-variant",
            Role::Shadow => "shadow",
            Role::Scrim => "scrim",
            Role::SurfaceTint => "surface-tint",
            Role::Primary => "primary",
            Role::OnPrimary => "on-primary",
            Role::PrimaryContainer => "primary-container",
            Role::OnPrimaryContainer => "on-primary-container",
            Role::InversePrimary => "inverse-primary",
            Role::PrimaryFixed => "primary-fixed",
            Role::PrimaryFixedDim => "primary-fixed-dim",
            Role::OnPrimaryFixed => "on-primary-fixed",
            Role::OnPrimaryFixedVariant => "on-primary-fixed-variant",
            Role::Secondary => "secondary",
            Role::OnSecondary => "on-secondary",
            Role::SecondaryContainer => "secondary-container",
            Role::OnSecondaryContainer => "on-secondary-container",
            Role::SecondaryFixed => "secondary-fixed",
            Role::SecondaryFixedDim => "secondary-fixed-dim",
            Role::OnSecondaryFixed => "on-secondary-fixed",
            Role::OnSecondaryFixedVariant => "on-secondary-fixed-variant",
            Role::Tertiary => "tertiary",
            Role::OnTertiary => "on-tertiary",
            Role::TertiaryContainer => "tertiary-container",
            Role::OnTertiaryContainer => "on-tertiary-container",
            Role::TertiaryFixed => "tertiary-fixed",
            Role::TertiaryFixedDim => "tertiary-fixed-dim",
            Role::OnTertiaryFixed => "on-tertiary-fixed",
            Role::OnTertiaryFixedVariant => "on-tertiary-fixed-variant",
            Role::Error => "error",
            Role::OnError => "on-error",
            Role::ErrorContainer => "error-container",
            Role::OnErrorContainer => "on-error-container",
        }
    }
}

pub(crate) const ALL_ROLES: [Role; 49] = [
    Role::Background,
    Role::OnBackground,
    Role::Surface,
    Role::SurfaceDim,
    Role::SurfaceBright,
    Role::SurfaceContainerLowest,
    Role::SurfaceContainerLow,
    Role::SurfaceContainer,
    Role::SurfaceContainerHigh,
    Role::SurfaceContainerHighest,
    Role::OnSurface,
    Role::SurfaceVariant,
    Role::OnSurfaceVariant,
    Role::InverseSurface,
    Role::InverseOnSurface,
    Role::Outline,
    Role::OutlineVariant,
    Role::Shadow,
    Role::Scrim,
    Role::SurfaceTint,
    Role::Primary,
    Role::OnPrimary,
    Role::PrimaryContainer,
    Role::OnPrimaryContainer,
    Role::InversePrimary,
    Role::PrimaryFixed,
    Role::PrimaryFixedDim,
    Role::OnPrimaryFixed,
    Role::OnPrimaryFixedVariant,
    Role::Secondary,
    Role::OnSecondary,
    Role::SecondaryContainer,
    Role::OnSecondaryContainer,
    Role::SecondaryFixed,
    Role::SecondaryFixedDim,
    Role::OnSecondaryFixed,
    Role::OnSecondaryFixedVariant,
    Role::Tertiary,
    Role::OnTertiary,
    Role::TertiaryContainer,
    Role::OnTertiaryContainer,
    Role::TertiaryFixed,
    Role::TertiaryFixedDim,
    Role::OnTertiaryFixed,
    Role::OnTertiaryFixedVariant,
    Role::Error,
    Role::OnError,
    Role::ErrorContainer,
    Role::OnErrorContainer,
];

#[derive(Clone, Copy, Debug)]
enum Bg {
    Role(Role),
    HighestSurface,
}

#[derive(Clone, Copy, Debug)]
enum Polarity {
    Nearer,
    Lighter,
    Darker,
}

#[derive(Clone, Copy, Debug)]
struct ToneDeltaPairSpec {
    role_a: Role,
    role_b: Role,
    delta: f64,
    polarity: Polarity,
    stay_together: bool,
}

#[derive(Clone, Copy, Debug)]
struct RoleSpec {
    palette: PaletteKind,
    is_background: bool,
    background: Option<Bg>,
    second_background: Option<Role>,
    contrast_curve: Option<[f64; 4]>,
    tone_delta_pair: Option<ToneDeltaPairSpec>,
}

#[derive(Clone, Debug)]
pub(crate) struct Scheme {
    pub is_dark: bool,
    pub source_hct: Hct,
    pub primary_palette: TonalPalette,
    pub secondary_palette: TonalPalette,
    pub tertiary_palette: TonalPalette,
    pub neutral_palette: TonalPalette,
    pub neutral_variant_palette: TonalPalette,
    pub error_palette: TonalPalette,
}

impl Scheme {
    pub(crate) fn tonal_spot(seed_argb: u32, is_dark: bool) -> Self {
        let source_hct = Hct::from_int(seed_argb);
        let hue = source_hct.hue;
        Scheme {
            is_dark,
            source_hct,
            primary_palette: TonalPalette::from_hue_and_chroma(hue, 36.0),
            secondary_palette: TonalPalette::from_hue_and_chroma(hue, 16.0),
            tertiary_palette: TonalPalette::from_hue_and_chroma(
                crate::color::sanitize_degrees_double(hue + 60.0),
                24.0,
            ),
            neutral_palette: TonalPalette::from_hue_and_chroma(hue, 6.0),
            neutral_variant_palette: TonalPalette::from_hue_and_chroma(hue, 8.0),
            error_palette: TonalPalette::from_hue_and_chroma(25.0, 84.0),
        }
    }

    pub(crate) fn palette(&self, kind: PaletteKind) -> &TonalPalette {
        match kind {
            PaletteKind::Primary => &self.primary_palette,
            PaletteKind::Secondary => &self.secondary_palette,
            PaletteKind::Tertiary => &self.tertiary_palette,
            PaletteKind::Neutral => &self.neutral_palette,
            PaletteKind::NeutralVariant => &self.neutral_variant_palette,
            PaletteKind::Error => &self.error_palette,
        }
    }

    pub(crate) fn color(&self, role: Role) -> u32 {
        let tone = resolve_tone(role, self);
        let spec = role_spec(role);
        self.palette(spec.palette).get_hct(tone).to_int()
    }

    pub(crate) fn key_color(&self, kind: PaletteKind) -> u32 {
        let palette = self.palette(kind);
        palette.get_hct(palette.key_color.tone).to_int()
    }

    pub(crate) fn roles(&self) -> BTreeMap<String, u32> {
        let mut map = BTreeMap::new();
        for role in ALL_ROLES {
            map.insert(role.as_str().to_owned(), self.color(role));
        }
        for (kind, name) in [
            (PaletteKind::Primary, "primary-palette-key-color"),
            (PaletteKind::Secondary, "secondary-palette-key-color"),
            (PaletteKind::Tertiary, "tertiary-palette-key-color"),
            (PaletteKind::Neutral, "neutral-palette-key-color"),
            (
                PaletteKind::NeutralVariant,
                "neutral-variant-palette-key-color",
            ),
            (PaletteKind::Error, "error-palette-key-color"),
        ] {
            map.insert(name.to_owned(), self.key_color(kind));
        }
        map
    }
}

const CURVE_3: [f64; 4] = [3.0, 3.0, 4.5, 7.0];
const CURVE_45: [f64; 4] = [4.5, 7.0, 11.0, 21.0];
const CURVE_3B: [f64; 4] = [3.0, 4.5, 7.0, 11.0];
const CURVE_OUTLINE: [f64; 4] = [1.5, 3.0, 4.5, 7.0];
const CURVE_OUTLINE_VARIANT: [f64; 4] = [1.0, 1.0, 3.0, 4.5];
const CURVE_ACTION: [f64; 4] = [3.0, 4.5, 7.0, 7.0];
const CURVE_CONTAINER: [f64; 4] = [1.0, 1.0, 3.0, 4.5];

fn role_spec(role: Role) -> RoleSpec {
    let bg = Some(Bg::HighestSurface);
    let curve = |c: [f64; 4]| Some(c);
    match role {
        Role::Background => RoleSpec {
            palette: PaletteKind::Neutral,
            is_background: true,
            background: None,
            second_background: None,
            contrast_curve: None,
            tone_delta_pair: None,
        },
        Role::OnBackground => RoleSpec {
            palette: PaletteKind::Neutral,
            is_background: false,
            background: Some(Bg::Role(Role::Background)),
            second_background: None,
            contrast_curve: curve(CURVE_3),
            tone_delta_pair: None,
        },
        Role::Surface => RoleSpec {
            palette: PaletteKind::Neutral,
            is_background: true,
            background: None,
            second_background: None,
            contrast_curve: None,
            tone_delta_pair: None,
        },
        Role::SurfaceDim | Role::SurfaceBright | Role::SurfaceContainerLowest
        | Role::SurfaceContainerLow | Role::SurfaceContainer | Role::SurfaceContainerHigh
        | Role::SurfaceContainerHighest | Role::SurfaceVariant | Role::SurfaceTint => RoleSpec {
            palette: if role == Role::SurfaceTint {
                PaletteKind::Primary
            } else if role == Role::SurfaceVariant {
                PaletteKind::NeutralVariant
            } else {
                PaletteKind::Neutral
            },
            is_background: true,
            background: None,
            second_background: None,
            contrast_curve: None,
            tone_delta_pair: None,
        },
        Role::OnSurface => RoleSpec {
            palette: PaletteKind::Neutral,
            is_background: false,
            background: bg,
            second_background: None,
            contrast_curve: curve(CURVE_45),
            tone_delta_pair: None,
        },
        Role::OnSurfaceVariant => RoleSpec {
            palette: PaletteKind::NeutralVariant,
            is_background: false,
            background: bg,
            second_background: None,
            contrast_curve: curve(CURVE_3B),
            tone_delta_pair: None,
        },
        Role::InverseSurface => RoleSpec {
            palette: PaletteKind::Neutral,
            is_background: true,
            background: None,
            second_background: None,
            contrast_curve: None,
            tone_delta_pair: None,
        },
        Role::InverseOnSurface => RoleSpec {
            palette: PaletteKind::Neutral,
            is_background: false,
            background: Some(Bg::Role(Role::InverseSurface)),
            second_background: None,
            contrast_curve: curve(CURVE_45),
            tone_delta_pair: None,
        },
        Role::Outline => RoleSpec {
            palette: PaletteKind::NeutralVariant,
            is_background: false,
            background: bg,
            second_background: None,
            contrast_curve: curve(CURVE_OUTLINE),
            tone_delta_pair: None,
        },
        Role::OutlineVariant => RoleSpec {
            palette: PaletteKind::NeutralVariant,
            is_background: false,
            background: bg,
            second_background: None,
            contrast_curve: curve(CURVE_OUTLINE_VARIANT),
            tone_delta_pair: None,
        },
        Role::Shadow | Role::Scrim => RoleSpec {
            palette: PaletteKind::Neutral,
            is_background: false,
            background: None,
            second_background: None,
            contrast_curve: None,
            tone_delta_pair: None,
        },
        Role::Primary => RoleSpec {
            palette: PaletteKind::Primary,
            is_background: true,
            background: bg,
            second_background: None,
            contrast_curve: curve(CURVE_ACTION),
            tone_delta_pair: Some(ToneDeltaPairSpec {
                role_a: Role::PrimaryContainer,
                role_b: Role::Primary,
                delta: 10.0,
                polarity: Polarity::Nearer,
                stay_together: false,
            }),
        },
        Role::OnPrimary => RoleSpec {
            palette: PaletteKind::Primary,
            is_background: false,
            background: Some(Bg::Role(Role::Primary)),
            second_background: None,
            contrast_curve: curve(CURVE_45),
            tone_delta_pair: None,
        },
        Role::PrimaryContainer => RoleSpec {
            palette: PaletteKind::Primary,
            is_background: true,
            background: bg,
            second_background: None,
            contrast_curve: curve(CURVE_CONTAINER),
            tone_delta_pair: Some(ToneDeltaPairSpec {
                role_a: Role::PrimaryContainer,
                role_b: Role::Primary,
                delta: 10.0,
                polarity: Polarity::Nearer,
                stay_together: false,
            }),
        },
        Role::OnPrimaryContainer => RoleSpec {
            palette: PaletteKind::Primary,
            is_background: false,
            background: Some(Bg::Role(Role::PrimaryContainer)),
            second_background: None,
            contrast_curve: curve(CURVE_3B),
            tone_delta_pair: None,
        },
        Role::InversePrimary => RoleSpec {
            palette: PaletteKind::Primary,
            is_background: false,
            background: Some(Bg::Role(Role::InverseSurface)),
            second_background: None,
            contrast_curve: curve(CURVE_ACTION),
            tone_delta_pair: None,
        },
        Role::PrimaryFixed | Role::PrimaryFixedDim => RoleSpec {
            palette: PaletteKind::Primary,
            is_background: true,
            background: bg,
            second_background: None,
            contrast_curve: curve(CURVE_CONTAINER),
            tone_delta_pair: Some(ToneDeltaPairSpec {
                role_a: Role::PrimaryFixed,
                role_b: Role::PrimaryFixedDim,
                delta: 10.0,
                polarity: Polarity::Lighter,
                stay_together: true,
            }),
        },
        Role::OnPrimaryFixed => RoleSpec {
            palette: PaletteKind::Primary,
            is_background: false,
            background: Some(Bg::Role(Role::PrimaryFixedDim)),
            second_background: Some(Role::PrimaryFixed),
            contrast_curve: curve(CURVE_45),
            tone_delta_pair: None,
        },
        Role::OnPrimaryFixedVariant => RoleSpec {
            palette: PaletteKind::Primary,
            is_background: false,
            background: Some(Bg::Role(Role::PrimaryFixedDim)),
            second_background: Some(Role::PrimaryFixed),
            contrast_curve: curve(CURVE_3B),
            tone_delta_pair: None,
        },
        Role::Secondary => RoleSpec {
            palette: PaletteKind::Secondary,
            is_background: true,
            background: bg,
            second_background: None,
            contrast_curve: curve(CURVE_ACTION),
            tone_delta_pair: Some(ToneDeltaPairSpec {
                role_a: Role::SecondaryContainer,
                role_b: Role::Secondary,
                delta: 10.0,
                polarity: Polarity::Nearer,
                stay_together: false,
            }),
        },
        Role::OnSecondary => RoleSpec {
            palette: PaletteKind::Secondary,
            is_background: false,
            background: Some(Bg::Role(Role::Secondary)),
            second_background: None,
            contrast_curve: curve(CURVE_45),
            tone_delta_pair: None,
        },
        Role::SecondaryContainer => RoleSpec {
            palette: PaletteKind::Secondary,
            is_background: true,
            background: bg,
            second_background: None,
            contrast_curve: curve(CURVE_CONTAINER),
            tone_delta_pair: Some(ToneDeltaPairSpec {
                role_a: Role::SecondaryContainer,
                role_b: Role::Secondary,
                delta: 10.0,
                polarity: Polarity::Nearer,
                stay_together: false,
            }),
        },
        Role::OnSecondaryContainer => RoleSpec {
            palette: PaletteKind::Secondary,
            is_background: false,
            background: Some(Bg::Role(Role::SecondaryContainer)),
            second_background: None,
            contrast_curve: curve(CURVE_3B),
            tone_delta_pair: None,
        },
        Role::SecondaryFixed | Role::SecondaryFixedDim => RoleSpec {
            palette: PaletteKind::Secondary,
            is_background: true,
            background: bg,
            second_background: None,
            contrast_curve: curve(CURVE_CONTAINER),
            tone_delta_pair: Some(ToneDeltaPairSpec {
                role_a: Role::SecondaryFixed,
                role_b: Role::SecondaryFixedDim,
                delta: 10.0,
                polarity: Polarity::Lighter,
                stay_together: true,
            }),
        },
        Role::OnSecondaryFixed => RoleSpec {
            palette: PaletteKind::Secondary,
            is_background: false,
            background: Some(Bg::Role(Role::SecondaryFixedDim)),
            second_background: Some(Role::SecondaryFixed),
            contrast_curve: curve(CURVE_45),
            tone_delta_pair: None,
        },
        Role::OnSecondaryFixedVariant => RoleSpec {
            palette: PaletteKind::Secondary,
            is_background: false,
            background: Some(Bg::Role(Role::SecondaryFixedDim)),
            second_background: Some(Role::SecondaryFixed),
            contrast_curve: curve(CURVE_3B),
            tone_delta_pair: None,
        },
        Role::Tertiary => RoleSpec {
            palette: PaletteKind::Tertiary,
            is_background: true,
            background: bg,
            second_background: None,
            contrast_curve: curve(CURVE_ACTION),
            tone_delta_pair: Some(ToneDeltaPairSpec {
                role_a: Role::TertiaryContainer,
                role_b: Role::Tertiary,
                delta: 10.0,
                polarity: Polarity::Nearer,
                stay_together: false,
            }),
        },
        Role::OnTertiary => RoleSpec {
            palette: PaletteKind::Tertiary,
            is_background: false,
            background: Some(Bg::Role(Role::Tertiary)),
            second_background: None,
            contrast_curve: curve(CURVE_45),
            tone_delta_pair: None,
        },
        Role::TertiaryContainer => RoleSpec {
            palette: PaletteKind::Tertiary,
            is_background: true,
            background: bg,
            second_background: None,
            contrast_curve: curve(CURVE_CONTAINER),
            tone_delta_pair: Some(ToneDeltaPairSpec {
                role_a: Role::TertiaryContainer,
                role_b: Role::Tertiary,
                delta: 10.0,
                polarity: Polarity::Nearer,
                stay_together: false,
            }),
        },
        Role::OnTertiaryContainer => RoleSpec {
            palette: PaletteKind::Tertiary,
            is_background: false,
            background: Some(Bg::Role(Role::TertiaryContainer)),
            second_background: None,
            contrast_curve: curve(CURVE_3B),
            tone_delta_pair: None,
        },
        Role::TertiaryFixed | Role::TertiaryFixedDim => RoleSpec {
            palette: PaletteKind::Tertiary,
            is_background: true,
            background: bg,
            second_background: None,
            contrast_curve: curve(CURVE_CONTAINER),
            tone_delta_pair: Some(ToneDeltaPairSpec {
                role_a: Role::TertiaryFixed,
                role_b: Role::TertiaryFixedDim,
                delta: 10.0,
                polarity: Polarity::Lighter,
                stay_together: true,
            }),
        },
        Role::OnTertiaryFixed => RoleSpec {
            palette: PaletteKind::Tertiary,
            is_background: false,
            background: Some(Bg::Role(Role::TertiaryFixedDim)),
            second_background: Some(Role::TertiaryFixed),
            contrast_curve: curve(CURVE_45),
            tone_delta_pair: None,
        },
        Role::OnTertiaryFixedVariant => RoleSpec {
            palette: PaletteKind::Tertiary,
            is_background: false,
            background: Some(Bg::Role(Role::TertiaryFixedDim)),
            second_background: Some(Role::TertiaryFixed),
            contrast_curve: curve(CURVE_3B),
            tone_delta_pair: None,
        },
        Role::Error => RoleSpec {
            palette: PaletteKind::Error,
            is_background: true,
            background: bg,
            second_background: None,
            contrast_curve: curve(CURVE_ACTION),
            tone_delta_pair: Some(ToneDeltaPairSpec {
                role_a: Role::ErrorContainer,
                role_b: Role::Error,
                delta: 10.0,
                polarity: Polarity::Nearer,
                stay_together: false,
            }),
        },
        Role::OnError => RoleSpec {
            palette: PaletteKind::Error,
            is_background: false,
            background: Some(Bg::Role(Role::Error)),
            second_background: None,
            contrast_curve: curve(CURVE_45),
            tone_delta_pair: None,
        },
        Role::ErrorContainer => RoleSpec {
            palette: PaletteKind::Error,
            is_background: true,
            background: bg,
            second_background: None,
            contrast_curve: curve(CURVE_CONTAINER),
            tone_delta_pair: Some(ToneDeltaPairSpec {
                role_a: Role::ErrorContainer,
                role_b: Role::Error,
                delta: 10.0,
                polarity: Polarity::Nearer,
                stay_together: false,
            }),
        },
        Role::OnErrorContainer => RoleSpec {
            palette: PaletteKind::Error,
            is_background: false,
            background: Some(Bg::Role(Role::ErrorContainer)),
            second_background: None,
            contrast_curve: curve(CURVE_3B),
            tone_delta_pair: None,
        },
    }
}

fn base_tone(role: Role, is_dark: bool) -> f64 {
    match role {
        Role::Background | Role::Surface => {
            if is_dark { 6.0 } else { 98.0 }
        }
        Role::OnBackground | Role::OnSurface => {
            if is_dark { 90.0 } else { 10.0 }
        }
        Role::SurfaceDim => {
            if is_dark { 6.0 } else { 87.0 }
        }
        Role::SurfaceBright => {
            if is_dark { 24.0 } else { 98.0 }
        }
        Role::SurfaceContainerLowest => {
            if is_dark { 4.0 } else { 100.0 }
        }
        Role::SurfaceContainerLow => {
            if is_dark { 10.0 } else { 96.0 }
        }
        Role::SurfaceContainer => {
            if is_dark { 12.0 } else { 94.0 }
        }
        Role::SurfaceContainerHigh => {
            if is_dark { 17.0 } else { 92.0 }
        }
        Role::SurfaceContainerHighest => {
            if is_dark { 22.0 } else { 90.0 }
        }
        Role::SurfaceVariant => {
            if is_dark { 30.0 } else { 90.0 }
        }
        Role::OnSurfaceVariant => {
            if is_dark { 80.0 } else { 30.0 }
        }
        Role::InverseSurface => {
            if is_dark { 90.0 } else { 20.0 }
        }
        Role::InverseOnSurface => {
            if is_dark { 20.0 } else { 95.0 }
        }
        Role::Outline => {
            if is_dark { 60.0 } else { 50.0 }
        }
        Role::OutlineVariant => {
            if is_dark { 30.0 } else { 80.0 }
        }
        Role::Shadow | Role::Scrim => 0.0,
        Role::SurfaceTint => {
            if is_dark { 80.0 } else { 40.0 }
        }
        Role::Primary => {
            if is_dark { 80.0 } else { 40.0 }
        }
        Role::OnPrimary => {
            if is_dark { 20.0 } else { 100.0 }
        }
        Role::PrimaryContainer => {
            if is_dark { 30.0 } else { 90.0 }
        }
        Role::OnPrimaryContainer => {
            if is_dark { 90.0 } else { 30.0 }
        }
        Role::InversePrimary => {
            if is_dark { 40.0 } else { 80.0 }
        }
        Role::PrimaryFixed => 90.0,
        Role::PrimaryFixedDim => 80.0,
        Role::OnPrimaryFixed => 10.0,
        Role::OnPrimaryFixedVariant => 30.0,
        Role::Secondary => {
            if is_dark { 80.0 } else { 40.0 }
        }
        Role::OnSecondary => {
            if is_dark { 20.0 } else { 100.0 }
        }
        Role::SecondaryContainer => {
            if is_dark { 30.0 } else { 90.0 }
        }
        Role::OnSecondaryContainer => {
            if is_dark { 90.0 } else { 30.0 }
        }
        Role::SecondaryFixed => 90.0,
        Role::SecondaryFixedDim => 80.0,
        Role::OnSecondaryFixed => 10.0,
        Role::OnSecondaryFixedVariant => 30.0,
        Role::Tertiary => {
            if is_dark { 80.0 } else { 40.0 }
        }
        Role::OnTertiary => {
            if is_dark { 20.0 } else { 100.0 }
        }
        Role::TertiaryContainer => {
            if is_dark { 30.0 } else { 90.0 }
        }
        Role::OnTertiaryContainer => {
            if is_dark { 90.0 } else { 30.0 }
        }
        Role::TertiaryFixed => 90.0,
        Role::TertiaryFixedDim => 80.0,
        Role::OnTertiaryFixed => 10.0,
        Role::OnTertiaryFixedVariant => 30.0,
        Role::Error => {
            if is_dark { 80.0 } else { 40.0 }
        }
        Role::OnError => {
            if is_dark { 20.0 } else { 100.0 }
        }
        Role::ErrorContainer => {
            if is_dark { 30.0 } else { 90.0 }
        }
        Role::OnErrorContainer => {
            if is_dark { 90.0 } else { 30.0 }
        }
    }
}

fn curve_get(curve: [f64; 4], contrast_level: f64) -> f64 {
    if contrast_level <= -1.0 {
        curve[0]
    } else if contrast_level < 0.0 {
        crate::color::lerp(curve[0], curve[1], contrast_level + 1.0)
    } else if contrast_level < 0.5 {
        crate::color::lerp(curve[1], curve[2], contrast_level / 0.5)
    } else if contrast_level < 1.0 {
        crate::color::lerp(curve[2], curve[3], (contrast_level - 0.5) / 0.5)
    } else {
        curve[3]
    }
}

fn tone_prefers_light_foreground(tone: f64) -> bool {
    tone.round() < 60.0
}

fn foreground_tone(bg_tone: f64, ratio: f64) -> f64 {
    let lighter_tone = contrast_lighter_unsafe(bg_tone, ratio);
    let darker_tone = contrast_darker_unsafe(bg_tone, ratio);
    let lighter_ratio = ratio_of_tones(lighter_tone, bg_tone);
    let darker_ratio = ratio_of_tones(darker_tone, bg_tone);
    let prefer_lighter = tone_prefers_light_foreground(bg_tone);
    if prefer_lighter {
        let negligible_difference = (lighter_ratio - darker_ratio).abs() < 0.1
            && lighter_ratio < ratio
            && darker_ratio < ratio;
        if lighter_ratio >= ratio || lighter_ratio >= darker_ratio || negligible_difference {
            lighter_tone
        } else {
            darker_tone
        }
    } else if darker_ratio >= ratio || darker_ratio >= lighter_ratio {
        darker_tone
    } else {
        lighter_tone
    }
}

fn resolve_bg_tone(bg: Bg, scheme: &Scheme) -> f64 {
    match bg {
        Bg::Role(role) => resolve_tone(role, scheme),
        Bg::HighestSurface => {
            let role = if scheme.is_dark {
                Role::SurfaceBright
            } else {
                Role::SurfaceDim
            };
            resolve_tone(role, scheme)
        }
    }
}

fn resolve_tone(role: Role, scheme: &Scheme) -> f64 {
    let spec = role_spec(role);
    let contrast_level = 0.0;
    if let Some(pair) = spec.tone_delta_pair {
        let a_is_nearer = match pair.polarity {
            Polarity::Nearer => true,
            Polarity::Lighter => !scheme.is_dark,
            Polarity::Darker => scheme.is_dark,
        };
        let nearer = if a_is_nearer {
            pair.role_a
        } else {
            pair.role_b
        };
        let farther = if a_is_nearer {
            pair.role_b
        } else {
            pair.role_a
        };
        let am_nearer = role == nearer;
        let expansion_dir = if scheme.is_dark { 1.0 } else { -1.0 };
        let mut n_tone = base_tone(nearer, scheme.is_dark);
        let mut f_tone = base_tone(farther, scheme.is_dark);
        let near_spec = role_spec(nearer);
        let far_spec = role_spec(farther);
        if let (Some(bg), Some(n_curve), Some(f_curve)) = (
            spec.background,
            near_spec.contrast_curve,
            far_spec.contrast_curve,
        ) {
            let bg_tone = resolve_bg_tone(bg, scheme);
            let n_contrast = curve_get(n_curve, contrast_level);
            let f_contrast = curve_get(f_curve, contrast_level);
            if ratio_of_tones(bg_tone, n_tone) < n_contrast {
                n_tone = foreground_tone(bg_tone, n_contrast);
            }
            if ratio_of_tones(bg_tone, f_tone) < f_contrast {
                f_tone = foreground_tone(bg_tone, f_contrast);
            }
        }
        if (f_tone - n_tone) * expansion_dir < pair.delta {
            f_tone = clamp_double(0.0, 100.0, n_tone + pair.delta * expansion_dir);
            if (f_tone - n_tone) * expansion_dir < pair.delta {
                n_tone = clamp_double(0.0, 100.0, f_tone - pair.delta * expansion_dir);
            }
        }
        if (50.0..60.0).contains(&n_tone) {
            if expansion_dir > 0.0 {
                n_tone = 60.0;
                f_tone = f_tone.max(n_tone + pair.delta * expansion_dir);
            } else {
                n_tone = 49.0;
                f_tone = f_tone.min(n_tone + pair.delta * expansion_dir);
            }
        } else if (50.0..60.0).contains(&f_tone) {
            if pair.stay_together {
                if expansion_dir > 0.0 {
                    n_tone = 60.0;
                    f_tone = f_tone.max(n_tone + pair.delta * expansion_dir);
                } else {
                    n_tone = 49.0;
                    f_tone = f_tone.min(n_tone + pair.delta * expansion_dir);
                }
            } else if expansion_dir > 0.0 {
                f_tone = 60.0;
            } else {
                f_tone = 49.0;
            }
        }
        return if am_nearer { n_tone } else { f_tone };
    }

    let mut answer = base_tone(role, scheme.is_dark);
    let Some(bg) = spec.background else {
        return answer;
    };
    let Some(contrast_curve) = spec.contrast_curve else {
        return answer;
    };
    let bg_tone = resolve_bg_tone(bg, scheme);
    let desired_ratio = curve_get(contrast_curve, contrast_level);
    if ratio_of_tones(bg_tone, answer) < desired_ratio {
        answer = foreground_tone(bg_tone, desired_ratio);
    }
    if spec.is_background && (50.0..60.0).contains(&answer) {
        if ratio_of_tones(49.0, bg_tone) >= desired_ratio {
            answer = 49.0;
        } else {
            answer = 60.0;
        }
    }
    let Some(second) = spec.second_background else {
        return answer;
    };
    let bg_tone1 = bg_tone;
    let bg_tone2 = resolve_bg_tone(Bg::Role(second), scheme);
    let upper = bg_tone1.max(bg_tone2);
    let lower = bg_tone1.min(bg_tone2);
    if ratio_of_tones(upper, answer) >= desired_ratio
        && ratio_of_tones(lower, answer) >= desired_ratio
    {
        return answer;
    }
    let light_option = contrast_lighter_safe(upper, desired_ratio);
    let dark_option = contrast_darker_safe(lower, desired_ratio);
    let prefers_light = tone_prefers_light_foreground(bg_tone1)
        || tone_prefers_light_foreground(bg_tone2);
    if prefers_light {
        return if light_option < 0.0 { 100.0 } else { light_option };
    }
    let mut availables = Vec::new();
    if light_option != -1.0 {
        availables.push(light_option);
    }
    if dark_option != -1.0 {
        availables.push(dark_option);
    }
    if availables.len() == 1 {
        return availables[0];
    }
    if dark_option < 0.0 { 0.0 } else { dark_option }
}

#[allow(dead_code)]
pub(crate) fn fix_tertiary_tone(seed: u32) -> f64 {
    let scheme = Scheme::tonal_spot(seed, false);
    let proposed = scheme
        .tertiary_palette
        .get_hct(scheme.source_hct.tone);
    fix_if_disliked(proposed).tone
}
