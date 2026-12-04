<script setup lang="ts">
import { ref, watch, onMounted, computed, h } from 'vue'
import { useRouter } from 'vue-router'
import { 
  NCard, 
  NGrid, 
  NGridItem, 
  NDataTable, 
  NStatistic,
  NSpin,
  NSpace,
  NButton,
  NSwitch,
  NInputNumber,
  NTag,
  NText
} from 'naive-ui'
import VChart from 'vue-echarts'
import { use } from 'echarts/core'
import { CanvasRenderer } from 'echarts/renderers'
import { CandlestickChart, LineChart, BarChart } from 'echarts/charts'
import { 
  GridComponent, 
  TooltipComponent, 
  LegendComponent,
  DataZoomComponent,
  MarkLineComponent
} from 'echarts/components'
import { useSimulationStore } from '@/stores/simulation'
import { marketApi } from '@/services/api'
import { useCancellableFetch } from '@/composables/useCancellableFetch'
import { formatAxisNumber } from '@/utils/format'
import { buildSingleSimEventMarkLine } from '@/utils/eventMarkers'
import SimulationMetaPanel from '@/components/SimulationMetaPanel.vue'

// Register ECharts components
use([
  CanvasRenderer, 
  CandlestickChart, 
  LineChart, 
  BarChart,
  GridComponent, 
  TooltipComponent, 
  LegendComponent,
  DataZoomComponent,
  MarkLineComponent
])

const router = useRouter()
const store = useSimulationStore()

// Data
const { loading, data: marketData, fetch: fetchMarket } = useCancellableFetch<any>()
const showEvents = ref(true)
const periodStartDay = ref(1)
const periodEndDay = ref(1)

const maxMarketDay = computed(() => {
  const kline = marketData.value?.klineData || []
  return kline.length > 0 ? Number(kline[kline.length - 1].day || kline.length) : 1
})

watch(() => marketData.value?.klineData, (kline) => {
  if (Array.isArray(kline) && kline.length > 0) {
    const firstDay = Number(kline[0].day || 1)
    const lastDay = Number(kline[kline.length - 1].day || kline.length)
    if (periodEndDay.value <= 1 || periodEndDay.value > lastDay || periodStartDay.value > periodEndDay.value) {
      periodStartDay.value = firstDay
      periodEndDay.value = lastDay
    }
  }
})

watch(() => store.currentSimulation, () => {
  periodStartDay.value = 1
  periodEndDay.value = 1
})

function resetMarketPeriod() {
  const kline = marketData.value?.klineData || []
  if (kline.length > 0) {
    periodStartDay.value = Number(kline[0].day || 1)
    periodEndDay.value = Number(kline[kline.length - 1].day || kline.length)
  }
}

const currentDayChange = computed(() => {
  const kline = marketData.value?.klineData || []
  const idx = kline.findIndex((d: any) => Number(d.day) === Number(store.currentDay))
  if (idx < 0) return null
  const row = kline[idx]
  const prevClose = idx > 0 ? Number(kline[idx - 1].close) : Number(row.open)
  const change = Number(row.close) - prevClose
  const pct = prevClose > 0 ? (change / prevClose) * 100 : 0
  return { change, pct }
})

