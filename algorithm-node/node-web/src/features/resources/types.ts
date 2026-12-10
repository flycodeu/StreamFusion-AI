export interface GpuSummary {
  count: number
  primaryName: string | null
  gpuPercent: number | null
  usedMiB: number | null
  totalMiB: number | null
  vramPercent: number | null
  maxTempC: number | null
  driverVersion?: string | null
  cudaVersion?: string | null
  smiVersion?: string | null
  smiAvailable?: boolean
}

export interface InferenceSummary {
  runtimeOnline: boolean
  configuredDevice: string | null
  activeDevice: 'cuda' | 'cpu' | 'unavailable' | 'unknown' | string | null
  activeProvider: string | null
  cudaAvailable: boolean | null
  availableProviders: string[]
  onnxruntimeVersion: string | null
  runningTasks: number | null
  maxTasks: number | null
}

export interface GpuCard {
  uuid?: string | null
  name: string
  driver?: string | null
  totalMiB?: number | null
  usedMiB?: number | null
  memoryPercent?: number | null
  gpuPercent?: number | null
  temperatureC?: number | null
}

export interface ProcessItem {
  pid: number
  service: string
  ports: number[]
  rssMiB: number | null
  cpuPercent?: number | null
  uptimeSeconds: number | null
}

export interface NetworkSummary {
  rxMbps: number | null
  txMbps: number | null
  dropDelta?: number | null
  errDelta?: number | null
  sockets?: { established: number; timeWait: number; udp: number } | null
  linuxSnmp?: { udpRcvbufErrDelta?: number; tcpRetransDelta?: number } | null
}

export interface NetworkInterfaceItem {
  name: string
  isUp: boolean
  isVirtual: boolean
  speed?: string | null
  duplex?: string | null
  mtu?: number | null
  rxKbps?: number | null
  txKbps?: number | null
  rxMbps?: number | null
  txMbps?: number | null
  linkUtilPercent?: number | null
  addresses?: string[] | string | null
  rxPps?: number | null
  txPps?: number | null
  bytesRecvGiB?: number | null
  bytesSentGiB?: number | null
  dropDelta?: number | null
  errDelta?: number | null
  dropTotal?: number | null
  errTotal?: number | null
}

export interface HistoryPoint {
  at: string
  cpu: number | null
  mem: number | null
  gpu: number | null
  vram: number | null
  rxKbps: number | null
  txKbps: number | null
  rxMbps: number | null
  txMbps: number | null
}

export interface ResourceSnapshot {
  host: string
  system?: string
  architecture?: string
  cpu?: string
  physical?: number | null
  logical?: number | null
  hostUptimeSeconds?: number | null
  loadAvg?: number[] | null
  cpuPercent?: number | null
  cpuPerCore?: number[]
  cpuActiveCores?: number | null
  cpuFreqMhz?: number | null
  memoryPercent?: number | null
  memoryUsedMiB?: number | null
  memoryTotalMiB?: number | null
  memoryAvailableMiB?: number | null
  diskPercent?: number | null
  diskUsedMiB?: number | null
  diskTotalMiB?: number | null
  diskFreeMiB?: number | null
  diskReadKbps?: number | null
  diskWriteKbps?: number | null
  netRxKbps?: number | null
  netTxKbps?: number | null
  networkSummary?: NetworkSummary | null
  network?: NetworkInterfaceItem[]
  gpus?: GpuCard[]
  gpuSummary?: GpuSummary
  inference?: InferenceSummary
  processes?: ProcessItem[]
  history?: HistoryPoint[]
  agentPort?: number
  runtimePort?: number
  runtimeHealthy?: boolean
  samplingError?: string | null
  sampledAt?: string
}
