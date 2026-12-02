/**
 * Bounded 4-way start concurrency queue preventing burst connection floods on multi-tile grids.
 */
export function useSlotStartQueue(current: (index: number, revision: number) => boolean) {
  const waitingStarts = new Map<
    number,
    { revision: number; resolve: (release: (() => void) | null) => void }
  >()
  let starting = 0

  function drainStarts() {
    while (starting < 4 && waitingStarts.size) {
      const [index, pending] = waitingStarts.entries().next().value!
      waitingStarts.delete(index)
      if (!current(index, pending.revision)) {
        pending.resolve(null)
        continue
      }
      starting++
      let released = false
      pending.resolve(() => {
        if (released) return
        released = true
        starting--
        drainStarts()
      })
    }
  }

  function startWhenReady(index: number, revision: number) {
    return new Promise<(() => void) | null>((resolve) => {
      waitingStarts.get(index)?.resolve(null)
      waitingStarts.set(index, { revision, resolve })
      drainStarts()
    })
  }

  function cancelStart(index: number) {
    waitingStarts.get(index)?.resolve(null)
    waitingStarts.delete(index)
  }

  return { startWhenReady, cancelStart }
}