const marketPeriodStats = computed(() => {
  const kline = marketData.value?.klineData || []
  if (kline.length === 0) return null
  const sDay = Math.min(periodStartDay.value, periodEndDay.value)
  const eDay = Math.max(periodStartDay.value, periodEndDay.value)
  const slice = kline.filter((d: any) => Number(d.day) >= sDay && Number(d.day) <= eDay)
  if (slice.length === 0) return null

  const firstIdx = kline.findIndex((d: any) => Number(d.day) === Number(slice[0].day))
  const basePrice = firstIdx > 0 ? Number(kline[firstIdx - 1].close) : Number(slice[0].open)
  const endClose = Number(slice[slice.length - 1].close)
  const periodChange = endClose - basePrice
  const periodReturnPct = basePrice > 0 ? (periodChange / basePrice) * 100 : 0

  let high = -Infinity
  let highDay = slice[0].day
  let low = Infinity
  let lowDay = slice[0].day
  let totalVolume = 0
  let totalTurnover = 0
  let turnoverRateSum = 0
  let runningPeak = basePrice
  let maxDrawdownPct = 0

  for (const d of slice) {
    const hVal = Number(d.high ?? d.close ?? 0)
    const lVal = Number(d.low ?? d.close ?? 0)
    const cVal = Number(d.close ?? 0)
    if (hVal > high) { high = hVal; highDay = d.day }
    if (lVal < low) { low = lVal; lowDay = d.day }
    totalVolume += Number(d.volume || 0)
    totalTurnover += Number(d.turnover || 0)
    turnoverRateSum += Number(d.turnoverRate || 0)
    if (cVal > runningPeak) runningPeak = cVal
    if (runningPeak > 0) {
      const dd = ((runningPeak - cVal) / runningPeak) * 100
      if (dd > maxDrawdownPct) maxDrawdownPct = dd
    }
  }

  const amplitudePct = basePrice > 0 ? ((high - low) / basePrice) * 100 : 0
  const avgTurnoverRatePct = (turnoverRateSum / slice.length) * 100

  return {
    dayCount: slice.length,
    basePrice,
    endClose,
    periodChange,
    periodReturnPct,
    high,
    highDay,
    low,
    lowDay,
    amplitudePct,
    maxDrawdownPct,
    totalVolume,
    totalTurnover,
    avgTurnoverRatePct
  }
})

// K-line chart option
const klineOption = computed(() => {
  if (!marketData.value?.klineData) return {}
  
  const data = marketData.value.klineData
  const days = data.map((d: any) => d.day)
  const ohlc = data.map((d: any) => [d.open, d.close, d.low, d.high])
  const volumes = data.map((d: any) => d.volume)
  const topMarkLine = showEvents.value
    ? buildSingleSimEventMarkLine(store.executedEvents, days, true)
    : undefined
  const bottomMarkLine = showEvents.value
    ? buildSingleSimEventMarkLine(store.executedEvents, days, false)
    : undefined
  
  return {
    backgroundColor: 'transparent',
    tooltip: {
      trigger: 'axis',
      axisPointer: { type: 'cross' },
      formatter: (params: any) => {
        if (!Array.isArray(params) || params.length === 0) return ''
        const idx = params[0].dataIndex
        const row = data[idx]
        if (!row) return ''
        const prevClose = idx > 0 ? Number(data[idx - 1].close) : Number(row.open)
        const change = Number(row.close) - prevClose
        const changePct = prevClose > 0 ? (change / prevClose) * 100 : 0
        const sign = change > 0 ? '+' : ''
        const color = change > 0 ? '#26a69a' : (change < 0 ? '#ef5350' : '#ccc')
        return [
          `<strong>Day ${row.day}</strong>`,
          `Open: ${Number(row.open).toFixed(2)}`,
          `Close: ${Number(row.close).toFixed(2)}`,
          `High: ${Number(row.high).toFixed(2)}`,
          `Low: ${Number(row.low).toFixed(2)}`,
          `Change: <span style="color:${color};font-weight:600">${sign}${change.toFixed(2)}</span>`,
          `Change %: <span style="color:${color};font-weight:600">${sign}${changePct.toFixed(2)}%</span>`,
          `Volume: ${formatLargeNumber(Number(row.volume || 0))}`
        ].join('<br/>')
      }
    },
    legend: {
      data: ['Market Index', 'Volume'],
      textStyle: { color: '#888' }
    },
    grid: [
      { left: '12px', right: '16px', top: '12%', height: '53%', containLabel: true },
      { left: '12px', right: '16px', top: '72%', height: '18%', containLabel: true }
    ],
    xAxis: [
      { type: 'category', data: days, boundaryGap: true, gridIndex: 0 },
      { type: 'category', data: days, boundaryGap: true, gridIndex: 1 }
    ],
    yAxis: [
      { scale: true, gridIndex: 0, splitLine: { lineStyle: { color: '#333' } }, axisLabel: { formatter: (v: any) => formatAxisNumber(v), color: '#888' } },
      { scale: true, gridIndex: 1, splitLine: { lineStyle: { color: '#333' } }, axisLabel: { formatter: (v: any) => formatAxisNumber(v), color: '#888' } }
    ],
    dataZoom: [
      { type: 'inside', xAxisIndex: [0, 1], start: 0, end: 100 },
      { type: 'slider', xAxisIndex: [0, 1], bottom: 0 }
    ],
    series: [
      {
        name: 'Market Index',
        type: 'candlestick',
        data: ohlc,
        itemStyle: {
          color: '#26a69a',
          color0: '#ef5350',
          borderColor: '#26a69a',
          borderColor0: '#ef5350'
        },
        markLine: topMarkLine
      },
      {
        name: 'Volume',
        type: 'bar',
        xAxisIndex: 1,
        yAxisIndex: 1,
        data: volumes,
        itemStyle: { color: 'rgba(100, 149, 237, 0.5)' },
        markLine: bottomMarkLine
      }
    ]
  }
})

