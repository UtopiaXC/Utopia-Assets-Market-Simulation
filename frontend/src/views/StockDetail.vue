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
  NTabs,
  NTabPane,
  NBreadcrumb,
  NBreadcrumbItem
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
import { stockApi } from '@/services/api'
import { useCancellableFetch } from '@/composables/useCancellableFetch'
import { formatAxisNumber } from '@/utils/format'
import { buildSingleSimEventMarkLine } from '@/utils/eventMarkers'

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

const route = useRoute()
const router = useRouter()
const store = useSimulationStore()

const stockId = computed(() => route.params.stockId as string)

// Data
const { loading, data: stockData, fetch: fetchStock } = useCancellableFetch<any>()
const showEvents = ref(true)

const stockCurrentChange = computed(() => {
  const hist = stockData.value?.history || []
  const idx = hist.findIndex((d: any) => Number(d.day) === Number(store.currentDay))
  if (idx < 0) return null
  const row = hist[idx]
  const prevClose = idx > 0 ? Number(hist[idx - 1].close) : Number(row.open)
  const change = Number(row.close) - prevClose
  const pct = prevClose > 0 ? (change / prevClose) * 100 : 0
  return { change, pct }
})

// K-line chart option
const klineOption = computed(() => {
  if (!stockData.value?.history) return {}
  
  const data = stockData.value.history
  const days = data.map((d: any) => d.day)
  const ohlc = data.map((d: any) => [d.open, d.close, d.low, d.high])
  const markLine = showEvents.value ? buildSingleSimEventMarkLine(store.executedEvents, days, true) : undefined
  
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
          `Volume: ${formatLargeNumber(Number(row.volume || 0))}`,
          `Turnover Rate: ${(Number(row.turnoverRate || 0) * 100).toFixed(2)}%`
        ].join('<br/>')
      }
    },
    grid: { left: '12px', right: '16px', top: '12%', bottom: '15%', containLabel: true },
    xAxis: { type: 'category', data: days },
    yAxis: { 
      scale: true, 
      splitLine: { lineStyle: { color: '#333' } },
      axisLabel: { formatter: (v: any) => formatAxisNumber(v), color: '#888' }
    },
    dataZoom: [
      { type: 'inside', start: 0, end: 100 },
      { type: 'slider', bottom: 0 }
    ],
    series: [{
      type: 'candlestick',
      data: ohlc,
      itemStyle: {
        color: '#26a69a',
        color0: '#ef5350',
        borderColor: '#26a69a',
        borderColor0: '#ef5350'
      },
      markLine
    }]
  }
})

// Valuation chart (PE/PB)
const valuationOption = computed(() => {
  if (!stockData.value?.history) return {}
  
  const data = stockData.value.history
  const days = data.map((d: any) => d.day)
  const markLine = showEvents.value ? buildSingleSimEventMarkLine(store.executedEvents, days, true) : undefined
  return {
    backgroundColor: 'transparent',
    tooltip: { trigger: 'axis' },
    legend: { data: ['PE TTM', 'PB Ratio'], textStyle: { color: '#888' } },
    grid: { left: '12px', right: '16px', top: '18%', bottom: '10%', containLabel: true },
    xAxis: { type: 'category', data: days },
    yAxis: [
      { 
        type: 'value', 
        name: 'PE', 
        splitLine: { lineStyle: { color: '#333' } },
        axisLabel: { formatter: (v: any) => formatAxisNumber(v), color: '#888' }
      },
      { 
        type: 'value', 
        name: 'PB', 
        position: 'right',
        axisLabel: { formatter: (v: any) => formatAxisNumber(v), color: '#888' }
      }
    ],
    series: [
      {
        name: 'PE TTM',
        type: 'line',
        data: data.map((d: any) => d.peTtm),
        itemStyle: { color: '#ffa726' },
        markLine
      },
      {
        name: 'PB Ratio',
        type: 'line',
        yAxisIndex: 1,
        data: data.map((d: any) => d.pbRatio),
        itemStyle: { color: '#66bb6a' },
        lineStyle: { type: 'dashed' }
      }
    ]
  }
})

