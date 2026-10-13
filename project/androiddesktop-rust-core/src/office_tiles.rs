/// CSS tile bounds followed by native twip bounds; one tile is 384 physical pixels.
pub fn visible_tiles(document: [f32; 2], scale: [f32; 2], viewport: [f32; 4]) -> Vec<f32> {
    let [zoom, dpr] = scale;
    let [left, top, width, height] = viewport;
    let twip_scale = zoom / 15.0;
    let size = 384.0 / dpr;
    let doc_width = document[0] * twip_scale;
    let doc_height = document[1] * twip_scale;
    let first_col = ((left / size).floor() as i32 - 1).max(0);
    let first_row = ((top / size).floor() as i32 - 1).max(0);
    let last_col =
        (((left + width) / size).ceil() as i32 + 1).min((doc_width / size).ceil() as i32);
    let last_row =
        (((top + height) / size).ceil() as i32 + 1).min((doc_height / size).ceil() as i32);
    let mut tiles = Vec::new();
    for row in first_row..last_row {
        for col in first_col..last_col {
            let x = col as f32 * size;
            let y = row as f32 * size;
            let w = size.min(doc_width - x);
            let h = size.min(doc_height - y);
            tiles.extend_from_slice(&[
                x,
                y,
                w,
                h,
                x / twip_scale,
                y / twip_scale,
                w / twip_scale,
                h / twip_scale,
            ]);
        }
    }
    tiles
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn visible_region_does_not_render_an_entire_long_document() {
        let tiles = visible_tiles(
            [11910.0, 1683800.0],
            [1.0, 1.0],
            [0.0, 9000.0, 800.0, 600.0],
        );
        assert!(tiles.len() <= 20 * 8);
        assert!(tiles
            .chunks_exact(8)
            .all(|t| t[1] >= 8448.0 && t[1] <= 9984.0));
    }

    #[test]
    fn physical_tiles_remain_384_pixels_at_high_dpi_and_zoom() {
        let tiles = visible_tiles([11910.0, 16838.0], [1.5, 2.0], [0.0, 0.0, 400.0, 300.0]);
        let first = &tiles[..8];
        assert_eq!(first[2], 192.0);
        assert_eq!(first[6], 1920.0);
        assert!(tiles
            .chunks_exact(8)
            .all(|t| t[0] + t[2] <= 1191.0 && t[1] + t[3] <= 1683.8));
    }
}
