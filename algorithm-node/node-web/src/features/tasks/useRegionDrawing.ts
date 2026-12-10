import { computed, onBeforeUnmount, onMounted, ref, watch, type Ref } from 'vue'
import {
  clampPoint,
  contentRect,
  isAxisAlignedRectangle,
  moveVertex,
  polygonCentroid,
  polygonSelfIntersects,
  polygonValid,
  rectanglePoints,
  resizeRectangle,
  translatePolygon,
  type Point,
  type Region,
} from './localTypes'

export type DrawTool = 'SELECT' | 'RECT' | 'POLYGON'

export type PointerLike = {
  clientX: number
  clientY: number
  button?: number
  pointerId?: number
  stopPropagation?: () => void
  preventDefault?: () => void
}

export interface SvgOverlayLike {
  getBoundingClientRect: () => { left: number; top: number; width: number; height: number }
  setPointerCapture?: (pointerId: number) => void
  hasPointerCapture?: (pointerId: number) => boolean
  releasePointerCapture?: (pointerId: number) => void
}

type DragSession =
  | { kind: 'rect-draw'; start: Point }
  | { kind: 'move'; regionIndex: number; start: Point; orig: Point[] }
  | { kind: 'vertex'; regionIndex: number; vertexIndex: number; isRect: boolean; orig: Point[] }

export interface UseRegionDrawingOptions {
  modelValue: () => Region[]
  readonlyMessage: () => string | undefined
  drawable: Ref<boolean>
  frameResolution: () => { width: number; height: number } | null | undefined
  scope: () => string | undefined
  onUpdate: (regions: Region[]) => void
}

