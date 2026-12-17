//! Text extraction for the search index.
//!
//! Extraction is deliberately conservative. A parser failure never crashes a
//! scan and never turns arbitrary binary bytes into lossy pretend-text: the
//! caller records the file as examined but unreadable, while name/path search
//! remains available.

use anyhow::{Context, Result};
use quick_xml::events::Event;
use quick_xml::Reader;
use std::io::Read;
use std::panic::AssertUnwindSafe;
use std::path::Path;

/// Binary extraction is bounded because PDF and Office parsers can otherwise
/// turn one enormous document into a long blocking scan. Files above this cap
/// remain name/path searchable, exactly like unsupported formats.
pub(crate) const MAX_BINARY_EXTRACT_BYTES: i64 = 32 * 1024 * 1024;
const MAX_DOCX_XML_BYTES: u64 = 64 * 1024 * 1024;

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub(crate) enum ExtractStatus {
    /// Extraction produced searchable text.
    Ready,
    /// The document was readable but contained no extractable text (for
    /// example an empty text file or an image-only PDF).
    Empty,
    /// The document could not be decoded or parsed as its extension claims.
    Failed,
    /// The document has been selected for extraction, but parsing has not
    /// finished. Pending rows are not proof that an unchanged file can skip
    /// extraction on a later scan.
    Pending,
}

impl ExtractStatus {
    pub(crate) fn as_str(self) -> &'static str {
        match self {
            ExtractStatus::Ready => "ready",
            ExtractStatus::Empty => "empty",
            ExtractStatus::Failed => "failed",
            ExtractStatus::Pending => "pending",
        }
    }
}

fn extension(rel_path: &str) -> String {
    Path::new(rel_path)
        .extension()
        .map(|ext| ext.to_string_lossy().to_lowercase())
        .unwrap_or_default()
}

/// Formats whose binary container has a real text extraction path here. This
/// is not a promise that every individual file is readable; encrypted,
/// malformed or scanned documents can still produce `failed`/`empty` rows.
pub(crate) fn is_extractable_binary(rel_path: &str, size: i64) -> bool {
    matches!(extension(rel_path).as_str(), "pdf" | "docx")
        && size >= 0
        && size <= MAX_BINARY_EXTRACT_BYTES
}

fn extract_pdf(path: &Path) -> Result<String> {
    // Some malformed PDFs have historically made parser crates panic rather
    // than return Err. A document must never take the whole indexing pass down.
    let result = std::panic::catch_unwind(AssertUnwindSafe(|| pdf_extract::extract_text(path)));
    match result {
        Ok(Ok(text)) => Ok(text),
        Ok(Err(error)) => Err(anyhow::Error::new(error)).context("extracting PDF text"),
        Err(_) => anyhow::bail!("PDF text extraction failed while parsing the document"),
    }
}

fn append_xml_text(xml: &str, output: &mut String) -> Result<()> {
    let mut reader = Reader::from_str(xml);
    reader.config_mut().trim_text(false);
    let mut in_text = false;
    loop {
        match reader.read_event().context("parsing Word document XML")? {
            Event::Start(event) => {
                let local = event.local_name();
                if local.as_ref() == "t" {
                    in_text = true;
                } else if local.as_ref() == "tab" {
                    output.push(' ');
                } else if local.as_ref() == "br" || local.as_ref() == "cr" {
                    output.push('\n');
                }
            }
            Event::Empty(event) => {
                let local = event.local_name();
                if local.as_ref() == "tab" {
                    output.push(' ');
                } else if local.as_ref() == "br" || local.as_ref() == "cr" {
                    output.push('\n');
                }
            }
            Event::End(event) => {
                let local = event.local_name();
                if local.as_ref() == "t" {
                    in_text = false;
                } else if local.as_ref() == "p" {
                    output.push('\n');
                }
            }
            Event::GeneralRef(event) if in_text => {
                match event.as_ref() {
                    "lt" => output.push('<'),
                    "gt" => output.push('>'),
                    "amp" => output.push('&'),
                    "quot" => output.push('"'),
                    "apos" => output.push('\''),
                    reference => {
                        if let Some(ch) = event.resolve_char_ref().context("decoding Word character reference")? {
                            output.push(ch);
                        } else {
                            anyhow::bail!("unsupported Word XML entity: {reference}");
                        }
                    }
                }
            }
            Event::Text(event) if in_text => {
                output.push_str(&event.xml10_content());
            }
            Event::Eof => break,
            _ => {}
        }
    }
    Ok(())
}

