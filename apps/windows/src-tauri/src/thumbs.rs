//! Bounded host-side image thumbnails.
//!
//! A file row needs a few dozen pixels, not the original multi-megabyte image.
//! Rendering on the host preserves the on-demand architecture: browsing uses a
//! small derived preview while the verified original remains the only document
//! bytes either interface ever treats as authoritative.

use std::path::Path;
use std::sync::OnceLock;

pub const THUMBNAIL_EDGE: u32 = 192;
pub const MAX_SOURCE_BYTES: u64 = 64 * 1024 * 1024;
pub const MAX_SOURCE_PIXELS: u64 = 64_000_000;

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

/// Decode, resize and encode one immutable source snapshot at the row size.
pub fn render_thumbnail(path: &Path) -> Result<RenderedThumb, ThumbError> {
    render_preview(path, THUMBNAIL_EDGE)
}

/// Decode, resize and encode one immutable source snapshot. The returned
/// `source_hash` is the hash of the exact bytes that were decoded, so the
/// caller can prove the preview still matches the workspace index.
pub fn render_preview(path: &Path, edge: u32) -> Result<RenderedThumb, ThumbError> {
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
        let rendered = render_thumbnail(&path).unwrap();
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
        let rendered = render_thumbnail(&path).unwrap();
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
        let rendered = render_thumbnail(&path).unwrap();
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
        let rendered = render_thumbnail(&path).unwrap();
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
    fn corrupt_input_is_not_a_thumbnail() {
        let dir = test_dir("corrupt");
        let path = dir.join("broken.png");
        std::fs::write(&path, b"not an image").unwrap();
        assert_eq!(render_thumbnail(&path).unwrap_err(), ThumbError::DecodeFailed);
    }

    #[test]
    fn dimension_limit_is_explicit() {
        assert!(dimensions_supported(8000, 8000));
        assert!(!dimensions_supported(10_000, 6_500));
        assert!(!dimensions_supported(0, 10));
    }
}
