//! Bounded host-side image thumbnails.
//!
//! A file row needs a few dozen pixels, not the original multi-megabyte image.
//! Rendering on the host preserves the on-demand architecture: browsing uses a
//! small derived preview while the verified original remains the only document
//! bytes either interface ever treats as authoritative.

use std::path::Path;
use std::sync::OnceLock;

pub const THUMBNAIL_EDGE: u32 = 192;
pub const MIN_PREVIEW_EDGE: u32 = 32;
pub const MAX_PREVIEW_EDGE: u32 = 1600;
pub const MAX_SOURCE_BYTES: u64 = 64 * 1024 * 1024;
pub const MAX_SOURCE_PIXELS: u64 = 64_000_000;
pub const PREVIEW_CACHE_MAX_BYTES: u64 = 96 * 1024 * 1024;
// Derived bytes depend on the renderer as well as the source and edge. Bump
// this when resizing, orientation, alpha or JPEG encoding changes materially.
const PREVIEW_CACHE_VERSION: u8 = 1;

/// Host decode work is serialized across the phone API and the local Windows
/// interface. A folder full of large images must not turn preview rendering
/// into concurrent multi-hundred-megabyte decode spikes.
pub(crate) fn render_permits() -> &'static tokio::sync::Semaphore {
    static PERMITS: OnceLock<tokio::sync::Semaphore> = OnceLock::new();
    PERMITS.get_or_init(|| tokio::sync::Semaphore::new(1))
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ThumbError {
    ReadFailed,
    Unsupported,
    TooLarge,
    DecodeFailed,
    EncodeFailed,
}

#[derive(Debug)]
pub struct RenderedThumb {
    pub bytes: Vec<u8>,
    pub width: u32,
    pub height: u32,
    pub source_hash: String,
}

fn supported_format(format: Option<image::ImageFormat>) -> bool {
    matches!(
        format,
        Some(image::ImageFormat::Jpeg)
            | Some(image::ImageFormat::Png)
            | Some(image::ImageFormat::WebP)
            | Some(image::ImageFormat::Gif)
            | Some(image::ImageFormat::Bmp)
            | Some(image::ImageFormat::Tiff)
            | Some(image::ImageFormat::Ico)
    )
}

fn dimensions_supported(width: u32, height: u32) -> bool {
    width > 0 && height > 0 && width as u64 * height as u64 <= MAX_SOURCE_PIXELS
}

fn target_dimensions(width: u32, height: u32, edge: u32) -> (u32, u32) {
    if width <= edge && height <= edge {
        return (width, height);
    }
    if width >= height {
        let height2 = ((height as u64 * edge as u64) / width as u64).max(1) as u32;
        (edge, height2)
    } else {
        let width2 = ((width as u64 * edge as u64) / height as u64).max(1) as u32;
        (width2, edge)
    }
}

fn box_reduce_rgb(rgb: image::RgbImage, target_width: u32, target_height: u32) -> image::RgbImage {
    let source_width = rgb.width() as usize;
    let source_height = rgb.height() as usize;
    let target_width_usize = target_width as usize;
    let target_height_usize = target_height as usize;
    let bin_count = target_width_usize * target_height_usize;
    let mut red = vec![0u64; bin_count];
    let mut green = vec![0u64; bin_count];
    let mut blue = vec![0u64; bin_count];
    let mut count = vec![0u32; bin_count];
    let raw = rgb.as_raw();

    for y in 0..source_height {
        let target_y = (y * target_height_usize) / source_height;
        let row = y * source_width * 3;
        for x in 0..source_width {
            let target_x = (x * target_width_usize) / source_width;
            let bin = target_y * target_width_usize + target_x;
            let offset = row + x * 3;
            red[bin] += raw[offset] as u64;
            green[bin] += raw[offset + 1] as u64;
            blue[bin] += raw[offset + 2] as u64;
            count[bin] += 1;
        }
    }

    let mut out = image::RgbImage::new(target_width, target_height);
    for y in 0..target_height_usize {
        for x in 0..target_width_usize {
            let bin = y * target_width_usize + x;
            let n = count[bin].max(1) as u64;
            out.put_pixel(
                x as u32,
                y as u32,
                image::Rgb([
                    (red[bin] / n) as u8,
                    (green[bin] / n) as u8,
                    (blue[bin] / n) as u8,
                ]),
            );
        }
    }
    out
}

