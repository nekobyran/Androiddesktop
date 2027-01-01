// PaperFly Stage v2.3.0, copyright 2026 businiaoyo.
// LicenseRef-MITNC-1.0, see project/stage/LICENSE.
use jni::{
    objects::{JClass, JFloatArray, JIntArray},
    sys::jintArray,
    JNIEnv,
};

pub(super) struct Scene {
    pub(super) w: f32,
    pub(super) h: f32,
    density: f32,
    focus: usize,
    scroll: f32,
    bounds: Vec<i32>,
}

impl Scene {
    pub(super) fn count(&self) -> usize {
        self.bounds.len() / 4
    }
    pub(super) fn dp(&self, value: f32) -> f32 {
        (value * self.density).round()
    }
    fn phone_portrait(&self) -> bool {
        self.h > self.w && self.w / self.density < 600.0
    }
    fn phone_landscape(&self) -> bool {
        self.w > self.h && self.h / self.density < 500.0
    }

    // The parent clips the full frame. Scrolling must not resize a window.
    pub(super) fn put(&mut self, index: usize, [l, t, r, b]: [f32; 4]) {
        let l = l.round() as i32;
        let t = t.round() as i32;
        let r = r.round() as i32;
        let b = b.round() as i32;
        if r > l && b > t {
            self.bounds[index * 4..index * 4 + 4].copy_from_slice(&[l, t, r, b]);
        }
    }

    fn secondary(&self, slot: usize) -> usize {
        slot + usize::from(slot >= self.focus)
    }

    // StageLayout.normalPrimaryCanvas and RailLayout.itemTop, default style with add slot.
    fn stage(&mut self) {
        let (w, h) = (self.w, self.h);
        let horizontal = self.phone_portrait();
        let landscape = self.phone_landscape();
        let margin = self.dp(8.0);
        let edge = self.dp(4.0);
        let gap = self.dp(12.0);
        let rail = if horizontal {
            (h * 0.145).round().clamp(self.dp(72.0), self.dp(116.0))
        } else {
            self.dp(if h > w { 112.0 } else { 190.0 }).min(w * 0.19)
        };
        let vertical = if landscape { 0.0 } else { margin };
        let main = if horizontal {
            [margin, edge + rail + edge, w - margin, h]
        } else {
            [rail + self.dp(2.0), vertical, w - margin, h - vertical]
        };
        self.put(self.focus, main);
        let ratio = (main[2] - main[0]).max(1.0) / (main[3] - main[1]).max(1.0);
        let start = if horizontal {
            margin
        } else {
            self.dp(if landscape { 48.0 } else { 56.0 })
        };
        let viewport = self.dp(100.0).max(if horizontal {
            w - margin - start
        } else {
            h - vertical - start
        });
        let visual = (rail - self.dp(2.0)).max(1.0);
        let extent = if horizontal {
            (rail * ratio)
                .min(self.dp(48.0).max(viewport * 0.42))
                .max(self.dp(40.0))
        } else {
            let projected = visual / (28f32.to_radians().cos() * (11.0 / 12.0));
            (visual / ratio.min(if landscape { 1.6 } else { 1.8 }))
                .max(projected / ratio)
                .min(viewport - gap)
                .max(1.0)
        };
        let item = extent + gap;
        let free = viewport - self.count() as f32 * item;
        let origin =
            start + free.max(0.0) * 0.5 - self.scroll.clamp(0.0, (-free).max(0.0)) + gap * 0.5;
        for i in 0..self.count() - 1 {
            let p = origin + i as f32 * item;
            let a = p;
            let b = p + extent;
            let x = (rail - visual) * 0.5;
            self.put(
                self.secondary(i),
                if horizontal {
                    [a, edge, b, edge + rail]
                } else {
                    [x, a, x + visual, b]
                },
            );
        }
    }

