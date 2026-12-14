use anyhow::{bail, Context, Result};
use std::path::{Component, Path, PathBuf};

/// Windows canonical paths begin with the `\\?\` verbatim prefix. That is
/// correct for the filesystem but wrong for anything a person reads; it used
/// to reach the roots table and the Settings screen verbatim.
pub fn display_path(text: &str) -> String {
    if let Some(rest) = text.strip_prefix(r"\\?\UNC\") {
        return format!(r"\\{rest}");
    }
    text.strip_prefix(r"\\?\").unwrap_or(text).to_string()
}

pub fn display_from_path(path: &Path) -> String {
    display_path(&path.to_string_lossy())
}

/// Rejects absolute paths, drive prefixes, `..` and anything that is not a
/// plain relative path. Peer-supplied paths are never trusted.
pub fn validate_rel(rel: &str) -> Result<PathBuf> {
    if rel.contains('\0') {
        bail!("PATH_NOT_ALLOWED: NUL in path");
    }
    let normalized = rel.replace('\\', "/");
    // Windows drive prefixes are absolute even when the binary validating the
    // path is running on another platform. `Path::components` only recognises
    // them on Windows, while the network API must reject the same strings in
    // tests and in cross-platform development builds.
    let bytes = normalized.as_bytes();
    if bytes.len() >= 2 && bytes[0].is_ascii_alphabetic() && bytes[1] == b':' {
        bail!("PATH_NOT_ALLOWED: drive prefix");
    }
    let trimmed = normalized.trim_start_matches('/');
    if trimmed.split('/').any(|p| p == "..") {
        bail!("PATH_NOT_ALLOWED: parent traversal");
    }
    let path = Path::new(&normalized);
    for component in path.components() {
        match component {
            Component::Normal(_) => {}
            Component::CurDir => {}
            Component::RootDir | Component::Prefix(_) | Component::ParentDir => {
                bail!("PATH_NOT_ALLOWED: non-relative component")
            }
        }
    }
    Ok(path.to_path_buf())
}

fn canonical_root(root: &Path) -> Result<PathBuf> {
    let canonical = root
        .canonicalize()
        .with_context(|| format!("root is unavailable: {}", root.display()))?;
    if !canonical.is_dir() {
        bail!("root is not a directory");
    }
    Ok(canonical)
}

fn ensure_within(canonical_root: &Path, candidate: &Path) -> Result<()> {
    if candidate.starts_with(canonical_root) {
        Ok(())
    } else {
        bail!("PATH_NOT_ALLOWED: escapes approved root")
    }
}

/// Resolve an existing file for reading. Symlinks are resolved and must stay
/// inside the approved root.
pub fn resolve_read(root: &Path, rel: &str) -> Result<PathBuf> {
    let root_canonical = canonical_root(root)?;
    let rel_path = validate_rel(rel)?;
    if rel_path.as_os_str().is_empty() {
        bail!("PATH_NOT_ALLOWED: empty path");
    }
    let joined = root_canonical.join(&rel_path);
    let real = joined
        .canonicalize()
        .with_context(|| format!("file not found: {rel}"))?;
    ensure_within(&root_canonical, &real)?;
    if !real.is_file() {
        bail!("not a file");
    }
    Ok(real)
}

/// Resolve a destination for writing. The file itself may not exist yet, so we
/// canonicalize the parent and verify the parent is inside the root.
pub fn resolve_write(root: &Path, rel: &str) -> Result<PathBuf> {
    let root_canonical = canonical_root(root)?;
    let rel_path = validate_rel(rel)?;
    let file_name = rel_path
        .file_name()
        .context("PATH_NOT_ALLOWED: missing file name")?
        .to_os_string();
    let parent = root_canonical.join(&rel_path);
    let parent = parent
        .parent()
        .context("PATH_NOT_ALLOWED: missing parent")?;
    let real_parent = parent
        .canonicalize()
        .with_context(|| format!("directory not found: {}", parent.display()))?;
    ensure_within(&root_canonical, &real_parent)?;
    Ok(real_parent.join(file_name))
}

/// Resolve an existing directory (or the root itself for an empty path).
pub fn resolve_dir(root: &Path, rel: &str) -> Result<PathBuf> {
    let root_canonical = canonical_root(root)?;
    if rel.trim().is_empty() {
        return Ok(root_canonical);
    }
    let rel_path = validate_rel(rel)?;
    let joined = root_canonical.join(&rel_path);
    let real = joined.canonicalize().context("directory not found")?;
    ensure_within(&root_canonical, &real)?;
    if !real.is_dir() {
        bail!("not a directory");
    }
    Ok(real)
}

/// Turn an absolute path inside a root into a canonical relative path with
/// forward slashes.
pub fn rel_from_root(root: &Path, absolute: &Path) -> Result<String> {
    rel_from_canonical_root(&canonical_root(root)?, absolute)
}

/// The same relative path, for a root that has already been canonicalized.
///
/// A scan resolves its root once and then maps thousands of entries under it.
/// Going through `rel_from_root` re-canonicalized and re-stat'ed the same
/// folder for every file in it, which is two filesystem calls per document on
/// every pass — a measurable share of a reconciliation that should be doing
/// almost no work at all.
pub fn rel_from_canonical_root(root_canonical: &Path, absolute: &Path) -> Result<String> {
    let relative = absolute
        .strip_prefix(root_canonical)
        .context("path is outside root")?;
    Ok(relative
        .components()
        .map(|c| c.as_os_str().to_string_lossy().to_string())
        .collect::<Vec<_>>()
        .join("/"))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn rejects_traversal() {
        assert!(validate_rel("../secret.txt").is_err());
        assert!(validate_rel("a/../../b").is_err());
        assert!(validate_rel("C:/Windows/win.ini").is_err());
        assert!(validate_rel("/etc/passwd").is_err());
        assert!(validate_rel("docs/readme.md").is_ok());
        assert!(validate_rel("docs/readme.md\0.png").is_err());
    }

    #[test]
    fn verbatim_prefix_is_hidden_from_people() {
        assert_eq!(display_path(r"\\?\C:\Users\me\Docs"), r"C:\Users\me\Docs");
        assert_eq!(display_path(r"\\?\UNC\server\share"), r"\\server\share");
        assert_eq!(display_path(r"C:\plain"), r"C:\plain");
        assert_eq!(display_path(r"\\?\C:\"), r"C:\");
    }

    #[test]
    fn escape_is_denied() {
        let root = std::env::temp_dir().join(format!("dw-paths-{}", uuid::Uuid::now_v7()));
        std::fs::create_dir_all(root.join("inside")).unwrap();
        std::fs::write(root.join("inside/a.txt"), b"x").unwrap();
        let ok = resolve_read(&root, "inside/a.txt").unwrap();
        assert!(ok.ends_with("a.txt"));
        assert!(resolve_read(&root, "inside/../../outside.txt").is_err());
        std::fs::remove_dir_all(&root).ok();
    }
}