// Top stocks table columns
const topStocksColumns = [
  { title: 'Rank', key: 'rank', width: 60 },
  { title: 'Stock ID', key: 'stockId', width: 100 },
  { title: 'Sector', key: 'sector', width: 100 },
  { 
    title: 'Close', 
    key: 'close', 
    width: 100,
    render: (row: any) => row.close?.toFixed(2)
  },
  { 
    title: 'Turnover', 
    key: 'turnover', 
    width: 120,
    render: (row: any) => formatLargeNumber(row.turnover)
  },
  { 
    title: 'Volume', 
    key: 'volume', 
    width: 120,
    render: (row: any) => formatLargeNumber(row.volume)
  },
  { 
    title: 'Turnover Rate', 
    key: 'turnoverRate', 
    width: 120,
    render: (row: any) => (row.turnoverRate * 100).toFixed(2) + '%'
  },
  {
    title: 'Action',
    key: 'action',
    width: 80,
    render: (row: any) => {
      return h(NButton, {
        size: 'small',
        type: 'primary',
        quaternary: true,
        onClick: () => router.push({ name: 'stockDetail', params: { stockId: row.stockId } })
      }, { default: () => 'View' })
    }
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

async function fetchData() {
  if (!store.currentSimulation) return
  await fetchMarket((signal) => marketApi.getOverview(store.currentSimulation!, store.currentDay, signal))
}

// Watch for changes
watch(() => [store.currentSimulation, store.currentDay], () => {
  if (store.currentSimulation) {
    fetchData()
  }
}, { immediate: true })

onMounted(() => {
  if (store.currentSimulation) {
    fetchData()
  }
})
</script>

<template>
  <div>
    <h1 style="margin-bottom: 24px">Market Overview</h1>
    
    <template v-if="!store.isConnected">
      <NCard>
        <p>Please select a simulation from the dropdown in the header to view market data.</p>
      </NCard>
    </template>
    
    <template v-else>
      <NSpin :show="loading">
        <!-- Day Stats Cards -->
        <NGrid :cols="5" :x-gap="16" :y-gap="16" style="margin-bottom: 24px">
          <NGridItem>
            <NCard>
              <NStatistic 
                label="Close" 
                :value="marketData?.dayDetail?.close?.toFixed(2) || '-'"
              >
                <template #suffix v-if="currentDayChange">
                  <span
                    :style="{
                      fontSize: '13px',
                      marginLeft: '6px',
                      color: currentDayChange.change >= 0 ? '#26a69a' : '#ef5350'
                    }"
                  >
                    {{ currentDayChange.change > 0 ? '+' : '' }}{{ currentDayChange.pct.toFixed(2) }}%
                  </span>
                </template>
              </NStatistic>
            </NCard>
          </NGridItem>
          <NGridItem>
            <NCard>
              <NStatistic 
                label="Volume" 
                :value="formatLargeNumber(marketData?.dayDetail?.volume)"
              />
            </NCard>
          </NGridItem>
          <NGridItem>
            <NCard>
              <NStatistic 
                label="Turnover" 
                :value="formatLargeNumber(marketData?.dayDetail?.turnover)"
              />
            </NCard>
          </NGridItem>
          <NGridItem>
            <NCard>
              <NStatistic 
                label="Turnover Rate" 
                :value="((marketData?.dayDetail?.turnoverRate || 0) * 100).toFixed(2) + '%'"
              />
            </NCard>
          </NGridItem>
          <NGridItem>
            <NCard>
              <NStatistic 
                label="Social Wealth Pool" 
                :value="formatLargeNumber(marketData?.dayDetail?.socialWealthPool)"
              />
            </NCard>
          </NGridItem>
        </NGrid>
        
        <!-- Saved Run Metadata, Configuration & Events -->
        <SimulationMetaPanel
          :meta="store.simulationMeta"
          :config="store.simulationConfig"
          :events="store.simulationEvents"
        />

        <!-- K-line Chart -->
        <NCard title="Market Index Trend" style="margin-bottom: 24px">
          <template #header-extra>
            <NSpace align="center" size="small">
              <span style="font-size: 12px; opacity: 0.75;">Show Events</span>
              <NSwitch v-model:value="showEvents" size="small" />
            </NSpace>
          </template>
          <VChart 
            :option="klineOption" 
            style="height: 450px" 
            autoresize
          />
        </NCard>

        <!-- Period Analytics Card -->
        <NCard title="Period Market Statistics" style="margin-bottom: 24px">
          <template #header-extra>
            <NSpace align="center" size="small">
              <NText depth="2" style="font-size: 12px;">From Day</NText>
              <NInputNumber
                v-model:value="periodStartDay"
                :min="1"
                :max="periodEndDay"
                size="small"
                style="width: 90px;"
              />
              <NText depth="2" style="font-size: 12px;">To Day</NText>
              <NInputNumber
                v-model:value="periodEndDay"
                :min="periodStartDay"
                :max="maxMarketDay"
                size="small"
                style="width: 90px;"
              />
              <NTag v-if="marketPeriodStats" size="small" :bordered="false">
                {{ marketPeriodStats.dayCount }} Days
              </NTag>
              <NButton size="small" secondary @click="resetMarketPeriod">
                All Days
              </NButton>
            </NSpace>
          </template>
          <NGrid v-if="marketPeriodStats" :cols="4" :x-gap="16" :y-gap="16">
            <NGridItem>
              <NStatistic label="Period Change">
                <span :style="{ color: marketPeriodStats.periodChange >= 0 ? '#26a69a' : '#ef5350' }">
                  {{ marketPeriodStats.periodChange > 0 ? '+' : '' }}{{ marketPeriodStats.periodChange.toFixed(2) }}
                </span>
              </NStatistic>
            </NGridItem>
            <NGridItem>
              <NStatistic label="Period Return">
                <span :style="{ color: marketPeriodStats.periodReturnPct >= 0 ? '#26a69a' : '#ef5350' }">
                  {{ marketPeriodStats.periodReturnPct > 0 ? '+' : '' }}{{ marketPeriodStats.periodReturnPct.toFixed(2) }}%
                </span>
              </NStatistic>
            </NGridItem>
            <NGridItem>
              <NStatistic label="Period High" :value="marketPeriodStats.high.toFixed(2)">
                <template #suffix>
                  <NText depth="3" style="font-size: 12px; margin-left: 4px;">D{{ marketPeriodStats.highDay }}</NText>
                </template>
              </NStatistic>
            </NGridItem>
            <NGridItem>
              <NStatistic label="Period Low" :value="marketPeriodStats.low.toFixed(2)">
                <template #suffix>
                  <NText depth="3" style="font-size: 12px; margin-left: 4px;">D{{ marketPeriodStats.lowDay }}</NText>
                </template>
              </NStatistic>
            </NGridItem>
            <NGridItem>
              <NStatistic label="Period Amplitude" :value="marketPeriodStats.amplitudePct.toFixed(2) + '%'" />
            </NGridItem>
            <NGridItem>
              <NStatistic label="Max Drawdown" :value="marketPeriodStats.maxDrawdownPct.toFixed(2) + '%'" />
            </NGridItem>
            <NGridItem>
              <NStatistic label="Period Volume" :value="formatLargeNumber(marketPeriodStats.totalVolume)" />
            </NGridItem>
            <NGridItem>
              <NStatistic label="Avg Turnover Rate" :value="marketPeriodStats.avgTurnoverRatePct.toFixed(2) + '%'" />
            </NGridItem>
          </NGrid>
        </NCard>
        
        <!-- Top Active Stocks -->
        <NCard title="Top 10 Active Stocks">
          <NDataTable
            :columns="topStocksColumns"
            :data="marketData?.topActiveStocks || []"
            :bordered="false"
            size="small"
          />
        </NCard>
      </NSpin>
    </template>
  </div>
</template>
