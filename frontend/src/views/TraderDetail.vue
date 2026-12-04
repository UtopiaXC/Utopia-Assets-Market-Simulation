<script setup lang="ts">
import { ref, watch, onMounted, computed, h } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { 
  NCard, 
  NGrid, 
  NGridItem, 
  NDataTable, 
  NStatistic,
  NSpin,
  NButton,
  NSpace,
  NSwitch,
  NInputNumber,
  NBreadcrumb,
  NBreadcrumbItem,
  NTag,
  NTabs,
  NTabPane,
  NText,
  NAlert,
  NEmpty,
  NModal,
  NScrollbar
} from 'naive-ui'
import VChart from 'vue-echarts'
import { use } from 'echarts/core'
import { CanvasRenderer } from 'echarts/renderers'
import { LineChart, GraphChart, BarChart } from 'echarts/charts'
import { 
  GridComponent, 
  TooltipComponent, 
  LegendComponent,
  MarkLineComponent,
  MarkPointComponent
} from 'echarts/components'
import { useSimulationStore } from '@/stores/simulation'
import { traderApi } from '@/services/api'
import { useCancellableFetch } from '@/composables/useCancellableFetch'
import { formatAxisNumber } from '@/utils/format'
import { buildSingleSimEventMarkLine } from '@/utils/eventMarkers'

use([
  CanvasRenderer, 
  LineChart,
  GraphChart,
  BarChart,
  GridComponent, 
  TooltipComponent, 
  LegendComponent,
  MarkLineComponent,
  MarkPointComponent
])

const route = useRoute()
const router = useRouter()
const store = useSimulationStore()

const traderId = computed(() => {
  const id = parseInt(route.params.traderId as string)
  return isNaN(id) ? undefined : id
})

// Data
const { loading, fetch: fetchTrader } = useCancellableFetch<any>()
const traderData = ref<any>(null)
const trades = ref<any[]>([])
const showEvents = ref(true)
const selectedEventTypeFilter = ref<string>('ALL')

// Social influence modal
const showInfluenceModal = ref(false)
const selectedTrade = ref<any>(null)
const selectedInfluenceData = ref<any[]>([])
const periodStartDay = ref(1)
const periodEndDay = ref(1)

const maxHistoryDay = computed(() => {
  const hist = traderData.value?.history || []
  return hist.length > 0 ? Number(hist[hist.length - 1].day || hist.length) : 1
})

const minHistoryDay = computed(() => {
  const hist = traderData.value?.history || []
  return hist.length > 0 ? Number(hist[0].day || 1) : 1
})

watch(() => traderData.value?.history, (hist) => {
  if (Array.isArray(hist) && hist.length > 0) {
    const firstD = Number(hist[0].day || 1)
    const lastD = Number(hist[hist.length - 1].day || hist.length)
    if (periodEndDay.value <= 1 || periodEndDay.value > lastD || periodStartDay.value < firstD || periodStartDay.value > periodEndDay.value) {
      periodStartDay.value = firstD
      periodEndDay.value = lastD
    }
  }
})

watch([() => store.currentSimulation, traderId], () => {
  periodStartDay.value = 1
  periodEndDay.value = 1
})

function resetTraderPeriod() {
  periodStartDay.value = minHistoryDay.value
  periodEndDay.value = maxHistoryDay.value
}

// Total PnL & Total Return up to store.currentDay relative to initial recorded assets
const totalPerformanceSummary = computed(() => {
  const hist = traderData.value?.history || []
  const currentAssets = traderData.value?.currentMetrics?.totalAssets
  if (hist.length === 0 || currentAssets === null || currentAssets === undefined) {
    return null
  }
  const initialAssets = Number(hist[0].totalAssets || 0)
  const pnl = Number(currentAssets) - initialAssets
  const returnPct = initialAssets > 0 ? (pnl / initialAssets) * 100 : 0
  return { initialAssets, pnl, returnPct }
})

