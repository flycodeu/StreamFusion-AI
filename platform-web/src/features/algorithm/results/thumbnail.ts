import { onScopeDispose, type ObjectDirective } from 'vue'

/** Resolve visible rows first and keep image traffic from flooding an event query. */
export function useThumbnailDirective(): ObjectDirective<HTMLImageElement, string> {
  const waiting = new Map<HTMLImageElement, string>()
  const visible = new Set<HTMLImageElement>()
  const active = new Set<HTMLImageElement>()
  let observer: IntersectionObserver | undefined
  function release(event: Event) {
    const image = event.currentTarget as HTMLImageElement
    active.delete(image)
    pump()
  }
  function pump() {
    for (const image of visible) {
      if (active.size >= 4) break
      const url = waiting.get(image)
      if (!url) continue
      waiting.delete(image)
      active.add(image)
      observer?.unobserve(image)
      visible.delete(image)
      image.src = url
    }
  }
  function drop(image: HTMLImageElement) {
    observer?.unobserve(image)
    waiting.delete(image)
    visible.delete(image)
    active.delete(image)
    image.removeEventListener('load', release)
    image.removeEventListener('error', release)
    image.removeAttribute('src')
    pump()
  }
  function observe(image: HTMLImageElement, url: string) {
    waiting.set(image, url)
    image.addEventListener('load', release)
    image.addEventListener('error', release)
    if (typeof IntersectionObserver === 'undefined') {
      visible.add(image)
      pump()
      return
    }
    observer ??= new IntersectionObserver((entries) => {
      for (const entry of entries) {
        if (entry.isIntersecting) visible.add(entry.target as HTMLImageElement)
        else visible.delete(entry.target as HTMLImageElement)
      }
      pump()
    })
    observer.observe(image)
  }
  onScopeDispose(() => observer?.disconnect())
  return {
    mounted: (image, b) => observe(image, b.value),
    updated(image, b) {
      if (b.value !== b.oldValue) {
        drop(image)
        observe(image, b.value)
      }
    },
    beforeUnmount: drop,
  }
}
