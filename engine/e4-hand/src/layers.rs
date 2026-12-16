//! Free-canvas layers: decode a layer's inline image, place it inside its
//! reference box, and paint the stack in `z` order.
//!
//! Everything here is deliberately geometric: the template decides the canvas and
//! the photo box, this module only maps normalised layer rects into pixels. The
//! same normalised rect is what the phone editor drags, so a drag and the exported
//! frame cannot disagree about where a layer sits.

use skia_safe::{Data, Image, Rect};

use crate::draw::{draw_text_exact, image_sampling_at, Env};
use crate::hand::Layer;

/// Base64 payload of a `data:image/…;base64,…` URL (or a bare base64 string).
pub fn decode_data_url(url: &str) -> Option<Vec<u8>> {
    let payload = url.split_once(',').map(|(_, p)| p).unwrap_or(url);
    b64_decode(payload)
}

/// Minimal base64 decoder: ignores whitespace, stops at `=`. Returns `None` on a
/// byte that cannot appear in base64, so a corrupt document fails loudly instead
/// of painting garbage.
fn b64_decode(input: &str) -> Option<Vec<u8>> {
    let mut out = Vec::with_capacity(input.len() * 3 / 4 + 3);
    let mut acc: u32 = 0;
    let mut bits: u8 = 0;
    for byte in input.bytes() {
        let value = match byte {
            b'A'..=b'Z' => byte - b'A',
            b'a'..=b'z' => byte - b'a' + 26,
            b'0'..=b'9' => byte - b'0' + 52,
            b'+' => 62,
            b'/' => 63,
            b'=' => break,
            b'\r' | b'\n' | b' ' | b'\t' => continue,
            _ => return None,
        };
        acc = (acc << 6) | value as u32;
        bits += 6;
        if bits >= 8 {
            bits -= 8;
            out.push((acc >> bits) as u8);
        }
    }
    if out.is_empty() { None } else { Some(out) }
}

fn image_of(layer: &Layer) -> Option<Image> {
    let url = layer.data_url.as_deref()?;
    let bytes = decode_data_url(url)?;
    Image::from_encoded(Data::new_copy(&bytes))
}

/// Paint every layer above the photo, in `z` order (document order breaks ties).
/// Returns the number of layers that were actually drawn, so a caller can tell an
/// empty stack from a stack whose assets all failed to decode.
pub fn draw_layers(env: &mut Env, photo: (f32, f32, f32, f32), canvas: (f32, f32)) -> usize {
    let mut ordered: Vec<&Layer> = env.design.layers.iter().collect();
    ordered.sort_by_key(|layer| layer.z);

    let mut drawn = 0;
    for layer in ordered {
        let (bx, by, bw, bh) = layer.reference_box(photo, canvas);
        if bw <= 0.0 || bh <= 0.0 {
            continue;
        }
        let x = bx + layer.x as f32 * bw;
        let y = by + layer.y as f32 * bh;
        let w = layer.w as f32 * bw;
        let h = layer.h as f32 * bh;
        if w <= 0.0 || h <= 0.0 {
            continue;
        }
        if layer.kind.eq_ignore_ascii_case("text") {
            if draw_text_layer(env, layer, x, y, w, h) {
                drawn += 1;
            }
            continue;
        }
        let Some(image) = image_of(layer) else {
            env.ctx
                .record_gap(format!("layer image '{}' has no decodable dataUrl", layer.reference));
            continue;
        };
        draw_image_layer(env, layer, &image, x, y, w, h);
        drawn += 1;
    }
    drawn
}

fn draw_image_layer(env: &mut Env, layer: &Layer, image: &Image, x: f32, y: f32, w: f32, h: f32) {
    // Contain inside the rect so a portrait mark in a square box keeps its shape;
    // the editor resizes the rect, never the asset.
    let iw = image.width().max(1) as f32;
    let ih = image.height().max(1) as f32;
    let scale = (w / iw).min(h / ih);
    let dw = iw * scale;
    let dh = ih * scale;
    let dx = x + (w - dw) / 2.0;
    let dy = y + (h - dh) / 2.0;
    let dst = Rect::from_xywh(dx, dy, dw, dh);

    let angle = layer.rotation as f32;
    let (cx, cy) = (dx + dw / 2.0, dy + dh / 2.0);
    env.ctx.save();
    env.ctx
        .set_global_alpha((layer.opacity as f32).clamp(0.0, 1.0));
    if angle.abs() > 0.001 {
        env.ctx.translate(cx, cy);
        env.ctx.rotate(angle.to_radians());
        env.ctx.translate(-cx, -cy);
    }
    env.ctx.draw_image(
        image,
        None,
        dst,
        image_sampling_at(iw, ih, dst),
        "layer",
    );
    env.ctx.restore();
}

fn draw_text_layer(env: &mut Env, layer: &Layer, x: f32, y: f32, w: f32, h: f32) -> bool {
    let Some(text) = layer.text.as_deref().filter(|t| !t.trim().is_empty()) else {
        return false;
    };
    // v0 keeps the layer text literal: placeholders are resolved by the caller
    // (it owns the photo's EXIF), so the engine never invents a value the user
    // did not see in the editor.
    let text = text.to_string();
    let align = layer.align.as_deref().unwrap_or("center");
    let anchor_x = match align {
        "left" => x,
        "right" => x + w,
        _ => x + w / 2.0,
    };
    let color = layer.color.as_deref().unwrap_or("#FFFFFF");
    let family = layer.font.as_deref().unwrap_or("Inter");
    let weight = layer.weight.unwrap_or(500);
    let tracking = layer.tracking.unwrap_or(0.0) as f32;
    env.ctx.save();
    env.ctx
        .set_global_alpha((layer.opacity as f32).clamp(0.0, 1.0));
    draw_text_exact(
        env,
        &text,
        anchor_x,
        y + h / 2.0,
        h,
        color,
        family,
        weight,
        align,
        "middle",
        tracking,
        false,
        None,
    );
    env.ctx.restore();
    true
}
