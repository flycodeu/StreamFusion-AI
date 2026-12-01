import { onUnmounted, ref } from "vue";
import { request } from "../../lib/http/api";

export function useWorkspacePage<T>(path: () => string, reportError: (error: unknown) => void) {
  const items = ref<T[]>([]), page = ref(1), pageSize = ref(10), total = ref(0), loading = ref(false);
  let controller: AbortController | undefined;
  async function load(nextPage = page.value, nextSize = pageSize.value): Promise<void> {
    controller?.abort();
    const current = new AbortController();
    controller = current;
    loading.value = true;
    const requestedPath = path();
    try {
      const out = await request<{ items: T[]; total: number }>(`${requestedPath}?page=${nextPage}&pageSize=${nextSize}`, "GET", undefined, current.signal);
      if (current.signal.aborted || requestedPath !== path()) return;
      const last = Math.max(1, Math.ceil(out.total / nextSize));
      if (nextPage > last) {
        await load(last, nextSize);
        return;
      }
      total.value = out.total;
      items.value = out.items as typeof items.value;
      page.value = nextPage;
      pageSize.value = nextSize;
    } catch (error) {
      if (!current.signal.aborted) throw error;
    } finally {
      if (controller === current) loading.value = false;
    }
  }
  function changePage(value: number) {
    void load(value).catch(reportError);
  }
  function changeSize(value: number) {
    void load(1, value).catch(reportError);
  }
  onUnmounted(() => controller?.abort());
  return { items, page, pageSize, total, loading, load, changePage, changeSize };
}