/// One-pass box reduction for large downscales. Every source pixel contributes
/// to exactly one output bin after being alpha-composited onto paper. That is
/// the right cost shape for turning multi-megapixel photos into 192px row
/// previews: proportional to the input once, without the multi-second filter
/// kernel cost of a direct high-quality resize. Small reductions still use the
/// filter path because they are cheap and benefit from its edge quality.
fn box_reduce_on_paper(rgba: image::RgbaImage, target_width: u32, target_height: u32) -> image::RgbImage {
    let source_width = rgba.width() as usize;
    let source_height = rgba.height() as usize;
    let target_width_usize = target_width as usize;
    let target_height_usize = target_height as usize;
    let bin_count = target_width_usize * target_height_usize;
    let mut red = vec![0u64; bin_count];
    let mut green = vec![0u64; bin_count];
    let mut blue = vec![0u64; bin_count];
    let mut count = vec![0u32; bin_count];
    let paper = [0xF5u32, 0xF1u32, 0xE8u32];
    let raw = rgba.as_raw();

    for y in 0..source_height {
        let target_y = (y * target_height_usize) / source_height;
        let row = y * source_width * 4;
        for x in 0..source_width {
            let target_x = (x * target_width_usize) / source_width;
            let bin = target_y * target_width_usize + target_x;
            let offset = row + x * 4;
            let alpha = raw[offset + 3] as u32;
            let inverse = 255 - alpha;
            red[bin] += ((raw[offset] as u32 * alpha + paper[0] * inverse) / 255) as u64;
            green[bin] += ((raw[offset + 1] as u32 * alpha + paper[1] * inverse) / 255) as u64;
            blue[bin] += ((raw[offset + 2] as u32 * alpha + paper[2] * inverse) / 255) as u64;
            count[bin] += 1;
        }
    }

    let mut rgb = image::RgbImage::new(target_width, target_height);
    for y in 0..target_height_usize {
        for x in 0..target_width_usize {
            let bin = y * target_width_usize + x;
            let n = count[bin].max(1) as u64;
            rgb.put_pixel(
                x as u32,
                y as u32,
                image::Rgb([
                    (red[bin] / n) as u8,
                    (green[bin] / n) as u8,
                    (blue[bin] / n) as u8,
                ]),
            );
        }
    }
    rgb
}

/// Composite transparency onto the same warm paper the Android row uses.
/// JPEG is deliberately the wire format: it is small for photographic images,
/// and flattening alpha here prevents transparent pixels from becoming black.
fn flatten_on_paper(rgba: image::RgbaImage) -> image::RgbImage {
    let width = rgba.width();
    let height = rgba.height();
    let mut rgb = image::RgbImage::new(width, height);
    // DocColors.Background, kept as numbers because the host does not own UI
    // theme state. This only decides what transparent pixels sit on.
    let paper = [0xF5u8, 0xF1u8, 0xE8u8];
    for (x, y, pixel) in rgba.enumerate_pixels() {
        let alpha = pixel[3] as u32;
        let inverse = 255 - alpha;
        let blended = [
            ((pixel[0] as u32 * alpha + paper[0] as u32 * inverse) / 255) as u8,
            ((pixel[1] as u32 * alpha + paper[1] as u32 * inverse) / 255) as u8,
            ((pixel[2] as u32 * alpha + paper[2] as u32 * inverse) / 255) as u8,
        ];
        rgb.put_pixel(x, y, image::Rgb(blended));
    }
    rgb
}

fn reader_for_bytes<'a>(
    bytes: &'a [u8],
    path: &Path,
) -> Result<image::ImageReader<std::io::Cursor<&'a [u8]>>, ThumbError> {
    let mut reader = image::ImageReader::new(std::io::Cursor::new(bytes))
        .with_guessed_format()
        .map_err(|_| ThumbError::Unsupported)?;
    if reader.format().is_none() {
        if let Some(format) = path.extension().and_then(image::ImageFormat::from_extension) {
            reader.set_format(format);
        }
    }
    Ok(reader)
}

