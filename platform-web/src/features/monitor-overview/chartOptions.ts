import type { OverviewChartOption } from '../../components/charts/echarts'
import type {
  CameraOverview,
  DailyTrendPoint,
  PreviewNodeOverviewItem,
  ResourceTrendPoint,
} from './api/types'
import { formatMonthDay, formatTimeShort } from './labels'

const CHART_TOOLTIP_STYLE = {
  backgroundColor: '#ffffff',
  borderColor: '#e2e8f0',
  textStyle: { color: '#0f172a', fontSize: 12 },
} as const

const AXIS_LABEL = { color: '#64748b', fontSize: 11 } as const
const CATEGORY_AXIS_LABEL = { color: '#334155', fontSize: 12 } as const
const SPLIT_LINE = { lineStyle: { color: '#f1f5f9' } } as const
const AXIS_LINE = { lineStyle: { color: '#e2e8f0' } } as const

export function calcPercent(
  used: number | null | undefined,
  total: number | null | undefined,
): number | null {
  if (used == null || total == null || total <= 0) return null
  return Math.round((used / total) * 1000) / 10
}

function gaugeColor(value: number | null): string {
  if (value == null) return '#94a3b8'
  if (value >= 85) return '#dc2626'
  if (value >= 70) return '#d97706'
  return '#2563eb'
}

export function buildGaugeOption(title: string, value: number | null): OverviewChartOption {
  const safeVal = value == null ? 0 : Math.max(0, Math.min(100, Number(value.toFixed(1))))
  const color = gaugeColor(value)
  return {
    series: [
      {
        type: 'gauge',
        startAngle: 215,
        endAngle: -35,
        min: 0,
        max: 100,
        radius: '92%',
        center: ['50%', '58%'],
        progress: { show: true, width: 9, roundCap: true, itemStyle: { color } },
        pointer: { show: false },
        axisLine: { roundCap: true, lineStyle: { width: 9, color: [[1, '#e2e8f0']] } },
        axisTick: { show: false },
        splitLine: { show: false },
        axisLabel: { show: false },
        title: { show: true, offsetCenter: [0, '40%'], fontSize: 12, color: '#64748b' },
        detail: {
          valueAnimation: false,
          offsetCenter: [0, '4%'],
          fontSize: 18,
          fontWeight: 700,
          color: value == null ? '#94a3b8' : '#0f172a',
          formatter: () => (value == null ? '—' : `${safeVal.toFixed(1)}%`),
        },
        data: [{ value: safeVal, name: title }],
      },
    ],
  }
}

export function buildResourceTrendOption(points: ResourceTrendPoint[]): OverviewChartOption | null {
  if (!points.length) return null
  return {
    tooltip: {
      trigger: 'axis',
      ...CHART_TOOLTIP_STYLE,
      valueFormatter: (val) => (val == null ? '—' : `${Number(val).toFixed(1)}%`),
    },
    legend: {
      top: 0,
      right: 4,
      itemWidth: 10,
      itemHeight: 6,
      textStyle: { color: '#64748b', fontSize: 12 },
    },
    grid: { top: 30, left: 40, right: 14, bottom: 24 },
    xAxis: {
      type: 'category',
      boundaryGap: false,
      data: points.map((p) => formatTimeShort(p.sampledAt)),
      axisLine: AXIS_LINE,
      axisLabel: AXIS_LABEL,
    },
    yAxis: {
      type: 'value',
      min: 0,
      max: 100,
      axisLabel: { ...AXIS_LABEL, formatter: '{value}%' },
      splitLine: SPLIT_LINE,
    },
    series: [
      {
        name: '主机 CPU',
        type: 'line',
        smooth: true,
        showSymbol: points.length <= 3,
        symbolSize: 5,
        lineStyle: { width: 2, color: '#2563eb' },
        itemStyle: { color: '#2563eb' },
        areaStyle: { color: 'rgba(37, 99, 235, 0.08)' },
        data: points.map((p) => p.hostCpuPercent),
      },
      {
        name: '主机内存',
        type: 'line',
        smooth: true,
        showSymbol: points.length <= 3,
        symbolSize: 5,
        lineStyle: { width: 2, color: '#059669' },
        itemStyle: { color: '#059669' },
        areaStyle: { color: 'rgba(5, 150, 105, 0.06)' },
        data: points.map((p) => p.hostMemoryPercent),
      },
      {
        name: 'JVM 堆',
        type: 'line',
        smooth: true,
        showSymbol: points.length <= 3,
        symbolSize: 5,
        lineStyle: { width: 1.8, type: 'dashed', color: '#d97706' },
        itemStyle: { color: '#d97706' },
        data: points.map((p) => p.jvmHeapPercent),
      },
    ],
  }
}

export function buildObservationDonutOption(
  data: CameraOverview | null | undefined,
): OverviewChartOption | null {
  if (!data || data.channelCount === 0) return null
  const obs = data.observation
  const items = [
    { name: '在线', value: obs.accessible, itemStyle: { color: '#059669' } },
    { name: '离线', value: obs.failed, itemStyle: { color: '#dc2626' } },
    { name: '未巡检', value: obs.neverChecked, itemStyle: { color: '#94a3b8' } },
    { name: '不支持', value: obs.unsupported, itemStyle: { color: '#d97706' } },
  ].filter((item) => item.value > 0)
  return {
    tooltip: {
      trigger: 'item',
      ...CHART_TOOLTIP_STYLE,
      formatter: '{b}: {c} 路 ({d}%)',
    },
    legend: {
      bottom: 0,
      left: 'center',
      itemWidth: 10,
      itemHeight: 10,
      textStyle: { color: '#475569', fontSize: 12 },
    },
    title: {
      text: String(data.channelCount),
      subtext: '可见通道',
      left: 'center',
      top: '34%',
      itemGap: 2,
      textStyle: { fontSize: 22, fontWeight: 700, color: '#0f172a' },
      subtextStyle: { fontSize: 11, color: '#64748b' },
    },
    series: [
      {
        type: 'pie',
        radius: ['54%', '76%'],
        center: ['50%', '44%'],
        avoidLabelOverlap: true,
        label: { show: false },
        data: items,
      },
    ],
  }
}

