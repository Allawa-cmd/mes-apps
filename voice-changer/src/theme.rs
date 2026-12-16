//! Colours, fonts and the hand-drawn widgets (pitch graph, level meters, voice cards).

use egui::{
    pos2, vec2, Align2, Color32, CornerRadius, FontId, Margin, Rect, Response, RichText, Sense, Shape, Stroke, Ui,
};

pub const BG: Color32 = Color32::from_rgb(18, 15, 25);
pub const PANEL: Color32 = Color32::from_rgb(24, 20, 33);
pub const CARD: Color32 = Color32::from_rgb(33, 28, 45);
pub const CARD_HI: Color32 = Color32::from_rgb(43, 36, 58);
pub const FIELD: Color32 = Color32::from_rgb(22, 18, 31);
pub const STROKE: Color32 = Color32::from_rgb(58, 50, 76);
pub const TEXT: Color32 = Color32::from_rgb(238, 232, 247);
pub const MUTED: Color32 = Color32::from_rgb(164, 154, 184);
pub const PINK: Color32 = Color32::from_rgb(255, 92, 162);
pub const PINK_SOFT: Color32 = Color32::from_rgb(255, 150, 196);
pub const VIOLET: Color32 = Color32::from_rgb(150, 112, 255);
pub const BLUE: Color32 = Color32::from_rgb(110, 160, 230);
pub const GREEN: Color32 = Color32::from_rgb(86, 214, 140);
pub const AMBER: Color32 = Color32::from_rgb(255, 196, 84);
pub const RED: Color32 = Color32::from_rgb(255, 98, 98);

pub fn apply(ctx: &egui::Context) {
    ctx.set_theme(egui::Theme::Dark);
    ctx.all_styles_mut(|style| {
        use egui::{FontFamily, TextStyle};
        style.text_styles = [
            (TextStyle::Heading, FontId::new(22.0, FontFamily::Proportional)),
            (TextStyle::Body, FontId::new(14.5, FontFamily::Proportional)),
            (TextStyle::Button, FontId::new(14.5, FontFamily::Proportional)),
            (TextStyle::Small, FontId::new(12.0, FontFamily::Proportional)),
            (TextStyle::Monospace, FontId::new(13.0, FontFamily::Monospace)),
        ]
        .into();
        style.spacing.item_spacing = vec2(8.0, 7.0);
        style.spacing.button_padding = vec2(12.0, 6.0);
        style.spacing.slider_width = 210.0;
        style.spacing.slider_rail_height = 6.0;
        style.spacing.interact_size.y = 24.0;
        style.spacing.combo_width = 240.0;

        let v = &mut style.visuals;
        v.dark_mode = true;
        v.override_text_color = Some(TEXT);
        v.panel_fill = BG;
        v.window_fill = PANEL;
        v.extreme_bg_color = FIELD;
        v.faint_bg_color = CARD;
        v.code_bg_color = FIELD;
        v.window_stroke = Stroke::new(1.0, STROKE);
        v.window_corner_radius = CornerRadius::same(12);
        v.menu_corner_radius = CornerRadius::same(10);
        v.hyperlink_color = PINK_SOFT;
        v.slider_trailing_fill = true;
        v.selection.bg_fill = PINK.gamma_multiply(0.75);
        v.selection.stroke = Stroke::new(1.5, Color32::WHITE);
        let r = CornerRadius::same(8);
        v.widgets.noninteractive.bg_fill = CARD;
        v.widgets.noninteractive.weak_bg_fill = CARD;
        v.widgets.noninteractive.bg_stroke = Stroke::new(1.0, STROKE);
        v.widgets.noninteractive.fg_stroke = Stroke::new(1.0, TEXT);
        v.widgets.noninteractive.corner_radius = r;
        v.widgets.inactive.bg_fill = Color32::from_rgb(58, 49, 78);
        v.widgets.inactive.weak_bg_fill = Color32::from_rgb(48, 41, 64);
        v.widgets.inactive.bg_stroke = Stroke::new(1.0, Color32::from_rgb(70, 61, 92));
        v.widgets.inactive.fg_stroke = Stroke::new(1.0, TEXT);
        v.widgets.inactive.corner_radius = r;
        v.widgets.hovered.bg_fill = Color32::from_rgb(78, 66, 104);
        v.widgets.hovered.weak_bg_fill = Color32::from_rgb(62, 53, 84);
        v.widgets.hovered.bg_stroke = Stroke::new(1.0, PINK_SOFT);
        v.widgets.hovered.fg_stroke = Stroke::new(1.5, Color32::WHITE);
        v.widgets.hovered.corner_radius = r;
        v.widgets.active.bg_fill = PINK;
        v.widgets.active.weak_bg_fill = Color32::from_rgb(84, 60, 104);
        v.widgets.active.bg_stroke = Stroke::new(1.0, PINK);
        v.widgets.active.fg_stroke = Stroke::new(2.0, Color32::WHITE);
        v.widgets.active.corner_radius = r;
        v.widgets.open.weak_bg_fill = Color32::from_rgb(62, 53, 84);
        v.widgets.open.corner_radius = r;
    });
}