fn read_source(path: &Path) -> Result<(Vec<u8>, String), ThumbError> {
    let metadata = std::fs::metadata(path).map_err(|_| ThumbError::ReadFailed)?;
    if metadata.len() == 0 || metadata.len() > MAX_SOURCE_BYTES {
        return Err(ThumbError::TooLarge);
    }
    // Decode the same immutable byte snapshot that is hash-checked. Reading the
    // path once for BLAKE3 and again for pixels would let a concurrent writer
    // turn the preview into bytes the index never proved.
    let source_bytes = std::fs::read(path).map_err(|_| ThumbError::ReadFailed)?;
    if source_bytes.is_empty() || source_bytes.len() as u64 > MAX_SOURCE_BYTES {
        return Err(ThumbError::TooLarge);
    }
    let source_hash = crate::util::blake3_hex(&source_bytes);
    Ok((source_bytes, source_hash))
}

fn cache_dir() -> std::path::PathBuf {
    crate::db::data_dir().join("preview-cache")
}

fn cache_file(source_hash: &str, edge: u32) -> std::path::PathBuf {
    cache_dir().join(format!(
        "v{PREVIEW_CACHE_VERSION}-{source_hash}-e{edge}.jpg"
    ))
}

fn cached_preview(source_hash: &str, edge: u32) -> Option<RenderedThumb> {
    let path = cache_file(source_hash, edge);
    let bytes = std::fs::read(&path).ok()?;
    if bytes.is_empty() || bytes.len() as u64 > 4 * 1024 * 1024 {
        let _ = std::fs::remove_file(&path);
        return None;
    }
    let reader = image::ImageReader::new(std::io::Cursor::new(bytes.as_slice()))
        .with_guessed_format()
        .ok()?;
    if reader.format() != Some(image::ImageFormat::Jpeg) {
        let _ = std::fs::remove_file(&path);
        return None;
    }
    let (width, height) = reader.into_dimensions().ok()?;
    if width == 0 || height == 0 || width > edge || height > edge {
        let _ = std::fs::remove_file(&path);
        return None;
    }
    Some(RenderedThumb {
        bytes,
        width,
        height,
        source_hash: source_hash.to_string(),
    })
}

fn store_cached_preview(source_hash: &str, edge: u32, bytes: &[u8]) {
    let dir = cache_dir();
    if std::fs::create_dir_all(&dir).is_err() {
        return;
    }
    let target = cache_file(source_hash, edge);
    let staging = dir.join(format!(
        ".{}.{}.tmp",
        target.file_name().unwrap_or_default().to_string_lossy(),
        uuid::Uuid::now_v7()
    ));
    if std::fs::write(&staging, bytes).is_err() {
        let _ = std::fs::remove_file(&staging);
        return;
    }
    if std::fs::rename(&staging, &target).is_err() {
        let _ = std::fs::remove_file(&staging);
        return;
    }

    // Bounded FIFO eviction. Hits do not rewrite timestamps; correctness does
    // not depend on which derivative survives, only on the cache never becoming
    // unbounded derived data beneath the host profile. A crashed process can
    // leave a hidden staging fragment; old fragments are never evidence.
    if let Ok(entries) = std::fs::read_dir(&dir) {
        for entry in entries.filter_map(|entry| entry.ok()) {
            let name = entry.file_name();
            let is_stale_staging = name.to_string_lossy().contains(".tmp")
                && entry
                    .metadata()
                    .and_then(|metadata| metadata.modified())
                    .map(|modified| {
                        modified
                            .elapsed()
                            .map(|age| age > std::time::Duration::from_secs(10 * 60))
                            .unwrap_or(false)
                    })
                    .unwrap_or(false);
            if is_stale_staging {
                let _ = std::fs::remove_file(entry.path());
            }
        }
    }
    let mut files: Vec<(std::path::PathBuf, u64, std::time::SystemTime)> = std::fs::read_dir(&dir)
        .map(|entries| {
            entries
                .filter_map(|entry| entry.ok())
                .filter_map(|entry| {
                    let path = entry.path();
                    if path.extension().and_then(|value| value.to_str()) != Some("jpg") {
                        return None;
                    }
                    let metadata = entry.metadata().ok()?;
                    Some((
                        path,
                        metadata.len(),
                        metadata
                            .modified()
                            .unwrap_or(std::time::SystemTime::UNIX_EPOCH),
                    ))
                })
                .collect()
        })
        .unwrap_or_default();
    files.sort_by_key(|(_, _, modified)| *modified);
    let mut total: u64 = files.iter().map(|(_, len, _)| *len).sum();
    for (path, len, _) in files {
        if total <= PREVIEW_CACHE_MAX_BYTES {
            break;
        }
        if std::fs::remove_file(&path).is_ok() {
            total = total.saturating_sub(len);
        }
    }
}

