// Run the production extractor against synthetic pages in an installed Chromium browser.
// node android/app/src/test/js/academic_portal.test.cjs
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const {spawnSync} = require('node:child_process');
const assert = require('node:assert/strict');
const source = fs.readFileSync(process.env.ACADEMIC_PORTAL_SCRIPT || path.resolve(__dirname, '../../main/res/raw/academic_portal.js'), 'utf8');
const chrome = process.env.CHROME_BIN || 'C:/Program Files/Google/Chrome/Application/chrome.exe';
const directory = fs.mkdtempSync(path.join(os.tmpdir(), 'academic-portal-fixtures-'));
const page = path.join(directory, 'fixtures.html');
async function runFixtures(source) {
  const cases = [];
  const details = '合成课程<br>周数:1-8周<br>地点:A101<br>教师:示例';
  const list = '<table><thead><tr><th>星期</th><th>节次</th><th>课程信息</th></tr></thead><tbody><tr><td rowspan=2>星期一</td><td>1-2</td><td>' + details + '</td></tr><tr><td>3-4</td><td>' + details + '</td></tr></tbody></table>';
  const days = '<tr><th>节次</th>' + ['一','二','三','四','五','六','日'].map(day => '<th>周' + day + '</th>').join('') + '</tr>';
  const check = (condition, message) => { if (!condition) throw Error(message); };
  const run = (allowList = true, allowQuery = true, origin = 'https://jwxt.hbc.edu.cn') => new Function('location', 'return (' + source.replaceAll('__PORTAL_ALLOW_LIST_SWITCH__', String(allowList)).replaceAll('__PORTAL_ALLOW_QUERY__', String(allowQuery)) + ')')({origin});
  const test = async (name, body) => {
    try { document.getElementById('fixture').innerHTML = ''; await body(); cases.push({name, passed: true}); }
    catch (error) { cases.push({name, passed: false, reason: error.message}); }
  };
  const host = document.getElementById('fixture');
  const withSchoolArrayMethods = body => {
    const original = {some: Array.prototype.some, filter: Array.prototype.filter, every: Array.prototype.every};
    // Match the callback order observed in the school page. Restore only in this isolated fixture.
    Array.prototype.some = function (callback, receiver) {
      const context = receiver || window;
      for (let index = 0; index < this.length; index++) if (callback.call(context, index, this[index], this)) return true;
      return false;
    };
    Array.prototype.filter = function (callback, receiver) {
      const selected = [], context = receiver || window;
      for (let index = 0; index < this.length; index++) if (callback.call(context, index, this[index], this)) selected.push(this[index]);
      return selected;
    };
    Array.prototype.every = function () { return true; };
    try { return body(); }
    finally {
      Array.prototype.some = original.some;
      Array.prototype.filter = original.filter;
      Array.prototype.every = original.every;
    }
  };
  await test('school_index_first_array_callbacks_keep_list_and_review_flags', () => {
    host.innerHTML = list.replace('课程信息', '课表信息') + '<p>其他课程</p>';
    host.querySelector('tbody tr:last-child td:last-child').style.cssText = 'font-style:italic;color:rgb(200,20,20)';
    const result = withSchoolArrayMethods(() => run(false, false));
    check(result.state === 'ready' && result.cells.length === 2, 'School index-first some/filter caused ' + result.state + '/' + result.errorPhase + '/' + result.errorName);
    check(result.pending && result.other, 'School array methods corrupted review flags');
    check(result.cells[0][1] === '1-2' && result.cells[1][1] === '3-4', 'School array methods corrupted course slots');
  });
  await test('school_index_first_array_callbacks_keep_grid_metadata', () => {
    host.innerHTML = '<table>' + days + '<tr><th>3-4</th><td><div class=timetable_con><div class=title>合成课程</div><p>3-4节</p><p>1-8周(单)</p><p title=教室>A101</p><p title=教师>示例</p></div></td>' + '<td></td>'.repeat(6) + '</tr></table>';
    const result = withSchoolArrayMethods(() => run(false, false));
    check(result.state === 'ready' && result.cells.length === 1, 'School array methods corrupted grid recognition');
    check(result.cells[0][1] === '3-4' && result.cells[0][2].includes('周数:1-8周(单)') && result.cells[0][2].includes('地点:A101'), 'School index-first filter corrupted grid metadata');
  });
  await test('visible_list_rowspan_and_review_flags', () => {
    host.innerHTML = list + '<p>其他课程</p>';
    host.querySelector('tbody tr:last-child td:last-child').style.cssText = 'font-style:italic;color:rgb(200,20,20)';
    const result = run();
    check(result.state === 'ready' && result.cells.length === 2, 'Expected two list courses');
    check(result.cells[1][0] === '周一' && result.cells[1][1] === '3-4', 'Rowspan mapping failed');
    check(result.other && result.pending, 'Review flags lost');
  });
  await test('period_cell_preserves_explicit_multiline_clock_range', () => {
    host.innerHTML = list.replace('<td>1-2</td>', '<td>1-2<br>08:10-09:50</td>');
    const result = withSchoolArrayMethods(() => run(false, false));
    check(result.cells[0][1] === '1-2' && result.cells[0][3] === '08:10' && result.cells[0][4] === '09:50', 'Explicit period-cell clock was lost');
    check(result.cells[1][3] === '' && result.cells[1][4] === '', 'A clock was guessed for the next period');
  });
  await test('inline_period_clock_handles_fullwidth_school_text', () => {
    host.innerHTML = list.replace('<td>1-2</td>', '<td>第１－２节（０８：１０－０９：５０）</td>');
    const result = run(false, false);
    check(result.cells[0][1] === '1-2' && result.cells[0][3] === '08:10' && result.cells[0][4] === '09:50', 'Inline fullwidth period-clock text was not normalized');
  });
  await test('separate_start_end_columns_keep_only_the_explicit_range', () => {
    host.innerHTML = '<table><tr><th>星期</th><th>节次</th><th>课程信息</th><th>开始时间</th><th>结束时间</th></tr>' +
      '<tr><td>星期一</td><td>1-2</td><td>' + details + '</td><td>8:10</td><td>09:50</td></tr></table>';
    const result = withSchoolArrayMethods(() => run(false, false));
    check(result.cells[0][3] === '08:10' && result.cells[0][4] === '09:50', 'Dedicated clock columns were lost');
  });
  await test('dedicated_time_range_column_is_preserved', () => {
    host.innerHTML = '<table><tr><th>星期</th><th>节次</th><th>课程信息</th><th>上课时间</th></tr>' +
      '<tr><td>星期一</td><td>1-2</td><td>' + details + '</td><td>08:10 至 09:50</td></tr></table>';
    const result = run(false, false);
    check(result.cells[0][3] === '08:10' && result.cells[0][4] === '09:50', 'Dedicated time range was lost');
  });
  await test('conflicting_period_and_column_clocks_are_not_selected', () => {
    host.innerHTML = '<table><tr><th>星期</th><th>节次</th><th>课程信息</th><th>上课时间</th></tr>' +
      '<tr><td>星期一</td><td>1-2<br>08:10-09:50</td><td>' + details + '</td><td>08:20-10:00</td></tr></table>';
    const result = run(false, false);
    check(result.cells[0][1] === '1-2' && result.cells[0][3] === '' && result.cells[0][4] === '', 'Ambiguous time was selected');
  });
  await test('time_inputs_are_excluded_from_clock_evidence', () => {
    host.innerHTML = '<table><tr><th>星期</th><th>节次</th><th>课程信息</th><th>上课时间</th></tr>' +
      '<tr><td>星期一</td><td>1-2</td><td>' + details + '</td><td><input value=private>08:10-09:50</td></tr></table>';
    const result = run(false, false);
    check(result.cells[0][3] === '' && result.cells[0][4] === '' && !JSON.stringify(result).includes('private'), 'Time inputs were read');
  });
  await test('grid_row_clock_is_preserved_without_filling_other_rows', () => {
    host.innerHTML = '<table>' + days + '<tr><th>1-2<br>08:10-09:50</th><td>' + details + '</td>' + '<td></td>'.repeat(6) + '</tr></table>';
    const result = run(false, false);
    check(result.cells[0][3] === '08:10' && result.cells[0][4] === '09:50', 'Grid row clock was lost');
  });
  await test('rowspanned_grid_does_not_apply_first_period_clock_to_entire_course', () => {
    host.innerHTML = '<table>' + days + '<tr><th>1<br>08:10-08:55</th><td rowspan=2>' + details + '</td>' + '<td></td>'.repeat(6) + '</tr>' +
      '<tr><th>2<br>09:05-09:50</th>' + '<td></td>'.repeat(6) + '</tr></table>';
    const result = run(false, false);
    check(result.cells[0][1] === '1-2' && result.cells[0][3] === '' && result.cells[0][4] === '', 'First period clock was assigned to a longer lesson');
  });
  await test('grid_card_normalization_retains_labeled_course_clock', () => {
    host.innerHTML = '<table>' + days + '<tr><th>3-4</th><td><div class=timetable_con><div class=title>合成课程</div><p>3-4节</p><p>1-8周(单)</p><p>上课时间：10:10-11:50</p><p title=教室>A101</p><p title=教师>示例</p></div></td>' + '<td></td>'.repeat(6) + '</tr></table>';
    const result = withSchoolArrayMethods(() => run(false, false));
    check(result.cells[0][2].includes('上课时间：10:10-11:50'), 'Grid normalization discarded explicit course clock');
  });
  const schoolDetails = name => '<p><span>' + name + '</span></p>' +
    '<p><span>周数</span><span>：</span><span>第9周</span></p>' +
    '<p><span>校区</span><span>：</span><span>合成校区</span></p>' +
    '<p><span>地点</span><span>：</span><span>A101</span></p>' +
    '<p><span>教师</span><span>：</span><span>示例教师</span></p>';
  await test('school_course_table_header_and_same_period_rowspans', () => {
    host.innerHTML = '<table><thead><tr><th>星期</th><th>节<br>次</th><th>课表信息</th></tr></thead><tbody>' +
      '<tr><td rowspan=3><p>星期四</p></td><td rowspan=2><span>1-2</span></td><td>' + schoolDetails('合成课程甲') + '</td></tr>' +
      '<tr><td>' + schoolDetails('合成课程乙') + '</td></tr>' +
      '<tr><td><span>3-4</span></td><td>' + schoolDetails('合成课程丙') + '</td></tr>' +
      '<tr><td>星期五</td><td>5-6</td><td>' + schoolDetails('合成课程丁') + '</td></tr></tbody></table>';
    const result = run();
    check(result.state === 'ready' && result.cells.length === 4, 'School 课表信息 header was not recognized');
    check(JSON.stringify(result.cells.map(cell => cell.slice(0, 2))) === JSON.stringify([['周四','1-2'],['周四','1-2'],['周四','3-4'],['周五','5-6']]), 'Day/period rowspans mapped courses to the wrong slot');
    check(result.cells.every(cell => cell[2].includes('周数：第9周') && cell[2].includes('地点：A101') && cell[2].includes('教师：示例教师')), 'School p/span detail fields were lost');
    check(result.cells[0][2].includes('合成课程甲') && result.cells[1][2].includes('合成课程乙'), 'Two courses at the same day and period were deduplicated');
  });
  await test('school_multiple_course_details_in_one_cell_are_preserved', () => {
    host.innerHTML = '<table><tr><th>星期</th><th>节次</th><th>课表信息</th></tr>' +
      '<tr><td>星期三</td><td>7-8</td><td>' + schoolDetails('合成课程甲') + schoolDetails('合成课程乙') + '</td></tr></table>';
    const result = run();
    check(result.cells.length === 1 && result.cells[0][0] === '周三' && result.cells[0][1] === '7-8', 'Single detail cell was split into duplicate timetable slots');
    const text = result.cells[0][2];
    check(text.includes('合成课程甲') && text.includes('合成课程乙') && (text.match(/周数/g) || []).length === 2, 'Multiple course detail blocks were dropped');
    check(text.split(/\n/).some(line => line.trim() === '合成课程乙'), 'Course boundary was lost for the Kotlin detail parser');
  });
  await test('school_rowspanned_detail_is_not_read_twice', () => {
    host.innerHTML = '<table><tr><th>星期</th><th>节次</th><th>课表信息</th></tr>' +
      '<tr><td rowspan=2>星期二</td><td rowspan=2>1-2</td><td rowspan=2>' + schoolDetails('合成课程甲') + '</td></tr><tr></tr></table>';
    const result = run();
    check(result.cells.length === 1 && result.cells[0][0] === '周二' && result.cells[0][1] === '1-2', 'A shared course detail cell was read twice');
  });
  await test('school_separate_header_body_and_zero_rowspan', () => {
    host.innerHTML = '<table><thead><tr><th>星期</th><th><span>节</span><br><span>次</span></th><th>课表信息</th></tr></thead><tbody>' +
      '<tr><td rowspan=0>星期四</td><td rowspan=2>第1-2节</td><td>' + schoolDetails('合成课程甲') + '</td></tr>' +
      '<tr><td>' + schoolDetails('合成课程乙') + '</td></tr>' +
      '<tr><td>3-4</td><td>' + schoolDetails('合成课程丙') + '</td></tr></tbody>' +
      '<tbody><tr><td>星期五</td><td>5-6</td><td>' + schoolDetails('合成课程丁') + '</td></tr></tbody></table>';
    const result = run(false, false);
    check(result.state === 'ready' && result.cells.length === 4, 'Row-group/rowspan=0 school list failed');
    check(result.cells[2][0] === '周四' && result.cells[3][0] === '周五', 'Rowspan leaked across row groups');
  });
  await test('school_table_hidden_rows_and_blank_cells', () => {
    host.innerHTML = '<table><tr><th>星期</th><th>节次</th><th>课表信息</th></tr>' +
      '<tr><td rowspan=3>星期四</td><td rowspan=3>1-2</td><td>' + schoolDetails('合成课程甲') + '</td></tr>' +
      '<tr style="display:none"><td>' + schoolDetails('合成隐藏课程') + '</td></tr><tr><td>' + schoolDetails('合成课程乙') + '</td></tr>' +
      '<tr><td></td><td></td><td></td></tr></table>';
    const result = run(false, false);
    check(result.state === 'ready' && result.cells.length === 2, 'Hidden rows corrupted list spans');
    check(result.cells[1][0] === '周四' && result.cells[1][1] === '1-2', 'Visible row lost spanned labels');
  });
  await test('school_nested_layout_table_does_not_throw', () => {
    host.innerHTML = '<table><tr><td><table><tr><th>星期</th><th>节次</th><th>课表信息</th></tr>' +
      '<tr><td>星期四</td><td>1-2</td><td>' + schoolDetails('合成课程甲') + '</td></tr></table></td></tr></table>';
    const result = run(false, false);
    check(result.state === 'ready' && result.cells.length === 1, 'Nested layout table caused an error or duplicate');
  });
  await test('grid_continuous_periods_span_once', () => {
    host.innerHTML = '<table>' + days + '<tr><th>1</th><td rowspan=2>' + details + '</td>' + '<td></td>'.repeat(6) + '</tr><tr><th>2</th>' + '<td></td>'.repeat(6) + '</tr></table>';
    const result = run();
    check(result.cells.length === 1 && result.cells[0][1] === '1-2', 'Grid span was split or lost');
  });
  await test('grid_school_card_with_unlabeled_weeks', () => {
    host.innerHTML = '<table>' + days + '<tr><th>3-4</th><td><div class=timetable_con><div class=title>合成课程</div><p>3-4节</p><p>1-8周(单)</p><p title=教室>A101</p><p title=教师>示例</p></div></td>' + '<td></td>'.repeat(6) + '</tr></table>';
    const result = run();
    check(result.cells.length === 1 && result.cells[0][1] === '3-4', 'School grid card was not read');
    check(result.cells[0][2].includes('周数:1-8周(单)') && result.cells[0][2].includes('地点:A101'), 'Grid metadata was lost');
  });
  await test('same_origin_iframe', async () => {
    const frame = document.createElement('iframe'); host.append(frame);
    frame.contentDocument.body.innerHTML = list;
    const result = run();
    check(result.cells.length === 2, 'Same-origin frame was not read');
  });
  await test('list_switch_only_once_then_ready', () => {
    host.innerHTML = '<button>列表</button>';
    host.querySelector('button').onclick = () => { host.innerHTML = list; };
    check(run().action === 'list', 'Missing automatic list switch');
    check(run(false).cells.length === 2, 'Switched list not read');
  });
  await test('query_without_prior_manual_query', () => {
    host.innerHTML = '<button id=search_go>查询</button>';
    let queries = 0;
    host.querySelector('button').onclick = () => { queries++; };
    check(run(false, true).action === 'query', 'Missing automatic query');
    check(run(false, false).state === 'empty' && queries === 1, 'Query repeated');
  });
  await test('hidden_lists_and_inputs_are_excluded', () => {
    host.innerHTML = '<div style="display:none">' + list + '</div><table><tr><td><input value="private"></td></tr></table>';
    check(run(false, false).cells.length === 0, 'Hidden/input content was read');
  });
  await test('different_origin_is_rejected', () => {
    host.innerHTML = list;
    check(run(true, true, 'https://other.example').state === 'wrong_page', 'Wrong-origin page was accepted');
  });
  await test('page_script_errors_return_explicit_state', () => {
    const original = document.querySelectorAll;
    document.querySelectorAll = () => { throw Error('fixture'); };
    try {
      const result = run();
      check(result.state === 'script_error' && result.errorPhase === 'scan_tables' && result.errorName === 'Error', 'Script exception phase/type was lost');
      check(!JSON.stringify(result).includes('fixture'), 'Exception message leaked into result');
    }
    finally { document.querySelectorAll = original; }
  });
  await test('pending_style_error_returns_sanitized_diagnostic', () => {
    host.innerHTML = list;
    const original = window.getComputedStyle;
    window.getComputedStyle = element => {
      const style = original.call(window, element);
      if (!element.matches('tbody td:last-child')) return style;
      return new Proxy(style, {get: (target, key) => {
        if (key === 'color') throw new TypeError('synthetic private detail must never be returned');
        return Reflect.get(target, key, target);
      }});
    };
    try {
      const result = run(false, false);
      check(result.state === 'script_error' && result.errorPhase === 'pending_style' && result.errorName === 'TypeError', 'Pending style phase/type was lost');
      check(!JSON.stringify(result).includes('synthetic private') && !('stack' in result) && !('message' in result), 'Diagnostic exposed forbidden error text');
    } finally { window.getComputedStyle = original; }
  });
  await test('table_rows_error_returns_sanitized_diagnostic', () => {
    host.innerHTML = list;
    const table = host.querySelector('table');
    Object.defineProperty(table, 'rows', {get: () => { throw new RangeError('synthetic hidden message'); }});
    const result = run(false, false);
    check(result.state === 'script_error' && result.errorPhase === 'table_rows' && result.errorName === 'RangeError', 'Table rows phase/type was lost');
    check(!JSON.stringify(result).includes('hidden message'), 'Exception message leaked into result');
  });
  await test('read_list_error_returns_sanitized_diagnostic', () => {
    host.innerHTML = list;
    Object.defineProperty(host.querySelector('tbody td:last-child'), 'innerText', {get: () => { throw new TypeError('synthetic hidden message'); }});
    const result = run(false, false);
    check(result.state === 'script_error' && result.errorPhase === 'read_list' && result.errorName === 'TypeError', 'List phase/type was lost');
  });
  await test('read_grid_error_returns_sanitized_diagnostic', () => {
    host.innerHTML = '<table>' + days + '<tr><th>1-2</th><td>' + details + '</td>' + '<td></td>'.repeat(6) + '</tr></table>';
    const cell = host.querySelector('tr:last-child td');
    const original = cell.querySelectorAll;
    cell.querySelectorAll = selector => {
      if (selector === '.timetable_con, .kbcontent') throw new TypeError('synthetic hidden message');
      return original.call(cell, selector);
    };
    const result = run(false, false);
    check(result.state === 'script_error' && result.errorPhase === 'read_grid' && result.errorName === 'TypeError', 'Grid phase/type was lost');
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
  assert.equal(results.length, 30);
  for (const result of results) assert.ok(result.passed, result.name + ' — ' + result.reason);
  console.log('PASS ' + results.length + ' production portal DOM fixtures in Chromium');
} finally {
  fs.rmSync(directory, {recursive: true, force: true, maxRetries: 5, retryDelay: 300});
}
