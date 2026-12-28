//! sRGB, XYZ and L* helpers ported from material-color-utilities 0.4.0.

pub(crate) const SRGB_TO_XYZ: [[f64; 3]; 3] = [
    [0.41233895, 0.35762064, 0.18051042],
    [0.2126, 0.7152, 0.0722],
    [0.01932141, 0.11916382, 0.95034478],
];

pub(crate) const XYZ_TO_SRGB: [[f64; 3]; 3] = [
    [3.2413774792388685, -1.5376652402851851, -0.49885366846268053],
    [-0.9691452513005321, 1.8758853451067872, 0.04156585616912061],
    [0.05562093689691305, -0.20395524564742123, 1.0571799111220335],
];

pub(crate) const WHITE_POINT_D65: [f64; 3] = [95.047, 100.0, 108.883];

pub(crate) fn signum(num: f64) -> f64 {
    if num < 0.0 {
        -1.0
    } else if num == 0.0 {
        0.0
    } else {
        1.0
    }
}

pub(crate) fn lerp(start: f64, stop: f64, amount: f64) -> f64 {
    (1.0 - amount) * start + amount * stop
}

pub(crate) fn clamp_double(min: f64, max: f64, input: f64) -> f64 {
    if input < min {
        min
    } else if input > max {
        max
    } else {
        input
    }
}

pub(crate) fn sanitize_degrees_double(degrees: f64) -> f64 {
    let mut degrees = degrees % 360.0;
    if degrees < 0.0 {
        degrees += 360.0;
    }
    degrees
}

pub(crate) fn matrix_multiply(row: [f64; 3], matrix: [[f64; 3]; 3]) -> [f64; 3] {
    [
        row[0] * matrix[0][0] + row[1] * matrix[0][1] + row[2] * matrix[0][2],
        row[0] * matrix[1][0] + row[1] * matrix[1][1] + row[2] * matrix[1][2],
        row[0] * matrix[2][0] + row[1] * matrix[2][1] + row[2] * matrix[2][2],
    ]
}

pub fn argb_from_rgb(red: u8, green: u8, blue: u8) -> u32 {
    (255u32 << 24) | ((red as u32) << 16) | ((green as u32) << 8) | blue as u32
}

pub fn red_from_argb(argb: u32) -> u8 {
    ((argb >> 16) & 255) as u8
}

pub fn green_from_argb(argb: u32) -> u8 {
    ((argb >> 8) & 255) as u8
}

pub fn blue_from_argb(argb: u32) -> u8 {
    (argb & 255) as u8
}

pub(crate) fn linearized(rgb_component: u8) -> f64 {
    let normalized = rgb_component as f64 / 255.0;
    if normalized <= 0.040449936 {
        normalized / 12.92 * 100.0
    } else {
        ((normalized + 0.055) / 1.055).powf(2.4) * 100.0
    }
}

pub(crate) fn delinearized(rgb_component: f64) -> u8 {
    let normalized = rgb_component / 100.0;
    let delinearized = if normalized <= 0.0031308 {
        normalized * 12.92
    } else {
        1.055 * normalized.powf(1.0 / 2.4) - 0.055
    };
    let v = (delinearized * 255.0 + 0.5).floor();
    (v.clamp(0.0, 255.0)) as u8
}

pub(crate) fn argb_from_linrgb(linrgb: [f64; 3]) -> u32 {
    argb_from_rgb(
        delinearized(linrgb[0]),
        delinearized(linrgb[1]),
        delinearized(linrgb[2]),
    )
}

pub(crate) fn argb_from_xyz(x: f64, y: f64, z: f64) -> u32 {
    let linear_r = XYZ_TO_SRGB[0][0] * x + XYZ_TO_SRGB[0][1] * y + XYZ_TO_SRGB[0][2] * z;
    let linear_g = XYZ_TO_SRGB[1][0] * x + XYZ_TO_SRGB[1][1] * y + XYZ_TO_SRGB[1][2] * z;
    let linear_b = XYZ_TO_SRGB[2][0] * x + XYZ_TO_SRGB[2][1] * y + XYZ_TO_SRGB[2][2] * z;
    argb_from_rgb(
        delinearized(linear_r),
        delinearized(linear_g),
        delinearized(linear_b),
    )
}

pub(crate) fn xyz_from_argb(argb: u32) -> [f64; 3] {
    let r = linearized(red_from_argb(argb));
    let g = linearized(green_from_argb(argb));
    let b = linearized(blue_from_argb(argb));
    matrix_multiply([r, g, b], SRGB_TO_XYZ)
}