export function useRegionDrawing(opts: UseRegionDrawingOptions) {
  const tool = ref<DrawTool>('RECT')
  const regionType = ref<'INCLUDE' | 'EXCLUDE'>('INCLUDE')
  const selectedIdx = ref<number | null>(null)
  const draftPoints = ref<Point[]>([])
  const hoverPoint = ref<Point | null>(null)
  const liveEdit = ref<{ index: number; points: Point[] } | null>(null)
  const drawError = ref('')

  const stageRef = ref<HTMLElement | null>(null)
  const overlayRef = ref<SvgOverlayLike | null>(null)
  const stageSize = ref({ width: 0, height: 0 })
  const naturalSize = ref({ width: 1280, height: 720 })

  let stageObserver: ResizeObserver | null = null
  let session: DragSession | null = null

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
    resetDraft()
    selectedIdx.value = null
    drawError.value = ''
  })

  watch(opts.readonlyMessage, (msg) => {
    if (msg) {
      resetDraft()
      selectedIdx.value = null
    }
  })

  watch(
    () => opts.modelValue().length,
    (len) => {
      if (selectedIdx.value !== null && selectedIdx.value >= len) {
        selectedIdx.value = null
      }
    },
  )

  const mediaBox = computed(() =>
    contentRect(
      stageSize.value.width,
      stageSize.value.height,
      naturalSize.value.width,
      naturalSize.value.height,
    ),
  )

  const canDraw = computed(
    () =>
      !opts.readonlyMessage() &&
      opts.drawable.value &&
      mediaBox.value.width > 0 &&
      mediaBox.value.height > 0,
  )

  const svgBoxStyle = computed(() => ({
    left: `${mediaBox.value.x}px`,
    top: `${mediaBox.value.y}px`,
    width: `${Math.max(1, mediaBox.value.width)}px`,
    height: `${Math.max(1, mediaBox.value.height)}px`,
  }))

  const isNearFirstVertex = computed(() => {
    if (tool.value !== 'POLYGON' || draftPoints.value.length < 3 || !hoverPoint.value) return false
    const box = mediaBox.value
    if (box.width <= 0 || box.height <= 0) return false
    const first = draftPoints.value[0]
    const hover = hoverPoint.value
    return Math.hypot((first.x - hover.x) * box.width, (first.y - hover.y) * box.height) <= 14
  })

  function toPx(p: Point): { x: number; y: number } {
    return {
      x: p.x * Math.max(1, mediaBox.value.width),
      y: p.y * Math.max(1, mediaBox.value.height),
    }
  }

  function toSvgPoints(points: Point[]): string {
    return points
      .map((p) => {
        const px = toPx(p)
        return `${px.x.toFixed(1)},${px.y.toFixed(1)}`
      })
      .join(' ')
  }

  function displayPoints(index: number, fallback: Point[]): Point[] {
    return liveEdit.value?.index === index ? liveEdit.value.points : fallback
  }

  function badgePosition(points: Point[]): { x: number; y: number } {
    const c = polygonCentroid(points)
    const px = toPx(c)
    const w = Math.max(1, mediaBox.value.width)
    const h = Math.max(1, mediaBox.value.height)
    return {
      x: Math.min(Math.max(px.x, 44), Math.max(44, w - 44)),
      y: Math.min(Math.max(px.y, 18), Math.max(18, h - 14)),
    }
  }

  function pointerToNorm(ev: PointerLike): Point | null {
    const svg = overlayRef.value
    if (svg) {
      const bounds = svg.getBoundingClientRect()
      if (bounds.width > 0 && bounds.height > 0) {
        return clampPoint({
          x: (ev.clientX - bounds.left) / bounds.width,
          y: (ev.clientY - bounds.top) / bounds.height,
        })
      }
    }
    const stage = stageRef.value
    const box = mediaBox.value
    if (!stage || box.width <= 0 || box.height <= 0) return null
    const rect = stage.getBoundingClientRect()
    return clampPoint({
      x: (ev.clientX - rect.left - box.x) / box.width,
      y: (ev.clientY - rect.top - box.y) / box.height,
    })
  }

  function resetDraft(): void {
    session = null
    draftPoints.value = []
    hoverPoint.value = null
    liveEdit.value = null
  }

  function selectTool(next: DrawTool): void {
    tool.value = next
    session = null
    draftPoints.value = []
    hoverPoint.value = null
    liveEdit.value = null
    drawError.value = ''
  }

  function undoDraftPoint(): void {
    if (draftPoints.value.length) {
      draftPoints.value = draftPoints.value.slice(0, -1)
      drawError.value = ''
    }
  }

  function commitRegion(points: Point[]): boolean {
    if (polygonSelfIntersects(points)) {
      drawError.value = '区域需 3～16 个顶点且边界不能交叉'
      return false
    }
    if (!polygonValid(points)) {
      drawError.value = '区域顶点无效或面积过小，请重新绘制'
      return false
    }
    const current = opts.modelValue()
    if (current.length >= 16) {
      drawError.value = '最多绘制 16 个区域'
      return false
    }
    drawError.value = ''
    const next: Region[] = [...current, { type: regionType.value, points: points.slice() }]
    opts.onUpdate(next)
    selectedIdx.value = next.length - 1
    resetDraft()
    return true
  }

  function finishDraftPolygon(): void {
    if (draftPoints.value.length >= 3) {
      commitRegion(draftPoints.value)
    }
  }

  function capturePointer(pointerId?: number): void {
    if (pointerId === undefined) return
    try {
      overlayRef.value?.setPointerCapture?.(pointerId)
    } catch {
      // ignore synthetic events
    }
  }

  function releasePointer(pointerId?: number): void {
    if (pointerId === undefined) return
    try {
      if (overlayRef.value?.hasPointerCapture?.(pointerId)) {
        overlayRef.value.releasePointerCapture?.(pointerId)
      }
    } catch {
      // ignore synthetic events
    }
  }

  function onSvgPointerDown(ev: PointerLike): void {
    if (ev.button !== 0 || !canDraw.value) return
    drawError.value = ''
    const pt = pointerToNorm(ev)
    if (!pt) return

    if (tool.value === 'SELECT') {
      selectedIdx.value = null
      return
    }

    if (tool.value === 'POLYGON') {
      if (draftPoints.value.length >= 3 && isNearFirstVertex.value) {
        finishDraftPolygon()
        return
      }
      if (draftPoints.value.length >= 16) {
        drawError.value = '单个多边形最多 16 个顶点'
        return
      }
      const prev = draftPoints.value[draftPoints.value.length - 1]
      if (prev && mediaBox.value.width > 0 && mediaBox.value.height > 0) {
        const dist = Math.hypot(
          (pt.x - prev.x) * mediaBox.value.width,
          (pt.y - prev.y) * mediaBox.value.height,
        )
        if (dist < 4) return
      }
      draftPoints.value = [...draftPoints.value, pt]
      return
    }

    selectedIdx.value = null
    session = { kind: 'rect-draw', start: pt }
    capturePointer(ev.pointerId)
    draftPoints.value = rectanglePoints(pt, pt)
  }

  function onPolygonPointerDown(index: number, ev: PointerLike, forceSelect = false): void {
    if (ev.button !== 0 || !canDraw.value) return
    if (tool.value === 'POLYGON' && draftPoints.value.length > 0) return
    if (!forceSelect && tool.value !== 'SELECT' && selectedIdx.value !== index) return
    ev.stopPropagation?.()
    drawError.value = ''
    selectedIdx.value = index
    const pt = pointerToNorm(ev)
    if (!pt) return
    const target = opts.modelValue()[index]
    if (!target) return
    const orig = target.points.map((p) => ({ ...p }))
    session = { kind: 'move', regionIndex: index, start: pt, orig }
    capturePointer(ev.pointerId)
  }

  function onHandlePointerDown(regionIndex: number, vertexIndex: number, ev: PointerLike): void {
    if (ev.button !== 0 || !canDraw.value) return
    ev.stopPropagation?.()
    drawError.value = ''
    selectedIdx.value = regionIndex
    const target = opts.modelValue()[regionIndex]
    if (!target) return
    const orig = target.points.map((p) => ({ ...p }))
    session = {
      kind: 'vertex',
      regionIndex,
      vertexIndex,
      isRect: isAxisAlignedRectangle(orig),
      orig,
    }
    capturePointer(ev.pointerId)
  }

  function onSvgPointerMove(ev: PointerLike): void {
    if (!canDraw.value) return
    const pt = pointerToNorm(ev)
    if (!pt) return
    hoverPoint.value = pt

    if (!session) return
    if (session.kind === 'rect-draw') {
      draftPoints.value = rectanglePoints(session.start, pt)
      return
    }
    if (session.kind === 'vertex') {
      const updated = session.isRect
        ? resizeRectangle(session.orig, session.vertexIndex, pt)
        : moveVertex(session.orig, session.vertexIndex, pt)
      liveEdit.value = { index: session.regionIndex, points: updated }
      return
    }
    if (session.kind === 'move') {
      liveEdit.value = {
        index: session.regionIndex,
        points: translatePolygon(session.orig, pt.x - session.start.x, pt.y - session.start.y),
      }
    }
  }

  function onSvgPointerUp(ev: PointerLike): void {
    if (!session) return
    const active = session
    session = null
    releasePointer(ev.pointerId)

    if (active.kind === 'rect-draw') {
      const pt = pointerToNorm(ev) ?? hoverPoint.value
      if (!pt) {
        resetDraft()
        return
      }
      const finalPoints = rectanglePoints(active.start, pt)
      const widthSpan = Math.abs(finalPoints[1].x - finalPoints[0].x)
      const heightSpan = Math.abs(finalPoints[2].y - finalPoints[0].y)
      if (widthSpan < 0.01 || heightSpan < 0.01) {
        resetDraft()
        return
      }
      commitRegion(finalPoints)
      return
    }

    if (liveEdit.value) {
      const edited = liveEdit.value
      liveEdit.value = null
      if (!polygonValid(edited.points)) {
        drawError.value = '边界不能交叉，已恢复原位置'
        return
      }
      const next = opts.modelValue().map((r, i) =>
        i === edited.index ? { ...r, points: edited.points } : r,
      )
      opts.onUpdate(next)
    }
  }

  function onSvgDoubleClick(): void {
    if (tool.value === 'POLYGON' && draftPoints.value.length >= 3) {
      finishDraftPolygon()
    }
  }

  function onSvgContextMenu(): void {
    if (tool.value === 'POLYGON' && draftPoints.value.length > 0) {
      undoDraftPoint()
    } else if (session?.kind === 'rect-draw') {
      resetDraft()
    }
  }

  function toggleRegionType(index: number): void {
    if (opts.readonlyMessage()) return
    const next = opts.modelValue().map((r, i) =>
      i === index
        ? { ...r, type: r.type === 'INCLUDE' ? ('EXCLUDE' as const) : ('INCLUDE' as const) }
        : r,
    )
    opts.onUpdate(next)
    selectedIdx.value = index
  }

  function removeRegion(index: number): void {
    if (opts.readonlyMessage()) return
    const next = opts.modelValue().filter((_, i) => i !== index)
    if (selectedIdx.value === index) selectedIdx.value = null
    else if (selectedIdx.value !== null && selectedIdx.value > index) selectedIdx.value -= 1
    opts.onUpdate(next)
  }

  function clearAll(): void {
    if (opts.readonlyMessage()) return
    resetDraft()
    selectedIdx.value = null
    drawError.value = ''
    opts.onUpdate([])
  }

  function onKeyDown(ev: { key: string; target: unknown; preventDefault: () => void }): void {
    if (!canDraw.value) return
    const tag = (ev.target as { tagName?: string } | null)?.tagName
    if (tag === 'INPUT' || tag === 'TEXTAREA' || tag === 'SELECT') return
    if (tool.value === 'POLYGON' && draftPoints.value.length > 0) {
      if (ev.key === 'Escape') {
        resetDraft()
        drawError.value = ''
      } else if (ev.key === 'Backspace') {
        ev.preventDefault()
        undoDraftPoint()
      } else if (ev.key === 'Enter' && draftPoints.value.length >= 3) {
        ev.preventDefault()
        finishDraftPolygon()
      }
      return
    }
    if (ev.key === 'Escape') {
      resetDraft()
      selectedIdx.value = null
    } else if (
      (ev.key === 'Delete' || ev.key === 'Backspace') &&
      selectedIdx.value !== null &&
      opts.modelValue()[selectedIdx.value]
    ) {
      ev.preventDefault()
      removeRegion(selectedIdx.value)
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

  const statusHint = computed(() => {
    if (opts.readonlyMessage()) return opts.readonlyMessage()!
    if (tool.value === 'POLYGON') {
      if (draftPoints.value.length >= 3) {
        return `已点 ${draftPoints.value.length} 个顶点 · 双击、按 Enter 或点击起点闭合，右键撤销`
      }
      return '依次点击画面添加多边形顶点（至少 3 个），右键可撤销上一点'
    }
    if (tool.value === 'RECT') {
      return opts.modelValue().length
        ? '在画面上按住拖动即可画出矩形，点击标签可拖动或调角点'
        : '在画面上按住拖动画出矩形区域；未画区域时默认分析全画面'
    }
    return '拖动区域移动位置，拖动角点调整形状，按 Delete 删除选中区域'
  })

  return {
    tool,
    regionType,
    selectedIdx,
    draftPoints,
    hoverPoint,
    drawError,
    stageRef,
    overlayRef,
    naturalSize,
    mediaBox,
    canDraw,
    svgBoxStyle,
    isNearFirstVertex,
    statusHint,
    toPx,
    toSvgPoints,
    displayPoints,
    badgePosition,
    resetDraft,
    selectTool,
    undoDraftPoint,
    finishDraftPolygon,
    onSvgPointerDown,
    onPolygonPointerDown,
    onHandlePointerDown,
    onSvgPointerMove,
    onSvgPointerUp,
    onSvgDoubleClick,
    onSvgContextMenu,
    toggleRegionType,
    removeRegion,
    clearAll,
    measureStage,
  }
}
