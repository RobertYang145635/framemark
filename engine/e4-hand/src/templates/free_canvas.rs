//! `freeCanvas` — the blank canvas: a photo (optionally inset inside a white or
//! glass frame) plus an arbitrary stack of user layers.
//!
//! Unlike every other hand template this one owns no fixed typography: the layout
//! is the photo box plus whatever `design.layers` carries. The template therefore
//! only decides (a) how big the canvas is, (b) what sits behind the photo, and
//! (c) that layers paint above it. Layer geometry lives in `layers.rs`.
//!
//! Frame = inset + material, not a separate concept:
//!   * `none`  — photo fills the canvas (the reference 「照片 + 一枚 logo」 look)
//!   * `white` — photo inset by `frameInsetPct`, canvas filled with `frameColor`
//!   * `glass` — photo inset, canvas filled with the photo's own blurred copy

use skia_safe::Rect;

use crate::draw::{draw_blurred_backdrop, draw_photo, theme_of, Env, LayoutEnv};
use crate::hand::{pct, str_param};
use crate::layers::draw_layers;

/// Share of the canvas the frame takes on each side (a fraction, not a percent).
fn inset_of(params: &crate::hand::Params) -> f32 {
    (pct(params, "frameInsetPct", 4.0) as f32 / 100.0).clamp(0.0, 0.12)
}

pub fn layout(env: &LayoutEnv) -> Result<(f32, f32), String> {
    // `none` is the full-bleed look: the photo *is* the canvas, so the inset is
    // ignored instead of silently growing a transparent margin.
    let inset = if str_param(env.params, "frameMode", "none") == "none" {
        0.0
    } else {
        inset_of(env.params)
    };
    let w = env.pw / (1.0 - 2.0 * inset);
    let h = env.ph / (1.0 - 2.0 * inset);
    Ok((w, h))
}

pub fn render(env: &mut Env) -> Result<Rect, String> {
    let (w, h) = (env.w, env.h);
    let theme = theme_of(env.themes, env.params);
    let mode = str_param(env.params, "frameMode", "none");
    let mode = mode.as_str();
    let inset = if mode == "none" { 0.0 } else { inset_of(env.params) };
    let px = w * inset;
    let py = h * inset;
    let pw = w - 2.0 * px;
    let ph = h - 2.0 * py;

    // The backdrop is drawn for every mode: at inset 0 the photo covers it, and a
    // transparent corner (rounded photo) then reads as black instead of garbage.
    match mode {
        "white" => {
            let color = str_param(env.params, "frameColor", "#FFFFFF");
            env.ctx.set_fill(&color);
            env.ctx.fill_rect(0.0, 0.0, w, h);
        }
        "glass" => {
            draw_blurred_backdrop(env, w, h, &theme, 0.0);
        }
        _ => {
            env.ctx.set_fill("#000000");
            env.ctx.fill_rect(0.0, 0.0, w, h);
        }
    }

    let radius = (pct(env.params, "radiusPct", 0.0) as f32 / 100.0) * w.min(h);
    draw_photo(
        &mut env.ctx,
        env.photo,
        &env.crop,
        px,
        py,
        pw,
        ph,
        radius,
        0.0,
        &theme,
        w.min(h),
    );

    if draw_layers(env, (px, py, pw, ph), (w, h)) != env.design.layers.len() {
        return Err("自由画布中有无法绘制的图层，请检查图片和文字".to_string());
    }

    Ok(Rect::from_xywh(px, py, pw, ph))
}
