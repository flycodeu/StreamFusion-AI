import { computed, onBeforeUnmount, onMounted, ref, watch, type Ref } from 'vue'
import {
  contentRect,
  isAxisAlignedRectangle,
  moveVertex,
  pointInPolygon,
  polygonSelfIntersects,
  polygonValid,
  resizeRectangle,
  translatePolygon,
  type Point,
  type Region,
} from './localTypes'

export type PointerLike = {
  clientX: number
  clientY: number
  button?: number
  stopPropagation?: () => void
  preventDefault?: () => void
}

export interface UseRegionDrawingOptions {
  modelValue: () => Region[]
  readonlyMessage: () => string | undefined
  viewMode: Ref<'PREVIEW' | 'ANNOTATE'>
  hasBackdrop: Ref<boolean>
  frameResolution: () => { width: number; height: number } | null | undefined
  scope: () => string | undefined
  onUpdate: (regions: Region[]) => void
}

export function useRegionDrawing(opts: UseRegionDrawingOptions) {
  const tool = ref<'SELECT' | 'RECT' | 'POLY'>('RECT')
  const regionType = ref<'INCLUDE' | 'EXCLUDE'>('INCLUDE')
  const selectedIdx = ref<number | null>(null)
  const rectStart = ref<Point | null>(null)
  const draftPoly = ref<Point[]>([])
  const hoverPt = ref<Point | null>(null)
  const drawWarning = ref<string | null>(null)

  const stageRef = ref<HTMLElement | null>(null)
  const stageSize = ref({ width: 0, height: 0 })
  const naturalSize = ref({ width: 1280, height: 720 })
  let stageObserver: ResizeObserver | null = null

  const dragState = ref<
    | { kind: 'move'; idx: number; origin: Point; initial: Point[] }
    | { kind: 'vertex'; idx: number; vertexIdx: number; isRect: boolean }
    | null
  >(null)

  watch(
    opts.frameResolution,
    (res) => {
      if (res && res.width > 0 && res.height > 0) {
        naturalSize.value = { width: res.width, height: res.height }
      }
    },
    { immediate: true },
  )

  watch(opts.scope, () => {
    cancelDrawing()
    selectedIdx.value = null
  })

  watch(opts.readonlyMessage, (msg) => {
    if (msg) cancelDrawing()
  })

  const mediaBox = computed(() =>
    contentRect(
      stageSize.value.width,
      stageSize.value.height,
      naturalSize.value.width,
      naturalSize.value.height,
    ),
  )

  const canDraw = computed(
    () => !opts.readonlyMessage() && opts.viewMode.value === 'ANNOTATE' && opts.hasBackdrop.value,
  )

  const svgBoxStyle = computed(() => ({
    left: `${mediaBox.value.x}px`,
    top: `${mediaBox.value.y}px`,
    width: `${Math.max(1, mediaBox.value.width)}px`,
    height: `${Math.max(1, mediaBox.value.height)}px`,
  }))

  function pxX(u: number): number {
    return u * Math.max(1, mediaBox.value.width)
  }

  function pxY(u: number): number {
    return u * Math.max(1, mediaBox.value.height)
  }

  function pxAttr(points: Point[]): string {
    return points.map((p) => `${pxX(p.x).toFixed(1)},${pxY(p.y).toFixed(1)}`).join(' ')
  }

  function clientToUnit(ev: PointerLike): Point | null {
    const stage = stageRef.value
    const box = mediaBox.value
    if (!stage || box.width <= 0 || box.height <= 0) return null
    const rect = stage.getBoundingClientRect()
    const localX = ev.clientX - rect.left - box.x
    const localY = ev.clientY - rect.top - box.y
    const clampRound = (val: number) => Math.round(Math.min(1, Math.max(0, val)) * 10000) / 10000
    return {
      x: clampRound(localX / box.width),
      y: clampRound(localY / box.height),
    }
  }

  const previewRectPoints = computed<Point[] | null>(() => {
    if (tool.value !== 'RECT' || !rectStart.value || !hoverPt.value) return null
    const x1 = Math.min(rectStart.value.x, hoverPt.value.x)
    const x2 = Math.max(rectStart.value.x, hoverPt.value.x)
    const y1 = Math.min(rectStart.value.y, hoverPt.value.y)
    const y2 = Math.max(rectStart.value.y, hoverPt.value.y)
    return [
      { x: x1, y: y1 },
      { x: x2, y: y1 },
      { x: x2, y: y2 },
      { x: x1, y: y2 },
    ]
  })

  function commitRegion(points: Point[]): boolean {
    if (polygonSelfIntersects(points)) {
      drawWarning.value = '多边形边界不能自相交，请重新绘制。'
      return false
    }
    if (!polygonValid(points)) {
      drawWarning.value = '区域顶点无效或面积过小。'
      return false
    }
    drawWarning.value = null
    const next: Region[] = [...opts.modelValue(), { type: regionType.value, points }]
    opts.onUpdate(next)
    selectedIdx.value = next.length - 1
    return true
  }

  function finishDraftPolygon(): void {
    if (draftPoly.value.length >= 3) {
      commitRegion(draftPoly.value)
    }
    draftPoly.value = []
  }

  function cancelDrawing(): void {
    rectStart.value = null
    draftPoly.value = []
    dragState.value = null
    drawWarning.value = null
  }

  function onStagePointerDown(ev: PointerLike): void {
    if (ev.button !== 0 || !canDraw.value) return
    const pt = clientToUnit(ev)
    if (!pt) return

    if (tool.value === 'RECT') {
      if (!rectStart.value) {
        rectStart.value = pt
        hoverPt.value = pt
        return
      }
      const pts = previewRectPoints.value
      rectStart.value = null
      if (pts && Math.abs(pts[2].x - pts[0].x) >= 0.015 && Math.abs(pts[2].y - pts[0].y) >= 0.015) {
        commitRegion(pts)
      }
      return
    }

    if (tool.value === 'POLY') {
      if (draftPoly.value.length >= 3) {
        const first = draftPoly.value[0]
        if (Math.hypot(pt.x - first.x, pt.y - first.y) < 0.025) {
          finishDraftPolygon()
          return
        }
      }
      if (draftPoly.value.length < 16) {
        draftPoly.value = [...draftPoly.value, pt]
      }
      return
    }

    const regions = opts.modelValue()
    for (let i = regions.length - 1; i >= 0; i--) {
      if (pointInPolygon(pt, regions[i].points)) {
        selectedIdx.value = i
        dragState.value = {
          kind: 'move',
          idx: i,
          origin: pt,
          initial: regions[i].points.map((p) => ({ ...p })),
        }
        return
      }
    }
    selectedIdx.value = null
  }

  function onVertexPointerDown(ev: PointerLike, idx: number, vIdx: number): void {
    if (ev.button !== 0 || !canDraw.value || tool.value !== 'SELECT') return
    ev.stopPropagation?.()
    selectedIdx.value = idx
    const isRect = isAxisAlignedRectangle(opts.modelValue()[idx].points)
    dragState.value = { kind: 'vertex', idx, vertexIdx: vIdx, isRect }
  }

  function onStagePointerMove(ev: PointerLike): void {
    if (!canDraw.value) return
    const pt = clientToUnit(ev)
    if (!pt) return
    hoverPt.value = pt
    const drag = dragState.value
    if (!drag) return

    const current = opts.modelValue()
    if (!current[drag.idx]) return

    let updatedPts: Point[]
    if (drag.kind === 'move') {
      updatedPts = translatePolygon(drag.initial, pt.x - drag.origin.x, pt.y - drag.origin.y)
    } else if (drag.isRect) {
      updatedPts = resizeRectangle(current[drag.idx].points, drag.vertexIdx, pt)
    } else {
      updatedPts = moveVertex(current[drag.idx].points, drag.vertexIdx, pt)
      if (polygonSelfIntersects(updatedPts)) {
        drawWarning.value = '顶点位置会导致多边形边界交叉。'
        return
      }
      drawWarning.value = null
    }
    opts.onUpdate(current.map((r, i) => (i === drag.idx ? { ...r, points: updatedPts } : r)))
  }

  function onStagePointerUp(): void {
    dragState.value = null
  }

  function onStageContextMenu(ev: { preventDefault: () => void }): void {
    if (!canDraw.value) return
    if (tool.value === 'POLY' && draftPoly.value.length > 0) {
      ev.preventDefault()
      draftPoly.value = draftPoly.value.slice(0, -1)
      return
    }
    if (tool.value === 'RECT' && rectStart.value) {
      ev.preventDefault()
      rectStart.value = null
    }
  }

  function removeRegion(idx: number): void {
    if (opts.readonlyMessage()) return
    opts.onUpdate(opts.modelValue().filter((_, i) => i !== idx))
    if (selectedIdx.value === idx) selectedIdx.value = null
  }

  function clearAll(): void {
    cancelDrawing()
    selectedIdx.value = null
    opts.onUpdate([])
  }

  function onKeyDown(ev: { key: string; target: unknown; preventDefault: () => void }): void {
    if (!canDraw.value) return
    const tag = (ev.target as { tagName?: string } | null)?.tagName
    if (tag === 'INPUT' || tag === 'TEXTAREA') return
    if (ev.key === 'Escape') {
      cancelDrawing()
      selectedIdx.value = null
    } else if (ev.key === 'Enter' && tool.value === 'POLY' && draftPoly.value.length >= 3) {
      ev.preventDefault()
      finishDraftPolygon()
    } else if (ev.key === 'Backspace' || ev.key === 'Delete') {
      if (tool.value === 'POLY' && draftPoly.value.length > 0) {
        ev.preventDefault()
        draftPoly.value = draftPoly.value.slice(0, -1)
      } else if (selectedIdx.value !== null && opts.modelValue()[selectedIdx.value]) {
        ev.preventDefault()
        removeRegion(selectedIdx.value)
      }
    }
  }

  function measureStage(): void {
    const el = stageRef.value
    if (!el) return
    stageSize.value = { width: el.clientWidth, height: el.clientHeight }
  }

  onMounted(() => {
    measureStage()
    if (stageRef.value && typeof ResizeObserver !== 'undefined') {
      stageObserver = new ResizeObserver(measureStage)
      stageObserver.observe(stageRef.value)
    }
    window.addEventListener('keydown', onKeyDown)
  })

  onBeforeUnmount(() => {
    stageObserver?.disconnect()
    stageObserver = null
    window.removeEventListener('keydown', onKeyDown)
  })

  const hudText = computed(() => {
    if (opts.viewMode.value === 'PREVIEW') return '预览模式 · 可点击「截取当前帧标注」'
    if (opts.readonlyMessage()) return '只读展示'
    if (tool.value === 'RECT') {
      return rectStart.value ? '点击对角完成矩形' : '点击左上与右下角画矩形'
    }
    if (tool.value === 'POLY') {
      return draftPoly.value.length >= 3
        ? `${draftPoly.value.length} 顶点 · 双击或 Enter 闭合`
        : '点击添加顶点 (3~16点)'
    }
    return '拖动平移 / 拖顶点缩放 / Delete 删除'
  })

  return {
    tool,
    regionType,
    selectedIdx,
    rectStart,
    draftPoly,
    hoverPt,
    drawWarning,
    stageRef,
    naturalSize,
    mediaBox,
    canDraw,
    svgBoxStyle,
    previewRectPoints,
    hudText,
    pxX,
    pxY,
    pxAttr,
    finishDraftPolygon,
    cancelDrawing,
    onStagePointerDown,
    onVertexPointerDown,
    onStagePointerMove,
    onStagePointerUp,
    onStageContextMenu,
    removeRegion,
    clearAll,
  }
}