    // HyperRibbonSession.splitLayout and layoutWithPreview.
    fn ribbon(&mut self, values: &[f32]) {
        let (w, h, n) = (self.w, self.h, self.count());
        let compact = self.phone_portrait();
        let fraction = |index: usize, default: f32| {
            values
                .get(index)
                .copied()
                .filter(|v| v.is_finite())
                .unwrap_or(default)
                .clamp(0.24, 0.95)
        };
        let half = self.dp(2.0);
        if !compact && n <= 2 {
            let seam = half.min((w * 0.24 - 1.0).max(0.0));
            let center = w * fraction(0, 0.5).min(0.76);
            self.put(0, [0.0, 0.0, center - seam, h]);
            if n == 2 {
                self.put(1, [center + seam, 0.0, w, h]);
            }
            return;
        }
        let default = if compact {
            0.84
        } else if w >= h {
            0.30
        } else {
            0.454
        };
        let outer = if compact {
            self.dp(8.0)
        } else if w >= h {
            self.dp(16.0).max((w * 0.042).round())
        } else {
            self.dp(16.0)
        };
        let gap = 2.0 * half;
        let spans: Vec<_> = (0..n)
            .map(|i| (w * fraction(i, default)).round().max(1.0))
            .collect();
        let total = spans.iter().sum::<f32>() + gap * (n - 1) as f32;
        let max_scroll = (total + outer * 2.0 - w).max(0.0);
        let origin = if n == 1 || max_scroll > 0.5 {
            outer
        } else {
            ((w - total) * 0.5).round()
        };
        let scroll = if self.scroll < 0.0 {
            origin
                + spans[..self.focus].iter().sum::<f32>()
                + self.focus as f32 * gap
                + (spans[self.focus] - w) * 0.5
        } else {
            self.scroll
        };
        let mut x = origin - scroll.clamp(0.0, max_scroll);
        for (i, span) in spans.into_iter().enumerate() {
            self.put(i, [x, 0.0, x + span, h]);
            x += span + gap;
        }
    }

    // OpenCanvasLayout.layoutTrioPanoramic keeps three slots even before all are occupied.
    fn panorama(&mut self) {
        let (w, h) = (self.w, self.h);
        let gap = self.dp(8.0).min((w.min(h) - 4.0).max(0.0) / 6.0);
        let compact = self.phone_portrait() || self.phone_landscape();
        let focus = self.focus.min(2);
        let (pw, ph) = if compact {
            let peek = self.dp(if h > w { 50.0 } else { 44.0 });
            (
                (w - self.dp(42.0).min(w * 0.16) - gap).max(1.0),
                (h - peek.min(h * 0.14) - gap).max(1.0),
            )
        } else {
            let s = if focus == 2 { 0.908 } else { 0.920 };
            (w * s, h * s)
        };
        if focus == 2 {
            let x = (w - pw) * 0.5;
            let bottom = if compact { h } else { h - gap };
            let y = bottom - ph - gap;
            let half = ((pw - gap) * 0.5).max(1.0);
            let top = y - if compact {
                ph * (half / pw)
            } else {
                h * (half / w)
            };
            self.put(0, [x, top, x + half, y]);
            self.put(1, [x + half + gap, top, x + pw, y]);
            self.put(2, [x, y + gap, x + pw, bottom]);
        } else {
            let x = if focus == 0 { 0.0 } else { w - pw };
            let first = if focus == 0 { 0.0 } else { x - gap - pw };
            self.put(0, [first, 0.0, first + pw, ph]);
            if self.count() > 1 {
                self.put(1, [first + pw + gap, 0.0, first + pw * 2.0 + gap, ph]);
            }
            if self.count() > 2 {
                self.put(2, [x, ph + gap, x + pw, ph * 2.0 + gap]);
            }
        }
    }

    // DesktopSession.cascade, outer frame including its title.
    fn desktop(&mut self, values: &[f32]) {
        let margin = self.dp(6.0).min(self.w.min(self.h) * 0.04);
        let w = self.w - margin * 2.0;
        let h = self.h - margin * 2.0;
        let title = self
            .dp(if self.phone_landscape() || self.phone_portrait() {
                28.0
            } else {
                36.0
            })
            .min(h * 0.4);
        let width = (w * 0.60).round().max(238.0 * self.density).min(w);
        let height = (h * 0.69).round().max(title + 128.0 * self.density).min(h);
        for i in 0..self.count() {
            // Saved frames use workspace-relative left, top, width and height.
            if let Some(&[x, y, width, height]) = values.get(i * 4..i * 4 + 4) {
                if width > 0.0 && height > 0.0 {
                    let left = (x * self.w).round();
                    let top = (y * self.h).round();
                    self.put(i, [left, top, left + width * self.w, top + height * self.h]);
                    continue;
                }
            }
            let step = (i % 4) as f32;
            let x = (margin + w * (0.035 + step * 0.11))
                .round()
                .min(margin + w - width);
            let y = (margin + h * (0.185 - step * 0.06))
                .round()
                .min(margin + h - height);
            self.put(i, [x, y, x + width, y + height]);
        }
    }

