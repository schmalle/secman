import React from 'react';
import { BarElement, CategoryScale, Chart as ChartJS, Legend, LinearScale, Tooltip } from 'chart.js';
import { Bar } from 'react-chartjs-2';

import { formatServerDate } from '../utils/dateUtils';
import { PQC_VERDICT, PQC_VERDICTS, type PqcVerdict } from '../utils/pqcReadiness';
import type { PqcTrendRow } from '../utils/pqcTrend';
import { SEVERITY_HEX, THEME_HEX } from '../utils/severityColors';

ChartJS.register(CategoryScale, LinearScale, BarElement, Tooltip, Legend);

/** The badge colors of the verdict tiles as literals, since a canvas cannot resolve var(). */
const VERDICT_HEX: Record<PqcVerdict, string> = {
  READY: THEME_HEX.success,
  PARTIAL: SEVERITY_HEX.high,
  NOT_READY: SEVERITY_HEX.critical,
  UNKNOWN: SEVERITY_HEX.low,
};

/** A texture per verdict, so that color is not the only difference. */
function verdictFill(verdict: PqcVerdict): string | CanvasPattern {
  const color = VERDICT_HEX[verdict];
  const tile = document.createElement('canvas');
  tile.width = tile.height = 8;
  const context = tile.getContext('2d');
  if (!context || verdict === 'READY') return color;
  context.fillStyle = color;
  context.fillRect(0, 0, 8, 8);
  context.strokeStyle = context.fillStyle = '#ffffff';
  context.lineWidth = 1.5;
  context.beginPath();
  if (verdict === 'PARTIAL') {
    context.moveTo(0, 8);
    context.lineTo(8, 0);
    context.stroke();
  } else if (verdict === 'NOT_READY') {
    context.moveTo(0, 4);
    context.lineTo(8, 4);
    context.stroke();
  } else {
    context.arc(4, 4, 1.5, 0, 2 * Math.PI);
    context.fill();
  }
  return context.createPattern(tile, 'repeat') ?? color;
}

/** Stacked bars of assets per verdict and week; the table next to it holds the same numbers. */
export default function PqcTrendChart({ rows }: { rows: PqcTrendRow[] }) {
  const theme = getComputedStyle(document.body);
  const data = {
    labels: rows.map((row) => formatServerDate(row.weekEnd)),
    datasets: PQC_VERDICTS.map((key) => ({
      label: PQC_VERDICT[key].label,
      data: rows.map((row) => row.counts[key]),
      backgroundColor: verdictFill(key),
      borderColor: theme.backgroundColor,
      borderWidth: { top: 2, right: 0, bottom: 0, left: 0 },
      maxBarThickness: 40,
    })),
  };
  const options = {
    responsive: true,
    maintainAspectRatio: false,
    color: theme.color,
    interaction: { mode: 'index' as const, intersect: false },
    plugins: { legend: { position: 'top' as const, labels: { color: theme.color } } },
    scales: {
      x: {
        stacked: true,
        grid: { display: false },
        ticks: { color: theme.color, maxRotation: 45 },
        title: { display: true, text: 'Week ending', color: theme.color },
      },
      y: {
        stacked: true,
        beginAtZero: true,
        ticks: { color: theme.color, precision: 0 },
        title: { display: true, text: 'Assets', color: theme.color },
      },
    },
  };
  return (
    <div className="position-relative" style={{ height: '350px' }}>
      <Bar data={data} options={options} role="img" aria-label="Assets by verdict per week. The numbers are in the table below." />
    </div>
  );
}
