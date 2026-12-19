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

/// Bumped when extraction output shape changes in a way rows indexed by an
/// older build cannot represent. The scan treats rows below this version as
/// absent, so an upgrade re-extracts each stale document exactly once —
/// never forever, and never silently keeping the old shape.
pub(crate) const CURRENT_EXTRACTOR_VERSION: i64 = 2;
/// One OOXML XML part is bounded independently of the 32 MiB container cap.
const MAX_OOXML_XML_BYTES: u64 = 64 * 1024 * 1024;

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
    matches!(extension(rel_path).as_str(), "pdf" | "docx" | "xlsx" | "pptx")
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
                .take(MAX_OOXML_XML_BYTES + 1)
                .read_to_string(&mut xml)
                .with_context(|| format!("decoding {name}"))?;
            if xml.len() as u64 > MAX_OOXML_XML_BYTES {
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


fn read_ooxml_part(
    archive: &mut zip::ZipArchive<std::fs::File>,
    name: &str,
) -> Result<String> {
    let mut entry = archive
        .by_name(name)
        .with_context(|| format!("reading {name}"))?;
    let mut xml = String::new();
    entry
        .by_ref()
        .take(MAX_OOXML_XML_BYTES + 1)
        .read_to_string(&mut xml)
        .with_context(|| format!("decoding {name}"))?;
    if xml.len() as u64 > MAX_OOXML_XML_BYTES {
        anyhow::bail!("{name} is too large to index");
    }
    Ok(xml)
}

fn open_ooxml(path: &Path, label: &str) -> Result<zip::ZipArchive<std::fs::File>> {
    let file = std::fs::File::open(path).with_context(|| format!("opening {label}"))?;
    zip::ZipArchive::new(file).with_context(|| format!("reading {label} container"))
}

fn zip_part_names(
    archive: &mut zip::ZipArchive<std::fs::File>,
    label: &str,
    mut wanted: impl FnMut(&str) -> bool,
) -> Result<Vec<String>> {
    let mut names = Vec::new();
    for index in 0..archive.len() {
        let name = archive
            .by_index(index)
            .with_context(|| format!("reading {label} entries"))?
            .name()
            .to_string();
        if wanted(&name) {
            names.push(name);
        }
    }
    names.sort();
    Ok(names)
}

fn append_character_reference(
    event: &quick_xml::events::BytesRef<'_>,
    output: &mut String,
) -> Result<()> {
    match event.as_ref() {
        "lt" => output.push('<'),
        "gt" => output.push('>'),
        "amp" => output.push('&'),
        "quot" => output.push('"'),
        "apos" => output.push('\''),
        reference => {
            if let Some(ch) = event
                .resolve_char_ref()
                .context("decoding Office character reference")?
            {
                output.push(ch);
            } else {
                anyhow::bail!("unsupported Office XML entity: {reference}");
            }
        }
    }
    Ok(())
}

/// Shared strings are user-visible cell text, parsed into the table sheet
/// cells point at. Phonetic guide runs (`rPh`) are pronunciation metadata, not
/// spreadsheet content, so they never become visible cell text.
fn xlsx_shared_strings(xml: &str) -> Result<Vec<String>> {
    let mut reader = Reader::from_str(xml);
    reader.config_mut().trim_text(false);
    let mut strings = Vec::new();
    let mut current = String::new();
    let mut in_si = false;
    let mut in_text = false;
    let mut hidden_depth = 0usize;
    loop {
        match reader
            .read_event()
            .context("parsing spreadsheet shared strings XML")?
        {
            Event::Start(event) => {
                let local = event.local_name();
                if hidden_depth > 0 {
                    hidden_depth += 1;
                } else if local.as_ref() == "rPh" {
                    hidden_depth = 1;
                } else if local.as_ref() == "si" {
                    in_si = true;
                    current.clear();
                } else if local.as_ref() == "t" && in_si {
                    in_text = true;
                }
            }
            Event::End(event) => {
                let local = event.local_name();
                if hidden_depth > 0 {
                    hidden_depth -= 1;
                } else if local.as_ref() == "t" {
                    in_text = false;
                } else if local.as_ref() == "si" {
                    strings.push(std::mem::take(&mut current));
                    in_si = false;
                }
            }
            Event::GeneralRef(event) if in_text && hidden_depth == 0 => {
                append_character_reference(&event, &mut current)?;
            }
            Event::Text(event) if in_text && hidden_depth == 0 => {
                current.push_str(&event.xml10_content());
            }
            Event::Eof => break,
            _ => {}
        }
    }
    Ok(strings)
}

/// Worksheet cells become rows of visible text: one line per row, cells
/// separated by tabs, shared-string indices resolved to the strings they
/// reference. Keeping the row shape is what makes the extracted text honest
/// as a document preview rather than a bag of searchable words. A cell whose
/// type is `s` only points into the shared-string table; indexing its numeric
/// index would create false matches.
fn append_xlsx_sheet_xml(xml: &str, shared: &[String], output: &mut String) -> Result<()> {
    let mut reader = Reader::from_str(xml);
    reader.config_mut().trim_text(false);
    let mut in_value = false;
    let mut in_is = false;
    let mut in_inline_t = false;
    let mut cell_type: Option<String> = None;
    let mut cell = String::new();
    loop {
        match reader
            .read_event()
            .context("parsing spreadsheet worksheet XML")?
        {
            Event::Start(event) => {
                let local = event.local_name();
                match local.as_ref() {
                    "c" => {
                        cell_type = event
                            .attributes()
                            .with_checks(false)
                            .flatten()
                            .find(|attribute| attribute.key.as_ref() == "t")
                            .map(|attribute| attribute.value.to_string());
                        cell.clear();
                        in_is = false;
                        in_inline_t = false;
                    }
                    "is" => in_is = true,
                    "t" if in_is => in_inline_t = true,
                    "v" => in_value = true,
                    _ => {}
                }
            }
            Event::End(event) => {
                let local = event.local_name();
                match local.as_ref() {
                    "v" => in_value = false,
                    "t" => in_inline_t = false,
                    "c" => {
                        let resolved = if cell_type.as_deref() == Some("s") {
                            cell.trim()
                                .parse::<usize>()
                                .ok()
                                .and_then(|index| shared.get(index))
                                .map(|s| s.as_str())
                                .unwrap_or("")
                        } else {
                            cell.trim()
                        };
                        if !resolved.is_empty() {
                            output.push_str(resolved);
                        }
                        output.push('\t');
                        cell_type = None;
                    }
                    "row" => {
                        if output.ends_with('\t') {
                            output.pop();
                        }
                        output.push('\n');
                    }
                    _ => {}
                }
            }
            Event::GeneralRef(event) if in_value || in_inline_t => {
                append_character_reference(&event, &mut cell)?;
            }
            Event::Text(event) if in_value || in_inline_t => {
                cell.push_str(&event.xml10_content());
            }
            Event::Eof => break,
            _ => {}
        }
    }
    Ok(())
}

fn extract_xlsx(path: &Path) -> Result<String> {
    let result = std::panic::catch_unwind(AssertUnwindSafe(|| -> Result<String> {
        let mut archive = open_ooxml(path, "Excel workbook")?;
        let shared = zip_part_names(&mut archive, "Excel workbook", |name| {
            name == "xl/sharedStrings.xml"
        })?;
        let sheets = zip_part_names(&mut archive, "Excel workbook", |name| {
            name.starts_with("xl/worksheets/") && name.ends_with(".xml")
        })?;
        if shared.len() + sheets.len() > 256 {
            anyhow::bail!("Excel workbook has too many text parts");
        }
        if sheets.is_empty() {
            anyhow::bail!("Excel workbook contains no worksheets");
        }
        // Rows read in sheet order (sheet2 before sheet10), cells resolved
        // against the shared-string table. The result is a document-shaped
        // preview: one line per row, one tab-separated value per cell.
        let sheet_number = |name: &str| -> u64 {
            name.trim_start_matches("xl/worksheets/sheet")
                .trim_end_matches(".xml")
                .parse()
                .unwrap_or(0)
        };
        let mut sheets = sheets;
        sheets.sort_by_key(|name| sheet_number(name));
        let mut shared_strings = Vec::new();
        for name in shared {
            let xml = read_ooxml_part(&mut archive, &name)?;
            shared_strings.extend(xlsx_shared_strings(&xml)?);
            if shared_strings.len() > 1_000_000 {
                anyhow::bail!("Excel workbook has too many shared strings");
            }
        }
        let mut output = String::new();
        for name in sheets {
            let xml = read_ooxml_part(&mut archive, &name)?;
            append_xlsx_sheet_xml(&xml, &shared_strings, &mut output)?;
            if output.len() > 16 * 1024 * 1024 {
                anyhow::bail!("Excel workbook text is too large to index");
            }
        }
        Ok(output)
    }));
    match result {
        Ok(value) => value,
        Err(_) => anyhow::bail!("Excel text extraction failed while parsing the document"),
    }
}

fn extract_pptx(path: &Path) -> Result<String> {
    let result = std::panic::catch_unwind(AssertUnwindSafe(|| -> Result<String> {
        let mut archive = open_ooxml(path, "PowerPoint presentation")?;
        let parts = zip_part_names(&mut archive, "PowerPoint presentation", |name| {
            name.ends_with(".xml")
                && (name.starts_with("ppt/slides/slide")
                    || name.starts_with("ppt/notesSlides/notesSlide")
                    || name.starts_with("ppt/comments/comment"))
        })?;
        if parts.is_empty() {
            anyhow::bail!("PowerPoint presentation contains no slide XML");
        }
        if parts.len() > 512 {
            anyhow::bail!("PowerPoint presentation has too many text parts");
        }
        let mut output = String::new();
        for name in parts {
            let xml = read_ooxml_part(&mut archive, &name)?;
            append_xml_text(&xml, &mut output)?;
            if output.len() > 16 * 1024 * 1024 {
                anyhow::bail!("PowerPoint text is too large to index");
            }
            output.push('\n');
        }
        Ok(output)
    }));
    match result {
        Ok(value) => value,
        Err(_) => anyhow::bail!("PowerPoint text extraction failed while parsing the document"),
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
        "xlsx" => extract_xlsx(path),
        "pptx" => extract_pptx(path),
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
fn write_zip_fixture(path: &Path, entries: &[(&str, String)]) {
    use std::io::Write;
    let file = std::fs::File::create(path).unwrap();
    let mut zip = zip::ZipWriter::new(file);
    for (name, xml) in entries {
        zip.start_file(*name, zip::write::SimpleFileOptions::default())
            .unwrap();
        zip.write_all(xml.as_bytes()).unwrap();
    }
    zip.finish().unwrap();
}

#[cfg(test)]
fn xml_fixture_escape(text: &str) -> String {
    text.replace('&', "&amp;")
        .replace('<', "&lt;")
        .replace('>', "&gt;")
}

#[cfg(test)]
pub(crate) fn write_xlsx_fixture(path: &Path, shared_text: &str) {
    let shared = xml_fixture_escape(shared_text);
    write_zip_fixture(
        path,
        &[
            (
                "xl/sharedStrings.xml",
                format!(r#"<sst xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><si><rPh>hiddenphoneticnoise</rPh><t>{shared}</t></si></sst>"#),
            ),
            (
                "xl/worksheets/sheet1.xml",
                r#"<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetData><row r="1"><c r="A1" t="s"><v>0</v></c><c r="B1"><v>42</v></c><c r="C1" t="inlineStr"><is><t>inlinecellcomet</t></is></c></row></sheetData></worksheet>"#.to_string(),
            ),
        ],
    );
}

#[cfg(test)]
pub(crate) fn write_pptx_fixture(path: &Path, text: &str) {
    let text = xml_fixture_escape(text);
    write_zip_fixture(
        path,
        &[(
            "ppt/slides/slide1.xml",
            format!(r#"<p:sld xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main" xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"><p:cSld><p:spTree><p:sp><p:txBody><a:p><a:r><a:t>{text}</a:t></a:r></a:p></p:txBody></p:sp></p:spTree></p:cSld></p:sld>"#),
        )],
    );
}

#[cfg(test)]
mod tests {
    use super::{
        append_xml_text, extract_binary_document, simple_pdf_fixture, write_docx_fixture,
        write_pptx_fixture, write_xlsx_fixture, ExtractStatus,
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

    #[test]
    fn xlsx_extracts_shared_inline_and_numeric_cells_without_phonetic_noise() {
        let path = temp_file("budget.xlsx");
        write_xlsx_fixture(&path, "Revenue moonlitbadger");
        let (status, text) = extract_binary_document("budget.xlsx", &path);
        assert_eq!(status, ExtractStatus::Ready);
        assert!(text.contains("moonlitbadger"), "shared string missing: {text:?}");
        assert!(text.contains("inlinecellcomet"), "inline cell missing: {text:?}");
        assert!(text.contains("42"), "numeric cell missing: {text:?}");
        assert!(!text.contains("hiddenphoneticnoise"), "phonetic metadata became content: {text:?}");
        assert!(!text.contains(" 0 "), "shared-string row index became cell content: {text:?}");
        // The row shape is the point of the extraction: a preview reads as the
        // spreadsheet reads, one tab-separated line per row, shared-string
        // references resolved in place rather than dumped out of context.
        let first_row = text.lines().next().unwrap_or("");
        assert_eq!(
            first_row, "Revenue moonlitbadger\t42\tinlinecellcomet",
            "sheet row lost its visible structure: {text:?}"
        );
    }

    #[test]
    fn pptx_slide_text_is_searchable_and_bad_zip_is_failed() {
        let path = temp_file("deck.pptx");
        write_pptx_fixture(&path, "Launch prismaticecho");
        let (status, text) = extract_binary_document("deck.pptx", &path);
        assert_eq!(status, ExtractStatus::Ready);
        assert!(text.contains("prismaticecho"), "slide text missing: {text:?}");

        let bad = temp_file("broken.xlsx");
        std::fs::write(&bad, b"not a zip").unwrap();
        let (status, text) = extract_binary_document("broken.xlsx", &bad);
        assert_eq!(status, ExtractStatus::Failed);
        assert!(text.is_empty());
    }
}