export function buildHorizontalBarOption(
  items: { label: string; count: number }[],
  options: { unit: string; color?: string; left?: number },
): OverviewChartOption | null {
  if (!items.length) return null
  const ordered = [...items].reverse()
  return {
    tooltip: {
      trigger: 'axis',
      axisPointer: { type: 'shadow' },
      ...CHART_TOOLTIP_STYLE,
      valueFormatter: (val) => `${val} ${options.unit}`,
    },
    grid: { top: 8, left: options.left ?? 82, right: 32, bottom: 16 },
    xAxis: {
      type: 'value',
      minInterval: 1,
      axisLabel: AXIS_LABEL,
      splitLine: SPLIT_LINE,
    },
    yAxis: {
      type: 'category',
      data: ordered.map((item) => item.label),
      axisLine: { show: false },
      axisTick: { show: false },
      axisLabel: CATEGORY_AXIS_LABEL,
    },
    series: [
      {
        type: 'bar',
        barMaxWidth: 15,
        itemStyle: { color: options.color ?? '#2563eb', borderRadius: [0, 4, 4, 0] },
        label: { show: true, position: 'right', color: '#475569', fontSize: 11 },
        data: ordered.map((item) => item.count),
      },
    ],
  }
}

export function buildNodeCapacityOption(
  nodes: PreviewNodeOverviewItem[],
): OverviewChartOption | null {
  if (!nodes.length) return null
  const items = [...nodes].slice(0, 8).reverse()
  return {
    tooltip: {
      trigger: 'axis',
      axisPointer: { type: 'shadow' },
      ...CHART_TOOLTIP_STYLE,
    },
    legend: {
      top: 0,
      right: 4,
      itemWidth: 10,
      itemHeight: 8,
      textStyle: { color: '#64748b', fontSize: 11 },
    },
    grid: { top: 28, left: 96, right: 24, bottom: 20 },
    xAxis: {
      type: 'value',
      minInterval: 1,
      axisLabel: AXIS_LABEL,
      splitLine: SPLIT_LINE,
    },
    yAxis: {
      type: 'category',
      data: items.map((n) => n.name),
      axisLine: { show: false },
      axisTick: { show: false },
      axisLabel: CATEGORY_AXIS_LABEL,
    },
    series: [
      {
        name: '当前观看',
        type: 'bar',
        stack: 'cap',
        barMaxWidth: 15,
        itemStyle: { color: '#2563eb', borderRadius: [3, 0, 0, 3] },
        data: items.map((n) => n.viewers),
      },
      {
        name: '剩余余量',
        type: 'bar',
        stack: 'cap',
        barMaxWidth: 15,
        itemStyle: { color: '#e2e8f0', borderRadius: [0, 3, 3, 0] },
        data: items.map((n) => Math.max(0, n.maxViewers - n.viewers)),
      },
    ],
  }
}

export function buildOperationsTrendOption(points: DailyTrendPoint[]): OverviewChartOption | null {
  if (!points.length) return null
  return {
    tooltip: {
      trigger: 'axis',
      ...CHART_TOOLTIP_STYLE,
    },
    legend: {
      top: 0,
      right: 4,
      itemWidth: 10,
      itemHeight: 8,
      textStyle: { color: '#64748b', fontSize: 12 },
    },
    grid: { top: 32, left: 42, right: 38, bottom: 24 },
    xAxis: {
      type: 'category',
      data: points.map((p) => formatMonthDay(p.date)),
      axisLine: AXIS_LINE,
      axisLabel: AXIS_LABEL,
    },
    yAxis: [
      {
        type: 'value',
        name: '操作',
        minInterval: 1,
        nameTextStyle: AXIS_LABEL,
        axisLabel: AXIS_LABEL,
        splitLine: SPLIT_LINE,
      },
      {
        type: 'value',
        name: '登录',
        minInterval: 1,
        nameTextStyle: AXIS_LABEL,
        axisLabel: AXIS_LABEL,
        splitLine: { show: false },
      },
    ],
    series: [
      {
        name: '成功操作',
        type: 'bar',
        stack: 'ops',
        barMaxWidth: 20,
        itemStyle: { color: '#2563eb' },
        data: points.map((p) => p.successCount),
      },
      {
        name: '失败 / 拒绝',
        type: 'bar',
        stack: 'ops',
        barMaxWidth: 20,
        itemStyle: { color: '#dc2626', borderRadius: [3, 3, 0, 0] },
        data: points.map((p) => p.failureCount + p.deniedCount),
      },
      {
        name: '成功登录',
        type: 'line',
        yAxisIndex: 1,
        smooth: true,
        symbolSize: 6,
        lineStyle: { width: 2, color: '#059669' },
        itemStyle: { color: '#059669' },
        data: points.map((p) => p.loginCount),
      },
    ],
  }
}