/// A rounded card with a title.
pub fn card<R>(ui: &mut Ui, title: &str, add: impl FnOnce(&mut Ui) -> R) -> R {
    egui::Frame::NONE
        .fill(CARD)
        .stroke(Stroke::new(1.0, STROKE))
        .corner_radius(CornerRadius::same(14))
        .inner_margin(Margin::same(14))
        .show(ui, |ui| {
            ui.set_width(ui.available_width());
            if !title.is_empty() {
                ui.label(RichText::new(title).size(15.5).strong().color(TEXT));
                ui.add_space(4.0);
            }
            add(ui)
        })
        .inner
}

pub fn muted(text: impl Into<String>) -> RichText {
    RichText::new(text.into()).color(MUTED).size(12.5)
}

/// Horizontal level meter, -60..0 dB.
pub fn level_meter(ui: &mut Ui, label: &str, peak: f32, width: f32) {
    ui.horizontal(|ui| {
        ui.add_sized([58.0, 18.0], egui::Label::new(RichText::new(label).color(MUTED).size(12.5)));
        let (rect, _) = ui.allocate_exact_size(vec2(width, 10.0), Sense::hover());
        let p = ui.painter();
        p.rect_filled(rect, CornerRadius::same(5), FIELD);
        let db = 20.0 * peak.max(1e-6).log10();
        let frac = ((db + 60.0) / 60.0).clamp(0.0, 1.0);
        if frac > 0.0 {
            let filled = Rect::from_min_size(rect.min, vec2(rect.width() * frac, rect.height()));
            let color = if db > -3.0 {
                RED
            } else if db > -12.0 {
                AMBER
            } else {
                GREEN
            };
            p.rect_filled(filled, CornerRadius::same(5), color);
        }
        ui.label(RichText::new(if db < -59.0 { "—".to_string() } else { format!("{db:.0} dB") }).color(MUTED).size(12.0));
    });
}

const F_LO: f32 = 60.0;
const F_HI: f32 = 520.0;

fn y_of(rect: Rect, f: f32) -> f32 {
    let t = ((f.max(F_LO) / F_LO).ln() / (F_HI / F_LO).ln()).clamp(0.0, 1.0);
    rect.bottom() - t * rect.height()
}

