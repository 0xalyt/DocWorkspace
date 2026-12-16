use base64::Engine as _;
use rand::RngCore;
use sha2::{Digest, Sha256};
use std::fs::{File, OpenOptions};
use std::io::Write;
use std::path::Path;

pub fn blake3_hex(bytes: &[u8]) -> String {
    blake3::hash(bytes).to_hex().to_string()
}

pub fn blake3_file(path: &Path) -> std::io::Result<String> {
    let mut reader = File::open(path)?;
    let mut hasher = blake3::Hasher::new();
    std::io::copy(&mut reader, &mut hasher)?;
    Ok(hasher.finalize().to_hex().to_string())
}


/// Copy a file in bounded memory while proving the bytes that actually landed.
/// The size/hash pair describes the destination, not merely the bytes the
/// caller hoped to copy.
pub fn copy_file_and_blake3(source: &Path, target: &Path) -> std::io::Result<(u64, String)> {
    let mut reader = File::open(source)?;
    let mut writer = OpenOptions::new().write(true).create_new(true).open(target)?;
    let mut hasher = blake3::Hasher::new();
    let mut total = 0u64;
    let mut buffer = [0u8; 128 * 1024];
    use std::io::Read;
    loop {
        let read = reader.read(&mut buffer)?;
        if read == 0 {
            break;
        }
        writer.write_all(&buffer[..read])?;
        hasher.update(&buffer[..read]);
        total += read as u64;
    }
    writer.sync_all()?;
    Ok((total, hasher.finalize().to_hex().to_string()))
}

pub fn sha256_hex(bytes: &[u8]) -> String {
    hex::encode(Sha256::digest(bytes))
}

pub fn sha256_file(path: &Path) -> std::io::Result<String> {
    let mut reader = File::open(path)?;
    let mut hasher = Sha256::new();
    std::io::copy(&mut reader, &mut hasher)?;
    Ok(hex::encode(hasher.finalize()))
}


/// One streaming pass for the two integrity identities downloads need:
/// BLAKE3 for the workspace index and SHA-256 for the phone's end-to-end proof.
pub fn sha256_and_blake3_file(path: &Path) -> std::io::Result<(String, String)> {
    let mut reader = File::open(path)?;
    let mut sha = Sha256::new();
    let mut blake = blake3::Hasher::new();
    let mut buffer = [0u8; 128 * 1024];
    use std::io::Read;
    loop {
        let read = reader.read(&mut buffer)?;
        if read == 0 {
            break;
        }
        sha.update(&buffer[..read]);
        blake.update(&buffer[..read]);
    }
    Ok((hex::encode(sha.finalize()), blake.finalize().to_hex().to_string()))
}

pub fn random_token() -> String {
    let mut bytes = [0u8; 32];
    rand::thread_rng().fill_bytes(&mut bytes);
    base64::engine::general_purpose::URL_SAFE_NO_PAD.encode(bytes)
}

pub fn random_code() -> String {
    use rand::Rng as _;
    // Uniform over the whole six-digit space (no modulo bias).
    format!("{:06}", rand::thread_rng().gen_range(0..1_000_000u32))
}

/// Write bytes durably: temp file in the same directory, fsync, atomic replace.
pub fn atomic_write(target: &Path, bytes: &[u8]) -> std::io::Result<()> {
    let dir = target
        .parent()
        .ok_or_else(|| std::io::Error::new(std::io::ErrorKind::InvalidInput, "no parent"))?;
    std::fs::create_dir_all(dir)?;
    let tmp = dir.join(format!(".dw-{}.tmp", uuid::Uuid::now_v7()));
    {
        let mut file = OpenOptions::new().write(true).create_new(true).open(&tmp)?;
        if let Err(e) = (|| {
            file.write_all(bytes)?;
            file.sync_all()?;
            Ok::<(), std::io::Error>(())
        })() {
            drop(file);
            let _ = std::fs::remove_file(&tmp);
            return Err(e);
        }
    }
    if let Err(e) = atomic_replace(target, &tmp) {
        let _ = std::fs::remove_file(&tmp);
        return Err(e);
    }
    flush_dir(dir);
    Ok(())
}

#[cfg(windows)]
pub fn atomic_replace(target: &Path, replacement: &Path) -> std::io::Result<()> {
    use std::os::windows::ffi::OsStrExt;
    use windows_sys::Win32::Storage::FileSystem::{MoveFileExW, ReplaceFileW};

    fn wide(p: &Path) -> Vec<u16> {
        p.as_os_str().encode_wide().chain(Some(0)).collect()
    }
    const MOVEFILE_REPLACE_EXISTING: u32 = 0x1;
    const MOVEFILE_WRITE_THROUGH: u32 = 0x8;

    let replaced = wide(target);
    let replacement_w = wide(replacement);
    // ReplaceFileW keeps ACLs and works when the target already exists.
    let ok = unsafe {
        ReplaceFileW(
            replaced.as_ptr(),
            replacement_w.as_ptr(),
            std::ptr::null(),
            0,
            std::ptr::null(),
            std::ptr::null(),
        )
    };
    if ok != 0 {
        return Ok(());
    }
    let moved = unsafe {
        MoveFileExW(
            replacement_w.as_ptr(),
            replaced.as_ptr(),
            MOVEFILE_REPLACE_EXISTING | MOVEFILE_WRITE_THROUGH,
        )
    };
    if moved != 0 {
        Ok(())
    } else {
        Err(std::io::Error::last_os_error())
    }
}

#[cfg(not(windows))]
pub fn atomic_replace(target: &Path, replacement: &Path) -> std::io::Result<()> {
    std::fs::rename(replacement, target)
}

#[cfg(windows)]
pub fn flush_dir(dir: &Path) {
    use std::os::windows::ffi::OsStrExt;
    use windows_sys::Win32::Foundation::INVALID_HANDLE_VALUE;
    use windows_sys::Win32::Storage::FileSystem::{
        CreateFileW, FlushFileBuffers, FILE_FLAG_BACKUP_SEMANTICS, FILE_SHARE_READ,
        FILE_SHARE_WRITE, OPEN_EXISTING,
    };
    let wide: Vec<u16> = dir.as_os_str().encode_wide().chain(Some(0)).collect();
    unsafe {
        // 0 = GENERIC_READ
        let handle = CreateFileW(
            wide.as_ptr(),
            0,
            FILE_SHARE_READ | FILE_SHARE_WRITE,
            std::ptr::null(),
            OPEN_EXISTING,
            FILE_FLAG_BACKUP_SEMANTICS,
            0,
        );
        if handle != INVALID_HANDLE_VALUE {
            let _ = FlushFileBuffers(handle);
            let _ = windows_sys::Win32::Foundation::CloseHandle(handle);
        }
    }
}

#[cfg(not(windows))]
pub fn flush_dir(dir: &Path) {
    if let Ok(handle) = File::open(dir) {
        let _ = handle.sync_all();
    }
}
