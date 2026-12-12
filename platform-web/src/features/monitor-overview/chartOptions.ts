import type { OverviewChartOption } from '../../components/charts/echarts'
import { hexToRgba, readChartPalette, type ChartPalette } from '../../components/charts/chartTheme'
import type { ThemeId } from '../../styles/theme'
import type {
  CameraOverview,
  DailyTrendPoint,
  PreviewNodeOverviewItem,
  ResourceTrendPoint,
} from './api/types'
import { formatMonthDay, formatTimeShort } from './labels'

function chartChrome(palette: ChartPalette) {
  return {
    tooltip: {
      backgroundColor: palette.surface,
      borderColor: palette.border,
      textStyle: { color: palette.textPrimary, fontSize: 12 },
    },
    axisLabel: { color: palette.textSecondary, fontSize: 11 },
    categoryAxisLabel: { color: palette.textRegular, fontSize: 12 },
    splitLine: { lineStyle: { color: palette.borderLight } },
    axisLine: { lineStyle: { color: palette.border } },
  }
}

export function calcPercent(
  used: number | null | undefined,
  total: number | null | undefined,
): number | null {
  if (used == null || total == null || total <= 0) return null
  return Math.round((used / total) * 1000) / 10
}

function gaugeColor(value: number | null, palette: ChartPalette): string {
  if (value == null) return palette.textMuted
  if (value >= 85) return palette.danger
  if (value >= 70) return palette.warning
  return palette.primary
}

export function buildGaugeOption(
  title: string,
  value: number | null,
  theme?: ThemeId,
): OverviewChartOption {
  const palette = readChartPalette(theme)
  const safeVal = value == null ? 0 : Math.max(0, Math.min(100, Number(value.toFixed(1))))
  const color = gaugeColor(value, palette)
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
        axisLine: { roundCap: true, lineStyle: { width: 9, color: [[1, palette.border]] } },
        axisTick: { show: false },
        splitLine: { show: false },
        axisLabel: { show: false },
        title: { show: true, offsetCenter: [0, '40%'], fontSize: 12, color: palette.textSecondary },
        detail: {
          valueAnimation: false,
          offsetCenter: [0, '4%'],
          fontSize: 18,
          fontWeight: 700,
          color: value == null ? palette.textMuted : palette.textPrimary,
          formatter: () => (value == null ? '—' : `${safeVal.toFixed(1)}%`),
        },
        data: [{ value: safeVal, name: title }],
      },
    ],
  }
}

export function buildResourceTrendOption(
  points: ResourceTrendPoint[],
  theme?: ThemeId,
): OverviewChartOption | null {
  if (!points.length) return null
  const palette = readChartPalette(theme)
  const chrome = chartChrome(palette)
  return {
    tooltip: {
      trigger: 'axis',
      ...chrome.tooltip,
      valueFormatter: (val) => (val == null ? '—' : `${Number(val).toFixed(1)}%`),
    },
    legend: {
      top: 0,
      right: 4,
      itemWidth: 10,
      itemHeight: 6,
      textStyle: { color: palette.textSecondary, fontSize: 12 },
    },
    grid: { top: 34, left: 40, right: 14, bottom: 24 },
    xAxis: {
      type: 'category',
      boundaryGap: false,
      data: points.map((p) => formatTimeShort(p.sampledAt)),
      axisLine: chrome.axisLine,
      axisLabel: chrome.axisLabel,
    },
    yAxis: {
      type: 'value',
      min: 0,
      max: 100,
      axisLabel: { ...chrome.axisLabel, formatter: '{value}%' },
      splitLine: chrome.splitLine,
    },
    series: [
      {
        name: '主机 CPU',
        type: 'line',
        smooth: true,
        showSymbol: points.length <= 3,
        symbolSize: 5,
        lineStyle: { width: 2, color: palette.primary },
        itemStyle: { color: palette.primary },
        areaStyle: { color: hexToRgba(palette.primary, 0.08) },
        data: points.map((p) => p.hostCpuPercent),
      },
      {
        name: '主机内存',
        type: 'line',
        smooth: true,
        showSymbol: points.length <= 3,
        symbolSize: 5,
        lineStyle: { width: 2, color: palette.success },
        itemStyle: { color: palette.success },
        areaStyle: { color: hexToRgba(palette.success, 0.06) },
        data: points.map((p) => p.hostMemoryPercent),
      },
      {
        name: 'JVM 堆',
        type: 'line',
        smooth: true,
        showSymbol: points.length <= 3,
        symbolSize: 5,
        lineStyle: { width: 1.8, type: 'dashed', color: palette.warning },
        itemStyle: { color: palette.warning },
        data: points.map((p) => p.jvmHeapPercent),
      },
    ],
  }
}

