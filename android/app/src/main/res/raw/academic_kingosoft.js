// Read-only KINGOSOFT (青果) timetable grid extractor.
// Runs only after the student taps “读取当前课表”. Page text is returned only for timetable cells.
(() => {
  const empty = (state = 'empty') => ({state, cells: [], skipped: 0, truncated: false, errorPhase: '', errorName: ''});
  let phase = 'scan_documents';
  try {
    const MAX_CELLS = 400;
    const MAX_TEXT = 4000;
    const MAX_TITLE = 500;
    const DAY_CHARS = '一二三四五六日';
    const compact = value => String(value || '').normalize('NFKC').replace(/\s+/g, '');
    const clean = (value, max) => {
      let text = String(value || '').replace(/\r\n?/g, '\n');
      text = text.replace(/[\u200b-\u200d\ufeff]/g, '').replace(/\u00a0/g, ' ');
      return text.split('\n').map(line => line.trim()).filter(Boolean).join('\n').slice(0, max);
    };
    const visible = element => {
      if (!element || !element.getClientRects) return false;
      return element.getClientRects().length > 0;
    };
    const dayNumber = value => {
      const raw = String(value || '').replace(/\r\n?/g, '\n');
      const lines = raw.split('\n').map(compact).filter(Boolean);
      const check = text => {
        const match = text.match(/^(?:星期|周|礼拜)?([一二三四五六日天])$/);
        if (!match) return 0;
        return DAY_CHARS.indexOf(match[1] === '天' ? '日' : match[1]) + 1;
      };
      for (const line of lines) {
        const day = check(line);
        if (day) return day;
      }
      return check(compact(raw));
    };
    const sectionText = value => {
      const lines = String(value || '').replace(/\r\n?/g, '\n').split('\n').map(compact).filter(Boolean);
      for (const line of lines) {
        const match = line.match(/^(?:第)?([0-9]{1,2})(?:[-~至—–]([0-9]{1,2}))?节?$/);
        if (match) {
          const start = Number(match[1]);
          const end = Number(match[2] || match[1]);
          if (start >= 1 && end >= start && end <= 30) return match[2] ? start + '-' + end : String(start);
        }
      }
      return '';
    };
    const hasWeekMarker = text => /[0-9][0-9,，、~\-至单双周()（）]*\s*周?\s*[\[【]\s*第?[0-9]{1,2}\s*(?:[-~至—–－]\s*[0-9]{1,2})?\s*节?\s*[\]】]/.test(text || '') ||
      /[\[【]\s*[0-9][0-9,，、~\-至单双周()（）]*周?\s*[\]】]\s*第?[0-9]{1,2}\s*(?:[-~至—–－]\s*[0-9]{1,2})?/.test(text || '');
    // Resolve table cells into columns while honoring rowspan/colspan across the whole table.
    const resolveGrid = table => {
      const spans = [];
      const grid = [];
      const rows = Array.from(table.rows || []);
      for (const row of rows) {
        if (!visible(row)) continue;
        const cells = Array.from(row.cells || []);
        const columns = [];
        let col = 0;
        const advance = () => {
          while (spans[col] && spans[col].left > 0) {
            columns[col] = {cell: spans[col].cell, ghost: true};
            spans[col].left--;
            col++;
          }
        };
        for (const cell of cells) {
          advance();
          const colSpan = Math.min(20, Math.max(1, Number(cell.colSpan) || 1));
          const rowSpan = Math.min(40, Math.max(1, Number(cell.rowSpan) || 1));
          for (let offset = 0; offset < colSpan; offset++) {
            columns[col + offset] = {cell, ghost: false};
            if (rowSpan > 1) spans[col + offset] = {cell, left: rowSpan - 1};
          }
          col += colSpan;
        }
        advance();
        grid.push(columns);
      }
      return grid;
    };
    const scanTable = (table, doc) => {
      if (!visible(table)) return null;
      const grid = resolveGrid(table);
      let best = null;
      for (const columns of grid) {
        const map = new Map();
        for (let col = 0; col < columns.length; col++) {
          const entry = columns[col];
          if (!entry || entry.ghost || !entry.cell) continue;
          if (!visible(entry.cell)) continue;
          const day = dayNumber(entry.cell.innerText != null ? entry.cell.innerText : entry.cell.textContent);
          if (day) map.set(col, day);
        }
        if (map.size >= 3 && (!best || map.size > best.map.size)) best = {columns, map};
      }
      if (!best) return null;
      const headerIndex = grid.indexOf(best.columns);
      const dayColumns = best.map;
      const minDayCol = Math.min(...dayColumns.keys());
      const cells = [];
      let strong = 0;
      let truncated = false;
      for (let rowIndex = headerIndex + 1; rowIndex < grid.length; rowIndex++) {
        const columns = grid[rowIndex];
        let section = '';
        for (let col = 0; col < minDayCol; col++) {
          const entry = columns[col];
          if (!entry || entry.ghost || !entry.cell) continue;
          const value = sectionText(entry.cell.innerText != null ? entry.cell.innerText : entry.cell.textContent);
          if (value) { section = value; break; }
        }
        for (const [col, day] of dayColumns) {
          const entry = columns[col];
          if (!entry || entry.ghost || !entry.cell) continue;
          const cell = entry.cell;
          if (!visible(cell)) continue;
          const raw = cell.innerText != null ? cell.innerText : cell.textContent;
          const text = clean(raw, MAX_TEXT);
          let title = '';
          try { title = clean(cell.getAttribute('title'), MAX_TITLE); } catch (_) { title = ''; }
          if (!text && !hasWeekMarker(title)) continue;
          if (!hasWeekMarker(text) && !hasWeekMarker(title) && !/[\[\]【】周]/.test(text)) continue;
          if (cells.length >= MAX_CELLS) { truncated = true; break; }
          if (hasWeekMarker(text) || hasWeekMarker(title)) strong++;
          cells.push({day, section, text, title});
        }
        if (truncated) break;
      }
      if (!cells.length) return null;
      const hasUseful = cells.some(cell => hasWeekMarker(cell.text) || hasWeekMarker(cell.title));
      if (!hasUseful) return null;
      // Prefer the table with the most cells that carry a week marker.
      return {cells, strong, truncated, weight: cells.length + strong * 50};
    };
    phase = 'scan_documents';
    const documents = [];
    const visit = (doc, depth) => {
      if (!doc || depth > 4 || documents.includes(doc)) return;
      documents.push(doc);
      let frames = [];
      try { frames = Array.from(doc.querySelectorAll('iframe, frame')); } catch (_) { frames = []; }
      for (const frame of frames) {
        let child = null;
        try { child = frame.contentDocument; } catch (_) { child = null; }
        if (child) visit(child, depth + 1);
      }
    };
    visit(document, 0);
    let best = null;
    for (const doc of documents) {
      let tables = [];
      try { tables = Array.from(doc.querySelectorAll('table')); } catch (_) { tables = []; }
      for (const table of tables) {
        phase = 'scan_table';
        const candidate = scanTable(table, doc);
        if (candidate && (!best || candidate.weight > best.weight)) best = candidate;
      }
    }
    if (!best) return empty('empty');
    return {
      state: 'ready',
      cells: best.cells,
      skipped: best.cells.filter(cell => !hasWeekMarker(cell.text) && !hasWeekMarker(cell.title)).length,
      truncated: best.truncated,
      errorPhase: '',
      errorName: '',
    };
  } catch (error) {
    const allowed = ['Error', 'TypeError', 'RangeError', 'ReferenceError', 'SyntaxError', 'SecurityError', 'InvalidStateError', 'NotSupportedError'];
    const name = allowed.includes(error && error.name) ? error.name : 'UnknownError';
    return {...empty('script_error'), errorPhase: phase, errorName: name};
  }
})()
