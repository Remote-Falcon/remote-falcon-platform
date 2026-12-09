const escapeHtml = (text) =>
  String(text).replace(/[&<>"']/g, (ch) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' })[ch]);

// HTML for an ApexCharts `tooltip.custom` on a point that has a per-item
// breakdown: heading (the date), then the point's total, then one row per
// item. Apex injects the string as HTML and the rows are user-named
// sequences, so every value is escaped. The apexcharts-tooltip-* classes
// pick up Apex's light/dark tooltip theme.
export const renderBreakdownTooltip = ({ heading, total, rows }) => {
  const rowHtml = (rows || [])
    .map((row) => `<div data-line>${escapeHtml(row.name)}: <strong>${escapeHtml(row.total.toLocaleString())}</strong></div>`)
    .join('');
  return (
    `<div class="apexcharts-tooltip-title" data-line>${escapeHtml(heading)}</div>` +
    '<div class="apexcharts-tooltip-series-group apexcharts-active" style="display:block;padding-bottom:8px">' +
    `<div data-line style="font-weight:600;margin-bottom:4px">${escapeHtml(total)}</div>` +
    rowHtml +
    '</div>'
  );
};
