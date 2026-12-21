// Run the production KINGOSOFT extractor against synthetic timetable pages in Chromium.
// node android/app/src/test/js/academic_kingosoft.test.cjs
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const {spawnSync} = require('node:child_process');
const assert = require('node:assert/strict');
const source = fs.readFileSync(process.env.ACADEMIC_KINGOSOFT_SCRIPT || path.resolve(__dirname, '../../main/res/raw/academic_kingosoft.js'), 'utf8');
const chrome = process.env.CHROME_BIN || 'C:/Program Files/Google/Chrome/Application/chrome.exe';
const directory = fs.mkdtempSync(path.join(os.tmpdir(), 'academic-kingosoft-fixtures-'));
const page = path.join(directory, 'fixtures.html');
async function runFixtures(source) {
  const cases = [];
  const check = (condition, message) => { if (!condition) throw Error(message); };
  const days = '<tr><th>节次</th>' + ['一','二','三','四','五','六','日'].map((day, index) => '<th>星期' + day + '<br>12-' + (20 + index) + '</th>').join('') + '</tr>';
  const cell = (name, teacher, weeks, room) => name + '<br>' + teacher + '<br>' + weeks + '<br>' + room;
  const grid = rows => '<table>' + days + rows + '</table>';
  const run = () => new Function('return (' + source + ')')();
  const test = async (name, body) => {
    try { document.getElementById('fixture').innerHTML = ''; await body(); cases.push({name, passed: true}); }
    catch (error) { cases.push({name, passed: false, reason: error.message}); }
  };
  const host = document.getElementById('fixture');

  await test('reads_kingosoft_grid_cells_with_section_and_text', () => {
    host.innerHTML = grid(
      '<tr><th>1-2<br>08:20-09:05</th><td>' + cell('高等数学A', '示例教师', '1-16[1-2]', '南教101') + '</td><td></td><td></td><td></td><td></td><td></td><td></td></tr>' +
      '<tr><th>3-4<br>10:15-11:00</th><td></td><td></td><td>' + cell('程序设计基础', '教师乙', '1-8,10-16[3-4]', '实验楼302') + cell('大学英语', '教师丙', '1-8(单)[3-4]', '北教201') + '</td><td></td><td></td><td></td><td></td></tr>'
    );
    const result = run();
    check(result.state === 'ready', 'expected ready got ' + result.state + '/' + result.errorName);
    check(result.cells.length === 2, 'expected 2 cells, got ' + result.cells.length);
    check(result.cells[0].day === 1 && result.cells[0].section === '1-2', 'day or section mismatch');
    check(result.cells[0].text.includes('高等数学A') && result.cells[0].text.includes('1-16[1-2]'), 'cell text lost');
    check(result.cells[1].day === 3 && result.cells[1].text.includes('大学英语') && result.cells[1].text.includes('\n'), 'multi-course cell or line breaks lost');
    check(result.skipped === 0 && result.truncated === false, 'unexpected skipped/truncated');
  });

  await test('accepts_five_day_and_short_weekday_headers', () => {
    host.innerHTML = '<table><tr><td>节次</td><td>周一</td><td>周二</td><td>周三</td><td>周四</td><td>周五</td></tr>' +
      '<tr><td>5-6</td><td></td><td></td><td>' + cell('形势与政策', '教师A', '7-9[5-6]', '信息楼101') + '</td><td></td><td></td></tr></table>';
    const result = run();
    check(result.state === 'ready' && result.cells.length === 1, 'five-day header was not read');
    check(result.cells[0].day === 3 && result.cells[0].section === '5-6', 'wrong weekday/section');
  });

  await test('rowspanned_course_cell_is_read_once', () => {
    host.innerHTML = '<table>' + days +
      '<tr><td rowspan=2>3-4</td><td></td><td rowspan=2>' + cell('大学物理', '教师D', '1-16[3-4]', '实验楼B203') + '</td><td></td><td></td><td></td><td></td><td></td></tr>' +
      '<tr><td></td><td></td><td></td><td></td><td></td><td></td></tr></table>';
    const result = run();
    check(result.cells.length === 1 && result.cells[0].day === 2, 'rowspan duplicated or shifted course: ' + JSON.stringify(result.cells));
  });

  await test('same_origin_iframe_is_scanned', () => {
    const frame = document.createElement('iframe');
    host.append(frame);
    frame.contentDocument.body.innerHTML = grid('<tr><td>1-2</td><td>' + cell('嵌入课程', '教师E', '1-8[1-2]', 'A101') + '</td><td></td><td></td><td></td><td></td><td></td><td></td></tr>');
    const result = run();
    check(result.state === 'ready' && result.cells.length === 1 && result.cells[0].text.includes('嵌入课程'), 'iframe timetable not read');
  });

  await test('ignores_hidden_and_unrelated_tables', () => {
    host.innerHTML = '<div style="display:none">' + grid('<tr><td>1-2</td><td>' + cell('隐藏课程', 'X', '1-16[1-2]', 'A101') + '</td></tr>') + '</div>' +
      '<table><tr><td>说明</td><td>没有课表</td></tr></table>';
    const result = run();
    check(result.state === 'empty' && result.cells.length === 0, 'hidden/unrelated content was read');
  });

  await test('prefers_table_with_week_markers_and_keeps_title', () => {
    host.innerHTML = '<table><tr><th>星期</th><th>星期一</th><th>星期二</th><th>星期三</th></tr>' +
      '<tr><td>1-2</td><td>占位</td><td>占位</td><td>占位</td></tr></table>' +
      grid('<tr><td>7-8</td><td></td><td title="人工智能导论\n赵老师\n2-16[7-8]\n工学楼203"></td><td></td><td></td><td></td><td></td><td></td></tr>');
    const result = run();
    check(result.state === 'ready' && result.cells.length === 1, 'marker table was not preferred');
    check(result.cells[0].day === 2 && result.cells[0].title.includes('人工智能导论'), 'title attribute fallback lost');
  });

  await test('nested_layout_table_does_not_duplicate_courses', () => {
    host.innerHTML = '<table><tr><td>' + grid('<tr><td>1-2</td><td>' + cell('嵌套课程', '教师F', '1-8[1-2]', 'A102') + '</td><td></td><td></td><td></td><td></td><td></td><td></td></tr>') + '</td></tr></table>';
    const result = run();
    check(result.state === 'ready' && result.cells.length === 1, 'nested table duplicated or failed');
  });

  await test('caps_huge_tables_and_reports_truncation', () => {
    const rows = [];
    for (let i = 0; i < 410; i++) rows.push('<tr><td>1</td><td>' + cell('课程' + i, '教师', '1-2[1-1]', 'A101') + '</td><td></td><td></td><td></td><td></td><td></td><td></td></tr>');
    host.innerHTML = grid(rows.join(''));
    const result = run();
    check(result.cells.length === 400 && result.truncated === true, 'cap not applied: ' + result.cells.length + '/' + result.truncated);
  });

  await test('script_errors_return_sanitized_diagnostic', () => {
    host.innerHTML = grid('<tr><td>1-2</td><td>' + cell('课程', '教师', '1-2[1-2]', 'A101') + '</td><td></td><td></td><td></td><td></td><td></td><td></td></tr>');
    const table = host.querySelector('table');
    Object.defineProperty(table, 'rows', {get: () => { throw new RangeError('synthetic private detail'); }});
    const result = run();
    check(result.state === 'script_error' && result.errorName === 'RangeError', 'error state/type lost');
    check(!JSON.stringify(result).includes('synthetic private'), 'error message leaked');
  });

  document.getElementById('result').textContent = JSON.stringify(cases);
}
try {
  fs.writeFileSync(page, '<!doctype html><meta charset="utf-8"><div id="fixture"></div><pre id="result"></pre><script>(' + runFixtures.toString() + ')(' + JSON.stringify(source) + ');</script>');
  const browser = spawnSync(chrome, ['--headless=new', '--disable-gpu', '--no-first-run', '--no-default-browser-check', '--disable-background-networking', '--user-data-dir=' + path.join(directory, 'profile'), '--dump-dom', '--virtual-time-budget=2000', page], {encoding: 'utf8', timeout: 30000, maxBuffer: 8 * 1024 * 1024, windowsHide: true});
  assert.equal(browser.status, 0, 'Chromium did not complete fixtures');
  const encoded = browser.stdout.match(/<pre id="result">([^<]+)<\/pre>/)?.[1];
  assert.ok(encoded, 'Chromium returned no fixture results');
  const results = JSON.parse(encoded.replaceAll('&quot;', '"').replaceAll('&amp;', '&').replaceAll('&lt;', '<').replaceAll('&gt;', '>'));
  for (const result of results) assert.ok(result.passed, result.name + ' — ' + result.reason);
  console.log('PASS ' + results.length + ' production KINGOSOFT DOM fixtures in Chromium');
} finally {
  fs.rmSync(directory, {recursive: true, force: true, maxRetries: 5, retryDelay: 300});
}