/// Pitch graph: input pitch (blue-grey) and output pitch (pink) over time, on a
/// log-frequency axis with the typical male and female speaking ranges shaded.
pub fn pitch_plot(
    ui: &mut Ui,
    height: f32,
    t0: f32,
    t1: f32,
    input: &[(f32, f32)],
    output: &[(f32, f32)],
    empty_msg: &str,
) -> Response {
    let width = ui.available_width();
    let (outer, resp) = ui.allocate_exact_size(vec2(width, height), Sense::hover());
    let p = ui.painter_at(outer);
    p.rect_filled(outer, CornerRadius::same(10), FIELD);
    let rect = Rect::from_min_max(outer.min + vec2(44.0, 8.0), outer.max - vec2(10.0, 8.0));

    // Ranges.
    let band = |lo: f32, hi: f32, c: Color32, label: &str| {
        let r = Rect::from_x_y_ranges(rect.x_range(), y_of(rect, hi)..=y_of(rect, lo));
        p.rect_filled(r, CornerRadius::ZERO, c);
        p.text(pos2(rect.right() - 6.0, r.top() + 3.0), Align2::RIGHT_TOP, label, FontId::proportional(11.5), c.gamma_multiply(4.0).to_opaque());
    };
    band(85.0, 155.0, BLUE.gamma_multiply(0.07), "zone masculine");
    band(165.0, 255.0, PINK.gamma_multiply(0.10), "zone féminine");

    for f in [100.0f32, 150.0, 200.0, 300.0, 400.0] {
        let y = y_of(rect, f);
        p.line_segment([pos2(rect.left(), y), pos2(rect.right(), y)], Stroke::new(1.0, Color32::from_rgba_unmultiplied(255, 255, 255, 14)));
        p.text(pos2(rect.left() - 6.0, y), Align2::RIGHT_CENTER, format!("{f:.0} Hz"), FontId::proportional(11.0), MUTED);
    }

    let span = (t1 - t0).max(1e-3);
    let x_of = |t: f32| rect.left() + (t - t0) / span * rect.width();
    let draw = |pts: &[(f32, f32)], color: Color32, w: f32| {
        let mut run: Vec<egui::Pos2> = Vec::new();
        let mut last_t = f32::MIN;
        for &(t, f) in pts {
            if t < t0 || t > t1 {
                continue;
            }
            let gap = t - last_t > 0.035;
            if f <= 0.0 || gap {
                if run.len() > 1 {
                    p.add(Shape::line(std::mem::take(&mut run), Stroke::new(w, color)));
                } else {
                    run.clear();
                }
            }
            if f > 0.0 {
                run.push(pos2(x_of(t), y_of(rect, f)));
            }
            last_t = t;
        }
        if run.len() > 1 {
            p.add(Shape::line(run, Stroke::new(w, color)));
        }
    };
    draw(input, BLUE.gamma_multiply(0.85), 2.0);
    draw(output, PINK, 2.6);

    if input.iter().all(|x| x.1 <= 0.0) && output.iter().all(|x| x.1 <= 0.0) {
        p.text(rect.center(), Align2::CENTER_CENTER, empty_msg, FontId::proportional(14.0), MUTED);
    }
    resp
}

/// A clickable card for a ready-made voice.
pub fn voice_card(ui: &mut Ui, name: &str, desc: &str, selected: bool, width: f32) -> Response {
    let (rect, resp) = ui.allocate_exact_size(vec2(width, 62.0), Sense::click());
    let p = ui.painter();
    let hovered = resp.hovered();
    let fill = if selected {
        Color32::from_rgb(64, 36, 66)
    } else if hovered {
        CARD_HI
    } else {
        Color32::from_rgb(38, 32, 52)
    };
    let stroke = if selected {
        Stroke::new(2.0, PINK)
    } else if hovered {
        Stroke::new(1.0, PINK_SOFT.gamma_multiply(0.6))
    } else {
        Stroke::new(1.0, STROKE)
    };
    p.rect(rect, CornerRadius::same(12), fill, stroke, egui::StrokeKind::Inside);
    // little dot
    let dot = pos2(rect.left() + 16.0, rect.top() + 20.0);
    p.circle_filled(dot, 5.0, if selected { PINK } else { MUTED.gamma_multiply(0.6) });
    p.text(pos2(rect.left() + 28.0, rect.top() + 11.0), Align2::LEFT_TOP, name, FontId::proportional(14.5), if selected { Color32::WHITE } else { TEXT });
    p.text(pos2(rect.left() + 28.0, rect.top() + 33.0), Align2::LEFT_TOP, desc, FontId::proportional(11.5), MUTED);
    if hovered {
        ui.ctx().set_cursor_icon(egui::CursorIcon::PointingHand);
    }
    resp
}

