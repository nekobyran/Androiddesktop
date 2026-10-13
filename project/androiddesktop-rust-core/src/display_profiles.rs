pub fn normalize_scale(desktop: bool, value: i32) -> i32 {
    let (min, max) = if desktop { (75, 250) } else { (50, 125) };
    ((value.clamp(min, max) + 2) / 5) * 5
}

pub fn normalize_font(value: i32) -> i32 {
    ((value.clamp(80, 200) + 2) / 5) * 5
}

pub fn resolve(
    desktop: bool,
    source_dpi: i32,
    system_font_permille: i32,
    scale: i32,
    font: i32,
    width_dp: i32,
    height_dp: i32,
) -> [i32; 4] {
    let base_dpi = if desktop { 160 } else { source_dpi };
    let density = (base_dpi * normalize_scale(desktop, scale) / 100).clamp(80, 1000);
    let base_font = if desktop { 1000 } else { system_font_permille };
    let font_scale = base_font * normalize_font(font) / 100;
    let dimension = |dp: i32| (dp * source_dpi + density / 2) / density;
    [
        density,
        font_scale,
        dimension(width_dp),
        dimension(height_dp),
    ]
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn desktop_uses_windows_logical_pixels_and_ignores_android_font_scale() {
        let profile = resolve(true, 480, 1800, 100, 100, 400, 225);
        assert_eq!(profile, [160, 1000, 1200, 675]);
        assert_eq!(
            resolve(true, 320, 1000, 150, 125, 600, 338),
            [240, 1250, 800, 451]
        );
    }

    #[test]
    fn mobile_preserves_device_density_and_accessibility_font_scale() {
        assert_eq!(
            resolve(false, 480, 1400, 80, 125, 400, 225),
            [384, 1750, 500, 281]
        );
        assert_eq!(
            resolve(false, 320, 1000, 100, 100, 600, 338),
            [320, 1000, 600, 338]
        );
    }

    #[test]
    fn profiles_have_independent_user_scale_ranges() {
        assert_eq!(normalize_scale(true, 300), 250);
        assert_eq!(normalize_scale(false, 300), 125);
        assert_eq!(normalize_scale(true, 10), 75);
        assert_eq!(normalize_scale(false, 10), 50);
        assert_eq!(normalize_font(112), 110);
    }
}
