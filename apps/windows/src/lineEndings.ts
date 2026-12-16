/** Newline fidelity for the textarea editor.
 *
 * HTML textareas canonicalise every line break to LF. The document model must
 * not: a Windows file often uses CRLF, and rewriting every unchanged line just
 * because one character was typed creates false noise and can destroy intent.
 * These functions keep the textarea in its required LF representation while
 * carrying newline identity through each edit in the document model.
 */

export type NewlineStyle = '\r\n' | '\n' | '\r';

/** The representation an HTML textarea is allowed to display/edit. */
export function textareaValue(text: string): string {
  return text.replace(/\r\n/g, '\n').replace(/\r/g, '\n');
}

function newlineStyles(text: string): NewlineStyle[] {
  const styles: NewlineStyle[] = [];
  for (let i = 0; i < text.length; i += 1) {
    if (text[i] === '\r') {
      if (text[i + 1] === '\n') {
        styles.push('\r\n');
        i += 1;
      } else {
        styles.push('\r');
      }
    } else if (text[i] === '\n') {
      styles.push('\n');
    }
  }
  return styles;
}

/** Dominant newline style used for newly inserted line breaks. */
export function preferredLineEnding(text: string): '\r\n' | '\n' {
  let crlf = 0;
  let lf = 0;
  for (let i = 0; i < text.length; i += 1) {
    if (text[i] === '\r' && text[i + 1] === '\n') {
      crlf += 1;
      i += 1;
    } else if (text[i] === '\n') {
      lf += 1;
    } else if (text[i] === '\r') {
      // A lone classic-Mac CR is not a reason to keep producing CRs in a
      // Windows workspace, but it should count against turning the file CRLF.
      lf += 1;
    }
  }
  return crlf > 0 && crlf >= lf ? '\r\n' : '\n';
}

function countLf(text: string, start: number, end: number): number {
  let count = 0;
  for (let i = start; i < end; i += 1) {
    if (text[i] === '\n') count += 1;
  }
  return count;
}

/**
 * Merges one LF-only textarea value back into the model that was visible before
 * the edit. Newline sequences outside the changed span keep their exact prior
 * bytes, including lone LF/CR in a mixed file. Newline sequences introduced by
 * the changed span use `preferred`.
 *
 * A textarea cannot express an intentional change of an unchanged newline's
 * style, so identical logical text is treated as unchanged bytes.
 */
export function mergeTextareaEdit(
  beforeModel: string,
  afterTextarea: string,
  preferred: '\r\n' | '\n',
): string {
  // Browsers are specified to expose LF here, but normalise defensively: paste
  // paths and test doubles must not let a raw CR enter the model as if it were
  // ordinary text.
  const after = textareaValue(afterTextarea);
  const beforeTextarea = textareaValue(beforeModel);
  if (beforeTextarea === after) return beforeModel;

  let prefix = 0;
  const prefixLimit = Math.min(beforeTextarea.length, after.length);
  while (prefix < prefixLimit && beforeTextarea[prefix] === after[prefix]) prefix += 1;

  let suffix = 0;
  const suffixLimit = Math.min(beforeTextarea.length - prefix, after.length - prefix);
  while (
    suffix < suffixLimit &&
    beforeTextarea[beforeTextarea.length - 1 - suffix] === after[after.length - 1 - suffix]
  ) {
    suffix += 1;
  }

  const styles = newlineStyles(beforeModel);
  const beforeNewlineTotal = styles.length;
  const afterNewlineTotal = countLf(after, 0, after.length);
  const prefixNewlines = countLf(beforeTextarea, 0, prefix);
  const suffixNewlines = countLf(beforeTextarea, beforeTextarea.length - suffix, beforeTextarea.length);
  const afterSuffixStart = afterNewlineTotal - suffixNewlines;
  const beforeSuffixStart = beforeNewlineTotal - suffixNewlines;

  let merged = '';
  let ordinal = 0;
  for (let i = 0; i < after.length; i += 1) {
    const char = after[i];
    if (char !== '\n') {
      merged += char;
      continue;
    }

    let style: NewlineStyle = preferred;
    if (ordinal < prefixNewlines) {
      style = styles[ordinal] ?? preferred;
    } else if (ordinal >= afterSuffixStart) {
      style = styles[beforeSuffixStart + (ordinal - afterSuffixStart)] ?? preferred;
    }
    merged += style;
    ordinal += 1;
  }
  return merged;
}
