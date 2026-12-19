//! In-app media playback bytes for the desktop interface.
//!
//! Video and audio play inside the window from the original bytes — never a
//! derivative — capped so a huge file cannot exhaust memory through the IPC
//! bridge. Larger files get an honest surface and remain one click away in
//! the default player. (Custom URI scheme streaming was tried and abandoned:
//! WebKitGTK's media pipeline never accepts the responses, and shipping
//! playback that only works on some platforms is not playback.)

use crate::index;

/// Beyond this the copy through the IPC bridge costs more memory than a
/// phone video is worth. The surface says the size honestly instead of
/// pretending, and the default player stays one action away.
pub const MAX_IN_APP_MEDIA_BYTES: u64 = 256 * 1024 * 1024;

pub fn mime_for(name: &str) -> &'static str {
    let ext = name.rsplit('.').next().unwrap_or("").to_lowercase();
    match ext.as_str() {
        "mp4" | "m4v" => "video/mp4",
        "webm" => "video/webm",
        "mov" => "video/quicktime",
        "mkv" => "video/x-matroska",
        "mp3" => "audio/mpeg",
        "m4a" | "aac" => "audio/mp4",
        "ogg" | "oga" => "audio/ogg",
        "opus" => "audio/opus",
        "wav" => "audio/wav",
        "flac" => "audio/flac",
        "pdf" => "application/pdf",
        _ => "application/octet-stream",
    }
}

pub enum MediaRead {
    WithinCap { mime: &'static str },
    TooLarge { size: u64 },
}

fn checked_indexed_media(file_id: &str) -> Result<(index::FileRow, MediaRead), String> {
    let file = index::file_row(file_id).ok_or_else(|| "File not found.".to_string())?;
    if file.deleted {
        return Err("This file was deleted or moved.".to_string());
    }
    let capability = index::capability_for(&file.name);
    if capability != "video" && capability != "audio" && capability != "pdf" {
        return Err("This file is not video, audio or a PDF.".to_string());
    }
    if file.size as u64 > MAX_IN_APP_MEDIA_BYTES {
        return Ok((file.clone(), MediaRead::TooLarge { size: file.size as u64 }));
    }
    let mime = mime_for(&file.name);
    Ok((file, MediaRead::WithinCap { mime }))
}

pub fn indexed_media_info(file_id: &str) -> Result<MediaRead, String> {
    Ok(checked_indexed_media(file_id)?.1)
}

/// The original bytes, transferred raw over the IPC bridge. Base64 was the
/// first implementation; for a 24 MB PDF it cost tens of millions of JavaScript
/// iterations before a single page could paint, so the bytes now cross as
/// bytes.
pub fn indexed_media_bytes(file_id: &str) -> Result<Vec<u8>, String> {
    let (file, _) = checked_indexed_media(file_id)?;
    if file.size as u64 > MAX_IN_APP_MEDIA_BYTES {
        return Err("This file is too large to read into the window.".to_string());
    }
    let path = index::resolve_read_target(&file.root_id, &file.rel_path).map_err(|e| format!("{e:#}"))?;
    std::fs::read(&path).map_err(|e| format!("Could not read the file: {e}"))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn mime_covers_the_formats_phones_record() {
        assert_eq!(mime_for("clip.mp4"), "video/mp4");
        assert_eq!(mime_for("voice note.m4a"), "audio/mp4");
        assert_eq!(mime_for("song.mp3"), "audio/mpeg");
        assert_eq!(mime_for("unknown.xyz"), "application/octet-stream");
    }
}
