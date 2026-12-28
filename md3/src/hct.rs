//! HCT color space ported from material-color-utilities 0.4.0 (hct/hct.ts).

use crate::cam16::Cam16;
use crate::color::lstar_from_argb;
use crate::hct_solver::solve_to_int;

#[derive(Clone, Copy, Debug)]
pub struct Hct {
    argb: u32,
    pub hue: f64,
    pub chroma: f64,
    pub tone: f64,
}

impl Hct {
    pub fn from_int(argb: u32) -> Self {
        let cam = Cam16::from_int(argb);
        Self {
            argb,
            hue: cam.hue,
            chroma: cam.chroma,
            tone: lstar_from_argb(argb),
        }
    }

    pub fn from(hue: f64, chroma: f64, tone: f64) -> Self {
        Self::from_int(solve_to_int(hue, chroma, tone))
    }

    pub fn to_int(&self) -> u32 {
        self.argb
    }

    pub fn is_blue(hue: f64) -> bool {
        (250.0..270.0).contains(&hue)
    }

    pub fn is_yellow(hue: f64) -> bool {
        (105.0..125.0).contains(&hue)
    }
}

/// DislikeAnalyzer from material-color-utilities 0.4.0.
pub(crate) fn fix_if_disliked(hct: Hct) -> Hct {
    let hue_passes = {
        let rounded = hct.hue.round();
        (90.0..=111.0).contains(&rounded)
    };
    let chroma_passes = hct.chroma.round() > 16.0;
    let tone_passes = hct.tone.round() < 65.0;
    if hue_passes && chroma_passes && tone_passes {
        Hct::from(hct.hue, hct.chroma, 70.0)
    } else {
        hct
    }
}