// Liquidity chart (Volume/Turnover)
const liquidityOption = computed(() => {
  if (!stockData.value?.history) return {}
  
  const data = stockData.value.history
  const days = data.map((d: any) => d.day)
  const markLine = showEvents.value ? buildSingleSimEventMarkLine(store.executedEvents, days, true) : undefined
  return {
    backgroundColor: 'transparent',
    tooltip: { trigger: 'axis' },
    legend: { data: ['Volume', 'Turnover Rate'], textStyle: { color: '#888' } },
    grid: { left: '12px', right: '16px', top: '18%', bottom: '10%', containLabel: true },
    xAxis: { type: 'category', data: days },
    yAxis: [
      { 
        type: 'value', 
        name: 'Volume', 
        splitLine: { lineStyle: { color: '#333' } },
        axisLabel: { formatter: (v: any) => formatAxisNumber(v), color: '#888' }
      },
      { 
        type: 'value', 
        name: 'Rate', 
        position: 'right',
        axisLabel: { formatter: (v: any) => (Number(v) * 100).toFixed(0) + '%', color: '#888' }
      }
    ],
    series: [
      {
        name: 'Volume',
        type: 'bar',
        data: data.map((d: any) => d.volume),
        itemStyle: { color: 'rgba(100, 149, 237, 0.5)' },
        markLine
      },
      {
        name: 'Turnover Rate',
        type: 'line',
        yAxisIndex: 1,
        data: data.map((d: any) => d.turnoverRate),
        itemStyle: { color: '#ef5350' }
      }
    ]
  }
})

// Market cap chart
const mcapOption = computed(() => {
  if (!stockData.value?.history) return {}
  
  const data = stockData.value.history
  const days = data.map((d: any) => d.day)
  const markLine = showEvents.value ? buildSingleSimEventMarkLine(store.executedEvents, days, true) : undefined
  return {
    backgroundColor: 'transparent',
    tooltip: { trigger: 'axis' },
    grid: { left: '12px', right: '16px', top: '12%', bottom: '10%', containLabel: true },
    xAxis: { type: 'category', data: days },
    yAxis: { 
      type: 'value', 
      splitLine: { lineStyle: { color: '#333' } },
      axisLabel: { formatter: (v: any) => formatAxisNumber(v), color: '#888' }
    },
    series: [{
      type: 'line',
      data: data.map((d: any) => d.totalMarketCap),
      areaStyle: { color: 'rgba(100, 149, 237, 0.3)' },
      itemStyle: { color: '#6495ed' },
      markLine
    }]
  }
})

// Shareholders table columns
const shareholderColumns = [
  { title: 'Trader ID', key: 'traderId', width: 100 },
  { title: 'Type', key: 'traderType', width: 120 },
  { 
    title: 'Shares', 
    key: 'quantity', 
    width: 120,
    render: (row: any) => formatNumber(row.quantity)
  },
  { 
    title: 'Value', 
    key: 'value', 
    width: 120,
    render: (row: any) => formatLargeNumber(row.value)
  },
  {
    title: 'Action',
    key: 'action',
    width: 80,
    render: (row: any) => {
      return h(NButton, {
        size: 'small',
        quaternary: true,
        onClick: () => router.push({ name: 'traderDetail', params: { traderId: row.traderId } })
      }, { default: () => 'View' })
    }
  }
]

function formatNumber(n: number): string {
  return n?.toLocaleString() || '-'
}

function formatLargeNumber(n: number): string {
  if (n === null || n === undefined) return '-'
  if (Math.abs(n) > 1e12) return (n / 1e12).toFixed(2) + ' T'
  if (Math.abs(n) > 1e9) return (n / 1e9).toFixed(2) + ' B'
  if (Math.abs(n) > 1e6) return (n / 1e6).toFixed(2) + ' M'
  if (Math.abs(n) > 1e3) return (n / 1e3).toFixed(2) + ' K'
  return n.toFixed(2)
}

async function fetchData() {
  if (!store.currentSimulation || !stockId.value) return
  await fetchStock((signal) => stockApi.getDetail(store.currentSimulation!, stockId.value, store.currentDay, signal))
}

// Watch for changes
watch(() => [store.currentSimulation, store.currentDay, stockId.value], () => {
  if (store.currentSimulation && stockId.value) {
    fetchData()
  }
}, { immediate: true })

