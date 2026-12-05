import { describe, expect, it } from 'vitest'
import {
  buildGaugeOption,
  buildHorizontalBarOption,
  buildNodeCapacityOption,
  buildObservationDonutOption,
  buildOperationsTrendOption,
  buildResourceTrendOption,
  calcPercent,
} from './chartOptions'

describe('monitor overview chart options', () => {
  it('computes rounded percentages and handles zero or missing totals safely', () => {
    expect(calcPercent(4, 16)).toBe(25)
    expect(calcPercent(1, 3)).toBe(33.3)
    expect(calcPercent(1, 0)).toBeNull()
    expect(calcPercent(null, 100)).toBeNull()
  })

  it('returns null for empty datasets instead of broken empty charts', () => {
    expect(buildResourceTrendOption([])).toBeNull()
    expect(buildHorizontalBarOption([], { unit: '台' })).toBeNull()
    expect(buildNodeCapacityOption([])).toBeNull()
    expect(buildOperationsTrendOption([])).toBeNull()
    expect(buildObservationDonutOption(null)).toBeNull()
  })

  it('clamps gauge values and selects threshold colors', () => {
    const high = buildGaugeOption('主机 CPU', 92.4)
    const series = Array.isArray(high.series) ? high.series[0] : high.series
    expect(series).toMatchObject({
      type: 'gauge',
      progress: { itemStyle: { color: '#dc2626' } },
      data: [{ value: 92.4, name: '主机 CPU' }],
    })
  })

  it('reverses horizontal bar order so top items appear at the top and clamps remaining node capacity', () => {
    const bar = buildHorizontalBarOption(
      [
        { label: '海康威视', count: 10 },
        { label: '大华', count: 4 },
      ],
      { unit: '台' },
    )
    expect(bar?.yAxis).toMatchObject({ data: ['大华', '海康威视'] })

    const cap = buildNodeCapacityOption([
      {
        nodeId: 'n1',
        name: '节点1',
        kind: 'LOCAL',
        desiredMode: 'LOCAL',
        actualState: 'READY',
        reasonCode: null,
        viewers: 40,
        maxViewers: 32,
        transcodes: 0,
        maxTranscodes: 0,
        sources: 1,
        maxSources: 16,
        zlmVersion: null,
        observedAt: null,
      },
    ])
    const capSeries = Array.isArray(cap?.series) ? cap.series : []
    expect(capSeries[0]).toMatchObject({ data: [40] })
    expect(capSeries[1]).toMatchObject({ data: [0] })
  })

  it('places operations trend legend centered above the grid so it never overlaps the right yAxis title', () => {
    const trend = buildOperationsTrendOption([
      { date: '2026-12-04', successCount: 10, failureCount: 1, deniedCount: 0, loginCount: 3 },
    ])
    expect(trend?.legend).toMatchObject({ left: 'center', top: 0 })
    expect(trend?.grid).toMatchObject({ top: 52 })
  })

  it('switches gauge, bar, and chrome palette when industrial-blue theme is requested', () => {
    const gauge = buildGaugeOption('主机 CPU', 42, 'industrial-blue')
    const gaugeSeries = Array.isArray(gauge.series) ? gauge.series[0] : gauge.series
    expect(gaugeSeries).toMatchObject({
      progress: { itemStyle: { color: '#1d4ed8' } },
      axisLine: { lineStyle: { color: [[1, '#dbe3ee']] } },
    })

    const bar = buildHorizontalBarOption([{ label: '大华', count: 5 }], {
      unit: '台',
      theme: 'industrial-blue',
    })
    const barSeries = Array.isArray(bar?.series) ? bar.series[0] : bar?.series
    expect(barSeries).toMatchObject({ itemStyle: { color: '#1d4ed8' } })
    expect(bar?.tooltip).toMatchObject({ borderColor: '#dbe3ee' })
  })
})