export function buildObservationDonutOption(
  data: CameraOverview | null | undefined,
  theme?: ThemeId,
): OverviewChartOption | null {
  if (!data || data.channelCount === 0) return null
  const palette = readChartPalette(theme)
  const chrome = chartChrome(palette)
  const obs = data.observation
  const items = [
    { name: '可访问', value: obs.accessible, itemStyle: { color: palette.success } },
    { name: '未通过', value: obs.failed, itemStyle: { color: palette.danger } },
    { name: '未巡检', value: obs.neverChecked, itemStyle: { color: palette.textMuted } },
    { name: '不支持', value: obs.unsupported, itemStyle: { color: palette.warning } },
  ].filter((item) => item.value > 0)
  return {
    tooltip: {
      trigger: 'item',
      ...chrome.tooltip,
      formatter: '{b}: {c} 路 ({d}%)',
    },
    legend: {
      bottom: 0,
      left: 'center',
      itemWidth: 10,
      itemHeight: 10,
      textStyle: { color: palette.textRegular, fontSize: 12 },
    },
    title: {
      text: String(data.channelCount),
      subtext: '可见通道',
      left: 'center',
      top: '34%',
      itemGap: 2,
      textStyle: { fontSize: 22, fontWeight: 700, color: palette.textPrimary },
      subtextStyle: { fontSize: 11, color: palette.textSecondary },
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
  options: { unit: string; color?: string; left?: number; theme?: ThemeId },
): OverviewChartOption | null {
  if (!items.length) return null
  const palette = readChartPalette(options.theme)
  const chrome = chartChrome(palette)
  const ordered = [...items].reverse()
  return {
    tooltip: {
      trigger: 'axis',
      axisPointer: { type: 'shadow' },
      ...chrome.tooltip,
      valueFormatter: (val) => `${val} ${options.unit}`,
    },
    grid: { top: 8, left: options.left ?? 82, right: 32, bottom: 16 },
    xAxis: {
      type: 'value',
      minInterval: 1,
      axisLabel: chrome.axisLabel,
      splitLine: chrome.splitLine,
    },
    yAxis: {
      type: 'category',
      data: ordered.map((item) => item.label),
      axisLine: { show: false },
      axisTick: { show: false },
      axisLabel: chrome.categoryAxisLabel,
    },
    series: [
      {
        type: 'bar',
        barMaxWidth: 15,
        itemStyle: { color: options.color ?? palette.primary, borderRadius: [0, 4, 4, 0] },
        label: { show: true, position: 'right', color: palette.textRegular, fontSize: 11 },
        data: ordered.map((item) => item.count),
      },
    ],
  }
}

export function buildNodeCapacityOption(
  nodes: PreviewNodeOverviewItem[],
  theme?: ThemeId,
): OverviewChartOption | null {
  if (!nodes.length) return null
  const palette = readChartPalette(theme)
  const chrome = chartChrome(palette)
  const items = [...nodes].slice(0, 8).reverse()
  return {
    tooltip: {
      trigger: 'axis',
      axisPointer: { type: 'shadow' },
      ...chrome.tooltip,
    },
    legend: {
      top: 0,
      right: 4,
      itemWidth: 10,
      itemHeight: 8,
      textStyle: { color: palette.textSecondary, fontSize: 11 },
    },
    grid: { top: 28, left: 96, right: 24, bottom: 20 },
    xAxis: {
      type: 'value',
      minInterval: 1,
      axisLabel: chrome.axisLabel,
      splitLine: chrome.splitLine,
    },
    yAxis: {
      type: 'category',
      data: items.map((n) => n.name),
      axisLine: { show: false },
      axisTick: { show: false },
      axisLabel: chrome.categoryAxisLabel,
    },
    series: [
      {
        name: '当前观看',
        type: 'bar',
        stack: 'cap',
        barMaxWidth: 15,
        itemStyle: { color: palette.primary, borderRadius: [3, 0, 0, 3] },
        data: items.map((n) => n.viewers),
      },
      {
        name: '剩余余量',
        type: 'bar',
        stack: 'cap',
        barMaxWidth: 15,
        itemStyle: { color: palette.border, borderRadius: [0, 3, 3, 0] },
        data: items.map((n) => Math.max(0, n.maxViewers - n.viewers)),
      },
    ],
  }
}

export function buildOperationsTrendOption(
  points: DailyTrendPoint[],
  theme?: ThemeId,
): OverviewChartOption | null {
  if (!points.length) return null
  const palette = readChartPalette(theme)
  const chrome = chartChrome(palette)
  return {
    tooltip: {
      trigger: 'axis',
      axisPointer: { type: 'shadow' },
      ...chrome.tooltip,
    },
    legend: {
      top: 0,
      left: 'center',
      itemWidth: 10,
      itemHeight: 8,
      itemGap: 18,
      textStyle: { color: palette.textSecondary, fontSize: 12 },
    },
    grid: { top: 52, left: 44, right: 44, bottom: 24 },
    xAxis: {
      type: 'category',
      data: points.map((p) => formatMonthDay(p.date)),
      axisLine: chrome.axisLine,
      axisLabel: chrome.axisLabel,
    },
    yAxis: [
      {
        type: 'value',
        name: '操作',
        nameGap: 12,
        minInterval: 1,
        nameTextStyle: chrome.axisLabel,
        axisLabel: chrome.axisLabel,
        splitLine: chrome.splitLine,
      },
      {
        type: 'value',
        name: '登录',
        nameGap: 12,
        minInterval: 1,
        nameTextStyle: chrome.axisLabel,
        axisLabel: chrome.axisLabel,
        splitLine: { show: false },
      },
    ],
    series: [
      {
        name: '成功操作',
        type: 'bar',
        stack: 'ops',
        barMaxWidth: 20,
        itemStyle: { color: palette.primary },
        data: points.map((p) => p.successCount),
      },
      {
        name: '失败 / 拒绝',
        type: 'bar',
        stack: 'ops',
        barMaxWidth: 20,
        itemStyle: { color: palette.danger, borderRadius: [3, 3, 0, 0] },
        data: points.map((p) => p.failureCount + p.deniedCount),
      },
      {
        name: '成功登录',
        type: 'line',
        yAxisIndex: 1,
        smooth: true,
        symbolSize: 6,
        lineStyle: { width: 2, color: palette.success },
        itemStyle: { color: palette.success },
        data: points.map((p) => p.loginCount),
      },
    ],
  }
}
