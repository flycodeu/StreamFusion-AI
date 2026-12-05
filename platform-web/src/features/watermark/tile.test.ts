import { describe, expect, it, vi } from 'vitest'
import { formatWatermarkTimestamp, markFrame, watermarkTileAsset } from './tile'

describe('watermark tile helpers', () => {
  it('formats local timestamp with or without seconds', () => {
    const sample = new Date(2026, 11, 4, 9, 5, 7)
    expect(formatWatermarkTimestamp(sample, false)).toBe('2026-12-04 09:05')
    expect(formatWatermarkTimestamp(sample, true)).toBe('2026-12-04 09:05:07')
  })

  it('renders crisp HiDPI page tile without stroke halo and supports snapshot marking', () => {
    const fillRect = vi.fn()
    const context = {
      canvas: { width: 640, height: 360 },
      createPattern: vi.fn(() => ({}) as CanvasPattern),
      save: vi.fn(),
      scale: vi.fn(),
      fillRect,
      restore: vi.fn(),
      fillStyle: '',
    } as unknown as CanvasRenderingContext2D

    const tilePen = {
      font: '',
      measureText: (t: string) => ({ width: t.length * 8 }),
      scale: vi.fn(),
      translate: vi.fn(),
      rotate: vi.fn(),
      textAlign: '',
      textBaseline: '',
      shadowColor: '',
      shadowBlur: 0,
      shadowOffsetY: 0,
      fillStyle: '',
      strokeText: vi.fn(),
      fillText: vi.fn(),
    }
    vi.stubGlobal('document', {
      createElement: () => ({ width: 0, height: 0, getContext: () => tilePen }),
    })

    try {
      const pageTile = watermarkTileAsset('admin · 127.0.0.1', '2026-12-04 09:05')
      expect(pageTile.canvas.width).toBe(pageTile.width * 2)
      expect(pageTile.canvas.height).toBe(pageTile.height * 2)
      expect(tilePen.scale).toHaveBeenCalledWith(2, 2)
      expect(tilePen.strokeText).not.toHaveBeenCalled()
      expect(tilePen.fillText).toHaveBeenCalledWith('admin · 127.0.0.1', 0, -9)
      expect(tilePen.fillText).toHaveBeenCalledWith('2026-12-04 09:05', 0, 9)

      markFrame(context, '', '2026-12-04 09:05:07')
      expect(fillRect).not.toHaveBeenCalled()

      markFrame(context, 'admin · 127.0.0.1', '2026-12-04 09:05:07')
      expect(tilePen.strokeText).not.toHaveBeenCalled()
      expect(fillRect).toHaveBeenCalledOnce()
    } finally {
      vi.unstubAllGlobals()
    }
  })
})
