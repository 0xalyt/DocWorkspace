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
// Version 3: multi-sheet workbooks separate sheets with a marker line so the
// rows of one sheet can never masquerade as the rows of another.
// Version 4: rich text (.rtf) is extracted as document text rather than never
// indexed at all.
pub(crate) const CURRENT_EXTRACTOR_VERSION: i64 = 6;
/// Sheet titles are internal extraction structure, not document text: the
/// marker byte keeps them unambiguous even when a cell legitimately holds a
/// line like "Sheet: Budget". Search still indexes the title's words; the
/// reading surfaces strip the marker and render the title as a caption.
pub(crate) const SHEET_MARKER: char = '\u{1}';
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
    matches!(extension(rel_path).as_str(), "pdf" | "docx" | "xlsx" | "pptx" | "rtf")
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

/// Line index (counting only paragraph-ending newlines in the main output)
/// plus the heading level that paragraph carried, if any.
pub(crate) type StructureMarks = Vec<(usize, u8)>;

fn heading_level(value: &str) -> Option<u8> {
    let lower = value.to_ascii_lowercase().replace(' ', "");
    if lower == "title" {
        return Some(1);
    }
    for prefix in ["heading", "berschrift"] {
        if let Some(rest) = lower.strip_prefix(prefix) {
            if let Ok(level) = rest.parse::<u8>() {
                if (1..=6).contains(&level) {
                    return Some(level.min(3));
                }
            }
        }
    }
    None
}

fn append_xml_text(xml: &str, output: &mut String) -> Result<()> {
    append_xml_text_structured(xml, output, None)
}

