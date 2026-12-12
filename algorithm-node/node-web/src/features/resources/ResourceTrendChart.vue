<script setup lang="ts">
import { onMounted, onUnmounted, ref, watch } from 'vue'
import { ElRadioButton, ElRadioGroup } from 'element-plus'
import * as echarts from 'echarts/core'
import { LineChart } from 'echarts/charts'
import { GridComponent, LegendComponent, TooltipComponent } from 'echarts/components'
import { CanvasRenderer } from 'echarts/renderers'
import { fmtShortTime } from './format'
import type { HistoryPoint } from './types'

echarts.use([LineChart, GridComponent, TooltipComponent, LegendComponent, CanvasRenderer])

const props = defineProps<{ history: HistoryPoint[] }>()

const mode = ref<'compute' | 'network'>('compute')
const chartRef = ref<HTMLDivElement | null>(null)

let chart: echarts.ECharts | null = null
let observer: ResizeObserver | null = null

function renderChart(): void {
  if (!chart) return
  const points = props.history
  const labels = points.map((p) => fmtShortTime(p.at))

  if (mode.value === 'compute') {
    chart.setOption(
      {
        color: ['#2563eb', '#059669', '#d97706'],
        tooltip: { trigger: 'axis' },
        legend: { top: 0, right: 0, itemWidth: 12, itemHeight: 8 },
        grid: { left: 42, right: 16, top: 34, bottom: 24 },
        xAxis: { type: 'category', boundaryGap: false, data: labels },
        yAxis: {
          type: 'value',
          min: 0,
          max: 100,
          axisLabel: { formatter: '{value}%' },
        },
        series: [
          {
            name: 'CPU',
            type: 'line',
            smooth: true,
            showSymbol: false,
            areaStyle: { opacity: 0.1 },
            data: points.map((p) => p.cpu),
          },
          {
            name: '内存',
            type: 'line',
            smooth: true,
            showSymbol: false,
            data: points.map((p) => p.mem),
          },
          {
            name: 'GPU',
            type: 'line',
            smooth: true,
            showSymbol: false,
            data: points.map((p) => p.gpu),
          },
        ],
      },
      true,
    )
    return
  }

  chart.setOption(
    {
      color: ['#2563eb', '#7c3aed'],
      tooltip: { trigger: 'axis' },
      legend: { top: 0, right: 0, itemWidth: 12, itemHeight: 8 },
      grid: { left: 52, right: 16, top: 34, bottom: 24 },
      xAxis: { type: 'category', boundaryGap: false, data: labels },
      yAxis: {
        type: 'value',
        min: 0,
        axisLabel: { formatter: '{value} Mbps' },
      },
      series: [
        {
          name: '入站',
          type: 'line',
          smooth: true,
          showSymbol: false,
          areaStyle: { opacity: 0.1 },
          data: points.map((p) => p.rxMbps ?? (p.rxKbps != null ? Number(((p.rxKbps * 8) / 1000).toFixed(2)) : null)),
        },
        {
          name: '出站',
          type: 'line',
          smooth: true,
          showSymbol: false,
          data: points.map((p) => p.txMbps ?? (p.txKbps != null ? Number(((p.txKbps * 8) / 1000).toFixed(2)) : null)),
        },
      ],
    },
    true,
  )
}

onMounted(() => {
  if (!chartRef.value) return
  chart = echarts.init(chartRef.value)
  renderChart()
  if (typeof ResizeObserver !== 'undefined') {
    observer = new ResizeObserver(() => chart?.resize())
    observer.observe(chartRef.value)
  }
})

onUnmounted(() => {
  observer?.disconnect()
  observer = null
  chart?.dispose()
  chart = null
})

watch([() => props.history, mode], () => renderChart(), { deep: true })
</script>

<template>
  <section class="sf-card">
    <div class="sf-section-head">
      <div>
        <h2 class="sf-section-title">实时资源趋势</h2>
        <span v-if="history.length" class="sf-section-sub">最近 {{ history.length }} 次采样</span>
      </div>
      <ElRadioGroup v-model="mode" size="small">
        <ElRadioButton value="compute">算力与内存</ElRadioButton>
        <ElRadioButton value="network">网络带宽</ElRadioButton>
      </ElRadioGroup>
    </div>
    <div ref="chartRef" class="trend-canvas" aria-label="实时资源趋势图" />
  </section>
</template>

<style scoped>
.trend-canvas {
  width: 100%;
  height: 240px;
}
</style>
