<script setup lang="ts">
import { ref, watch, onMounted, computed } from 'vue'
import { 
  NCard, 
  NGrid, 
  NGridItem, 
  NSpin,
  NSpace,
  NSwitch
} from 'naive-ui'
import VChart from 'vue-echarts'
import { use } from 'echarts/core'
import { CanvasRenderer } from 'echarts/renderers'
import { LineChart } from 'echarts/charts'
import { 
  GridComponent, 
  TooltipComponent, 
  LegendComponent,
  MarkLineComponent
} from 'echarts/components'
import { useSimulationStore } from '@/stores/simulation'
import { sectorApi } from '@/services/api'
import { useCancellableFetch } from '@/composables/useCancellableFetch'
import { formatAxisNumber } from '@/utils/format'
import { buildSingleSimEventMarkLine } from '@/utils/eventMarkers'

// Register ECharts components
use([
  CanvasRenderer, 
  LineChart,
  GridComponent, 
  TooltipComponent, 
  LegendComponent,
  MarkLineComponent
])

const store = useSimulationStore()

// Data
const { loading, data: sectorData, fetch: fetchSectors } = useCancellableFetch<any>()
const showEvents = ref(true)

// Sector colors
const sectorColors = [
  '#2196F3', '#4CAF50', '#FF9800', '#E91E63', '#9C27B0',
  '#00BCD4', '#FFEB3B', '#795548', '#607D8B', '#3F51B5'
]

// Market cap chart
const marketCapOption = computed(() => {
  if (!sectorData.value?.marketCapHistory) return {}
  
  const data = sectorData.value.marketCapHistory
  const sectors = [...new Set(data.map((d: any) => d.sector))]
  const days = [...new Set(data.map((d: any) => d.day))].sort((a: any, b: any) => a - b) as number[]
  const markLine = showEvents.value ? buildSingleSimEventMarkLine(store.executedEvents, days, true) : undefined
  
  return {
    backgroundColor: 'transparent',
    title: { text: 'Sector Market Cap', textStyle: { color: '#888' } },
    tooltip: { trigger: 'axis' },
    legend: { 
      data: sectors, 
      textStyle: { color: '#888' },
      type: 'scroll',
      bottom: 0
    },
    grid: { left: '12px', right: '16px', top: '12%', bottom: '15%', containLabel: true },
    xAxis: { type: 'category', data: days },
    yAxis: { 
      type: 'value', 
      splitLine: { lineStyle: { color: '#333' } },
      axisLabel: { formatter: (v: any) => formatAxisNumber(v), color: '#888' }
    },
    series: sectors.map((sector, idx) => ({
      name: sector,
      type: 'line',
      data: days.map(day => {
        const point = data.find((d: any) => d.day === day && d.sector === sector)
        return point?.value || 0
      }),
      itemStyle: { color: sectorColors[idx % sectorColors.length] },
      markLine: idx === 0 ? markLine : undefined
    }))
  }
})

// PE ratio chart
const peOption = computed(() => {
  if (!sectorData.value?.peHistory) return {}
  
  const data = sectorData.value.peHistory
  const sectors = [...new Set(data.map((d: any) => d.sector))]
  const days = [...new Set(data.map((d: any) => d.day))].sort((a: any, b: any) => a - b) as number[]
  const markLine = showEvents.value ? buildSingleSimEventMarkLine(store.executedEvents, days, true) : undefined
  
  return {
    backgroundColor: 'transparent',
    title: { text: 'Sector Avg PE', textStyle: { color: '#888' } },
    tooltip: { trigger: 'axis' },
    legend: { 
      data: sectors, 
      textStyle: { color: '#888' },
      type: 'scroll',
      bottom: 0
    },
    grid: { left: '12px', right: '16px', top: '12%', bottom: '15%', containLabel: true },
    xAxis: { type: 'category', data: days },
    yAxis: { 
      type: 'value', 
      splitLine: { lineStyle: { color: '#333' } },
      axisLabel: { formatter: (v: any) => formatAxisNumber(v), color: '#888' }
    },
    series: sectors.map((sector, idx) => ({
      name: sector,
      type: 'line',
      data: days.map(day => {
        const point = data.find((d: any) => d.day === day && d.sector === sector)
        return point?.value || 0
      }),
      itemStyle: { color: sectorColors[idx % sectorColors.length] },
      markLine: idx === 0 ? markLine : undefined
    }))
  }
})

async function fetchData() {
  if (!store.currentSimulation) return
  try {
    await fetchSectors((signal) => sectorApi.getStats(store.currentSimulation!, signal))
  } catch (e) {}
}

// Watch for changes
watch(() => store.currentSimulation, () => {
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
    <div style="display: flex; align-items: center; justify-content: space-between; margin-bottom: 24px;">
      <h1 style="margin: 0">Sector Analysis</h1>
      <NSpace v-if="store.isConnected" align="center" size="small">
        <span style="font-size: 13px; opacity: 0.75;">Show Events</span>
        <NSwitch v-model:value="showEvents" size="small" />
      </NSpace>
    </div>
    
    <template v-if="!store.isConnected">
      <NCard>
        <p>Please select a simulation from the dropdown in the header to view sector data.</p>
      </NCard>
    </template>
    
    <template v-else>
      <NSpin :show="loading" size="large" description="Loading sector analysis data..." style="min-height: 420px">
        <NGrid :cols="2" :x-gap="16" :y-gap="16">
          <NGridItem>
            <NCard>
              <VChart :option="marketCapOption" style="height: 400px" autoresize />
            </NCard>
          </NGridItem>
          <NGridItem>
            <NCard>
              <VChart :option="peOption" style="height: 400px" autoresize />
            </NCard>
          </NGridItem>
        </NGrid>
      </NSpin>
    </template>
  </div>
</template>