fn extract_docx(path: &Path) -> Result<String> {
    let result = std::panic::catch_unwind(AssertUnwindSafe(|| -> Result<String> {
        let file = std::fs::File::open(path).context("opening Word document")?;
        let mut archive = zip::ZipArchive::new(file).context("reading Word document container")?;
        let mut wanted = Vec::new();
        for index in 0..archive.len() {
            let name = archive
                .by_index(index)
                .context("reading Word document entries")?
                .name()
                .to_string();
            let main = name == "word/document.xml"
                || name == "word/footnotes.xml"
                || name == "word/endnotes.xml"
                || name == "word/comments.xml";
            let marginalia = name.starts_with("word/header") || name.starts_with("word/footer");
            if (main || marginalia) && name.ends_with(".xml") {
                wanted.push(name);
            }
        }
        wanted.sort();
        if wanted.is_empty() {
            anyhow::bail!("Word document contains no document XML");
        }
        if wanted.len() > 64 {
            anyhow::bail!("Word document has too many text parts");
        }

        let mut output = String::new();
        for name in wanted {
            let mut entry = archive
                .by_name(&name)
                .with_context(|| format!("reading {name}"))?;
            let mut xml = String::new();
            entry
                .by_ref()
                .take(MAX_DOCX_XML_BYTES + 1)
                .read_to_string(&mut xml)
                .with_context(|| format!("decoding {name}"))?;
            if xml.len() as u64 > MAX_DOCX_XML_BYTES {
                anyhow::bail!("{name} is too large to index");
            }
            append_xml_text(&xml, &mut output)?;
            if output.len() > 16 * 1024 * 1024 {
                anyhow::bail!("Word document text is too large to index");
            }
            output.push('\n');
        }
        Ok(output)
    }));
    match result {
        Ok(value) => value,
        Err(_) => anyhow::bail!("Word text extraction failed while parsing the document"),
    }
}

/// Extract document text or explain, through status alone, why there is none.
/// Errors are deliberately folded into `Failed` here: indexing must continue
/// for the rest of the share, and the report can count unreadable documents
/// without exposing parser internals or paths.
pub(crate) fn extract_binary_document(rel_path: &str, path: &Path) -> (ExtractStatus, String) {
    let extracted = match extension(rel_path).as_str() {
        "pdf" => extract_pdf(path),
        "docx" => extract_docx(path),
        _ => return (ExtractStatus::Failed, String::new()),
    };
    match extracted {
        Ok(text) if text.trim().is_empty() => (ExtractStatus::Empty, String::new()),
        Ok(text) => (ExtractStatus::Ready, text),
        Err(_) => (ExtractStatus::Failed, String::new()),
    }
}

#[cfg(test)]
pub(crate) fn simple_pdf_fixture(text: &str) -> Vec<u8> {
    let stream = format!("BT /F1 18 Tf 72 720 Td ({text}) Tj ET");
    let objects = [
            "1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n".to_string(),
            "2 0 obj\n<< /Type /Pages /Kids [3 0 R] /Count 1 >>\nendobj\n".to_string(),
            "3 0 obj\n<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F1 5 0 R >> >> /Contents 4 0 R >>\nendobj\n".to_string(),
            format!("4 0 obj\n<< /Length {} >>\nstream\n{}\nendstream\nendobj\n", stream.len(), stream),
            "5 0 obj\n<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>\nendobj\n".to_string(),
        ];
    let mut pdf = b"%PDF-1.4\n".to_vec();
    let mut offsets = vec![0usize];
    for object in objects {
        offsets.push(pdf.len());
        pdf.extend_from_slice(object.as_bytes());
    }
    let xref = pdf.len();
    pdf.extend_from_slice(format!("xref\n0 {}\n", offsets.len()).as_bytes());
    pdf.extend_from_slice(b"0000000000 65535 f \n");
    for offset in offsets.iter().skip(1) {
        pdf.extend_from_slice(format!("{offset:010} 00000 n \n").as_bytes());
    }
    pdf.extend_from_slice(
        format!(
            "trailer\n<< /Size {} /Root 1 0 R >>\nstartxref\n{}\n%%EOF\n",
            offsets.len(),
            xref
        )
        .as_bytes(),
    );
    pdf
}