fn lab_f(t: f64) -> f64 {
    let e = 216.0 / 24389.0;
    let kappa = 24389.0 / 27.0;
    if t > e {
        t.powf(1.0 / 3.0)
    } else {
        (kappa * t + 16.0) / 116.0
    }
}

fn lab_invf(ft: f64) -> f64 {
    let e = 216.0 / 24389.0;
    let kappa = 24389.0 / 27.0;
    let ft3 = ft * ft * ft;
    if ft3 > e {
        ft3
    } else {
        (116.0 * ft - 16.0) / kappa
    }
}

pub(crate) fn y_from_lstar(lstar: f64) -> f64 {
    100.0 * lab_invf((lstar + 16.0) / 116.0)
}

pub(crate) fn lstar_from_y(y: f64) -> f64 {
    lab_f(y / 100.0) * 116.0 - 16.0
}

pub(crate) fn lstar_from_argb(argb: u32) -> f64 {
    let y = xyz_from_argb(argb)[1];
    116.0 * lab_f(y / 100.0) - 16.0
}

pub(crate) fn argb_from_lstar(lstar: f64) -> u32 {
    let y = y_from_lstar(lstar);
    let component = delinearized(y);
    argb_from_rgb(component, component, component)
}

/// Contrast ratio helpers (material-color-utilities contrast.ts).
pub(crate) fn ratio_of_tones(tone_a: f64, tone_b: f64) -> f64 {
    let tone_a = clamp_double(0.0, 100.0, tone_a);
    let tone_b = clamp_double(0.0, 100.0, tone_b);
    ratio_of_ys(y_from_lstar(tone_a), y_from_lstar(tone_b))
}

fn ratio_of_ys(y1: f64, y2: f64) -> f64 {
    let lighter = if y1 > y2 { y1 } else { y2 };
    let darker = if lighter == y2 { y1 } else { y2 };
    (lighter + 5.0) / (darker + 5.0)
}

fn contrast_lighter(tone: f64, ratio: f64) -> f64 {
    if tone < 0.0 || tone > 100.0 {
        return -1.0;
    }
    let dark_y = y_from_lstar(tone);
    let light_y = ratio * (dark_y + 5.0) - 5.0;
    let real_contrast = ratio_of_ys(light_y, dark_y);
    let delta = (real_contrast - ratio).abs();
    if real_contrast < ratio && delta > 0.04 {
        return -1.0;
    }
    let return_value = lstar_from_y(light_y) + 0.4;
    if !(0.0..=100.0).contains(&return_value) {
        return -1.0;
    }
    return_value
}

fn contrast_darker(tone: f64, ratio: f64) -> f64 {
    if tone < 0.0 || tone > 100.0 {
        return -1.0;
    }
    let light_y = y_from_lstar(tone);
    let dark_y = ((light_y + 5.0) / ratio) - 5.0;
    let real_contrast = ratio_of_ys(light_y, dark_y);
    let delta = (real_contrast - ratio).abs();
    if real_contrast < ratio && delta > 0.04 {
        return -1.0;
    }
    let return_value = lstar_from_y(dark_y) - 0.4;
    if !(0.0..=100.0).contains(&return_value) {
        return -1.0;
    }
    return_value
}

pub(crate) fn contrast_lighter_unsafe(tone: f64, ratio: f64) -> f64 {
    let safe = contrast_lighter(tone, ratio);
    if safe < 0.0 { 100.0 } else { safe }
}

pub(crate) fn contrast_darker_unsafe(tone: f64, ratio: f64) -> f64 {
    let safe = contrast_darker(tone, ratio);
    if safe < 0.0 { 0.0 } else { safe }
}

pub(crate) fn contrast_lighter_safe(tone: f64, ratio: f64) -> f64 {
    contrast_lighter(tone, ratio)
}

pub(crate) fn contrast_darker_safe(tone: f64, ratio: f64) -> f64 {
    contrast_darker(tone, ratio)
}

pub(crate) fn true_delinearized(rgb_component: f64) -> f64 {
    let normalized = rgb_component / 100.0;
    let delinearized = if normalized <= 0.0031308 {
        normalized * 12.92
    } else {
        1.055 * normalized.powf(1.0 / 2.4) - 0.055
    };
    delinearized * 255.0
}