// Period Analytics (from periodStartDay to periodEndDay)
const periodPerformanceStats = computed(() => {
  const hist = traderData.value?.history || []
  if (hist.length === 0) return null

  const sDay = Math.min(periodStartDay.value, periodEndDay.value)
  const eDay = Math.max(periodStartDay.value, periodEndDay.value)
  const slice = hist.filter((d: any) => Number(d.day) >= sDay && Number(d.day) <= eDay)
  if (slice.length === 0) return null

  const firstIdx = hist.findIndex((d: any) => Number(d.day) === Number(slice[0].day))
  const startBase = firstIdx > 0 ? Number(hist[firstIdx - 1].totalAssets || 0) : Number(slice[0].totalAssets || 0)
  const endAssets = Number(slice[slice.length - 1].totalAssets || 0)
  const periodPnl = endAssets - startBase
  const periodReturnPct = startBase > 0 ? (periodPnl / startBase) * 100 : 0

  let highAssets = -Infinity
  let highDay = slice[0].day
  let lowAssets = Infinity
  let lowDay = slice[0].day
  let runningPeak = startBase > 0 ? startBase : Number(slice[0].totalAssets || 0)
  let maxDrawdownPct = 0
  let winDays = 0
  let evalDays = 0
  const dailyReturns: number[] = []

  for (let i = 0; i < slice.length; i++) {
    const val = Number(slice[i].totalAssets || 0)
    const prevVal = i > 0 ? Number(slice[i - 1].totalAssets || 0) : startBase
    if (val > highAssets) { highAssets = val; highDay = slice[i].day }
    if (val < lowAssets) { lowAssets = val; lowDay = slice[i].day }
    if (val > runningPeak) runningPeak = val
    if (runningPeak > 0) {
      const dd = ((runningPeak - val) / runningPeak) * 100
      if (dd > maxDrawdownPct) maxDrawdownPct = dd
    }
    if (prevVal > 0 && (i > 0 || firstIdx > 0)) {
      const r = (val - prevVal) / prevVal
      dailyReturns.push(r)
      evalDays++
      if (val > prevVal) winDays++
    }
  }

  let dailySharpe = 0
  if (dailyReturns.length >= 2) {
    const meanR = dailyReturns.reduce((a, b) => a + b, 0) / dailyReturns.length
    const varR = dailyReturns.reduce((a, b) => a + (b - meanR) * (b - meanR), 0) / dailyReturns.length
    const stdR = Math.sqrt(varR)
    if (stdR > 1e-12) {
      dailySharpe = (meanR / stdR) * Math.sqrt(250)
    }
  }

  const periodTrades = trades.value.filter((t: any) => Number(t.day) >= sDay && Number(t.day) <= eDay)
  let buyCount = 0
  let sellCount = 0
  let turnover = 0
  for (const tr of periodTrades) {
    if (tr.buyerId === traderId.value) buyCount++
    if (tr.sellerId === traderId.value) sellCount++
    turnover += Number(tr.price || 0) * Number(tr.quantity || 0)
  }

  const winRatePct = evalDays > 0 ? (winDays / evalDays) * 100 : 0

  return {
    dayCount: slice.length,
    startBase,
    endAssets,
    periodPnl,
    periodReturnPct,
    highAssets,
    highDay,
    lowAssets,
    lowDay,
    maxDrawdownPct,
    winDays,
    evalDays,
    winRatePct,
    buyCount,
    sellCount,
    totalTrades: periodTrades.length,
    turnover,
    dailySharpe
  }
})

// Cumulative return (%) timeline chart
const cumulativeReturnOption = computed(() => {
  const hist = traderData.value?.history || []
  if (hist.length === 0) return {}
  const base = Number(hist[0].totalAssets || 0)
  const days = hist.map((d: any) => d.day)
  const returnsPct = hist.map((d: any) => base > 0 ? ((Number(d.totalAssets || 0) - base) / base) * 100 : 0)
  const markLine = showEvents.value ? buildSingleSimEventMarkLine(store.executedEvents, days, true) : undefined

  return {
    backgroundColor: 'transparent',
    tooltip: {
      trigger: 'axis',
      formatter: (params: any) => {
        if (!Array.isArray(params) || params.length === 0) return ''
        const p = params[0]
        const val = Number(p.value || 0)
        const sign = val > 0 ? '+' : ''
        return `Day ${p.axisValue}<br/>Cumulative Return: ${sign}${val.toFixed(2)}%`
      }
    },
    grid: { left: '12px', right: '16px', top: '14%', bottom: '10%', containLabel: true },
    xAxis: { type: 'category', data: days },
    yAxis: {
      type: 'value',
      scale: true,
      splitLine: { lineStyle: { color: '#333' } },
      axisLabel: { formatter: (v: any) => Number(v).toFixed(1) + '%', color: '#888' }
    },
    series: [{
      name: 'Cumulative Return',
      type: 'line',
      data: returnsPct,
      smooth: true,
      itemStyle: { color: '#2080f0' },
      areaStyle: { color: 'rgba(32, 128, 240, 0.15)' },
      markLine
    }]
  }
})

// Asset composition chart
const assetOption = computed(() => {
  if (!traderData.value?.history) return {}
  const data = traderData.value.history
  const days = data.map((d: any) => d.day)
  const markLine = showEvents.value ? buildSingleSimEventMarkLine(store.executedEvents, days, true) : undefined
  return {
    backgroundColor: 'transparent',
    tooltip: { trigger: 'axis' },
    legend: { 
      data: ['Savings', 'Stocks', 'Cash', 'Frozen'], 
      textStyle: { color: '#888' } 
    },
    grid: { left: '12px', right: '16px', top: '18%', bottom: '10%', containLabel: true },
    xAxis: { type: 'category', data: days },
    yAxis: { 
      type: 'value', 
      splitLine: { lineStyle: { color: '#333' } },
      axisLabel: { formatter: (v: any) => formatAxisNumber(v), color: '#888' }
    },
    series: [
      { name: 'Savings', type: 'line', stack: 'total', areaStyle: {},
        data: data.map((d: any) => d.privateSavings), itemStyle: { color: '#4CAF50' }, markLine },
      { name: 'Stocks', type: 'line', stack: 'total', areaStyle: {},
        data: data.map((d: any) => d.stockValue), itemStyle: { color: '#2196F3' } },
      { name: 'Cash', type: 'line', stack: 'total', areaStyle: {},
        data: data.map((d: any) => d.cash), itemStyle: { color: '#FFD700' } },
      { name: 'Frozen', type: 'line', stack: 'total', areaStyle: {},
        data: data.map((d: any) => d.reservedCash), itemStyle: { color: '#FF9800' } }
    ]
  }
})