/// A larger selectable card: a title, an optional little badge and a description that wraps.
pub fn choice_card(ui: &mut Ui, title: &str, desc: &str, badge: Option<&str>, selected: bool, width: f32) -> Response {
    let desc_galley = ui.painter().layout(desc.to_string(), FontId::proportional(12.0), MUTED, (width - 42.0).max(40.0));
    let height = (36.0 + desc_galley.size().y + 12.0).max(66.0);
    let (rect, resp) = ui.allocate_exact_size(vec2(width, height), Sense::click());
    let p = ui.painter();
    let hovered = resp.hovered();
    let fill = if selected {
        Color32::from_rgb(64, 36, 66)
    } else if hovered {
        CARD_HI
    } else {
        Color32::from_rgb(38, 32, 52)
    };
    let stroke = if selected {
        Stroke::new(2.0, PINK)
    } else if hovered {
        Stroke::new(1.0, PINK_SOFT.gamma_multiply(0.6))
    } else {
        Stroke::new(1.0, STROKE)
    };
    p.rect(rect, CornerRadius::same(12), fill, stroke, egui::StrokeKind::Inside);
    p.circle_filled(pos2(rect.left() + 16.0, rect.top() + 20.0), 5.0, if selected { PINK } else { MUTED.gamma_multiply(0.6) });
    let title_galley = p.layout_no_wrap(title.to_string(), FontId::proportional(15.0), if selected { Color32::WHITE } else { TEXT });
    let title_w = title_galley.size().x;
    p.galley(pos2(rect.left() + 28.0, rect.top() + 10.0), title_galley, TEXT);
    if let Some(b) = badge {
        let bg = p.layout_no_wrap(b.to_string(), FontId::proportional(10.5), Color32::WHITE);
        let pad = vec2(7.0, 2.0);
        let min = pos2(rect.left() + 28.0 + title_w + 8.0, rect.top() + 12.0);
        let pill = egui::Rect::from_min_size(min, bg.size() + 2.0 * pad);
        if pill.right() < rect.right() - 6.0 {
            p.rect_filled(pill, CornerRadius::same(8), VIOLET);
            p.galley(min + pad, bg, Color32::WHITE);
        }
    }
    p.galley(pos2(rect.left() + 28.0, rect.top() + 34.0), desc_galley, MUTED);
    if hovered {
        ui.ctx().set_cursor_icon(egui::CursorIcon::PointingHand);
    }
    resp
}

/// The app's logo: a stylised sound wave in a pink-violet disc.
pub fn logo(ui: &mut Ui, size: f32) {
    let (rect, _) = ui.allocate_exact_size(vec2(size, size), Sense::hover());
    let p = ui.painter();
    let c = rect.center();
    p.circle_filled(c, size * 0.5, VIOLET);
    p.circle_filled(c + vec2(size * 0.08, -size * 0.06), size * 0.40, PINK);
    let hs = [0.25f32, 0.55, 0.85, 0.55, 0.3];
    for (i, h) in hs.iter().enumerate() {
        let x = c.x + (i as f32 - 2.0) * size * 0.12;
        let half = h * size * 0.28;
        p.line_segment([pos2(x, c.y - half), pos2(x, c.y + half)], Stroke::new(size * 0.07, Color32::WHITE));
    }
}

/// Note name for a frequency (for the readouts).
pub fn note_name(f: f32) -> String {
    if f <= 0.0 {
        return String::new();
    }
    let names = ["Do", "Do#", "Ré", "Ré#", "Mi", "Fa", "Fa#", "Sol", "Sol#", "La", "La#", "Si"];
    let midi = (69.0 + 12.0 * (f / 440.0).log2()).round() as i32;
    let octave = midi / 12 - 1;
    format!("{}{}", names[(midi.rem_euclid(12)) as usize], octave)
}
