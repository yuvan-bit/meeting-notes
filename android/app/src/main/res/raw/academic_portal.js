// Invoked explicitly by “识别导课”. Return only visible timetable cells and review flags.
(() => {
  if (location.origin !== 'https://jwxt.hbc.edu.cn') return null;
  const empty = () => ({cells: [], other: false, pending: false, skipped: 0});
  const compact = text => text.normalize('NFKC').replace(/\s+/g, '');
  const visible = element => {
    if (!element || !element.getClientRects().length) return false;
    const style = getComputedStyle(element);
    if (style.visibility !== 'visible' || style.opacity === '0') return false;
    return !element.checkVisibility || element.checkVisibility({checkOpacity: true});
  };
  const pending = element => {
    const style = getComputedStyle(element);
    if (style.fontStyle !== 'italic' || !visible(element)) return false;
    const rgb = style.color.match(/\d+/g);
    return rgb && +rgb[0] > 160 && +rgb[1] < 100 && +rgb[2] < 100;
  };
  const readList = table => {
    const result = empty();
    let columns, group, spans = [];
    const rows = table.rows;
    if (!visible(table) || rows.length > 600) return result;
    for (const row of rows) {
      if (group !== row.parentNode) {
        group = row.parentNode;
        spans = [];
      }
      // Span lengths include hidden rows and stop at the end of each row group.
      const grid = spans.map(slot => slot.until > row.sectionRowIndex ? slot.cell : null);
      if (!visible(row)) continue;
      let col = 0;
      for (const cell of row.cells) {
        if (!visible(cell)) continue;
        while (grid[col]) col++;
        if (col + cell.colSpan > 48) break;
        const until = cell.rowSpan ? row.sectionRowIndex + cell.rowSpan : Infinity;
        for (let i = 0; i < cell.colSpan; i++, col++) {
          grid[col] = cell;
          spans[col] = {cell, until};
        }
      }
      if (!columns) {
        const titles = grid.map(cell => cell && !cell.querySelector('table, input, textarea, select')
          ? compact(cell.innerText) : '');
        const day = titles.findIndex(t => /^(星期|周几)$/.test(t));
        const section = titles.findIndex(t => /^(节次|上课节次)$/.test(t));
        const course = titles.findIndex(t => /^(课程信息|课程详情|课程明细|课程名称|课程)$/.test(t));
        if (day >= 0 && section >= 0 && course >= 0) columns = {day, section, course};
        continue;
      }
      const cell = grid[columns.course];
      if (!cell || cell.parentNode !== row || cell.querySelector('input, textarea, select')) continue;
      const text = cell.innerText.trim();
      if (!text || !/(周\s*[数次]|教学周)/.test(text)) continue;
      const day = compact(grid[columns.day]?.innerText || '');
      const section = compact(grid[columns.section]?.innerText || '').replace(/^第|节$/g, '');
      if (!/^(星期|周)[一二三四五六日天1-7]$/.test(day) || !/^\d{1,2}(?:[-~至—–]\d{1,2})?$/.test(section)) {
        result.skipped++;
        continue;
      }
      result.cells.push([day, section, text]);
      if (!result.pending) result.pending = pending(cell) || Array.from(cell.querySelectorAll('*')).some(pending);
    }
    return result;
  };
  let best = empty();
  const visit = (doc, depth) => {
    if (!doc || depth > 5) return;
    for (const table of doc.querySelectorAll('table')) {
      const list = readList(table);
      if (list.cells.length > best.cells.length) {
        best = list;
        // Other courses have no day/period. Send only a flag, never their text.
        best.other = Array.from(doc.querySelectorAll('td, th, span, p, div, label, b, strong, font'))
          .some(el => Array.from(el.childNodes).some(node => node.nodeType === 3 && /其[它他]课程/.test(node.data)) && visible(el));
      }
    }
    for (const frame of doc.querySelectorAll('iframe, frame')) {
      if (visible(frame)) visit(frame.contentDocument, depth + 1); // null for a different origin
    }
  };
  visit(document, 0);
  return best;
})()
