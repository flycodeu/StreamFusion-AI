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
})