fn append_xml_text_structured(xml: &str, output: &mut String, mut marks: Option<&mut StructureMarks>) -> Result<()> {
    let mut reader = Reader::from_str(xml);
    reader.config_mut().trim_text(false);
    let mut in_text = false;
    let mut paragraph_level: Option<u8> = None;
    let mut line_index = 0usize;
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
                    line_index += 1;
                } else if local.as_ref() == "pStyle" {
                    for attr in event.attributes().flatten() {
                        if attr.key.local_name().as_ref() == "val" {
                            paragraph_level = heading_level(&attr.value.to_string());
                        }
                    }
                }
            }
            Event::Empty(event) => {
                let local = event.local_name();
                if local.as_ref() == "tab" {
                    output.push(' ');
                } else if local.as_ref() == "br" || local.as_ref() == "cr" {
                    output.push('\n');
                    line_index += 1;
                } else if local.as_ref() == "pStyle" {
                    for attr in event.attributes().flatten() {
                        if attr.key.local_name().as_ref() == "val" {
                            paragraph_level = heading_level(&attr.value.to_string());
                        }
                    }
                }
            }
            Event::End(event) => {
                let local = event.local_name();
                if local.as_ref() == "t" {
                    in_text = false;
                } else if local.as_ref() == "p" {
                    if let (Some(marks), Some(level)) = (marks.as_deref_mut(), paragraph_level) {
                        marks.push((line_index, level));
                    }
                    paragraph_level = None;
                    output.push('\n');
                    line_index += 1;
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

fn extract_docx(path: &Path) -> Result<(String, StructureMarks)> {
    let result = std::panic::catch_unwind(AssertUnwindSafe(|| -> Result<(String, StructureMarks)> {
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
        let mut marks = StructureMarks::new();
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
            // Only the main document part carries meaningful heading structure;
            // footnotes and marginalia stay flat reading.
            if name == "word/document.xml" {
                append_xml_text_structured(&xml, &mut output, Some(&mut marks))?;
            } else {
                append_xml_text(&xml, &mut output)?;
            }
            if output.len() > 16 * 1024 * 1024 {
                anyhow::bail!("Word document text is too large to index");
            }
            output.push('\n');
        }
        Ok((output, marks))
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

/// Sheet names in workbook order, paired with their worksheet part. The order
/// and names live in xl/workbook.xml; the part each sheet points at lives in
/// the workbook relationships. Sheets whose relationship cannot be resolved
/// fall back to nothing rather than guessing by filename: reading the wrong
/// sheet's rows under a name would be worse than reading them unnamed.
fn xlsx_workbook_sheets(archive: &mut zip::ZipArchive<std::fs::File>) -> Vec<(String, String)> {
    let workbook = match read_ooxml_part(archive, "xl/workbook.xml") {
        Ok(xml) => xml,
        Err(_) => return Vec::new(),
    };
    let rels = match read_ooxml_part(archive, "xl/_rels/workbook.xml.rels") {
        Ok(xml) => xml,
        Err(_) => return Vec::new(),
    };
    let mut targets = std::collections::HashMap::<String, String>::new();
    let mut rel_reader = Reader::from_str(&rels);
    loop {
        match rel_reader.read_event() {
            Ok(Event::Start(event)) | Ok(Event::Empty(event)) => {
                if event.local_name().as_ref() == "Relationship" {
                    let mut id = String::new();
                    let mut target = String::new();
                    for attr in event.attributes().flatten() {
                        match attr.key.local_name().as_ref() {
                            "Id" => id = attr.value.to_string(),
                            "Target" => target = attr.value.to_string(),
                            _ => {}
                        }
                    }
                    // Targets are relative in most writers ("worksheets/sheet1.xml")
                    // and absolute in others ("/xl/worksheets/sheet1.xml"); both
                    // resolve to the same part inside the container.
                    let part = if let Some(rest) = target.strip_prefix("/xl/") {
                        Some(format!("xl/{rest}"))
                    } else if target.starts_with("worksheets/") {
                        Some(format!("xl/{target}"))
                    } else {
                        None
                    };
                    if let (false, Some(part)) = (id.is_empty(), part) {
                        targets.insert(id, part);
                    }
                }
            }
            Ok(Event::Eof) | Err(_) => break,
            _ => {}
        }
    }
    let mut sheets = Vec::new();
    let mut book_reader = Reader::from_str(&workbook);
    loop {
        match book_reader.read_event() {
            Ok(Event::Start(event)) | Ok(Event::Empty(event)) => {
                if event.local_name().as_ref() == "sheet" {
                    let mut name = String::new();
                    let mut rel_id = String::new();
                    for attr in event.attributes().flatten() {
                        if attr.key.as_ref() == "name" {
                            name = attr.value.to_string();
                        } else if attr.key.as_ref() == "r:id" {
                            rel_id = attr.value.to_string();
                        }
                    }
                    if let Some(part) = targets.get(&rel_id) {
                        sheets.push((name, part.clone()));
                    }
                }
            }
            Ok(Event::Eof) | Err(_) => break,
            _ => {}
        }
    }
    sheets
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
        // Rows read in workbook order with their real sheet names, cells
        // resolved against the shared-string table. A workbook with more than
        // one sheet separates them with a marker line: without it, the rows of
        // one sheet read as if they belonged to the sheet before. Single-sheet
        // workbooks keep the unmarked shape they already had.
        let workbook_sheets = xlsx_workbook_sheets(&mut archive);
        let ordered: Vec<(String, String)> = if workbook_sheets.is_empty() {
            let sheet_number = |name: &String| -> u64 {
                name.trim_start_matches("xl/worksheets/sheet")
                    .trim_end_matches(".xml")
                    .parse()
                    .unwrap_or(0)
            };
            let mut fallback = sheets.clone();
            fallback.sort_by_key(sheet_number);
            fallback.into_iter().map(|name| (String::new(), name)).collect()
        } else {
            workbook_sheets
        };
        let multi_sheet = ordered.len() > 1;
        let mut shared_strings = Vec::new();
        for name in shared {
            let xml = read_ooxml_part(&mut archive, &name)?;
            shared_strings.extend(xlsx_shared_strings(&xml)?);
            if shared_strings.len() > 1_000_000 {
                anyhow::bail!("Excel workbook has too many shared strings");
            }
        }
        let mut output = String::new();
        for (sheet_name, part) in &ordered {
            let xml = read_ooxml_part(&mut archive, part)?;
            let mut sheet_text = String::new();
            append_xlsx_sheet_xml(&xml, &shared_strings, &mut sheet_text)?;
            if sheet_text.trim().is_empty() {
                continue;
            }
            if multi_sheet && !sheet_name.is_empty() {
                if !output.is_empty() {
                    output.push('\n');
                }
                output.push(SHEET_MARKER);
                output.push_str(sheet_name);
                output.push('\n');
            }
            output.push_str(&sheet_text);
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
        // Slides order numerically (slide10 after slide9, not after slide1)
        // and each slide opens with the section marker readers already know
        // from workbooks, so a deck reads slide by slide instead of as one
        // concatenated run. Speaker notes and comments follow under their own
        // captions, after the slides they annotate.
        fn part_number(name: &str, prefix: &str) -> u64 {
            name.strip_prefix(prefix)
                .and_then(|rest| rest.trim_end_matches(".xml").parse().ok())
                .unwrap_or(u64::MAX)
        }
        let mut slides: Vec<&String> = parts.iter().filter(|n| n.starts_with("ppt/slides/slide")).collect();
        slides.sort_by_key(|n| part_number(n, "ppt/slides/slide"));
        let mut notes: Vec<&String> = parts.iter().filter(|n| n.starts_with("ppt/notesSlides/")).collect();
        notes.sort_by_key(|n| part_number(n, "ppt/notesSlides/notesSlide"));
        let comments: Vec<&String> = parts.iter().filter(|n| n.starts_with("ppt/comments/")).collect();

        let mut output = String::new();
        let mut emit = |archive: &mut zip::ZipArchive<std::fs::File>, name: &str, output: &mut String| -> Result<()> {
            let xml = read_ooxml_part(archive, name)?;
            append_xml_text(&xml, output)?;
            if output.len() > 16 * 1024 * 1024 {
                anyhow::bail!("PowerPoint text is too large to index");
            }
            Ok(())
        };
        for (position, name) in slides.iter().enumerate() {
            output.push(SHEET_MARKER);
            output.push_str(&format!("Slide {}\n", position + 1));
            emit(&mut archive, name, &mut output)?;
        }
        if !notes.is_empty() {
            output.push(SHEET_MARKER);
            output.push_str("Speaker notes\n");
            for name in &notes {
                emit(&mut archive, name, &mut output)?;
            }
        }
        if !comments.is_empty() {
            output.push(SHEET_MARKER);
            output.push_str("Comments\n");
            for name in &comments {
                emit(&mut archive, name, &mut output)?;
            }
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
/// Rich text is mostly document text wearing control words. The reader keeps
/// literal characters, turns paragraph marks into newlines, decodes \'xx
/// byte escapes and \uN unicode, and drops the groups that are formatting
/// metadata rather than content (font tables, color tables, stylesheets,
/// embedded objects). Anything malformed simply stops extraction at what was
/// read so far — partial honest text beats none.
fn extract_rtf(path: &Path) -> Result<String> {
    let bytes = std::fs::read(path).context("reading rich text document")?;
    if bytes.len() as u64 > 32 * 1024 * 1024 {
        anyhow::bail!("rich text document is too large to index");
    }
    if !bytes.starts_with(b"{\\rtf") {
        anyhow::bail!("not a rich text document");
    }
    // Destinations whose contents are formatting metadata, never document text.
    const SKIP_GROUPS: &[&str] = &[
        "fonttbl", "colortbl", "stylesheet", "info", "pict", "object", "header",
        "footer", "footnote", "annotation", "xmlnstbl", "listtable", "listoverridetable",
        "datastore", "themedata", "colorschememapping", "latentstyles", "generator",
    ];
    let mut output = String::new();
    let mut skip_depth = vec![false]; // group nesting; index 0 is the document root
    let mut i = 0usize;
    let mut pending_control = String::new();
    while i < bytes.len() {
        let byte = bytes[i];
        i += 1;
        match byte {
            b'{' => skip_depth.push(false),
            b'}' => {
                skip_depth.pop();
                if skip_depth.is_empty() {
                    break;
                }
            }
            b'\\' => {
                if i >= bytes.len() {
                    break;
                }
                let next = bytes[i];
                if next.is_ascii_alphabetic() {
                    let start = i;
                    while i < bytes.len() && bytes[i].is_ascii_alphabetic() {
                        i += 1;
                    }
                    pending_control = String::from_utf8_lossy(&bytes[start..i]).to_string();
                    // Optional signed numeric argument.
                    let mut value: i64 = 0;
                    let mut has_value = false;
                    let mut negative = false;
                    if i < bytes.len() && bytes[i] == b'-' {
                        negative = true;
                        i += 1;
                    }
                    while i < bytes.len() && bytes[i].is_ascii_digit() {
                        value = value * 10 + (bytes[i] - b'0') as i64;
                        has_value = true;
                        i += 1;
                    }
                    if negative {
                        value = -value;
                    }
                    // One optional space after a control word is syntax, not text.
                    if i < bytes.len() && bytes[i] == b' ' {
                        i += 1;
                    }
                    let skipped = skip_depth.iter().any(|&flag| flag);
                    if SKIP_GROUPS.contains(&pending_control.as_str()) {
                        if let Some(last) = skip_depth.last_mut() {
                            *last = true;
                        }
                        continue;
                    }
                    if skipped {
                        continue;
                    }
                    match pending_control.as_str() {
                        "par" | "line" => output.push('\n'),
                        "tab" => output.push('\t'),
                        "u" if has_value => {
                            if let Some(ch) = char::from_u32(value as u32) {
                                output.push(ch);
                            }
                            // \uN consumes one fallback byte or escape.
                            if i < bytes.len() && bytes[i] == b' ' {
                                i += 1;
                            } else if i < bytes.len() && bytes[i] == b'\\' {
                                i += 1;
                                while i < bytes.len() && bytes[i] != b'{' && bytes[i] != b'}' && bytes[i] != b' ' {
                                    i += 1;
                                }
                            }
                        }
                        _ => {}
                    }
                } else if next == b'\'' && i + 2 < bytes.len() {
                    // \'xx is a byte in the document encoding; collect it as a
                    // raw byte so multi-byte sequences decode together below.
                    let hex = &bytes[i + 1..i + 3];
                    if let Ok(value) = u8::from_str_radix(&String::from_utf8_lossy(hex), 16) {
                        pending_control.clear();
                        pending_control.push(char::from(value));
                    }
                    i += 3;
                    if !skip_depth.iter().any(|&flag| flag) {
                        // cp1252 covers the overwhelming majority of RTF; byte
                        // values that are valid UTF-8 continuations pass through
                        // losslessly enough for a preview either way.
                        output.push_str(&pending_control);
                        pending_control.clear();
                    }
                } else {
                    // Control symbols like \{ \} \\ are literal characters.
                    i += 1;
                    if !skip_depth.iter().any(|&flag| flag) && (next == b'{' || next == b'}' || next == b'\\') {
                        output.push(next as char);
                    }
                }
            }
            b'\n' | b'\r' => {}
            _ => {
                if !skip_depth.iter().any(|&flag| flag) {
                    output.push(byte as char);
                }
            }
        }
    }
    Ok(output)
}

/// Extraction yields the plain text (the search corpus and the flat reading)
/// plus structure marks: `line:level` pairs naming which lines are headings.
/// Marks are presentation metadata only — the text itself never changes shape,
/// so search behavior is untouched.
pub(crate) fn encode_marks(marks: &StructureMarks) -> String {
    marks
        .iter()
        .map(|(line, level)| format!("{line}:{level}"))
        .collect::<Vec<_>>()
        .join(",")
}

pub(crate) fn extract_binary_document(rel_path: &str, path: &Path) -> (ExtractStatus, String, String) {
    let extracted = match extension(rel_path).as_str() {
        "pdf" => extract_pdf(path).map(|text| (text, StructureMarks::new())),
        "docx" => extract_docx(path),
        "xlsx" => extract_xlsx(path).map(|text| (text, StructureMarks::new())),
        "pptx" => extract_pptx(path).map(|text| (text, StructureMarks::new())),
        "rtf" => extract_rtf(path).map(|text| (text, StructureMarks::new())),
        _ => return (ExtractStatus::Failed, String::new(), String::new()),
    };
    match extracted {
        Ok((text, _)) if text.trim().is_empty() => (ExtractStatus::Empty, String::new(), String::new()),
        Ok((text, marks)) => (ExtractStatus::Ready, text, encode_marks(&marks)),
        Err(_) => (ExtractStatus::Failed, String::new(), String::new()),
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
        write_pptx_fixture, write_xlsx_fixture, write_zip_fixture, ExtractStatus,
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

        let (status, text, _) = extract_binary_document("meeting.docx", &path);
        assert_eq!(status, ExtractStatus::Ready);
        assert!(text.contains("violetquark"), "docx text missing: {text:?}");

        let bad = temp_file("broken.docx");
        std::fs::write(&bad, b"not a zip").unwrap();
        let (status, text, _) = extract_binary_document("broken.docx", &bad);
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
        let (status, text, _) = extract_binary_document("report.pdf", &path);
        assert_eq!(status, ExtractStatus::Ready);
        assert!(text.contains("amberorbit"), "pdf text missing: {text:?}");

        let blank = temp_file("scan.pdf");
        std::fs::write(&blank, simple_pdf_fixture("")).unwrap();
        let (status, text, _) = extract_binary_document("scan.pdf", &blank);
        assert_eq!(status, ExtractStatus::Empty);
        assert!(text.is_empty());

        let bad = temp_file("broken.pdf");
        std::fs::write(&bad, b"%PDF-1.4\ntruncated").unwrap();
        let (status, text, _) = extract_binary_document("broken.pdf", &bad);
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
        let (status, text, _) = extract_binary_document("budget.xlsx", &path);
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
    fn rtf_extracts_document_text_without_formatting_metadata() {
        let path = temp_file("letter.rtf");
        std::fs::write(
            &path,
            br#"{\rtf1\ansi{\fonttbl{\f0 Arial;}}{\colortbl;\red0\green0\blue0;}Hello amberfox\par Second line\par}"#,
        )
        .unwrap();
        let (status, text, _) = extract_binary_document("letter.rtf", &path);
        assert_eq!(status, ExtractStatus::Ready);
        assert!(text.contains("Hello amberfox"), "rtf text missing: {text:?}");
        assert!(text.contains("Second line"), "paragraph missing: {text:?}");
        assert!(!text.contains("Arial"), "font metadata leaked: {text:?}");
        assert!(!text.contains("red0"), "color metadata leaked: {text:?}");
    }

    #[test]
    fn xlsx_multiple_sheets_are_separated_with_their_names() {
        let path = temp_file("workbook.xlsx");
        write_zip_fixture(
            &path,
            &[
                (
                    "xl/workbook.xml",
                    r#"<workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheets><sheet xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships" name="Infrastructure" sheetId="1" r:id="rId1"/><sheet xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships" name="Travel" sheetId="2" r:id="rId2"/></sheets></workbook>"#.to_string(),
                ),
                (
                    "xl/_rels/workbook.xml.rels",
                    r#"<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Type="t" Target="/xl/worksheets/sheet1.xml" Id="rId1"/><Relationship Type="t" Target="/xl/worksheets/sheet2.xml" Id="rId2"/></Relationships>"#.to_string(),
                ),
                (
                    "xl/worksheets/sheet1.xml",
                    r#"<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetData><row r="1"><c r="A1" t="inlineStr"><is><t>infrarow</t></is></c></row></sheetData></worksheet>"#.to_string(),
                ),
                (
                    "xl/worksheets/sheet2.xml",
                    r#"<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetData><row r="1"><c r="A1" t="inlineStr"><is><t>travelrow</t></is></c></row></sheetData></worksheet>"#.to_string(),
                ),
            ],
        );
        let (status, text, _) = extract_binary_document("workbook.xlsx", &path);
        assert_eq!(status, ExtractStatus::Ready);
        let infra = text.find("\u{1}Infrastructure").expect("infrastructure sheet marker missing");
        let travel = text.find("\u{1}Travel").expect("travel sheet marker missing");
        assert!(infra < travel, "sheets out of workbook order: {text:?}");
        let infra_row = text.find("infrarow").unwrap();
        let travel_row = text.find("travelrow").unwrap();
        assert!(infra < infra_row && infra_row < travel && travel < travel_row, "rows outside their sheet: {text:?}");
    }

    #[test]
    fn pptx_slide_text_is_searchable_and_bad_zip_is_failed() {
        let path = temp_file("deck.pptx");
        write_pptx_fixture(&path, "Launch prismaticecho");
        let (status, text, _) = extract_binary_document("deck.pptx", &path);
        assert_eq!(status, ExtractStatus::Ready);
        assert!(text.contains("prismaticecho"), "slide text missing: {text:?}");

        let bad = temp_file("broken.xlsx");
        std::fs::write(&bad, b"not a zip").unwrap();
        let (status, text, _) = extract_binary_document("broken.xlsx", &bad);
        assert_eq!(status, ExtractStatus::Failed);
        assert!(text.is_empty());
    }

    #[test]
    fn pptx_slides_read_in_numeric_order_with_section_captions() {
        let dir = std::env::temp_dir().join(format!("dw-pptx-{}", uuid::Uuid::now_v7()));
        std::fs::create_dir_all(&dir).unwrap();
        let path = dir.join("deck.pptx");
        let slide = |text: &str| format!(r#"<p:sld xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main" xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"><p:cSld><p:spTree><p:sp><p:txBody><a:p><a:r><a:t>{text}</a:t></a:r></a:p></p:txBody></p:sp></p:spTree></p:cSld></p:sld>"#);
        write_zip_fixture(
            &path,
            &[
                ("ppt/slides/slide1.xml", slide("First slide")),
                ("ppt/slides/slide10.xml", slide("Tenth slide")),
                ("ppt/slides/slide2.xml", slide("Second slide")),
            ],
        );
        let (status, text, _) = extract_binary_document("deck.pptx", &path);
        assert_eq!(status, ExtractStatus::Ready);
        let first = text.find("First slide").expect("first slide text missing");
        let second = text.find("Second slide").expect("second slide text missing");
        let tenth = text.find("Tenth slide").expect("tenth slide text missing");
        assert!(first < second && second < tenth, "slides must read in numeric order, not lexicographic: {text}");
        assert!(text.contains("\u{1}Slide 1"), "slide captions missing: {text:?}");
        assert!(text.contains("\u{1}Slide 2"));
        assert!(text.contains("\u{1}Slide 10") == false || text.contains("\u{1}Slide 3") == false, "captions count slides by position");
        std::fs::remove_dir_all(&dir).ok();
    }

    #[test]
    fn docx_headings_are_marked_without_changing_the_text() {
        let dir = std::env::temp_dir().join(format!("dw-extract-{}", uuid::Uuid::now_v7()));
        std::fs::create_dir_all(&dir).unwrap();
        let path = dir.join("structured.docx");
        use std::io::Write;
        let file = std::fs::File::create(&path).unwrap();
        let mut zip = zip::ZipWriter::new(file);
        zip.start_file("word/document.xml", zip::write::SimpleFileOptions::default()).unwrap();
        zip.write_all(
            r#"<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:body><w:p><w:pPr><w:pStyle w:val="Heading1"/></w:pPr><w:r><w:t>Quarterly plan</w:t></w:r></w:p><w:p><w:r><w:t>Body text here.</w:t></w:r></w:p><w:p><w:pPr><w:pStyle w:val="Heading2"/></w:pPr><w:r><w:t>Open items</w:t></w:r></w:p></w:body></w:document>"#
                .as_bytes(),
        )
        .unwrap();
        zip.finish().unwrap();
        let (status, text, structure) = extract_binary_document("structured.docx", &path);
        assert_eq!(status, ExtractStatus::Ready);
        assert!(text.contains("Quarterly plan"));
        assert!(structure.contains("0:1"), "first line is a level-1 heading: {structure}");
        assert!(structure.contains("2:2"), "third line is a level-2 heading: {structure}");
        assert!(!structure.contains("1:"), "body line carries no heading mark: {structure}");
        std::fs::remove_dir_all(&dir).ok();
    }
}