    // SpatialCanvasSession.Tile.position and fitBoard/align. World coordinates
    // start with camera center and zoom, then center and size for each tile.
    fn spatial(&mut self, overview: bool, values: &[f32]) {
        let (w, h, n) = (self.w, self.h, self.count());
        let aspect = w / h;
        let tile = |i: usize| {
            let start = 3 + i * 4;
            if let Some(&[x, y, width, height]) = values.get(start..start + 4) {
                if width > 0.0 && height > 0.0 {
                    return [x, y, width, height];
                }
            }
            [
                (i % 3) as f32 * 940.0,
                (i / 3) as f32 * 940.0,
                785.0 * aspect.min(1.0),
                785.0 / aspect.max(1.0),
            ]
        };
        let base = w.min(h) * 0.001;
        let (cx, cy, scale) = if values.len() >= 3 && values[2] > 0.0 {
            (values[0], values[1], base * values[2].clamp(0.06, 5.0))
        } else if overview {
            let (mut l, mut t, mut r, mut b) = (f32::MAX, f32::MAX, f32::MIN, f32::MIN);
            for i in 0..n {
                let [x, y, tw, th] = tile(i);
                l = l.min(x - tw * 0.5);
                t = t.min(y - th * 0.5);
                r = r.max(x + tw * 0.5);
                b = b.max(y + th * 0.5);
            }
            let fit = (w * 0.91 / (r - l)).min(h * 0.83 / (b - t)) / base;
            ((l + r) * 0.5, (t + b) * 0.5, base * fit.min(0.44))
        } else {
            let [x, y, tw, th] = tile(self.focus);
            let fit = (w * 0.91 / tw).min(h * 0.83 / th) / base;
            (x, y, base * fit.clamp(0.06, 5.0))
        };
        for i in 0..n {
            let [x, y, tw, th] = tile(i);
            let left = (w * 0.5 + (x - cx - tw * 0.5) * scale - self.scroll).round();
            let top = (h * 0.5 + (y - cy - th * 0.5) * scale).round();
            self.put(
                i,
                [
                    left,
                    top,
                    left + (tw * scale).round(),
                    top + (th * scale).round(),
                ],
            );
        }
    }
    // OneStepLayout, default left column and no video or dock inset.
    fn one_step(&mut self) {
        let (w, h) = (self.w, self.h);
        let (header, max) = if self.phone_portrait() {
            (78.0, 4)
        } else if self.phone_landscape() {
            (42.0, 4)
        } else if h > w {
            (84.0, 5)
        } else {
            (46.0, 5)
        };
        let slots = (self.count() - 1).clamp(3, max);
        let top = self.dp(header).min(h);
        let gap = self.dp(2.0).max(1.0);
        let each = (h - top - gap * (slots - 1) as f32).max(0.0) / slots as f32;
        let ratio = if h > top {
            each / (h - top)
        } else {
            1.0 / slots as f32
        };
        let usable = (w - gap).max(0.0);
        let mut side = (usable * ratio / (1.0 + ratio)).round();
        if self.phone_landscape() && (usable - side) as i32 % 2 != 0 {
            side += 1.0;
        }
        self.put(self.focus, [side + gap, top, w, h]);
        for i in 0..slots.min(self.count() - 1) {
            let y = top + i as f32 * (each + gap);
            self.put(self.secondary(i), [0.0, y, side, y + each]);
        }
    }
}