fn cache_hash_from_file_name(name: &str) -> Option<&str> {
    let stem = name.strip_suffix(".jpg")?;
    let mut parts = stem.split('-');
    if parts.next()? != format!("v{PREVIEW_CACHE_VERSION}") {
        return None;
    }
    let hash = parts.next()?;
    let edge = parts.next()?.strip_prefix('e')?;
    if parts.next().is_some()
        || edge.is_empty()
        || !edge.bytes().all(|byte| byte.is_ascii_digit())
        || hash.len() != 64
        || !hash.bytes().all(|byte| byte.is_ascii_hexdigit())
    {
        return None;
    }
    Some(hash)
}

/// Removes derived previews whose source bytes are no longer live in any
/// approved share. Cache bytes must never become a second, hidden lifetime for
/// a deleted image; re-rendering a restored file is cheap compared with that.
pub fn prune_cache_to_live_sources() {
    let Some(db) = crate::db::try_db() else {
        return;
    };
    let live: std::collections::HashSet<String> = {
        let conn = db.conn();
        let Ok(mut statement) = conn.prepare(
            "SELECT DISTINCT content_hash FROM files WHERE deleted = 0 AND content_hash <> ''",
        ) else {
            return;
        };
        let Ok(rows) = statement.query_map([], |row| row.get::<_, String>(0)) else {
            return;
        };
        rows.filter_map(|row| row.ok()).collect()
    };
    prune_cache_dir_to_live_sources(&cache_dir(), &live);
}

fn prune_cache_dir_to_live_sources(dir: &Path, live: &std::collections::HashSet<String>) {
    let Ok(entries) = std::fs::read_dir(dir) else {
        return;
    };
    for entry in entries.filter_map(|entry| entry.ok()) {
        let name = entry.file_name();
        let Some(name) = name.to_str() else {
            continue;
        };
        // This directory is dedicated to renderer output. A JPEG whose name is
        // not a current-version cache key is stale implementation residue, not
        // user data, so it does not get to stay behind merely because it is
        // unparsable.
        let keep = cache_hash_from_file_name(name)
            .map(|hash| live.contains(hash))
            .unwrap_or(false);
        if !keep {
            let _ = std::fs::remove_file(entry.path());
        }
    }
}

/// Decode, resize and encode one immutable source snapshot without consulting
/// the derivative cache. Tests use this as the uncached baseline; production
/// callers use `render_preview_cached`.
#[cfg(test)]
pub fn render_preview(path: &Path, edge: u32) -> Result<RenderedThumb, ThumbError> {
    let (source_bytes, source_hash) = read_source(path)?;
    render_preview_bytes(path, source_bytes, source_hash, edge)
}

/// Returns a derivative for the exact indexed source hash when one has already
/// been rendered. Cache validation is cheap header parsing only; the BLAKE3 key
/// is the correctness boundary, and a corrupt hit is deleted and rendered again.
pub fn render_preview_cached(path: &Path, edge: u32) -> Result<RenderedThumb, ThumbError> {
    let (source_bytes, source_hash) = read_source(path)?;
    if let Some(cached) = cached_preview(&source_hash, edge) {
        return Ok(cached);
    }
    let rendered = render_preview_bytes(path, source_bytes, source_hash.clone(), edge)?;
    store_cached_preview(&source_hash, edge, &rendered.bytes);
    Ok(rendered)
}

