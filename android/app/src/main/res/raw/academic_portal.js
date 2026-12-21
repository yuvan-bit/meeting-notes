// Read only after the user taps “识别当前课表”. No page data is retained.
(() => {
  const empty = (state = 'empty') => ({cells: [], other: false, pending: false, skipped: 0, state, action: ''});
  if (location.origin !== 'https://jwxt.hbc.edu.cn') return empty('wrong_page');
  const allowListSwitch = __PORTAL_ALLOW_LIST_SWITCH__;
  const allowQuery = __PORTAL_ALLOW_QUERY__;
  let phase = 'start';
  // The school page replaces some/filter with index-first callbacks. Use local iteration.
  const any = (values, predicate) => {
    for (const value of values) if (predicate(value)) return true;
    return false;
  };
  const select = (values, predicate) => {
    const selected = [];
    for (const value of values) if (predicate(value)) selected.push(value);
    return selected;
  };
  const compact = text => (text || '').normalize('NFKC').replace(/\s+/g, '');
  const clock = value => {
    const match = compact(value).match(/^([01]?\d|2[0-3]):([0-5]\d)$/);
    return match ? match[1].padStart(2, '0') + ':' + match[2] : '';
  };
  const clockRanges = value => {
    const text = (value || '').normalize('NFKC').replace(/\s+/g, ' '), ranges = [];
    const pattern = /(?:^|[^\d:])([01]?\d|2[0-3]):([0-5]\d)\s*[-~至—–－]\s*([01]?\d|2[0-3]):([0-5]\d)(?![\d:])/g;
    for (const match of text.matchAll(pattern)) {
      const start = match[1].padStart(2, '0') + ':' + match[2];
      const end = match[3].padStart(2, '0') + ':' + match[4];
      if (start < end) ranges.push([start, end]);
    }
    return ranges;
  };
  const uniqueClockRange = ranges => {
    const unique = new Map();
    for (const range of ranges) unique.set(range.join('-'), range);
    return unique.size === 1 ? unique.values().next().value : ['', ''];
  };
  const visible = element => {
    if (!element || !element.getClientRects().length) return false;
    const style = element.ownerDocument.defaultView.getComputedStyle(element);
    return style.display !== 'none' && style.visibility === 'visible' && style.opacity !== '0';
  };
  const pending = element => {
    if (!visible(element)) return false;
    const style = element.ownerDocument.defaultView.getComputedStyle(element);
    const rgb = style.color.match(/\d+/g);
    return style.fontStyle === 'italic' && rgb && +rgb[0] > 160 && +rgb[1] < 100 && +rgb[2] < 100;
  };
  const dayNumber = value => {
    const match = compact(value).match(/^(?:(?:星期|周)([一二三四五六日天1-7])|([一二三四五六日天]))(?:$|[（(\d])/);
    if (!match) return 0;
    const token = match[1] || match[2];
    return /^[1-7]$/.test(token) ? +token : '一二三四五六日'.indexOf(token.replace('天', '日')) + 1;
  };
  const section = value => {
    const firstLine = (value || '').split(/\n/).find(line => compact(line)) || '';
    const text = compact(firstLine);
    const withoutClock = text.replace(/[（(]?([01]?\d|2[0-3]):[0-5]\d[-~至—–－]([01]?\d|2[0-3]):[0-5]\d[)）]?$/, '');
    const match = withoutClock.match(/^[（(]?第?(\d{1,2})(?:[-~至—–－](\d{1,2}))?节?[)）]?$/);
    if (!match || +match[1] < 1 || +(match[2] || match[1]) > 30 || +(match[2] || match[1]) < +match[1]) return '';
    return match[1] + (match[2] ? '-' + match[2] : '');
  };
  const sectionIn = text => {
    const labeled = compact(text).match(/(?:上课)?节次[:：]?[（(]?第?(\d{1,2}(?:[-~至—–－]\d{1,2})?)节?/);
    if (labeled) return section(labeled[1]);
    const line = (text || '').split(/\n/).find(line => /^[(（]?第?\d{1,2}(?:[-~至—–－]\d{1,2})?节[)）]?$/.test(compact(line)));
    return line ? section(line) : '';
  };
  const tableRows = table => {
    phase = 'table_rows';
    if (!visible(table) || table.rows.length > 600) return [];
    const result = [];
    let group, spans = [];
    for (const row of table.rows) {
      if (group !== row.parentNode) { group = row.parentNode; spans = []; }
      const grid = spans.map(slot => slot && slot.until > row.sectionRowIndex ? slot.cell : null);
      if (!visible(row)) continue;
      let col = 0;
      for (const cell of row.cells) {
        if (!visible(cell)) continue;
        while (grid[col]) col++;
        if (col + cell.colSpan > 48) break;
        const until = cell.rowSpan ? row.sectionRowIndex + cell.rowSpan : Infinity;
        for (let i = 0; i < cell.colSpan; i++, col++) { grid[col] = cell; spans[col] = {cell, until}; }
      }
      result.push({row, grid});
    }
    return result;
  };
  const markPending = (result, cell) => {
    const previous = phase;
    phase = 'pending_style';
    if (!result.pending) result.pending = !!(pending(cell) || any(cell.querySelectorAll('*'), pending));
    phase = previous;
  };
  const cellText = cell => cell && visible(cell) && !cell.querySelector('table, input, textarea, select') ? cell.innerText : '';
  const readList = rows => {
    phase = 'read_list';
    const result = empty();
    let columns;
    for (const {row, grid} of rows) {
      if (!columns) {
        const titles = grid.map(cell => cell && !cell.querySelector('table, input, textarea, select') ? compact(cell.innerText) : '');
        const day = titles.findIndex(t => /^(星期|周几|星期几|上课星期)$/.test(t));
        const period = titles.findIndex(t => /^(节次|上课节次)$/.test(t));
        const course = titles.findIndex(t => /^(课表信息|课程信息|课程详情|课程明细|课程名称|课程)$/.test(t));
        const start = titles.findIndex(t => /^(开始|开始时间|上课开始时间|起始时间)$/.test(t));
        const end = titles.findIndex(t => /^(结束|结束时间|下课时间|上课结束时间)$/.test(t));
        const time = titles.findIndex(t => /^(上课时间|上课时段|课程时间|起止时间|时间)$/.test(t));
        if (day >= 0 && period >= 0 && course >= 0) columns = {day, period, course, start, end, time};
        continue;
      }
      const cell = grid[columns.course];
      if (!cell || cell.parentNode !== row || cell.querySelector('input, textarea, select')) continue;
      const text = cell.innerText.trim();
      if (!text || !/(周\s*[数次]|教学周)/.test(text)) continue;
      const day = dayNumber(cellText(grid[columns.day]));
      const periodText = cellText(grid[columns.period]);
      const period = section(periodText);
      if (!day || !period) { result.skipped++; continue; }
      const ranges = [...clockRanges(periodText), ...clockRanges(cellText(grid[columns.time]))];
      const start = clock(cellText(grid[columns.start])), end = clock(cellText(grid[columns.end]));
      if (start && end && start < end) ranges.push([start, end]);
      const times = uniqueClockRange(ranges);
      result.cells.push(['周' + '一二三四五六日'[day - 1], period, text, ...times]);
      markPending(result, cell);
    }
    return result;
  };
  const readGrid = rows => {
    phase = 'read_grid';
    const result = empty();
    let columns, firstDayColumn = 0;
    const seen = new Set();
    for (let index = 0; index < rows.length; index++) {
      const {row, grid} = rows[index];
      if (!columns) {
        const found = select(Array.from(grid, (cell, col) => ({col, day: cell && !cell.querySelector('table, input, textarea, select') ? dayNumber(cell.innerText) : 0})), item => item.day);
        if (new Set(found.map(item => item.day)).size >= 5) { columns = found; firstDayColumn = found[0].col; }
        continue;
      }
      const rowLabels = grid.slice(0, firstDayColumn).map(cell => cellText(cell));
      const rowPeriod = rowLabels.map(section).find(Boolean) || '';
      for (const {col, day} of columns) {
        const cell = grid[col];
        if (!cell || seen.has(cell) || cell.parentNode !== row || cell.querySelector('table, input, textarea, select') || !visible(cell)) continue;
        seen.add(cell);
        if (any(columns, item => item.day !== day && grid[item.col] === cell)) { if (cell.innerText.trim()) result.skipped++; continue; }
        const blocks = select(cell.querySelectorAll('.timetable_con, .kbcontent'), block => !block.querySelector('.timetable_con, .kbcontent'));
        for (const block of blocks.length ? blocks : [cell]) {
          if (!visible(block)) continue;
          let text = block.innerText.trim();
          if (!text) continue;
          if (!/(周\s*[数次]|教学周)/.test(text)) {
            const lines = select(text.split(/\n/).map(line => line.trim()), Boolean);
            const weekIndex = lines.findIndex(line => /^[（(]?\d{1,2}(?:[-~至—–－,，、]\d{1,2})*(?:周(?:[（(]?[单双]周?[)）]?)?|[（(]?[单双]周?[)）]?周)[)）]?$/.test(compact(line)));
            if (weekIndex < 0) continue;
            const title = block.querySelector('.title, .course-name')?.innerText.trim() || lines[0];
            if (!title || weekIndex === 0) { result.skipped++; continue; }
            const weeks = compact(lines[weekIndex]).replace(/^[（(](.*)[)）]$/, '$1');
            const labeled = select(select(block.querySelectorAll('[title], [aria-label]'), visible).map(element => {
              const label = element.getAttribute('title') || element.getAttribute('aria-label') || '';
              if (/^(上课)?(地点|教室)$/.test(label)) return '地点:' + element.innerText;
              if (/^(任课|授课)?(教师|老师)$/.test(label)) return '教师:' + element.innerText;
              return '';
            }), Boolean);
            const explicitTimes = select(block.innerText.split(/\n/), line => /^(?:上课时间|上课时段|课程时间|起止时间|时间)[:：]/.test(compact(line)));
            text = [title, '周数:' + weeks, ...labeled, ...explicitTimes].join('\n');
          }
          let period = sectionIn(block.innerText) || rowPeriod;
          if (!sectionIn(block.innerText) && cell.rowSpan > 1 && rowPeriod) {
            const last = rows[index + cell.rowSpan - 1];
            const end = last?.grid.slice(0, firstDayColumn).map(cell => section(cell?.innerText)).find(Boolean)?.split('-').pop();
            if (end) period = rowPeriod.split('-')[0] + '-' + end;
          }
          if (!period) { result.skipped++; continue; }
          text = select(text.split(/\n/), line => !/^[(（]?第?\d{1,2}(?:[-~至—–－]\d{1,2})?节[)）]?$/.test(compact(line)) && !/^(?:上课)?节次[:：]/.test(compact(line))).join('\n');
          // A row-spanned lesson may cover several individually timed rows. Do not
          // assign the first row's clock to the entire lesson or infer a timetable.
          const rowRanges = [];
          if (cell.rowSpan <= 1) for (const label of rowLabels) rowRanges.push(...clockRanges(label));
          const times = uniqueClockRange(rowRanges);
          result.cells.push(['周' + '一二三四五六日'[day - 1], period, text, ...times]);
          markPending(result, block);
        }
      }
    }
    return result;
  };
  try {
    let best = empty();
    const documents = [];
    const visit = (doc, depth) => {
      if (!doc || depth > 5 || documents.includes(doc)) return;
      documents.push(doc);
      phase = 'scan_tables';
      for (const table of doc.querySelectorAll('table')) {
        const rows = tableRows(table);
        for (const result of [readList(rows), readGrid(rows)]) if (result.cells.length > best.cells.length) {
          best = result;
          phase = 'other_courses';
          best.other = any(doc.querySelectorAll('td, th, span, p, div, label, b, strong, font'), element => any(element.childNodes, node => node.nodeType === 3 && /其[它他]课程/.test(node.data)) && visible(element));
        }
      }
      phase = 'scan_frames';
      for (const frame of doc.querySelectorAll('iframe, frame')) {
        if (!visible(frame)) continue;
        try { visit(frame.contentDocument, depth + 1); } catch (_) { /* Different origin. */ }
      }
    };
    visit(document, 0);
    if (best.cells.length) { best.state = 'ready'; return best; }
    phase = 'list_switch';
    if (allowListSwitch) for (const doc of documents) {
      const tab = Array.from(doc.querySelectorAll('a, button, [role=tab], input[type=button]')).find(element => /^(列表|列表模式|列表课表)$/.test(compact(element.innerText || element.value)) && visible(element) && !element.disabled && element.getAttribute('aria-selected') !== 'true' && !element.classList.contains('active') && !element.parentElement?.classList.contains('active'));
      if (tab) { tab.click(); return {...empty('waiting'), action: 'list'}; }
    }
    phase = 'query';
    if (allowQuery) for (const doc of documents) {
      const query = doc.querySelector('#search_go, #btn_query');
      if (query && visible(query) && !query.disabled) { query.click(); return {...empty('waiting'), action: 'query'}; }
    }
    return best;
  } catch (error) {
    const errorName = ['Error', 'TypeError', 'RangeError', 'ReferenceError', 'SyntaxError', 'SecurityError', 'InvalidStateError', 'NotSupportedError'].includes(error?.name) ? error.name : 'UnknownError';
    // Fixed phase names and standard error types only. Never return message, stack or page content.
    return {...empty('script_error'), errorPhase: phase, errorName};
  }
})()
