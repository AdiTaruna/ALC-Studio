// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah
// SPDX-FileCopyrightText: 2026 ALC Music International (ALC Studio changes)

//! ALC Studio: the ALC Music International logo, turning, in the top right
//! corner of every exported video.
//!
//! The app copies its animated GIF out of the APK and names it in the
//! environment ([`ENV`]) before the engine starts; an engine run anywhere
//! else has no such variable and exports as Concat always has. The app's
//! switch for the logo removes the file and puts it back, so the
//! environment is set once and never changed under a running export.
//!
//! The logo is sized from the frame's short side, so a 9:16 and a 16:9
//! export show it at the same size against the picture, and at any
//! resolution. It is laid over every other layer as one more picture.

use std::collections::HashMap;
use std::sync::{Arc, Mutex, OnceLock};

use concat_core::frame::Frame;
use concat_core::time::Rational;
use concat_render::{FramePlan, PlannedLayer};

/// The variable the app puts the logo's path in.
pub const ENV: &str = "ALC_STUDIO_LOGO";

/// The GIF's frames: 48 of 50 ms, one turn of the coin in 2.4 s.
const FRAMES: i64 = 48;
const FRAME_MS: i64 = 50;

/// The logo's width, as a share of the frame's short side: 170 px on a
/// 1080x1920 frame.
const SIZE: f64 = 170.0 / 1080.0;
/// The space above the logo, as a share of the frame's height: 150 px on
/// a 1080x1920 frame, under TikTok's tabs, close to the corner and away
/// from the subject (Adi's placement, 14 Dec 2026).
const MARGIN_TOP: f64 = 150.0 / 1920.0;
/// The space right of the logo, as a share of the frame's width: 40 px
/// on a 1080 px wide frame.
const MARGIN_RIGHT: f64 = 40.0 / 1080.0;

/// Decoded frames, by GIF frame and decoded size: a 30-second export draws
/// each of the 48 pictures many times over, and seeking the GIF each time
/// would decode it from its start again.
fn cache() -> &'static Mutex<HashMap<(i64, u32), Arc<Frame>>> {
    static CACHE: OnceLock<Mutex<HashMap<(i64, u32), Arc<Frame>>>> = OnceLock::new();
    CACHE.get_or_init(Default::default)
}

/// Lays the logo over `plan`, read through `pool`. Nothing is drawn when
/// the app named no logo, or when the logo cannot be read: an export is
/// never failed for its watermark.
pub(crate) fn stamp(plan: &mut FramePlan, pool: &concat_media::ReaderPool) {
    let path = match std::env::var(ENV) {
        Ok(path) if !path.is_empty() => path,
        _ => return,
    };
    if plan.width == 0 || plan.height == 0 {
        return;
    }
    // The logo switched off in the app: its file is gone.
    if !std::path::Path::new(&path).is_file() {
        return;
    }
    let (width, height) = (f64::from(plan.width), f64::from(plan.height));
    let short = width.min(height);
    let side = ((short * SIZE).round() as u32).max(16);

    // Which of the GIF's pictures is on screen now: the turn loops for as
    // long as the video runs.
    let ms = (plan.time.as_f64() * 1000.0).max(0.0) as i64;
    let index = (ms / FRAME_MS).rem_euclid(FRAMES);

    let picture = {
        let mut cache = cache().lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        if let Some(picture) = cache.get(&(index, side)) {
            Some(picture.clone())
        } else {
            // The middle of the picture's 50 ms, so a decoder rounding the
            // time either way still lands on it.
            let at = Rational::new(index * FRAME_MS + FRAME_MS / 2, 1000);
            let request =
                concat_media::FrameRequest::new(&path, at, side, side).at_any_size(true);
            match pool.frame(&request) {
                Ok(picture) => {
                    cache.insert((index, side), picture.clone());
                    Some(picture)
                }
                Err(error) => {
                    log::warn!("ALC logo {path}: {error}");
                    None
                }
            }
        }
    };
    let Some(picture) = picture else { return };

    // Placed by its centre, as a share of the frame from the frame's
    // centre: the logo's size from the short side, the margins from the
    // height above it and the width beside it.
    let logo = short * SIZE;
    let mut layer = PlannedLayer::picture(concat_render::detached_clip(), picture);
    layer.track = plan
        .layers
        .iter()
        .map(|layer| layer.track + 1)
        .max()
        .unwrap_or(0);
    layer.transform.scale = SIZE;
    layer.transform.offset_x = (width / 2.0 - width * MARGIN_RIGHT - logo / 2.0) / width;
    layer.transform.offset_y = -(height / 2.0 - height * MARGIN_TOP - logo / 2.0) / height;
    plan.layers.push(layer);
}