onMounted(() => {
  if (store.currentSimulation && stockId.value) {
    fetchData()
  }
})
</script>

<template>
  <div>
    <!-- Breadcrumb -->
    <NBreadcrumb style="margin-bottom: 16px">
      <NBreadcrumbItem @click="router.push({ name: 'stocks' })">Stocks</NBreadcrumbItem>
      <NBreadcrumbItem>{{ stockId }}</NBreadcrumbItem>
    </NBreadcrumb>
    
    <h1 style="margin-bottom: 24px">Stock Analysis: {{ stockId }}</h1>

    <template v-if="!store.isConnected">
      <NCard>
        <p>Please select a simulation from the dropdown in the header.</p>
      </NCard>
    </template>
    
    <template v-else>
      <NSpin :show="loading">
        <!-- Metrics Cards -->
        <NGrid :cols="6" :x-gap="16" :y-gap="16" style="margin-bottom: 24px">
          <NGridItem>
            <NCard>
              <NStatistic 
                label="Price" 
                :value="stockData?.currentMetrics?.close?.toFixed(2) || '-'"
              >
                <template #suffix v-if="stockCurrentChange">
                  <span
                    :style="{
                      fontSize: '13px',
                      marginLeft: '6px',
                      color: stockCurrentChange.change >= 0 ? '#26a69a' : '#ef5350'
                    }"
                  >
                    {{ stockCurrentChange.change > 0 ? '+' : '' }}{{ stockCurrentChange.pct.toFixed(2) }}%
                  </span>
                </template>
              </NStatistic>
            </NCard>
          </NGridItem>
          <NGridItem>
            <NCard>
              <NStatistic 
                label="PE TTM" 
                :value="stockData?.currentMetrics?.peTtm?.toFixed(2) || '-'"
              />
            </NCard>
          </NGridItem>
          <NGridItem>
            <NCard>
              <NStatistic 
                label="PB Ratio" 
                :value="stockData?.currentMetrics?.pbRatio?.toFixed(2) || '-'"
              />
            </NCard>
          </NGridItem>
          <NGridItem>
            <NCard>
              <NStatistic 
                label="Market Cap" 
                :value="formatLargeNumber(stockData?.currentMetrics?.totalMarketCap)"
              />
            </NCard>
          </NGridItem>
          <NGridItem>
            <NCard>
              <NStatistic 
                label="Volume" 
                :value="formatLargeNumber(stockData?.currentMetrics?.volume)"
              />
            </NCard>
          </NGridItem>
          <NGridItem>
            <NCard>
              <NStatistic 
                label="Turnover Rate" 
                :value="((stockData?.currentMetrics?.turnoverRate || 0) * 100).toFixed(2) + '%'"
              />
            </NCard>
          </NGridItem>
        </NGrid>
        
        <!-- K-line Chart -->
        <NCard title="Price Chart" style="margin-bottom: 24px">
          <template #header-extra>
            <NSpace align="center" size="small">
              <span style="font-size: 12px; opacity: 0.75;">Show Events</span>
              <NSwitch v-model:value="showEvents" size="small" />
            </NSpace>
          </template>
          <VChart :option="klineOption" style="height: 350px" autoresize />
        </NCard>
        
        <!-- Indicator Tabs -->
        <NCard style="margin-bottom: 24px">
          <NTabs type="line">
            <NTabPane name="valuation" tab="Valuation">
              <VChart :option="valuationOption" style="height: 250px" autoresize />
            </NTabPane>
            <NTabPane name="liquidity" tab="Liquidity">
              <VChart :option="liquidityOption" style="height: 250px" autoresize />
            </NTabPane>
            <NTabPane name="mcap" tab="Market Cap">
              <VChart :option="mcapOption" style="height: 250px" autoresize />
            </NTabPane>
          </NTabs>
        </NCard>
        
        <!-- Shareholders -->
        <NCard title="Top Shareholders">
          <NDataTable
            :columns="shareholderColumns"
            :data="stockData?.shareholders || []"
            :bordered="false"
            size="small"
            :max-height="300"
          />
        </NCard>
      </NSpin>
    </template>
  </div>
</template>