#[cfg(test)]
pub(crate) fn write_docx_fixture(path: &Path, text: &str) {
    use std::io::Write;
    let file = std::fs::File::create(path).unwrap();
    let mut zip = zip::ZipWriter::new(file);
    zip.start_file(
        "word/document.xml",
        zip::write::SimpleFileOptions::default(),
    )
    .unwrap();
    zip.write_all(format!(r#"<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:body><w:p><w:r><w:t>{text}</w:t></w:r></w:p></w:body></w:document>"#).as_bytes()).unwrap();
    zip.finish().unwrap();
}

#[cfg(test)]
mod tests {
    use super::{
        append_xml_text, extract_binary_document, simple_pdf_fixture, write_docx_fixture,
        ExtractStatus,
    };
    use std::path::PathBuf;

    fn temp_file(name: &str) -> PathBuf {
        let dir = std::env::temp_dir().join(format!("dw-text-extract-{}", uuid::Uuid::now_v7()));
        std::fs::create_dir_all(&dir).unwrap();
        dir.join(name)
    }

    #[test]
    fn word_xml_extracts_text_entities_and_paragraphs() {
        let mut out = String::new();
        append_xml_text(
            r#"<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:body><w:p><w:r><w:t>Hello &amp; welcome &#8212; yes</w:t></w:r></w:p><w:p><w:r><w:t>second line</w:t></w:r></w:p></w:body></w:document>"#,
            &mut out,
        ).unwrap();
        assert!(out.contains("Hello & welcome — yes"));
        assert!(out.contains("second line"));
        assert!(out.contains('\n'));
    }

    #[test]
    fn docx_text_is_searchable_and_malformed_docx_is_failed() {
        let path = temp_file("meeting.docx");
        write_docx_fixture(&path, "The covenant is violetquark.");

        let (status, text) = extract_binary_document("meeting.docx", &path);
        assert_eq!(status, ExtractStatus::Ready);
        assert!(text.contains("violetquark"), "docx text missing: {text:?}");

        let bad = temp_file("broken.docx");
        std::fs::write(&bad, b"not a zip").unwrap();
        let (status, text) = extract_binary_document("broken.docx", &bad);
        assert_eq!(status, ExtractStatus::Failed);
        assert!(text.is_empty());
    }

    #[test]
    fn simple_pdf_text_is_searchable_and_invalid_pdf_is_failed() {
        let path = temp_file("report.pdf");
        std::fs::write(
            &path,
            simple_pdf_fixture("A silent amberorbit appears in this PDF"),
        )
        .unwrap();
        let (status, text) = extract_binary_document("report.pdf", &path);
        assert_eq!(status, ExtractStatus::Ready);
        assert!(text.contains("amberorbit"), "pdf text missing: {text:?}");

        let blank = temp_file("scan.pdf");
        std::fs::write(&blank, simple_pdf_fixture("")).unwrap();
        let (status, text) = extract_binary_document("scan.pdf", &blank);
        assert_eq!(status, ExtractStatus::Empty);
        assert!(text.is_empty());

        let bad = temp_file("broken.pdf");
        std::fs::write(&bad, b"%PDF-1.4\ntruncated").unwrap();
        let (status, text) = extract_binary_document("broken.pdf", &bad);
        assert!(matches!(
            status,
            ExtractStatus::Failed | ExtractStatus::Empty
        ));
        assert!(text.is_empty());
    }
}