fn render_preview_bytes(
    path: &Path,
    source_bytes: Vec<u8>,
    source_hash: String,
    edge: u32,
) -> Result<RenderedThumb, ThumbError> {
    let dimensions_reader = reader_for_bytes(source_bytes.as_slice(), path)?;
    if !supported_format(dimensions_reader.format()) {
        return Err(ThumbError::Unsupported);
    }
    let (source_width, source_height) = dimensions_reader
        .into_dimensions()
        .map_err(|_| ThumbError::DecodeFailed)?;
    if !dimensions_supported(source_width, source_height) {
        return Err(ThumbError::TooLarge);
    }

    let mut decoder = reader_for_bytes(source_bytes.as_slice(), path)?
        .into_decoder()
        .map_err(|_| ThumbError::DecodeFailed)?;
    let orientation = {
        use image::ImageDecoder as _;
        decoder
            .orientation()
            .unwrap_or(image::metadata::Orientation::NoTransforms)
    };
    let mut decoded = image::DynamicImage::from_decoder(decoder)
        .map_err(|_| ThumbError::DecodeFailed)?;
    // The decoder borrow ends here. Release the compressed source before the
    // much larger decoded pixels are resized, keeping peak memory bounded.
    drop(source_bytes);
    decoded.apply_orientation(orientation);
    let (target_width, target_height) = target_dimensions(decoded.width(), decoded.height(), edge);
    let large_reduction = decoded.width() > edge * 2 || decoded.height() > edge * 2;
    let rgb = if large_reduction {
        match decoded {
            image::DynamicImage::ImageRgb8(source) => box_reduce_rgb(source, target_width, target_height),
            image::DynamicImage::ImageRgba8(source) => box_reduce_on_paper(source, target_width, target_height),
            other => box_reduce_on_paper(other.to_rgba8(), target_width, target_height),
        }
    } else {
        let resized = decoded.resize(
            edge,
            edge,
            image::imageops::FilterType::CatmullRom,
        );
        flatten_on_paper(resized.to_rgba8())
    };
    let width = rgb.width();
    let height = rgb.height();

    let mut bytes = Vec::new();
    {
        use image::ImageEncoder as _;
        let encoder = image::codecs::jpeg::JpegEncoder::new_with_quality(&mut bytes, 82);
        encoder
            .write_image(
                rgb.as_raw(),
                width,
                height,
                image::ExtendedColorType::Rgb8,
            )
            .map_err(|_| ThumbError::EncodeFailed)?;
    }
    Ok(RenderedThumb {
        bytes,
        width,
        height,
        source_hash,
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    fn test_dir(name: &str) -> std::path::PathBuf {
        let dir = std::env::temp_dir().join(format!("dw-thumb-test-{name}-{}", uuid::Uuid::now_v7()));
        std::fs::create_dir_all(&dir).unwrap();
        dir
    }

    #[test]
    fn resize_preserves_aspect_ratio() {
        let dir = test_dir("aspect");
        let path = dir.join("wide.png");
        let image = image::RgbImage::from_pixel(640, 320, image::Rgb([20, 80, 160]));
        image.save(&path).unwrap();
        let rendered = render_preview(&path, THUMBNAIL_EDGE).unwrap();
        assert_eq!(rendered.width, THUMBNAIL_EDGE);
        assert_eq!(rendered.height, THUMBNAIL_EDGE / 2);
        assert!(rendered.bytes.len() > 100);
        assert_eq!(&rendered.bytes[..2], &[0xff, 0xd8]);
    }

    #[test]
    fn transparency_flattens_onto_paper_not_black() {
        let dir = test_dir("alpha");
        let path = dir.join("alpha.png");
        let image = image::RgbaImage::from_pixel(32, 32, image::Rgba([0, 0, 0, 0]));
        image.save(&path).unwrap();
        let rendered = render_preview(&path, THUMBNAIL_EDGE).unwrap();
        let decoded = image::load_from_memory(&rendered.bytes).unwrap().to_rgb8();
        let pixel = decoded.get_pixel(5, 5);
        assert!(pixel[0] > 220 && pixel[1] > 215 && pixel[2] > 200);
    }

    #[test]
    fn large_transparent_reduction_still_flattens_on_paper() {
        let dir = test_dir("large-alpha");
        let path = dir.join("large-alpha.png");
        let image = image::RgbaImage::from_pixel(500, 300, image::Rgba([0, 0, 0, 0]));
        image.save(&path).unwrap();
        let rendered = render_preview(&path, THUMBNAIL_EDGE).unwrap();
        let decoded = image::load_from_memory(&rendered.bytes).unwrap().to_rgb8();
        let pixel = decoded.get_pixel(5, 5);
        assert!(pixel[0] > 220 && pixel[1] > 215 && pixel[2] > 200);
    }

    #[test]
    fn jpeg_exif_orientation_is_applied_before_resize() {
        let dir = test_dir("orientation");
        let path = dir.join("rotated.jpg");
        let source = image::RgbImage::from_pixel(400, 200, image::Rgb([30, 90, 160]));
        // Little-endian TIFF with one orientation entry: tag 0x0112, SHORT, value 6 (Rotate90).
        let exif = vec![
            0x49, 0x49, 42, 0, 8, 0, 0, 0,
            1, 0,
            0x12, 0x01, 3, 0, 1, 0, 0, 0, 6, 0, 0, 0,
            0, 0, 0, 0,
        ];
        let mut bytes = Vec::new();
        {
            use image::ImageEncoder as _;
            let mut encoder = image::codecs::jpeg::JpegEncoder::new_with_quality(&mut bytes, 90);
            encoder.set_exif_metadata(exif).unwrap();
            encoder
                .write_image(
                    source.as_raw(),
                    source.width(),
                    source.height(),
                    image::ExtendedColorType::Rgb8,
                )
                .unwrap();
        }
        std::fs::write(&path, bytes).unwrap();
        let rendered = render_preview(&path, THUMBNAIL_EDGE).unwrap();
        assert_eq!(rendered.width, 96);
        assert_eq!(rendered.height, THUMBNAIL_EDGE);
    }

    #[test]
    fn larger_previews_keep_the_same_aspect_ratio() {
        let dir = test_dir("large-preview");
        let path = dir.join("wide.png");
        image::RgbImage::from_pixel(640, 320, image::Rgb([30, 90, 160]))
            .save(&path)
            .unwrap();
        let rendered = render_preview(&path, 384).unwrap();
        assert_eq!((rendered.width, rendered.height), (384, 192));
    }

    #[test]
    fn cache_file_names_expose_only_the_current_versioned_hash_key() {
        let hash = "a".repeat(64);
        assert_eq!(
            cache_hash_from_file_name(&format!("v{PREVIEW_CACHE_VERSION}-{hash}-e192.jpg")),
            Some(hash.as_str())
        );
        assert_eq!(cache_hash_from_file_name("v0-aaaaaaaa-e192.jpg"), None);
        assert_eq!(cache_hash_from_file_name("preview.jpg"), None);
        assert_eq!(
            cache_hash_from_file_name(&format!("v{PREVIEW_CACHE_VERSION}-{hash}-e192-extra.jpg")),
            None
        );
    }

    #[test]
    fn deleted_source_hashes_do_not_keep_derived_cache_lifetime() {
        let dir = test_dir("cache-prune");
        let live_hash = "b".repeat(64);
        let deleted_hash = "c".repeat(64);
        for hash in [&live_hash, &deleted_hash] {
            std::fs::write(
                dir.join(format!("v{PREVIEW_CACHE_VERSION}-{hash}-e192.jpg")),
                b"jpeg",
            )
            .unwrap();
        }
        std::fs::write(dir.join("stale-preview.jpg"), b"jpeg").unwrap();
        let live = std::collections::HashSet::from([live_hash.clone()]);
        prune_cache_dir_to_live_sources(&dir, &live);
        assert!(dir
            .join(format!("v{PREVIEW_CACHE_VERSION}-{live_hash}-e192.jpg"))
            .is_file());
        assert!(!dir
            .join(format!("v{PREVIEW_CACHE_VERSION}-{deleted_hash}-e192.jpg"))
            .exists());
        assert!(!dir.join("stale-preview.jpg").exists());
    }

    #[test]
    fn cached_preview_is_hash_and_edge_scoped() {
        let dir = test_dir("cache-scoped");
        let path = dir.join("scoped.png");
        image::RgbImage::from_pixel(320, 160, image::Rgb([41, 92, 143]))
            .save(&path)
            .unwrap();
        let first = render_preview_cached(&path, THUMBNAIL_EDGE).unwrap();
        let small_cache = cache_file(&first.source_hash, THUMBNAIL_EDGE);
        assert!(small_cache.is_file());
        let second = render_preview_cached(&path, THUMBNAIL_EDGE).unwrap();
        assert_eq!(first.bytes, second.bytes);

        let large = render_preview_cached(&path, 384).unwrap();
        assert_eq!((large.width, large.height), (384, 192));
        assert!(cache_file(&first.source_hash, 384).is_file());
        assert_ne!(small_cache, cache_file(&first.source_hash, 384));
    }

    #[test]
    fn corrupt_cached_preview_is_deleted_and_rendered_again() {
        let dir = test_dir("cache-corrupt");
        let path = dir.join("corrupt-cache.png");
        image::RgbImage::from_pixel(300, 180, image::Rgb([120, 40, 90]))
            .save(&path)
            .unwrap();
        let first = render_preview_cached(&path, THUMBNAIL_EDGE).unwrap();
        let target = cache_file(&first.source_hash, THUMBNAIL_EDGE);
        std::fs::write(&target, b"not a jpeg").unwrap();
        let repaired = render_preview_cached(&path, THUMBNAIL_EDGE).unwrap();
        assert_eq!(first.bytes, repaired.bytes);
        assert_eq!(&std::fs::read(&target).unwrap()[..2], &[0xff, 0xd8]);
    }

    #[test]
    #[ignore = "wall-clock probe: run explicitly with --ignored --nocapture"]
    fn preview_cache_probe() {
        let dir = test_dir("cache-probe");
        let path = dir.join("large-photo.png");
        // High-frequency deterministic pixels keep the PNG photograph-sized;
        // a flat or smoothly repeating fixture would make the cache-hit hash
        // cost look unrealistically small.
        let image = image::RgbImage::from_fn(2400, 1600, |x, y| {
            let seed = x
                .wrapping_mul(2_654_435_761)
                .wrapping_add(y.wrapping_mul(2_246_822_519))
                .wrapping_add(3_266_489_917);
            image::Rgb([
                (seed & 0xff) as u8,
                ((seed >> 8) & 0xff) as u8,
                ((seed >> 16) & 0xff) as u8,
            ])
        });
        image.save(&path).unwrap();
        let source_hash = crate::util::blake3_hex(&std::fs::read(&path).unwrap());
        let _ = std::fs::remove_file(cache_file(&source_hash, 1280));

        let time = |mut f: Box<dyn FnMut() -> usize>| -> Vec<f64> {
            (0..5)
                .map(|_| {
                    let start = std::time::Instant::now();
                    let bytes = f();
                    assert!(bytes > 1000);
                    start.elapsed().as_secs_f64() * 1000.0
                })
                .collect()
        };
        let uncached = time(Box::new(|| render_preview(&path, 1280).unwrap().bytes.len()));
        let miss = render_preview_cached(&path, 1280).unwrap().bytes.len();
        assert!(miss > 1000);
        let hits = time(Box::new(|| render_preview_cached(&path, 1280).unwrap().bytes.len()));
        println!(
            "preview cache probe: uncached_ms={uncached:?} cached_hit_ms={hits:?}",
        );
    }

    #[test]
    fn corrupt_input_is_not_a_thumbnail() {
        let dir = test_dir("corrupt");
        let path = dir.join("broken.png");
        std::fs::write(&path, b"not an image").unwrap();
        assert_eq!(render_preview(&path, THUMBNAIL_EDGE).unwrap_err(), ThumbError::DecodeFailed);
    }

    #[test]
    fn dimension_limit_is_explicit() {
        assert!(dimensions_supported(8000, 8000));
        assert!(!dimensions_supported(10_000, 6_500));
        assert!(!dimensions_supported(0, 10));
    }
}
