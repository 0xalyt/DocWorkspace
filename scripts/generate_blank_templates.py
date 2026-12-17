#!/usr/bin/env python3
"""Regenerate the bundled blank document templates.

Development-only provenance script; the Android build uses the checked-in
assets and does not require these packages. Tested with:
python-docx 1.2.0, openpyxl 3.1.5, python-pptx 1.0.2, reportlab 5.1.0.
"""

from datetime import datetime, timezone
from io import BytesIO
from pathlib import Path
import os
import zipfile

from docx import Document
from openpyxl import Workbook
from pptx import Presentation
from reportlab.lib.pagesizes import letter
from reportlab.pdfgen import canvas

OUT = Path(__file__).resolve().parents[1] / "apps/android/app/src/main/assets/templates"
OUT.mkdir(parents=True, exist_ok=True)

word = Document()
word.add_paragraph("")
word.save(OUT / "blank.docx")

workbook = Workbook()
workbook.active.title = "Sheet1"
fixed_time = datetime(2024, 1, 1, tzinfo=timezone.utc)
workbook.properties.created = fixed_time
workbook.properties.modified = fixed_time
workbook.save(OUT / "blank.xlsx")

presentation = Presentation()
presentation.slides.add_slide(presentation.slide_layouts[6])
presentation.save(OUT / "blank.pptx")

pdf_bytes = BytesIO()
pdf = canvas.Canvas(pdf_bytes, pagesize=letter, invariant=1)
pdf.showPage()
pdf.save()
(OUT / "blank.pdf").write_bytes(pdf_bytes.getvalue())


def canonicalize_zip(path: Path) -> None:
    """Remove archive timestamps/metadata so regenerated Office templates are reproducible."""
    with zipfile.ZipFile(path, "r") as source:
        entries = [(name, source.read(name)) for name in source.namelist()]
    replacement = path.with_suffix(path.suffix + ".canonical")
    with zipfile.ZipFile(replacement, "w", compression=zipfile.ZIP_DEFLATED) as target:
        for name, data in entries:
            info = zipfile.ZipInfo(name, date_time=(1980, 1, 1, 0, 0, 0))
            info.compress_type = zipfile.ZIP_DEFLATED
            info.external_attr = 0o600 << 16
            target.writestr(info, data)
    os.replace(replacement, path)


for office_name in ("blank.docx", "blank.xlsx", "blank.pptx"):
    canonicalize_zip(OUT / office_name)

for path in sorted(OUT.iterdir()):
    print(f"{path.name}: {path.stat().st_size} bytes")
