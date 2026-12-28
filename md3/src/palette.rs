//! Tonal palettes and key colors, ported from material-color-utilities 0.4.0
//! (palettes/tonal_palette.ts).

use crate::color::{argb_from_rgb, blue_from_argb, green_from_argb, red_from_argb};
use crate::hct::Hct;

#[derive(Clone, Debug)]
pub struct TonalPalette {
    pub hue: f64,
    pub chroma: f64,
    pub key_color: Hct,
}

impl TonalPalette {
    pub fn from_hct(hct: Hct) -> Self {
        Self {
            hue: hct.hue,
            chroma: hct.chroma,
            key_color: hct,
        }
    }

    pub fn from_hue_and_chroma(hue: f64, chroma: f64) -> Self {
        let key_color = KeyColor::new(hue, chroma).create();
        Self {
            hue,
            chroma,
            key_color,
        }
    }

    pub fn tone(&self, tone: f64) -> u32 {
        if tone == 99.0 && Hct::is_yellow(self.hue) {
            self.average_argb(self.tone(98.0), self.tone(100.0))
        } else {
            Hct::from(self.hue, self.chroma, tone).to_int()
        }
    }

    pub fn get_hct(&self, tone: f64) -> Hct {
        Hct::from_int(self.tone(tone))
    }

    fn average_argb(&self, argb1: u32, argb2: u32) -> u32 {
        let red1 = red_from_argb(argb1) as f64;
        let green1 = green_from_argb(argb1) as f64;
        let blue1 = blue_from_argb(argb1) as f64;
        let red2 = red_from_argb(argb2) as f64;
        let green2 = green_from_argb(argb2) as f64;
        let blue2 = blue_from_argb(argb2) as f64;
        let red = ((red1 + red2) / 2.0).round() as u8;
        let green = ((green1 + green2) / 2.0).round() as u8;
        let blue = ((blue1 + blue2) / 2.0).round() as u8;
        argb_from_rgb(red, green, blue)
    }
}

struct KeyColor {
    hue: f64,
    requested_chroma: f64,
    max_chroma_value: f64,
}

impl KeyColor {
    fn new(hue: f64, requested_chroma: f64) -> Self {
        Self {
            hue,
            requested_chroma,
            max_chroma_value: 200.0,
        }
    }

    fn create(&self) -> Hct {
        let pivot_tone: f64 = 50.0;
        let tone_step_size: f64 = 1.0;
        let epsilon: f64 = 0.01;
        let mut lower_tone: f64 = 0.0;
        let mut upper_tone: f64 = 100.0;
        while lower_tone < upper_tone {
            let mid_tone = ((lower_tone + upper_tone) / 2.0).floor();
            let is_ascending =
                self.max_chroma(mid_tone) < self.max_chroma(mid_tone + tone_step_size);
            let sufficient_chroma = self.max_chroma(mid_tone) >= self.requested_chroma - epsilon;
            if sufficient_chroma {
                if (lower_tone - pivot_tone).abs() < (upper_tone - pivot_tone).abs() {
                    upper_tone = mid_tone;
                } else {
                    if lower_tone == mid_tone {
                        return Hct::from(self.hue, self.requested_chroma, lower_tone);
                    }
                    lower_tone = mid_tone;
                }
            } else if is_ascending {
                lower_tone = mid_tone + tone_step_size;
            } else {
                upper_tone = mid_tone;
            }
        }
        Hct::from(self.hue, self.requested_chroma, lower_tone)
    }

    fn max_chroma(&self, tone: f64) -> f64 {
        Hct::from(self.hue, self.max_chroma_value, tone).chroma
    }
}
