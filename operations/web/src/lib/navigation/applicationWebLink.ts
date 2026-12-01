export function applicationWebLink(value?: string) {
  if (!value || !/^https?:\/\//.test(value) || /[\s\\?#]/.test(value)) return "";
  try {
    const url = new URL(value);
    if (["http:", "https:"].includes(url.protocol) && !url.username && !url.password && !url.search && !url.hash) return url.href;
  } catch { /* Await a complete URL. */ }
  return "";
}