// Risk tolerance chart
const riskOption = computed(() => {
  if (!traderData.value?.history) return {}
  const data = traderData.value.history
  const days = data.map((d: any) => d.day)
  const markLine = showEvents.value ? buildSingleSimEventMarkLine(store.executedEvents, days, true) : undefined
  return {
    backgroundColor: 'transparent',
    tooltip: { trigger: 'axis' },
    grid: { left: '12px', right: '16px', top: '14%', bottom: '10%', containLabel: true },
    xAxis: { type: 'category', data: days },
    yAxis: { type: 'value', min: 0, max: 1, splitLine: { lineStyle: { color: '#333' } } },
    series: [{ type: 'line', data: data.map((d: any) => d.riskTolerance), itemStyle: { color: '#E91E63' }, markLine }]
  }
})

// Agent leverage & lifecycle events
const agentEvents = computed<any[]>(() => traderData.value?.events || [])
const lifecycleSummary = computed<any>(() => traderData.value?.lifecycleSummary || null)

const eventTypeOptions = [
  { label: 'All Events', value: 'ALL' },
  { label: 'Margin Borrow', value: 'BORROW' },
  { label: 'Debt Repay', value: 'REPAY' },
  { label: 'Margin Call', value: 'MARGIN_CALL' },
  { label: 'Forced Liquidation', value: 'FORCED_LIQUIDATION' },
  { label: 'Bankruptcy', value: 'BANKRUPTCY' }
]

const filteredAgentEvents = computed(() => {
  if (selectedEventTypeFilter.value === 'ALL') return agentEvents.value
  return agentEvents.value.filter((ev: any) => ev.eventType === selectedEventTypeFilter.value)
})

function getEventTypeMeta(eventType: string): { label: string; tagType: 'info' | 'success' | 'warning' | 'error' | 'default'; color: string } {
  switch (eventType) {
    case 'BORROW':
      return { label: 'Margin Borrow', tagType: 'info', color: '#2080f0' }
    case 'REPAY':
      return { label: 'Debt Repay', tagType: 'success', color: '#18a058' }
    case 'MARGIN_CALL':
      return { label: 'Margin Call', tagType: 'warning', color: '#f0a020' }
    case 'FORCED_LIQUIDATION':
      return { label: 'Forced Liquidation', tagType: 'error', color: '#d03050' }
    case 'BANKRUPTCY':
      return { label: 'Bankruptcy', tagType: 'error', color: '#8a1538' }
    default:
      return { label: eventType || 'Event', tagType: 'default', color: '#999' }
  }
}

const agentEventColumns = [
  { title: 'Day', key: 'day', width: 70, sorter: (a: any, b: any) => Number(a.day) - Number(b.day) },
  {
    title: 'Event',
    key: 'eventType',
    width: 165,
    render: (row: any) => {
      const meta = getEventTypeMeta(row.eventType)
      return h(NTag, { type: meta.tagType, size: 'small', bordered: false }, { default: () => meta.label })
    }
  },
  {
    title: 'Amount',
    key: 'amount',
    width: 120,
    render: (row: any) => formatLargeNumber(row.amount)
  },
  {
    title: 'Debt After',
    key: 'borrowedAfter',
    width: 120,
    render: (row: any) => formatLargeNumber(row.borrowedAfter)
  },
  {
    title: 'Total Assets',
    key: 'totalAssets',
    width: 120,
    render: (row: any) => formatLargeNumber(row.totalAssets)
  },
  {
    title: 'Net Equity',
    key: 'netEquity',
    width: 120,
    render: (row: any) => formatLargeNumber(row.netEquity)
  },
  {
    title: 'Margin Ratio',
    key: 'marginRatio',
    width: 115,
    render: (row: any) => {
      const mr = Number(row.marginRatio || 0)
      return mr > 0 ? (mr * 100).toFixed(1) + '%' : '-'
    }
  },
  { title: 'Details', key: 'description', minWidth: 260 }
]

