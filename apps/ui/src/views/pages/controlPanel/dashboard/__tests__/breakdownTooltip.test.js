import { describe, it, expect } from 'vitest';

import { renderBreakdownTooltip } from '../breakdownTooltip';

// Custom ApexCharts tooltip for a point with a per-item breakdown: the
// heading (date), then the point's total, then one row per item. Operators
// read the total first and the songs under it, as the pre-May-2026
// dashboard showed them.
describe('renderBreakdownTooltip', () => {
  const parse = (html) => {
    const el = document.createElement('div');
    el.innerHTML = html;
    return el;
  };

  it('puts the total above the rows, in order', () => {
    const el = parse(
      renderBreakdownTooltip({
        heading: 'Nov 18, 2026',
        total: 'Requests: 27',
        rows: [
          { name: 'Carol of the Bells', total: 12 },
          { name: 'Light of Christmas', total: 9 }
        ]
      })
    );
    const lines = [...el.querySelectorAll('[data-line]')].map((n) => n.textContent);
    expect(lines).toEqual(['Nov 18, 2026', 'Requests: 27', 'Carol of the Bells: 12', 'Light of Christmas: 9']);
  });

  it('escapes every caller-supplied string, since Apex injects it as HTML', () => {
    const html = renderBreakdownTooltip({
      heading: '<b>h</b>',
      total: '<i>t</i>',
      rows: [{ name: '<img src=x onerror=alert(1)>', total: '<script>' }]
    });
    expect(html).not.toMatch(/<(b|i|img|script)[\s>]/);
    const lines = [...parse(html).querySelectorAll('[data-line]')].map((n) => n.textContent);
    expect(lines).toEqual(['<b>h</b>', '<i>t</i>', '<img src=x onerror=alert(1)>: <script>']);
  });

  it('renders just the heading and total when there are no rows', () => {
    const lines = [...parse(renderBreakdownTooltip({ heading: 'Dec 2', total: 'Requests: 0', rows: [] })).querySelectorAll('[data-line]')];
    expect(lines.map((n) => n.textContent)).toEqual(['Dec 2', 'Requests: 0']);
  });

  it('formats row counts with thousands separators', () => {
    const lines = [...parse(renderBreakdownTooltip({ heading: 'h', total: 't', rows: [{ name: 'Big', total: 1240 }] })).querySelectorAll('[data-line]')];
    expect(lines[2].textContent).toBe(`Big: ${(1240).toLocaleString()}`);
  });
});
