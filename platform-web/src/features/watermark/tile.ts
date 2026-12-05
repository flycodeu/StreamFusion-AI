function pad(value: number): string {
  return String(value).padStart(2, '0')
}

export function formatWatermarkTimestamp(date = new Date(), withSeconds = false): string {
  const base = `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())} ${pad(date.getHours())}:${pad(date.getMinutes())}`
  return withSeconds ? `${base}:${pad(date.getSeconds())}` : base
}

export interface WatermarkTileOptions {
  variant?: 'page' | 'snapshot'
  dpr?: number
}

export interface WatermarkTileResult {
  canvas: HTMLCanvasElement
  width: number
  height: number
}

export function watermarkTileAsset(
  text: string,
  subtext?: string,
  options: WatermarkTileOptions = {},
): WatermarkTileResult {
  const variant = options.variant ?? 'page'
  const dpr = Math.max(1, options.dpr ?? (variant === 'page' ? 2 : 1))
  const tile = document.createElement('canvas')
  const pen = tile.getContext('2d')
  if (!pen) throw new Error('浏览器无法绘制水印')

  const primaryFont = '500 12px system-ui, -apple-system, sans-serif'
  const secondaryFont = '400 11px system-ui, -apple-system, sans-serif'

  pen.font = primaryFont
  const primaryWidth = Math.ceil(pen.measureText(text).width)
  let secondaryWidth = 0
  if (subtext) {
    pen.font = secondaryFont
    secondaryWidth = Math.ceil(pen.measureText(subtext).width)
  }

  const contentWidth = Math.max(primaryWidth, secondaryWidth)
  const width = Math.max(300, contentWidth + 108)
  const height = Math.max(176, Math.ceil(contentWidth * 0.36) + (subtext ? 76 : 56))
  tile.width = Math.round(width * dpr)
  tile.height = Math.round(height * dpr)

  if (dpr !== 1) pen.scale(dpr, dpr)
  pen.translate(width / 2, height / 2)
  pen.rotate(-Math.PI / 9)
  pen.textAlign = 'center'
  pen.textBaseline = 'middle'

  if (variant === 'snapshot') {
    pen.shadowColor = 'rgba(15, 23, 42, 0.35)'
    pen.shadowBlur = 1.5
    pen.shadowOffsetY = 0.5
  }

  const drawLine = (value: string, font: string, y: number, fill: string) => {
    pen.font = font
    pen.fillStyle = fill
    pen.fillText(value, 0, y)
  }

  const primaryColor =
    variant === 'snapshot' ? 'rgba(248, 250, 252, 0.24)' : 'rgba(100, 116, 139, 0.11)'
  const secondaryColor =
    variant === 'snapshot' ? 'rgba(248, 250, 252, 0.20)' : 'rgba(100, 116, 139, 0.085)'

  if (subtext) {
    drawLine(text, primaryFont, -9, primaryColor)
    drawLine(subtext, secondaryFont, 9, secondaryColor)
  } else {
    drawLine(text, primaryFont, 0, primaryColor)
  }

  return { canvas: tile, width, height }
}

export function watermarkTile(text: string, subtext?: string): HTMLCanvasElement {
  return watermarkTileAsset(text, subtext).canvas
}

export function markFrame(context: CanvasRenderingContext2D, text: string, subtext?: string): void {
  if (!text) return
  const { canvas: tile } = watermarkTileAsset(text, subtext, { variant: 'snapshot', dpr: 1 })
  const scale = Math.min(1, context.canvas.width / tile.width, context.canvas.height / tile.height)
  const pattern = context.createPattern(tile, 'repeat')
  if (!pattern) throw new Error('截图水印生成失败')
  context.save()
  context.scale(scale, scale)
  context.fillStyle = pattern
  context.fillRect(0, 0, context.canvas.width / scale, context.canvas.height / scale)
  context.restore()
}
