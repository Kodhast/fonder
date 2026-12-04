"""Påhittad Avanza-transaktionsexport (xlsx) för AvanzaTransactionsParserTest.

Samma struktur som Avanzas export: ett blad "in", rubrikrad i rad 1, strängar som sharedStrings
(t="s"), datum som Excel-serienummer med stil s="1" (mm-dd-yy), tal som numeriska celler och tomma
celler som saknas helt. Fonder, ISIN, kontonummer och belopp är påhittade.
"""
import sys
import zipfile
from datetime import date
from xml.sax.saxutils import escape

out = sys.argv[1]
header = ["Datum", "Konto", "Typ av transaktion", "Värdepapper/beskrivning", "Antal", "Kurs", "Belopp",
          "Transaktionsvaluta", "Courtage", "Valutakurs", "Instrumentvaluta", "ISIN", "Resultat"]
rows = [
    (date(2026, 11, 2), 9100001, "Insättning", "Insättning", None, None, 50000, "SEK", None, None, None, None, None),
    (date(2026, 11, 3), 9100001, "Köp", "Testfond Global Index A", 87.2519, 123.45, -10771.25, "SEK", None, None, "SEK", "SE0000000301", None),
    (date(2026, 11, 5), 9100002, "Köp", "Exempelbolaget B", 10, 250.5, -2506.5, "SEK", 1.5, None, "SEK", "SE0000000302", None),
    (date(2026, 11, 20), 9100001, "Sälj", "Testfond Global Index A", -20.5, 130.1, 2667.05, "SEK", None, None, "SEK", "SE0000000301", 136.33),
    (date(2026, 11, 25), 9100002, "Utdelning", "Exempelbolaget B", 10, 2, 20, "SEK", None, None, "SEK", "SE0000000302", None),
    (date(2026, 12, 1), 9100001, "Insättning", "Insättning", None, None, 1000, "SEK", None, None, None, None, None),
]

strings = []
def sst(s):
    if s not in strings:
        strings.append(s)
    return strings.index(s)

def col(i):
    return "ABCDEFGHIJKLM"[i]

def cell(ref, v):
    if v is None:
        return ""
    if isinstance(v, date):
        serial = (v - date(1899, 12, 30)).days
        return f'<c r="{ref}" s="1"><v>{serial}</v></c>'
    if isinstance(v, str):
        return f'<c r="{ref}" t="s"><v>{sst(v)}</v></c>'
    return f'<c r="{ref}"><v>{v}</v></c>'

sheet_rows = []
for r, values in enumerate([header] + rows, start=1):
    cells = "".join(cell(f"{col(i)}{r}", v) for i, v in enumerate(values))
    sheet_rows.append(f'<row r="{r}">{cells}</row>')

NS = 'xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"'
RNS = 'xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"'
DECL = '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>\n'
files = {
    "[Content_Types].xml": DECL + '<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">'
        '<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>'
        '<Default Extension="xml" ContentType="application/xml"/>'
        '<Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>'
        '<Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>'
        '<Override PartName="/xl/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml"/>'
        '<Override PartName="/xl/sharedStrings.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sharedStrings+xml"/>'
        '<Override PartName="/docProps/app.xml" ContentType="application/vnd.openxmlformats-officedocument.extended-properties+xml"/>'
        '</Types>',
    "_rels/.rels": DECL + '<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">'
        '<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/>'
        '<Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/extended-properties" Target="docProps/app.xml"/>'
        '</Relationships>',
    "docProps/app.xml": DECL + '<Properties xmlns="http://schemas.openxmlformats.org/officeDocument/2006/extended-properties"><Application>Excel Android</Application></Properties>',
    "xl/workbook.xml": DECL + f'<workbook {NS} {RNS}><sheets><sheet name="in" sheetId="1" r:id="rId1"/></sheets></workbook>',
    "xl/_rels/workbook.xml.rels": DECL + '<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">'
        '<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/>'
        '<Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/>'
        '<Relationship Id="rId3" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/sharedStrings" Target="sharedStrings.xml"/>'
        '</Relationships>',
    "xl/styles.xml": DECL + f'<styleSheet {NS}><fonts count="1"><font><sz val="11"/><name val="Calibri"/></font></fonts>'
        '<fills count="1"><fill><patternFill patternType="none"/></fill></fills><borders count="1"><border/></borders>'
        '<cellStyleXfs count="1"><xf numFmtId="0" fontId="0" fillId="0" borderId="0"/></cellStyleXfs>'
        '<cellXfs count="2"><xf numFmtId="0" fontId="0" fillId="0" borderId="0" xfId="0"/>'
        '<xf numFmtId="14" fontId="0" fillId="0" borderId="0" xfId="0" applyNumberFormat="1"/></cellXfs></styleSheet>',
    "xl/worksheets/sheet1.xml": DECL + f'<worksheet {NS} {RNS}><dimension ref="A1:M{len(rows) + 1}"/><sheetData>' + "".join(sheet_rows) + '</sheetData></worksheet>',
}
files["xl/sharedStrings.xml"] = DECL + f'<sst {NS} count="{len(strings)}" uniqueCount="{len(strings)}">' + "".join(
    f"<si><t>{escape(s)}</t></si>" for s in strings) + "</sst>"

order = ["[Content_Types].xml", "_rels/.rels", "docProps/app.xml", "xl/workbook.xml", "xl/_rels/workbook.xml.rels",
         "xl/styles.xml", "xl/sharedStrings.xml", "xl/worksheets/sheet1.xml"]
with zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED) as z:
    for name in order:
        info = zipfile.ZipInfo(name, date_time=(2026, 12, 4, 0, 0, 0))
        info.compress_type = zipfile.ZIP_DEFLATED
        z.writestr(info, files[name].encode("utf-8"))
