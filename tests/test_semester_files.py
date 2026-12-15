import csv
import io
from datetime import date, time
from zipfile import ZIP_DEFLATED, ZipFile

import pytest

from app.semester import parse_semester
from app.semester_files import MAX_BYTES, MAX_COLS, MAX_EXPANDED, MAX_ROWS, read_table


def _save(tmp_path, book):
    file = tmp_path / '学期.XLSX'
    book.save(file)
    book.close()
    return file


@pytest.fixture
def book():
    from openpyxl import Workbook
    return Workbook()


@pytest.mark.parametrize('ext,encoding', [('tsv','utf-8-sig'), ('csv','gb18030'), ('txt','utf-8')])
def test_read_plain_text(tmp_path, ext, encoding):
    path = tmp_path / ('测试.' + ext)
    text = '课程,星期,周次,开始,结束,地点\r\n数学,周五,每周,08:00,09:00,B座'
    if ext == 'tsv':
        text = text.replace(',', '\t')
    path.write_bytes(text.encode(encoding))
    rows = parse_semester(read_table(str(path)), '2026-09-07', 18)
    assert len(rows) == 18 and rows[0]['title'] == '数学'


def test_first_and_last_sheets_empty_time_and_optional_location(tmp_path, book):
    sheet = book.create_sheet('秋季')
    sheet.append(['课程', '星期', '周次', '开始', '结束', '地点'])
    sheet.append(['体育', 3, '2-16双周', time(8), time(9, 30)])
    book.create_sheet('留空')
    rows = parse_semester(read_table(_save(tmp_path, book)), '2026-09-07', 16)
    assert len(rows) == 8 and rows[0]['location'] == ''
    assert (rows[0]['start'], rows[0]['end']) == ('08:00', '09:30')


def test_matrix_and_dates_preserved(tmp_path, book):
    book.active.append(['节次', date(2026, 9, 7), date(2026, 9, 8)])
    book.active.append(['第1节', None, '英语\n外语楼'])
    matrix = read_table(_save(tmp_path, book))
    assert list(csv.reader(io.StringIO(matrix), delimiter='\t')) == [
        ['节次', '2026-09-07', '2026-09-08'], ['第1节', '', '英语\n外语楼']]


def test_reject_multiple_sheets_even_if_hidden(tmp_path, book):
    book.active.append(['一'])
    second = book.create_sheet('第二周')
    second.append(['二'])
    second.sheet_state = 'hidden'
    with pytest.raises(ValueError, match='多个非空'):
        read_table(_save(tmp_path, book))


def test_formula_never_silently_dropped(tmp_path, book):
    book.active.append(['=1+2'])
    with pytest.raises(ValueError, match='公式'):
        read_table(_save(tmp_path, book))


@pytest.mark.parametrize('row,col', [(1, MAX_COLS + 1), (MAX_ROWS + 1, 1)])
def test_limit_xlsx(tmp_path, book, row, col):
    book.active.cell(row, col, '课程')
    with pytest.raises(ValueError, match='最多'):
        read_table(_save(tmp_path, book))


@pytest.mark.parametrize('data', [b'X' * (MAX_BYTES + 1), b'x\n' * (MAX_ROWS + 1),
                                  b'x\t' * MAX_COLS, b'\x00', b''],
                         ids=['file-size', 'rows', 'columns', 'binary', 'empty'])
def test_limit_text(tmp_path, data):
    file = tmp_path / 'a.tsv'
    file.write_bytes(data)
    with pytest.raises(ValueError):
        read_table(file)


def test_limit_expanded(tmp_path):
    file = tmp_path / 'a.xlsx'
    with ZipFile(file, 'w', ZIP_DEFLATED) as archive:
        archive.writestr('data', b'Z' * (MAX_EXPANDED + 1))
    with pytest.raises(ValueError, match='解压'):
        read_table(file)