// Leverage debt & margin ratio timeline chart with agent lifecycle markers
const leverageOption = computed(() => {
  const hist = traderData.value?.history || []
  if (hist.length === 0) return {}
  const days = hist.map((d: any) => d.day)
  const dayIndexSet = new Set(days.map((d: any) => Number(d)))
  const debtSeries = hist.map((d: any) => Number(d.borrowedCash || 0))
  const marginRatioSeries = hist.map((d: any) => {
    const debt = Number(d.borrowedCash || 0)
    const mr = Number(d.marginRatio || 0)
    return debt > 0 && mr > 0 ? Number((mr * 100).toFixed(2)) : null
  })

  // Build agent-specific markLines grouped by day for key lifecycle events
  const eventLinesByDay = new Map<number, any[]>()
  for (const ev of agentEvents.value) {
    const d = Number(ev.day)
    if (!dayIndexSet.has(d)) continue
    if (!eventLinesByDay.has(d)) eventLinesByDay.set(d, [])
    eventLinesByDay.get(d)!.push(ev)
  }

  const markLineData: any[] = []
  for (const [d, evs] of eventLinesByDay.entries()) {
    const priorityOrder = ['BANKRUPTCY', 'FORCED_LIQUIDATION', 'MARGIN_CALL', 'BORROW', 'REPAY']
    const topEv = [...evs].sort((a, b) => priorityOrder.indexOf(a.eventType) - priorityOrder.indexOf(b.eventType))[0]
    const meta = getEventTypeMeta(topEv.eventType)
    const idx = days.findIndex((x: any) => Number(x) === d)
    if (idx < 0) continue
    markLineData.push({
      xAxis: idx,
      lineStyle: { color: meta.color, type: 'dashed', width: 1.5 },
      label: {
        show: true,
        formatter: `D${d} ${meta.label}`,
        color: meta.color,
        fontSize: 10
      }
    })
  }

  return {
    backgroundColor: 'transparent',
    tooltip: {
      trigger: 'axis',
      formatter: (params: any) => {
        if (!Array.isArray(params) || params.length === 0) return ''
        const dayNum = Number(params[0].axisValue)
        const lines = [`<b>Day ${dayNum}</b>`]
        for (const p of params) {
          if (p.seriesName === 'Borrowed Debt') {
            lines.push(`Borrowed Debt: ${formatLargeNumber(Number(p.value || 0))}`)
          } else if (p.seriesName === 'Margin Ratio') {
            lines.push(`Margin Ratio: ${p.value !== null && p.value !== undefined ? Number(p.value).toFixed(1) + '%' : 'No Debt'}`)
          }
        }
        const dayEvs = agentEvents.value.filter((ev: any) => Number(ev.day) === dayNum)
        if (dayEvs.length > 0) {
          lines.push('<hr style="border:none;border-top:1px solid #444;margin:4px 0"/>')
          for (const ev of dayEvs.slice(0, 6)) {
            const meta = getEventTypeMeta(ev.eventType)
            lines.push(`<span style="color:${meta.color}">●</span> ${meta.label}: ${formatLargeNumber(Number(ev.amount || 0))}`)
          }
          if (dayEvs.length > 6) {
            lines.push(`... +${dayEvs.length - 6} more events`)
          }
        }
        return lines.join('<br/>')
      }
    },
    legend: {
      data: ['Borrowed Debt', 'Margin Ratio'],
      textStyle: { color: '#888' }
    },
    grid: { left: '12px', right: '16px', top: '18%', bottom: '10%', containLabel: true },
    xAxis: { type: 'category', data: days },
    yAxis: [
      {
        type: 'value',
        name: 'Debt',
        splitLine: { lineStyle: { color: '#333' } },
        axisLabel: { formatter: (v: any) => formatAxisNumber(v), color: '#888' }
      },
      {
        type: 'value',
        name: 'Margin %',
        splitLine: { show: false },
        axisLabel: { formatter: (v: any) => Number(v).toFixed(0) + '%', color: '#888' }
      }
    ],
    series: [
      {
        name: 'Borrowed Debt',
        type: 'line',
        yAxisIndex: 0,
        areaStyle: { color: 'rgba(240, 160, 32, 0.20)' },
        itemStyle: { color: '#f0a020' },
        data: debtSeries,
        markLine: markLineData.length > 0 ? { symbol: 'none', data: markLineData } : undefined
      },
      {
        name: 'Margin Ratio',
        type: 'line',
        yAxisIndex: 1,
        connectNulls: false,
        itemStyle: { color: '#18a058' },
        data: marginRatioSeries
      }
    ]
  }
})

// Social Network Graph from selected trade
const socialGraphOption = computed(() => {
  if (selectedInfluenceData.value.length === 0) return {}

  const influences = selectedInfluenceData.value

  // Central node
  const nodes: any[] = [{
    id: String(traderId.value),
    name: `Agent ${traderId.value}`,
    symbolSize: 60,
    itemStyle: { color: '#FF6B35', shadowBlur: 20, shadowColor: 'rgba(255, 107, 53, 0.5)' },
    label: { show: true, fontSize: 14, fontWeight: 'bold', color: '#fff' },
    x: 300, y: 300
  }]

  // Neighbor nodes
  const angleStep = (2 * Math.PI) / influences.length
  influences.forEach((inf: any, idx: number) => {
    const angle = angleStep * idx
    const radius = 200
    nodes.push({
      id: String(inf.neighborId),
      name: `Agent ${inf.neighborId}`,
      symbolSize: 20 + (inf.weight || 0) * 80,
      x: 300 + radius * Math.cos(angle),
      y: 300 + radius * Math.sin(angle),
      itemStyle: {
        color: (inf.similarity || 0) > 0.8 ? '#4CAF50' :
               (inf.similarity || 0) > 0.5 ? '#2196F3' : '#9E9E9E'
      },
      label: { show: true, fontSize: 10, color: '#bbb' }
    })
  })

  // Edges
  const links = influences.map((inf: any) => ({
    source: String(traderId.value),
    target: String(inf.neighborId),
    lineStyle: {
      width: 1 + (inf.weight || 0) * 8,
      color: (inf.similarity || 0) > 0.8 ? 'rgba(76, 175, 80, 0.6)' :
             (inf.similarity || 0) > 0.5 ? 'rgba(33, 150, 243, 0.6)' : 'rgba(158, 158, 158, 0.3)',
      curveness: 0.1
    }
  }))

  return {
    backgroundColor: 'transparent',
    tooltip: {
      trigger: 'item',
      formatter: (params: any) => {
        if (params.dataType === 'node') {
          const nId = parseInt(params.data.id)
          if (nId === traderId.value) return `<b>Agent ${nId}</b> (Current)`
          const inf = influences.find((i: any) => i.neighborId === nId)
          if (inf) {
            return `<b>Agent ${nId}</b><br/>` +
              `Similarity: ${(inf.similarity || 0).toFixed(3)}<br/>` +
              `Influence Weight: ${((inf.weight || 0) * 100).toFixed(1)}%<br/>` +
              `Belief: ${(inf.belief || 0).toFixed(2)}`
          }
        }
        return ''
      }
    },
    series: [{
      type: 'graph', layout: 'none', roam: true,
      data: nodes, links: links,
      lineStyle: { opacity: 0.9 },
      emphasis: { focus: 'adjacency', lineStyle: { width: 6 } },
      animation: true, animationDuration: 1500
    }]
  }
})

