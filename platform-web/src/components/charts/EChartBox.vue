<!-- 通用 ECharts 容器组件：承载延迟加载、空态切换、容器尺寸自适应与卸载清理。 -->
<script setup lang="ts">
import { onBeforeUnmount, onMounted, shallowRef, watch } from 'vue'
import { echarts, type OverviewChartOption } from './echarts'

defineOptions({ name: 'EChartBox' })

type ChartDom = Parameters<typeof echarts.init>[0]
type ResizeObserverLike = {
  observe: (target: NonNullable<ChartDom>) => void
  disconnect: () => void
}
type ResizeObserverCtor = new (callback: () => void) => ResizeObserverLike

const props = withDefaults(
  defineProps<{
    option: OverviewChartOption | null
    height?: string
    label?: string
    emptyText?: string
  }>(),
  {
    height: '220px',
    label: '监控图表',
    emptyText: '暂无可展示数据',
  },
)

const boxRef = shallowRef<ChartDom | null>(null)
const containerRef = shallowRef<ChartDom | null>(null)
let chart: echarts.ECharts | null = null
let resizeObserver: ResizeObserverLike | null = null

function canRenderCanvas(): boolean {
  const el = containerRef.value
  return (
    typeof globalThis !== 'undefined' &&
    'document' in globalThis &&
    el != null &&
    typeof el.getBoundingClientRect === 'function'
  )
}

function disposeChart() {
  if (chart) {
    chart.dispose()
    chart = null
  }
}

function renderChart() {
  if (!props.option || !canRenderCanvas() || !containerRef.value) {
    disposeChart()
    return
  }
  if (chart && chart.getDom() !== containerRef.value) {
    disposeChart()
  }
  if (!chart) {
    chart = echarts.init(containerRef.value, undefined, { renderer: 'canvas' })
  }
  chart.setOption(props.option, { notMerge: true, lazyUpdate: true })
}

function handleResize() {
  chart?.resize()
}

onMounted(() => {
  renderChart()
  const Observer = (globalThis as { ResizeObserver?: ResizeObserverCtor }).ResizeObserver
  if (typeof Observer === 'function' && boxRef.value) {
    resizeObserver = new Observer(() => {
      handleResize()
    })
    resizeObserver.observe(boxRef.value)
  }
  if (typeof globalThis.addEventListener === 'function') {
    globalThis.addEventListener('resize', handleResize)
  }
})

watch(
  () => props.option,
  () => {
    renderChart()
  },
  { flush: 'post' },
)

onBeforeUnmount(() => {
  if (typeof globalThis.removeEventListener === 'function') {
    globalThis.removeEventListener('resize', handleResize)
  }
  resizeObserver?.disconnect()
  resizeObserver = null
  disposeChart()
})
</script>

<template>
  <div ref="boxRef" class="sf-chart-box" :style="{ height }">
    <div v-if="option" ref="containerRef" class="sf-chart-canvas" role="img" :aria-label="label" />
    <div v-else class="sf-chart-empty">
      <span>{{ emptyText }}</span>
    </div>
  </div>
</template>

<style scoped>
.sf-chart-box {
  position: relative;
  width: 100%;
  min-width: 0;
}

.sf-chart-canvas {
  width: 100%;
  height: 100%;
}

.sf-chart-empty {
  display: flex;
  align-items: center;
  justify-content: center;
  width: 100%;
  height: 100%;
  border: 1px dashed var(--sf-border);
  border-radius: 6px;
  color: var(--sf-text-muted);
  font-size: 13px;
}
</style>
