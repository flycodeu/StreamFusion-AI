export interface Difference {
  label: string
  local: string
  remote: string
}
export function difference(label: string, local: string, remote: string): Difference[] {
  return local === remote ? [] : [{ label, local, remote }]
}