// Trade records table columns
const tradeColumns = [
  { title: 'Day', key: 'day', width: 60 },
  { title: 'Stock', key: 'stockId', width: 80 },
  { title: 'Side', key: 'side', width: 60,
    render: (row: any) => h(NTag, { 
      type: row.buyerId === traderId.value ? 'success' : 'error', size: 'small' 
    }, { default: () => row.buyerId === traderId.value ? 'BUY' : 'SELL' })
  },
  { title: 'Price', key: 'price', width: 80,
    render: (row: any) => row.price?.toFixed(2)
  },
  { title: 'Quantity', key: 'quantity', width: 80,
    render: (row: any) => row.quantity?.toLocaleString()
  },
  { title: 'Counterparty', key: 'counterparty', width: 100,
    render: (row: any) => {
      const cpId = row.buyerId === traderId.value ? row.sellerId : row.buyerId
      return h(NButton, {
        size: 'tiny', text: true, type: 'info',
        onClick: () => router.push({ name: 'traderDetail', params: { traderId: cpId } })
      }, { default: () => `Agent ${cpId}` })
    }
  },
  { title: 'Influence', key: 'influence', width: 80,
    render: (row: any) => {
      if (!row.influenceJson) return h(NText, { depth: 3 }, { default: () => '—' })
      return h(NButton, {
        size: 'tiny', type: 'primary', quaternary: true,
        onClick: () => showTradeInfluence(row)
      }, { default: () => 'View' })
    }
  }
]

// Holdings table columns
const holdingsColumns = [
  { title: 'Stock ID', key: 'stockId', width: 120 },
  { title: 'Quantity', key: 'quantity', width: 120,
    render: (row: any) => row.quantity?.toLocaleString() },
  { title: 'Price', key: 'price', width: 100,
    render: (row: any) => row.price?.toFixed(2) },
  { title: 'Value', key: 'marketValue', width: 120,
    render: (row: any) => formatLargeNumber(row.marketValue) },
  { title: 'Action', key: 'action', width: 80,
    render: (row: any) => h(NButton, {
      size: 'small', quaternary: true,
      onClick: () => router.push({ name: 'stockDetail', params: { stockId: row.stockId } })
    }, { default: () => 'View' })
  }
]

function formatLargeNumber(n: number): string {
  if (n === null || n === undefined) return '-'
  if (Math.abs(n) > 1e12) return (n / 1e12).toFixed(2) + ' T'
  if (Math.abs(n) > 1e9) return (n / 1e9).toFixed(2) + ' B'
  if (Math.abs(n) > 1e6) return (n / 1e6).toFixed(2) + ' M'
  if (Math.abs(n) > 1e3) return (n / 1e3).toFixed(2) + ' K'
  return n.toFixed(2)
}

const dailyPnlClass = computed(() => {
  const pnl = traderData.value?.currentMetrics?.dailyPnl || 0
  return pnl > 0 ? 'positive' : pnl < 0 ? 'negative' : ''
})

const dailyPnlText = computed(() => {
  const pnl = traderData.value?.currentMetrics?.dailyPnl
  if (pnl === null || pnl === undefined) return '-'
  return (pnl > 0 ? '+' : '') + formatLargeNumber(pnl)
})

function showTradeInfluence(trade: any) {
  selectedTrade.value = trade
  try {
    selectedInfluenceData.value = JSON.parse(trade.influenceJson) || []
  } catch (e) {
    selectedInfluenceData.value = []
  }
  showInfluenceModal.value = true
}

async function fetchData() {
  if (!store.currentSimulation || traderId.value === undefined) return
  const data = await fetchTrader(async (signal) => {
    const [detail, tradeData] = await Promise.all([
      traderApi.getDetail(store.currentSimulation!, traderId.value, store.currentDay, signal),
      traderApi.getAllTrades(store.currentSimulation!, traderId.value, signal)
    ])
    return { detail, tradeData }
  })
  
  if (data) {
    traderData.value = data.detail
    trades.value = (data.tradeData as any[]) || []
  }
}

async function navigateToTrader(targetTraderId: number) {
  showInfluenceModal.value = false
  await router.push({ name: 'traderDetail', params: { traderId: targetTraderId } })
  await fetchData()
}

watch(
  [() => store.currentSimulation, () => store.currentDay, () => route.params.traderId],
  () => {
    if (store.currentSimulation && route.params.traderId !== undefined) {
      fetchData()
    }
  },
  { immediate: true }
)

onMounted(() => {
  if (store.currentSimulation && route.params.traderId !== undefined) {
    fetchData()
  }
})
</script>