fn layout(
    env: &mut JNIEnv,
    mode: i32,
    template: i32,
    width: i32,
    height: i32,
    density: f32,
    focus: i32,
    scroll: i32,
    count: i32,
    values: &[f32],
) -> jintArray {
    let mut scene = Scene {
        w: width as f32,
        h: height as f32,
        density,
        focus: focus.max(0).min((count.max(1)) - 1) as usize,
        scroll: scroll as f32,
        bounds: vec![0; count.max(0) as usize * 4],
    };
    if count > 0 && width > 0 && height > 0 {
        match mode {
            0 => scene.stage(),
            1 => super::stage_parallel::layout(&mut scene, template, values),
            2 => scene.ribbon(values),
            3 => scene.panorama(),
            4 => scene.desktop(values),
            5 => scene.spatial(focus < 0, values),
            6 => scene.one_step(),
            _ => {}
        }
    }
    super::jni_int_array(env, &scene.bounds, "StageGeometry")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_StageGeometry_layout(
    mut env: JNIEnv,
    _: JClass,
    mode: i32,
    template: i32,
    width: i32,
    height: i32,
    density: f32,
    focus: i32,
    scroll: i32,
    count: i32,
) -> jintArray {
    layout(
        &mut env,
        mode,
        template,
        width,
        height,
        density,
        focus,
        scroll,
        count,
        &[],
    )
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_StageGeometry_layoutWithFractions(
    mut env: JNIEnv,
    _: JClass,
    mode: i32,
    template: i32,
    width: i32,
    height: i32,
    density: f32,
    focus: i32,
    scroll: i32,
    count: i32,
    fractions: JFloatArray,
) -> jintArray {
    let result = env.get_array_length(&fractions).and_then(|len| {
        let mut values = vec![0.0; len as usize];
        env.get_float_array_region(&fractions, 0, &mut values)?;
        Ok(values)
    });
    match result {
        Ok(values) => layout(
            &mut env, mode, template, width, height, density, focus, scroll, count, &values,
        ),
        Err(error) => {
            let _ = env.throw_new(
                "java/lang/IllegalArgumentException",
                format!("StageGeometry fractions: {error}"),
            );
            std::ptr::null_mut()
        }
    }
}

// StageLayout.horizontalSplit, PaneLayout.member and StageLayout.mapMember.
// The focused card is the reference canvas for every multi-app rail preview.
fn group_layout(
    width: i32,
    height: i32,
    density: f32,
    focus: i32,
    scroll: i32,
    groups: &[i32],
    split: &[f32],
    axes: Option<&[i32]>,
    placements: Option<&[f32]>,
) -> Vec<i32> {
    let output_size = groups.len() * if placements.is_some() { 8 } else { 4 };
    let mut scene = Scene {
        w: width as f32,
        h: height as f32,
        density,
        focus: 0,
        scroll: scroll as f32,
        bounds: vec![0; output_size],
    };
    if groups.is_empty() || width <= 0 || height <= 0 {
        return scene.bounds;
    }
    let focused = (focus.max(0) as usize).min(groups.len() - 1);
    let mut indices = std::collections::HashMap::new();
    let mut cards: Vec<Vec<usize>> = Vec::new();
    for (app, &group) in groups.iter().enumerate() {
        let slot = *indices.entry(group).or_insert_with(|| {
            cards.push(Vec::new());
            cards.len() - 1
        });
        cards[slot].push(app);
        if app == focused {
            scene.focus = slot;
        }
    }
    scene.bounds.truncate(cards.len() * 4);
    scene.stage();
    let frames = std::mem::replace(&mut scene.bounds, vec![0; output_size]);
    let reference = &frames[scene.focus * 4..scene.focus * 4 + 4];
    let rw = (reference[2] - reference[0]) as f32;
    let rh = (reference[3] - reference[1]) as f32;
    for (members, frame) in cards.iter().zip(frames.chunks_exact(4)) {
        let n = members.len().min(4);
        if n == 1 {
            let offset = members[0] * 4;
            scene.bounds[offset..offset + 4].copy_from_slice(frame);
            continue;
        }
        if rw <= 0.0 || rh <= 0.0 {
            continue;
        }
        let w = (frame[2] - frame[0]) as f32;
        let h = (frame[3] - frame[1]) as f32;
        if let Some(poses) = placements {
            if poses[members[0] * 4 + 2] > 0.0 {
                // StagePane owns the caption. Return the outer WindowPlacement
                // and the original card, never the union of overlapping windows.
                for &app in members.iter().take(n) {
                    let p = &poses[app * 4..app * 4 + 4];
                    let left = frame[0] as f32 + p[0] * w;
                    let top = frame[1] as f32 + p[1] * h;
                    scene.put(app, [left, top, left + p[2] * w, top + p[3] * h]);
                    let offset = (groups.len() + app) * 4;
                    scene.bounds[offset..offset + 4].copy_from_slice(frame);
                }
                continue;
            }
        }
        let scale = (w / rw).min(h / rh);
        let x = frame[0] as f32 + (w - rw * scale) * 0.5;
        let y = frame[1] as f32 + (h - rh * scale) * 0.5;
        let horizontal = match axes.and_then(|a| a.get(members[0])).copied() {
            Some(1) => true,
            Some(2) => false,
            _ => width >= height,
        };
        let length = if horizontal { rw } else { rh };
        let rest = (n - 1) as f32;
        let gap = scene.dp(4.0).min(((length - n as f32) / rest).max(0.0));
        let available = length - gap * rest;
        let mut shares = [0.0; 4];
        if axes.is_some() {
            // SplitWeights.validate normalizes by member identity, never card order.
            // A viewport can display only a subset of the persisted group.
            let mut total = 0.0;
            for (index, &app) in members.iter().take(n).enumerate() {
                shares[index] = split
                    .get(app)
                    .copied()
                    .filter(|w| w.is_finite() && *w > 0.0)
                    .unwrap_or(1.0);
                total += shares[index];
            }
            for weight in &mut shares[..n] {
                *weight /= total;
            }
        } else {
            let first = split
                .get(members[0])
                .copied()
                .filter(|v| v.is_finite())
                .map(|v| v.clamp(0.2, 0.8))
                .unwrap_or(1.0 / n as f32);
            shares[0] = first;
            shares[1..n].fill((1.0 - first) / rest);
        }
        let mut before = 0.0;
        for (index, &app) in members.iter().take(n).enumerate() {
            let start = available * before + gap * index as f32;
            let end = start + available * shares[index];
            before += shares[index];
            scene.put(
                app,
                if horizontal {
                    [x + start * scale, y, x + end * scale, y + rh * scale]
                } else {
                    [x, y + start * scale, x + rw * scale, y + end * scale]
                },
            );
        }
    }
    scene.bounds
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_StageGeometry_groupLayout(
    env: JNIEnv,
    _: JClass,
    width: i32,
    height: i32,
    density: f32,
    focus: i32,
    scroll: i32,
    groups: JIntArray,
    split: JFloatArray,
) -> jintArray {
    group_layout_jni(
        env, width, height, density, focus, scroll, groups, split, None, None,
    )
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_StageGeometry_weightedGroupLayout(
    env: JNIEnv,
    _: JClass,
    width: i32,
    height: i32,
    density: f32,
    focus: i32,
    scroll: i32,
    groups: JIntArray,
    weights: JFloatArray,
    axes: JIntArray,
) -> jintArray {
    group_layout_jni(
        env,
        width,
        height,
        density,
        focus,
        scroll,
        groups,
        weights,
        Some(axes),
        None,
    )
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_StageGeometry_freeGroupLayout(
    env: JNIEnv,
    _: JClass,
    width: i32,
    height: i32,
    density: f32,
    focus: i32,
    scroll: i32,
    groups: JIntArray,
    weights: JFloatArray,
    axes: JIntArray,
    placements: JFloatArray,
) -> jintArray {
    group_layout_jni(
        env,
        width,
        height,
        density,
        focus,
        scroll,
        groups,
        weights,
        Some(axes),
        Some(placements),
    )
}

fn group_layout_jni(
    mut env: JNIEnv,
    width: i32,
    height: i32,
    density: f32,
    focus: i32,
    scroll: i32,
    groups: JIntArray,
    split: JFloatArray,
    axes: Option<JIntArray>,
    placements: Option<JFloatArray>,
) -> jintArray {
    let result = env.get_array_length(&groups).and_then(|len| {
        let mut ids = vec![0; len as usize];
        let mut weights = vec![0.0; env.get_array_length(&split)? as usize];
        env.get_int_array_region(&groups, 0, &mut ids)?;
        env.get_float_array_region(&split, 0, &mut weights)?;
        let directions = if let Some(array) = axes {
            let mut directions = vec![0; len as usize];
            env.get_int_array_region(&array, 0, &mut directions)?;
            Some(directions)
        } else {
            None
        };
        let poses = if let Some(array) = placements {
            let mut data = vec![0.0; len as usize * 4];
            env.get_float_array_region(&array, 0, &mut data)?;
            Some(data)
        } else {
            None
        };
        Ok(group_layout(
            width,
            height,
            density,
            focus,
            scroll,
            &ids,
            &weights,
            directions.as_deref(),
            poses.as_deref(),
        ))
    });
    match result {
        Ok(bounds) => super::jni_int_array(&mut env, &bounds, "StageGeometry.groupLayout"),
        Err(error) => {
            let _ = env.throw_new(
                "java/lang/IllegalArgumentException",
                format!("StageGeometry group arrays: {error}"),
            );
            std::ptr::null_mut()
        }
    }
}
