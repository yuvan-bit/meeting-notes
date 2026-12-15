"""Bounded file import for the local semester preview. No formulas are executed."""
from __future__ import annotations

import csv
import io
from datetime import date, datetime, time
from pathlib import Path
from zipfile import ZipFile

MAX_BYTES = 2 * 1024 * 1024
MAX_EXPANDED = 16 * 1024 * 1024
MAX_ROWS = 2000
MAX_COLS = 64


def _dimensions(row: int, columns: int) -> None:
    if row > MAX_ROWS or columns > MAX_COLS:
        raise ValueError(f'课表最多支持 {MAX_ROWS} 行、{MAX_COLS} 列，请只保留课程区域')


def _read_text(data: bytes) -> str:
    try:
        text = data.decode('utf-8-sig')
    except UnicodeDecodeError:
        try:
            text = data.decode('gb18030')
        except UnicodeDecodeError as exc:
            raise ValueError('请将课表另存为 UTF-8 或 GB18030 编码') from exc
    if '\x00' in text:
        raise ValueError('请将课表另存为 UTF-8 或 GB18030 编码')
    text = text.replace('\r\n', '\n').replace('\r', '\n').lstrip('\n')
    first = text.partition('\n')[0]
    sep = '\t' if '\t' in first else ',' if ',' in first else '，'
    reader = csv.reader(io.StringIO(text), delimiter=sep, strict=True, skipinitialspace=True)
    try:
        for row in reader:
            _dimensions(reader.line_num, len(row))
    except csv.Error as exc:
        raise ValueError(f'第 {reader.line_num} 行的列过长或格式错误，请检查分隔符和引号') from exc
    return text


def _cell(cell) -> str:
    value = cell.value
    if value is None:
        return ''
    if cell.data_type in ('f', 'e'):
        raise ValueError(f'单元格 {cell.coordinate} 含公式或错误，请在副本里粘贴为值并检查')
    if isinstance(value, datetime) and value.time() == time.min:
        return value.date().isoformat()
    if isinstance(value, (datetime, time)):
        return value.isoformat(timespec='seconds' if value.second or value.microsecond else 'minutes')
    if isinstance(value, date):
        return value.isoformat()
    if isinstance(value, float) and value.is_integer():
        return str(int(value))
    return str(value).strip()


def _read_xlsx(data: bytes) -> str:
    try:
        import defusedxml.ElementTree  # noqa: F401 - required for openpyxl's XML readers
        from openpyxl import load_workbook
        from openpyxl.xml import DEFUSEDXML
    except ImportError as exc:
        raise ValueError('Excel 支持需安装 openpyxl 和 defusedxml，或另存为 CSV') from exc
    if not DEFUSEDXML:
        raise ValueError('Excel 安全解析未启用，请另存为 CSV')
    source = io.BytesIO(data)
    with ZipFile(source) as archive:
        parts = archive.infolist()
        if len(parts) > 512 or sum(p.file_size for p in parts) > MAX_EXPANDED:
            raise ValueError('Excel 解压后不能超过 16 MiB 或 512 个文件，请仅导出课表')
    source.seek(0)
    book = load_workbook(source, read_only=True, data_only=False, keep_links=False)
    try:
        table = []
        size = 0
        for sheet in book.worksheets:
            # Excel exports sometimes set a stale used range (e.g. A1:A1), so inspect actual rows.
            sheet.reset_dimensions()
            current = []
            for n, cells in enumerate(sheet.iter_rows(), 1):
                _dimensions(n, len(cells))
                row = [_cell(cell) for cell in cells]
                while row and not row[-1]:
                    row.pop()
                if row:
                    if table:
                        raise ValueError('Excel 含多个非空工作表，请先合并或只导出完整学期的课程表')
                    size += sum(len(value.encode('utf-8')) for value in row)
                    if size > MAX_BYTES:
                        raise ValueError('课表文字超过 2 MiB，请只保留课程区域')
                if current or row:
                    current.append(row)
            if current:
                table = current
    finally:
        book.close()
    width = max(map(len, table), default=0)
    output = io.StringIO(newline='')
    writer = csv.writer(output, delimiter='\t', lineterminator='\r\n')
    for row in table:
        # Keep empty cells, including trailing optional fields, when converting a matrix to TSV.
        writer.writerow(row + [''] * (width - len(row)))
    return output.getvalue().rstrip('\r\n')


def read_table(path: str) -> str:
    """Return text for the preview. XLSX is converted to TSV, preserving multiline cells."""
    if not path:
        raise ValueError('请先选择课表文件')
    file = Path(path)
    ext = file.suffix.lower()
    if ext not in {'.xlsx', '.csv', '.tsv', '.txt'}:
        raise ValueError('支持 .xlsx、.csv、.tsv 和 .txt 文件，旧版 .xls 请先另存为 .xlsx')
    try:
        with file.open('rb') as source:
            data = source.read(MAX_BYTES + 1)
    except OSError as exc:
        raise ValueError('无法读取课表，请重新选择文件') from exc
    if len(data) > MAX_BYTES:
        raise ValueError('课表文件不能超过 2 MiB')
    try:
        text = _read_xlsx(data) if ext == '.xlsx' else _read_text(data)
    except ValueError:
        raise
    except Exception as exc:
        raise ValueError('无法解析课表，请检查文件是否损坏、加密或格式不符') from exc
    if not text.strip():
        raise ValueError('课表为空，请确认文件中有可读取的文字')
    return text