<template>
  <div>
    <NBreadcrumb style="margin-bottom: 16px">
      <NBreadcrumbItem @click="router.push({ name: 'traders' })">Traders</NBreadcrumbItem>
      <NBreadcrumbItem>{{ traderId !== undefined ? traderId : 'N/A' }}</NBreadcrumbItem>
    </NBreadcrumb>
    
    <div style="display: flex; align-items: center; gap: 12px; margin-bottom: 24px">
      <h1 style="margin: 0">Trader {{ traderId !== undefined ? traderId : 'N/A' }} Deep Dive</h1>
      <NTag :type="traderData?.isActive ? 'success' : 'error'" size="large">
        {{ traderData?.traderType || '-' }}
      </NTag>
      <NTag v-if="lifecycleSummary?.bankrupted" type="error" size="large" :bordered="false">
        Bankrupt · Day {{ lifecycleSummary.bankruptcyDay }}
      </NTag>
      <NTag v-else-if="traderData && !traderData.isActive" type="warning" size="large" :bordered="false">
        Inactive
      </NTag>
      <NTag v-else-if="traderData" type="success" size="medium" :bordered="false">
        Active
      </NTag>
    </div>
    
    <template v-if="!store.isConnected">
      <NCard><p>Please select a simulation from the dropdown in the header.</p></NCard>
    </template>
    
    <template v-else>
      <NSpin :show="loading">
        <!-- Metrics Cards -->
        <NGrid :cols="4" :x-gap="16" :y-gap="16" style="margin-bottom: 16px">
          <NGridItem><NCard>
            <NStatistic label="Total Assets" :value="formatLargeNumber(traderData?.currentMetrics?.totalAssets)" />
          </NCard></NGridItem>
          <NGridItem><NCard>
            <NStatistic label="Total PnL">
              <span :class="(totalPerformanceSummary?.pnl || 0) > 0 ? 'positive' : (totalPerformanceSummary?.pnl || 0) < 0 ? 'negative' : ''">
                {{ totalPerformanceSummary ? ((totalPerformanceSummary.pnl > 0 ? '+' : '') + formatLargeNumber(totalPerformanceSummary.pnl)) : '-' }}
              </span>
            </NStatistic>
          </NCard></NGridItem>
          <NGridItem><NCard>
            <NStatistic label="Total Return">
              <span :class="(totalPerformanceSummary?.returnPct || 0) > 0 ? 'positive' : (totalPerformanceSummary?.returnPct || 0) < 0 ? 'negative' : ''">
                {{ totalPerformanceSummary ? ((totalPerformanceSummary.returnPct > 0 ? '+' : '') + totalPerformanceSummary.returnPct.toFixed(2) + '%') : '-' }}
              </span>
            </NStatistic>
          </NCard></NGridItem>
          <NGridItem><NCard>
            <NStatistic label="Daily PnL"><span :class="dailyPnlClass">{{ dailyPnlText }}</span></NStatistic>
          </NCard></NGridItem>
          <NGridItem><NCard>
            <NStatistic label="Savings" :value="formatLargeNumber(traderData?.currentMetrics?.privateSavings)" />
          </NCard></NGridItem>
          <NGridItem><NCard>
            <NStatistic label="Cash" :value="formatLargeNumber((traderData?.currentMetrics?.cash || 0) + (traderData?.currentMetrics?.reservedCash || 0))" />
          </NCard></NGridItem>
          <NGridItem><NCard>
            <NStatistic label="Stocks" :value="formatLargeNumber(traderData?.currentMetrics?.stockValue)" />
          </NCard></NGridItem>
          <NGridItem><NCard>
            <NStatistic label="Risk Tolerance" :value="traderData?.currentMetrics?.riskTolerance?.toFixed(2) || '-'" />
          </NCard></NGridItem>
          <NGridItem><NCard>
            <NStatistic label="Net Equity" :value="formatLargeNumber(traderData?.currentMetrics?.netEquity)" />
          </NCard></NGridItem>
          <NGridItem><NCard>
            <NStatistic label="Borrowed Debt">
              <span :class="(traderData?.currentMetrics?.borrowedCash || 0) > 0 ? 'negative' : ''">
                {{ formatLargeNumber(traderData?.currentMetrics?.borrowedCash) }}
              </span>
            </NStatistic>
          </NCard></NGridItem>
          <NGridItem><NCard>
            <NStatistic label="Margin Ratio" :value="(traderData?.currentMetrics?.borrowedCash || 0) > 0 && (traderData?.currentMetrics?.marginRatio || 0) > 0 ? ((traderData.currentMetrics.marginRatio * 100).toFixed(1) + '%') : 'No Debt'" />
          </NCard></NGridItem>
          <NGridItem><NCard>
            <NStatistic label="Account Status">
              <span :class="lifecycleSummary?.bankrupted ? 'negative' : 'positive'">
                {{ lifecycleSummary?.bankrupted ? `Bankrupt D${lifecycleSummary.bankruptcyDay}` : (traderData?.isActive ? 'Active' : 'Inactive') }}
              </span>
            </NStatistic>
          </NCard></NGridItem>
        </NGrid>

        <!-- Leverage & Lifecycle Summary Strip -->
        <NCard title="Leverage & Account Lifecycle Summary" style="margin-bottom: 24px">
          <NGrid :cols="5" :x-gap="16" :y-gap="12">
            <NGridItem>
              <NStatistic label="Margin Borrow" :value="lifecycleSummary?.borrowCount || 0">
                <template #suffix>
                  <NText depth="3" style="font-size: 12px; margin-left: 4px;">
                    {{ lifecycleSummary?.firstBorrowDay ? `First D${lifecycleSummary.firstBorrowDay}` : 'None' }}
                  </NText>
                </template>
              </NStatistic>
              <NText depth="3" style="font-size: 12px;">
                Total: {{ formatLargeNumber(lifecycleSummary?.totalBorrowedAmount || 0) }}
              </NText>
            </NGridItem>
            <NGridItem>
              <NStatistic label="Debt Repay" :value="lifecycleSummary?.repayCount || 0">
                <template #suffix>
                  <NText depth="3" style="font-size: 12px; margin-left: 4px;">
                    {{ lifecycleSummary?.firstRepayDay ? `First D${lifecycleSummary.firstRepayDay}` : 'None' }}
                  </NText>
                </template>
              </NStatistic>
              <NText depth="3" style="font-size: 12px;">
                Total: {{ formatLargeNumber(lifecycleSummary?.totalRepaidAmount || 0) }}
              </NText>
            </NGridItem>
            <NGridItem>
              <NStatistic label="Margin Calls" :value="lifecycleSummary?.marginCallCount || 0">
                <template #suffix>
                  <NText depth="3" style="font-size: 12px; margin-left: 4px;">
                    {{ lifecycleSummary?.firstMarginCallDay ? `First D${lifecycleSummary.firstMarginCallDay}` : 'None' }}
                  </NText>
                </template>
              </NStatistic>
            </NGridItem>
            <NGridItem>
              <NStatistic label="Forced Liquidations" :value="lifecycleSummary?.forcedLiquidationCount || 0">
                <template #suffix>
                  <NText depth="3" style="font-size: 12px; margin-left: 4px;">
                    {{ lifecycleSummary?.firstForcedLiquidationDay ? `First D${lifecycleSummary.firstForcedLiquidationDay}` : 'None' }}
                  </NText>
                </template>
              </NStatistic>
            </NGridItem>
            <NGridItem>
              <NStatistic label="Bankruptcy">
                <span :class="lifecycleSummary?.bankrupted ? 'negative' : 'positive'">
                  {{ lifecycleSummary?.bankrupted ? `Day ${lifecycleSummary.bankruptcyDay}` : 'No' }}
                </span>
              </NStatistic>
            </NGridItem>
          </NGrid>
        </NCard>

        <!-- Period Performance Analysis -->
        <NCard title="Period Return & Risk Analysis" style="margin-bottom: 24px">
          <template #header-extra>
            <NSpace align="center" size="small">
              <NText depth="2" style="font-size: 12px;">From Day</NText>
              <NInputNumber
                v-model:value="periodStartDay"
                :min="minHistoryDay"
                :max="periodEndDay"
                size="small"
                style="width: 88px;"
              />
              <NText depth="2" style="font-size: 12px;">To Day</NText>
              <NInputNumber
                v-model:value="periodEndDay"
                :min="periodStartDay"
                :max="maxHistoryDay"
                size="small"
                style="width: 88px;"
              />
              <NTag v-if="periodPerformanceStats" size="small" :bordered="false">
                {{ periodPerformanceStats.dayCount }} Days
              </NTag>
              <NButton size="small" secondary @click="resetTraderPeriod">
                Full Period
              </NButton>
            </NSpace>
          </template>
          <NGrid v-if="periodPerformanceStats" :cols="4" :x-gap="16" :y-gap="16">
            <NGridItem>
              <NStatistic label="Period PnL">
                <span :class="periodPerformanceStats.periodPnl > 0 ? 'positive' : periodPerformanceStats.periodPnl < 0 ? 'negative' : ''">
                  {{ (periodPerformanceStats.periodPnl > 0 ? '+' : '') + formatLargeNumber(periodPerformanceStats.periodPnl) }}
                </span>
              </NStatistic>
            </NGridItem>
            <NGridItem>
              <NStatistic label="Period Return">
                <span :class="periodPerformanceStats.periodReturnPct > 0 ? 'positive' : periodPerformanceStats.periodReturnPct < 0 ? 'negative' : ''">
                  {{ (periodPerformanceStats.periodReturnPct > 0 ? '+' : '') + periodPerformanceStats.periodReturnPct.toFixed(2) + '%' }}
                </span>
              </NStatistic>
            </NGridItem>
            <NGridItem>
              <NStatistic label="Max Drawdown" :value="periodPerformanceStats.maxDrawdownPct.toFixed(2) + '%'" />
            </NGridItem>
            <NGridItem>
              <NStatistic label="Annualized Sharpe" :value="periodPerformanceStats.dailySharpe.toFixed(2)" />
            </NGridItem>
            <NGridItem>
              <NStatistic label="Peak Assets" :value="formatLargeNumber(periodPerformanceStats.highAssets)">
                <template #suffix>
                  <NText depth="3" style="font-size: 12px; margin-left: 4px;">D{{ periodPerformanceStats.highDay }}</NText>
                </template>
              </NStatistic>
            </NGridItem>
            <NGridItem>
              <NStatistic label="Win Days Rate" :value="`${periodPerformanceStats.winRatePct.toFixed(1)}%`">
                <template #suffix>
                  <NText depth="3" style="font-size: 12px; margin-left: 4px;">{{ periodPerformanceStats.winDays }}/{{ periodPerformanceStats.evalDays }}</NText>
                </template>
              </NStatistic>
            </NGridItem>
            <NGridItem>
              <NStatistic label="Period Trades" :value="periodPerformanceStats.totalTrades">
                <template #suffix>
                  <NText depth="3" style="font-size: 12px; margin-left: 4px;">B{{ periodPerformanceStats.buyCount }} · S{{ periodPerformanceStats.sellCount }}</NText>
                </template>
              </NStatistic>
            </NGridItem>
            <NGridItem>
              <NStatistic label="Traded Turnover" :value="formatLargeNumber(periodPerformanceStats.turnover)" />
            </NGridItem>
          </NGrid>
        </NCard>
        
        <NTabs type="card">
          <!-- Portfolio Tab -->
          <NTabPane name="portfolio" tab="Portfolio">
            <NGrid :cols="2" :x-gap="16" :y-gap="16">
              <NGridItem>
                <NCard title="Asset Composition History" style="margin-bottom: 16px">
                  <template #header-extra>
                    <NSpace align="center" size="small">
                      <span style="font-size: 12px; opacity: 0.75;">Show Events</span>
                      <NSwitch v-model:value="showEvents" size="small" />
                    </NSpace>
                  </template>
                  <VChart :option="assetOption" style="height: 300px" autoresize />
                </NCard>
                <NCard title="Cumulative Return" style="margin-bottom: 16px">
                  <VChart :option="cumulativeReturnOption" style="height: 220px" autoresize />
                </NCard>
                <NCard title="Leverage Debt & Margin Ratio" style="margin-bottom: 16px">
                  <VChart :option="leverageOption" style="height: 240px" autoresize />
                </NCard>
                <NCard title="Risk Tolerance">
                  <VChart :option="riskOption" style="height: 200px" autoresize />
                </NCard>
              </NGridItem>
              <NGridItem>
                <NCard title="Current Holdings">
                  <NDataTable :columns="holdingsColumns" :data="traderData?.holdings || []"
                    :bordered="false" size="small" :max-height="540" />
                </NCard>
              </NGridItem>
            </NGrid>
          </NTabPane>
          
          <!-- Leverage & Lifecycle Events Tab -->
          <NTabPane name="events" :tab="`Leverage & Lifecycle Events · ${agentEvents.length}`">
            <NCard title="Borrow, Repay, Margin Call, Forced Liquidation & Bankruptcy Log">
              <template #header-extra>
                <NSpace size="small">
                  <NButton
                    v-for="opt in eventTypeOptions"
                    :key="opt.value"
                    size="small"
                    :type="selectedEventTypeFilter === opt.value ? 'primary' : 'default'"
                    :secondary="selectedEventTypeFilter !== opt.value"
                    @click="selectedEventTypeFilter = opt.value"
                  >
                    {{ opt.label }}
                  </NButton>
                </NSpace>
              </template>
              <NDataTable
                v-if="filteredAgentEvents.length > 0"
                :columns="agentEventColumns"
                :data="filteredAgentEvents"
                :bordered="false"
                size="small"
                :max-height="500"
                :pagination="{ pageSize: 20 }"
              />
              <NEmpty
                v-else
                description="No leverage or lifecycle events recorded for this trader."
              />
            </NCard>
          </NTabPane>

          <!-- Trade Details Tab -->
          <NTabPane name="trades" tab="Trade Records">
            <NAlert type="info" title="Trade Influence" style="margin-bottom: 12px">
              Click the View icon on any trade to see which agents influenced this trading decision.
            </NAlert>
            <NCard title="Trade Records">
              <NDataTable :columns="tradeColumns" :data="trades"
                :bordered="false" size="small" :max-height="500"
                :pagination="{ pageSize: 20 }" />
            </NCard>
          </NTabPane>
        </NTabs>
      </NSpin>
    </template>
    
    <!-- Social Influence Modal -->
    <NModal v-model:show="showInfluenceModal" preset="card" 
      :title="`Social Influence — Stock ${selectedTrade?.stockId} · Day ${selectedTrade?.day}`"
      style="width: 900px; max-width: 95vw;">
      <template v-if="selectedInfluenceData.length > 0">
        <NGrid :cols="2" :x-gap="16">
          <NGridItem>
            <NCard title="Influence Network" size="small">
              <VChart :option="socialGraphOption" style="height: 400px" autoresize />
            </NCard>
          </NGridItem>
          <NGridItem>
            <NCard title="Influencing Agents & Factors" size="small">
              <NScrollbar style="max-height: 380px">
                <NDataTable
                  :columns="[
                    { title: 'Influencing Agent', key: 'neighborId', width: 140,
                      render: (row: any) => h('span', { style: 'font-weight: 600;' }, `Agent ${row.neighborId}`) },
                    { title: 'Similarity', key: 'similarity', width: 85,
                      render: (row: any) => (row.similarity || 0).toFixed(3) },
                    { title: 'Weight', key: 'weight', width: 85,
                      render: (row: any) => ((row.weight || 0) * 100).toFixed(1) + '%' },
                    { title: 'Belief', key: 'belief', width: 85,
                      render: (row: any) => (row.belief || 0).toFixed(2) },
                    { title: 'Action', key: 'action', width: 80,
                      render: (row: any) => h(NButton, {
                        size: 'tiny', type: 'primary', secondary: true,
                        onClick: () => navigateToTrader(row.neighborId)
                      }, { default: () => 'Inspect' })
                    }
                  ]"
                  :data="selectedInfluenceData" :bordered="false" size="small" />
              </NScrollbar>
            </NCard>
          </NGridItem>
        </NGrid>
      </template>
      <template v-else>
        <NEmpty description="No influence data available for this trade." />
      </template>
    </NModal>
  </div>
</template>

<style scoped>
.positive { color: #4CAF50; }
.negative { color: #F44336; }
</style>
