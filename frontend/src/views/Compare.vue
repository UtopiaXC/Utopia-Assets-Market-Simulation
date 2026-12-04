<script setup lang="ts">
import { ref, computed } from 'vue'
import { 
  NCard, 
  NGrid, 
  NGridItem, 
  NSelect,
  NButton,
  NEmpty,
  NSpin,
  NSpace,
  NSwitch,
  NSlider,
  NTag,
  NCollapse,
  NCollapseItem
} from 'naive-ui'
import VChart from 'vue-echarts'
import { use } from 'echarts/core'
import { CanvasRenderer } from 'echarts/renderers'
import { LineChart, BarChart } from 'echarts/charts'
import { 
  GridComponent, 
  TooltipComponent, 
  LegendComponent,
  DataZoomComponent,
  ToolboxComponent,
  MarkPointComponent
} from 'echarts/components'
import { useSimulationStore, type SimulationEventItem } from '@/stores/simulation'
import { marketApi, macroApi, simulationApi } from '@/services/api'
import { useCancellableFetch } from '@/composables/useCancellableFetch'
import { formatAxisNumber } from '@/utils/format'
import {
  buildCompareCurveEventMarkPoints,
  formatEventShortLabel,
  getEventCategory,
  getEventColor
} from '@/utils/eventMarkers'

// Register ECharts components (NO MarkLine / NO extra vertical axes in Compare view)
use([
  CanvasRenderer, 
  LineChart,
  BarChart,
  GridComponent, 
  TooltipComponent, 
  LegendComponent,
  DataZoomComponent,
  ToolboxComponent,
  MarkPointComponent
])

const store = useSimulationStore()

// Selected simulations
const selectedSimulations = ref<string[]>([])
const { loading, fetch: fetchComparison } = useCancellableFetch<any>()
const comparisonData = ref<any>({})
const showEventMarkers = ref(true)
const dayZoomRange = ref<[number, number]>([1, 1])

const indexChartRef = ref<any>(null)
const populationChartRef = ref<any>(null)
const marketCapChartRef = ref<any>(null)
const volumeChartRef = ref<any>(null)
const turnoverChartRef = ref<any>(null)
const wealthChartRef = ref<any>(null)
const finalStatsChartRef = ref<any>(null)

const maxComparisonDays = computed(() => {
  let maxDays = 1
  for (const sim of selectedSimulations.value) {
    const d = comparisonData.value[sim]
    if (d) {
      maxDays = Math.max(
        maxDays,
        d.klineData?.length || 0,
        d.populationHistory?.length || 0,
        d.wealthHistory?.length || 0
      )
    }
  }
  return maxDays
})

function buildDataZoomConfig(bottomOffset = 6) {
  return [
    { type: 'inside', xAxisIndex: 0, start: 0, end: 100 },
    {
      type: 'slider',
      xAxisIndex: 0,
      start: 0,
      end: 100,
      height: 18,
      bottom: bottomOffset,
      borderColor: 'rgba(255, 255, 255, 0.12)',
      fillerColor: 'rgba(33, 150, 243, 0.18)',
      textStyle: { color: '#888' }
    }
  ]
}

function buildToolboxConfig(yAxisIndex: number | number[] = 0) {
  return {
    right: 8,
    top: 0,
    itemSize: 13,
    iconStyle: { borderColor: '#888' },
    feature: {
      dataZoom: {
        yAxisIndex,
        title: { zoom: 'Area Zoom', back: 'Step Back' }
      },
      restore: { title: 'Reset Zoom' }
    }
  }
}

function applyDayRangeZoom(range: [number, number]) {
  dayZoomRange.value = range
  const startIdx = Math.max(0, range[0] - 1)
  const endIdx = Math.max(startIdx, range[1] - 1)
  const refs = [
    indexChartRef.value,
    populationChartRef.value,
    marketCapChartRef.value,
    volumeChartRef.value,
    turnoverChartRef.value,
    wealthChartRef.value
  ]
  for (const chart of refs) {
    chart?.dispatchAction?.({
      type: 'dataZoom',
      dataZoomIndex: 0,
      startValue: startIdx,
      endValue: endIdx
    })
  }
}

function resetAllZoom() {
  const maxD = maxComparisonDays.value
  dayZoomRange.value = [1, maxD]
  const refs = [
    indexChartRef.value,
    populationChartRef.value,
    marketCapChartRef.value,
    volumeChartRef.value,
    turnoverChartRef.value,
    wealthChartRef.value,
    finalStatsChartRef.value
  ]
  for (const chart of refs) {
    chart?.dispatchAction?.({ type: 'restore' })
  }
}

// Simulation options
const simulationOptions = computed(() => 
  store.simulations.map(s => ({ label: s.name, value: s.name }))
)

// Comparison colors
const compareColors = ['#2196F3', '#E91E63', '#4CAF50', '#FF9800', '#9C27B0', '#00BCD4', '#795548']

function formatSimShortName(sim: string): string {
  return sim.replace('.db', '').split('_').slice(0, 2).join('_')
}

// Helper function for chart base config
function getBaseChartConfig(title: string) {
  return {
    backgroundColor: 'transparent',
    title: { text: title, textStyle: { color: '#888' } },
    tooltip: { trigger: 'axis' },
    toolbox: buildToolboxConfig(0),
    grid: { left: '12px', right: '16px', top: '18%', bottom: '52px', containLabel: true },
    xAxis: { type: 'category' as const, axisLabel: { color: '#888' } },
    yAxis: { 
      type: 'value' as const,
      scale: true,
      splitLine: { lineStyle: { color: '#333' } }, 
      axisLabel: { 
        color: '#888',
        formatter: (v: number) => formatAxisNumber(v)
      } 
    },
    dataZoom: buildDataZoomConfig(6)
  }
}

function buildMarkedLineSeries(
  sim: string,
  idx: number,
  rawRows: any[],
  yMapper: (d: any) => number,
  extra: Record<string, any> = {}
) {
  const color = compareColors[idx % compareColors.length]
  const name = formatSimShortName(sim)
  const yValues = rawRows.map(yMapper)
  const simDays = rawRows.map((d: any, i: number) => d.day ?? (i + 1))
  const executedEvents: SimulationEventItem[] = comparisonData.value[sim]?.executedEvents || []
  const markPoint = showEventMarkers.value
    ? buildCompareCurveEventMarkPoints(name, color, executedEvents, simDays, yValues)
    : undefined

  return {
    name,
    type: 'line',
    data: yValues,
    itemStyle: { color },
    smooth: true,
    markPoint,
    ...extra
  }
}

// 1. Market Index Comparison
const indexCompareOption = computed(() => {
  if (Object.keys(comparisonData.value).length === 0) return {}
  
  const series: any[] = []
  let maxDays = 0
  
  selectedSimulations.value.forEach((sim, idx) => {
    const data = comparisonData.value[sim]?.klineData
    if (data) {
      maxDays = Math.max(maxDays, data.length)
      series.push(buildMarkedLineSeries(sim, idx, data, (d: any) => Number(d.close || 0)))
    }
  })
  
  return {
    ...getBaseChartConfig('Market Index'),
    legend: { data: series.map(s => s.name), textStyle: { color: '#888' } },
    xAxis: { type: 'category', data: Array.from({ length: maxDays }, (_, i) => i + 1), axisLabel: { color: '#888' } },
    series
  }
})

// 2. Active Agents Comparison
const populationCompareOption = computed(() => {
  if (Object.keys(comparisonData.value).length === 0) return {}
  
  const series: any[] = []
  let maxDays = 0
  
  selectedSimulations.value.forEach((sim, idx) => {
    const data = comparisonData.value[sim]?.populationHistory
    if (data) {
      maxDays = Math.max(maxDays, data.length)
      series.push(buildMarkedLineSeries(sim, idx, data, (d: any) => Number(d.count || 0)))
    }
  })
  
  return {
    ...getBaseChartConfig('Active Agents'),
    legend: { data: series.map(s => s.name), textStyle: { color: '#888' } },
    xAxis: { type: 'category', data: Array.from({ length: maxDays }, (_, i) => i + 1), axisLabel: { color: '#888' } },
    series
  }
})

// 3. Total Market Cap Comparison
const marketCapCompareOption = computed(() => {
  if (Object.keys(comparisonData.value).length === 0) return {}
  
  const series: any[] = []
  let maxDays = 0
  
  selectedSimulations.value.forEach((sim, idx) => {
    const data = comparisonData.value[sim]?.klineData
    if (data) {
      maxDays = Math.max(maxDays, data.length)
      series.push(buildMarkedLineSeries(sim, idx, data, (d: any) => Number((d.totalMarketCap || 0) / 1e9)))
    }
  })
  
  return {
    ...getBaseChartConfig('Total Market Cap'),
    legend: { data: series.map(s => s.name), textStyle: { color: '#888' } },
    xAxis: { type: 'category', data: Array.from({ length: maxDays }, (_, i) => i + 1), axisLabel: { color: '#888' } },
    series
  }
})

// 4. Trading Volume Comparison
const volumeCompareOption = computed(() => {
  if (Object.keys(comparisonData.value).length === 0) return {}
  
  const series: any[] = []
  let maxDays = 0
  
  selectedSimulations.value.forEach((sim, idx) => {
    const data = comparisonData.value[sim]?.klineData
    if (data) {
      maxDays = Math.max(maxDays, data.length)
      series.push(buildMarkedLineSeries(
        sim,
        idx,
        data,
        (d: any) => Number((d.volume || 0) / 1e6),
        { areaStyle: { opacity: 0.1 } }
      ))
    }
  })
  
  return {
    ...getBaseChartConfig('Trading Volume'),
    legend: { data: series.map(s => s.name), textStyle: { color: '#888' } },
    xAxis: { type: 'category', data: Array.from({ length: maxDays }, (_, i) => i + 1), axisLabel: { color: '#888' } },
    series
  }
})

// 5. Turnover Rate Comparison
const turnoverCompareOption = computed(() => {
  if (Object.keys(comparisonData.value).length === 0) return {}
  
  const series: any[] = []
  let maxDays = 0
  
  selectedSimulations.value.forEach((sim, idx) => {
    const data = comparisonData.value[sim]?.klineData
    if (data) {
      maxDays = Math.max(maxDays, data.length)
      series.push(buildMarkedLineSeries(
        sim,
        idx,
        data,
        (d: any) => Number(((d.turnoverRate || 0) * 100).toFixed(2))
      ))
    }
  })
  
  return {
    ...getBaseChartConfig('Turnover Rate'),
    legend: { data: series.map(s => s.name), textStyle: { color: '#888' } },
    xAxis: { type: 'category', data: Array.from({ length: maxDays }, (_, i) => i + 1), axisLabel: { color: '#888' } },
    series
  }
})

// 6. Social Wealth Pool Comparison
const wealthCompareOption = computed(() => {
  if (Object.keys(comparisonData.value).length === 0) return {}
  
  const series: any[] = []
  let maxDays = 0
  
  selectedSimulations.value.forEach((sim, idx) => {
    const data = comparisonData.value[sim]?.wealthHistory
    if (data) {
      maxDays = Math.max(maxDays, data.length)
      series.push(buildMarkedLineSeries(sim, idx, data, (d: any) => Number((d.socialWealthPool ?? d.socialWealth ?? 0) / 1e9)))
    }
  })
  
  return {
    ...getBaseChartConfig('Social Wealth Pool'),
    legend: { data: series.map(s => s.name), textStyle: { color: '#888' } },
    xAxis: { type: 'category', data: Array.from({ length: maxDays }, (_, i) => i + 1), axisLabel: { color: '#888' } },
    series
  }
})

// 7. Final Statistics Bar Chart
const finalStatsOption = computed(() => {
  if (Object.keys(comparisonData.value).length === 0) return {}
  
  const simNames: string[] = []
  const finalIndex: number[] = []
  const finalAgents: number[] = []
  const finalMarketCap: number[] = []
  
  selectedSimulations.value.forEach((sim) => {
    const kline = comparisonData.value[sim]?.klineData
    const pop = comparisonData.value[sim]?.populationHistory
    
    if (kline && kline.length > 0) {
      simNames.push(sim.replace('.db', '').split('_').slice(0, 2).join('_'))
      const lastKline = kline[kline.length - 1]
      finalIndex.push(lastKline.close || 0)
      finalMarketCap.push((lastKline.totalMarketCap || 0) / 1e9)
    }
    if (pop && pop.length > 0) {
      finalAgents.push(pop[pop.length - 1].count || 0)
    }
  })
  
  return {
    backgroundColor: 'transparent',
    title: { text: 'Final Statistics Comparison', textStyle: { color: '#888' } },
    tooltip: { trigger: 'axis' },
    toolbox: buildToolboxConfig([0, 1]),
    legend: { data: ['Final Index', 'Final Agents', 'Final Market Cap'], textStyle: { color: '#888' } },
    grid: { left: '12px', right: '16px', top: '18%', bottom: '62px', containLabel: true },
    xAxis: { type: 'category', data: simNames, axisLabel: { color: '#888', rotate: 15 } },
    yAxis: [
      { 
        type: 'value', 
        name: 'Index & Agents', 
        splitLine: { lineStyle: { color: '#333' } }, 
        axisLabel: { 
          color: '#888',
          formatter: (v: number) => formatAxisNumber(v)
        } 
      },
      { 
        type: 'value', 
        name: 'Market Cap', 
        splitLine: { show: false }, 
        axisLabel: { 
          color: '#888',
          formatter: (v: number) => formatAxisNumber(v)
        } 
      }
    ],
    dataZoom: buildDataZoomConfig(6),
    series: [
      { name: 'Final Index', type: 'bar', data: finalIndex, itemStyle: { color: '#2196F3' } },
      { name: 'Final Agents', type: 'bar', data: finalAgents, itemStyle: { color: '#4CAF50' } },
      { name: 'Final Market Cap', type: 'bar', yAxisIndex: 1, data: finalMarketCap, itemStyle: { color: '#FF9800' } }
    ]
  }
})

async function loadComparison() {
  if (selectedSimulations.value.length === 0) return
  
  await fetchComparison(async (signal) => {
    const newData: any = {}
    for (const sim of selectedSimulations.value) {
      const [klineData, populationData, wealthData, infoRes] = await Promise.all([
        marketApi.getKlineData(sim, signal),
        macroApi.getPopulation(sim, signal),
        macroApi.getWealth(sim, signal),
        simulationApi.getSimulationInfo(sim, signal).catch(() => ({} as any))
      ])
      
      newData[sim] = { 
        klineData: (klineData as any).klineData || [],
        populationHistory: (populationData as any).population || [],
        wealthHistory: (wealthData as any).wealth || [],
        meta: (infoRes as any)?.meta || null,
        config: (infoRes as any)?.config || null,
        events: (infoRes as any)?.events || [],
        executedEvents: (infoRes as any)?.executedEvents || []
      }
    }
    comparisonData.value = newData
    dayZoomRange.value = [1, maxComparisonDays.value]
    return newData
  })
}
</script>

<template>
  <div>
    <h1 style="margin-bottom: 24px">Compare Simulations</h1>
    
    <NCard title="Select Simulations to Compare" style="margin-bottom: 24px">
      <NSpace vertical>
        <NSpace>
          <NSelect
            v-model:value="selectedSimulations"
            :options="simulationOptions"
            multiple
            placeholder="Select up to 5 simulations..."
            style="width: 500px"
            :max-tag-count="3"
          />
          <NButton 
            type="primary" 
            @click="loadComparison"
            :loading="loading"
            :disabled="selectedSimulations.length === 0"
          >
            Compare
          </NButton>
          <NSpace align="center" size="small" style="margin-left: 12px;">
            <span style="font-size: 13px; opacity: 0.8;">Show Event Markers</span>
            <NSwitch v-model:value="showEventMarkers" size="small" />
          </NSpace>
        </NSpace>
        <NSpace v-if="Object.keys(comparisonData).length > 0" align="center" style="margin-top: 4px;">
          <span style="font-size: 13px; opacity: 0.85;">Day Range</span>
          <NSlider
            v-model:value="dayZoomRange"
            range
            :min="1"
            :max="maxComparisonDays"
            :step="1"
            style="width: 320px;"
            @update:value="applyDayRangeZoom"
          />
          <NTag size="small" :bordered="false">
            Day {{ dayZoomRange[0] }} - Day {{ dayZoomRange[1] }}
          </NTag>
          <NButton size="small" secondary @click="resetAllZoom">
            Reset Zoom
          </NButton>
        </NSpace>
        <p style="opacity: 0.6; margin: 0">
          Select multiple simulation results to compare performance, policy effects, and market events directly on each curve.
        </p>
      </NSpace>
    </NCard>
    
    <template v-if="Object.keys(comparisonData).length === 0 && !loading">
      <NEmpty description="Select simulations and click Compare to view comparison charts" />
    </template>
    
    <template v-else>
      <NSpin :show="loading" size="large" description="Loading comparison data..." style="min-height: 400px">
        <!-- Compared Scenarios & Executed Events Summary -->
        <NCard title="Compared Simulations — Scenarios & Executed Events" size="small" style="margin-bottom: 16px">
          <NCollapse :default-expanded-names="['summary']">
            <NCollapseItem title="Scenario & Event Breakdown by Simulation" name="summary">
              <div style="display: flex; flex-direction: column; gap: 10px;">
                <div
                  v-for="(sim, idx) in selectedSimulations"
                  :key="sim"
                  style="padding: 8px 12px; border-radius: 6px; border: 1px solid rgba(255,255,255,0.08);"
                >
                  <NSpace align="center" style="margin-bottom: 6px;">
                    <span
                      :style="{
                        display: 'inline-block',
                        width: '12px',
                        height: '12px',
                        borderRadius: '50%',
                        backgroundColor: compareColors[idx % compareColors.length]
                      }"
                    />
                    <strong>{{ sim }}</strong>
                    <NTag size="small" type="info" :bordered="false">
                      Scenario: {{ comparisonData[sim]?.config?.scenarioName || comparisonData[sim]?.meta?.scenarioName || 'Unknown' }}
                    </NTag>
                    <NTag v-if="comparisonData[sim]?.meta?.seed !== undefined" size="small" :bordered="false">
                      Seed: {{ comparisonData[sim].meta.seed }}
                    </NTag>
                    <NTag v-if="comparisonData[sim]?.config?.priceLimitRatio !== undefined" size="small" :bordered="false">
                      Limit: ±{{ (Number(comparisonData[sim].config.priceLimitRatio) * 100).toFixed(0) }}%
                    </NTag>
                    <NTag v-if="comparisonData[sim]?.config?.settlementDays !== undefined" size="small" :bordered="false">
                      T+{{ comparisonData[sim].config.settlementDays }}
                    </NTag>
                  </NSpace>
                  <NSpace size="small" wrap v-if="(comparisonData[sim]?.executedEvents || []).length > 0">
                    <NTag
                      v-for="(ev, evIdx) in comparisonData[sim].executedEvents"
                      :key="evIdx"
                      size="small"
                      :style="{
                        backgroundColor: `${getEventColor(getEventCategory(ev))}22`,
                        color: getEventColor(getEventCategory(ev)),
                        borderColor: getEventColor(getEventCategory(ev))
                      }"
                    >
                      D{{ ev.day }} · {{ formatEventShortLabel(ev) }}
                    </NTag>
                  </NSpace>
                  <span v-else style="font-size: 12px; opacity: 0.6;">
                    No executed policy, shock, or circuit-breaker events recorded.
                  </span>
                </div>
              </div>
            </NCollapseItem>
          </NCollapse>
        </NCard>

        <NGrid :cols="2" :x-gap="16" :y-gap="16">
          <!-- Market Index -->
          <NGridItem>
            <NCard title="Market Index">
              <VChart ref="indexChartRef" :option="indexCompareOption" style="height: 340px" autoresize />
            </NCard>
          </NGridItem>
          
          <!-- Active Agents -->
          <NGridItem>
            <NCard title="Active Agents">
              <VChart ref="populationChartRef" :option="populationCompareOption" style="height: 340px" autoresize />
            </NCard>
          </NGridItem>
          
          <!-- Total Market Cap -->
          <NGridItem>
            <NCard title="Total Market Cap">
              <VChart ref="marketCapChartRef" :option="marketCapCompareOption" style="height: 340px" autoresize />
            </NCard>
          </NGridItem>
          
          <!-- Trading Volume -->
          <NGridItem>
            <NCard title="Trading Volume">
              <VChart ref="volumeChartRef" :option="volumeCompareOption" style="height: 340px" autoresize />
            </NCard>
          </NGridItem>
          
          <!-- Turnover Rate -->
          <NGridItem>
            <NCard title="Turnover Rate">
              <VChart ref="turnoverChartRef" :option="turnoverCompareOption" style="height: 340px" autoresize />
            </NCard>
          </NGridItem>
          
          <!-- Social Wealth -->
          <NGridItem>
            <NCard title="Social Wealth">
              <VChart ref="wealthChartRef" :option="wealthCompareOption" style="height: 340px" autoresize />
            </NCard>
          </NGridItem>
          
          <!-- Final Statistics Bar Chart (full width) -->
          <NGridItem :span="2">
            <NCard title="Final Statistics">
              <VChart ref="finalStatsChartRef" :option="finalStatsOption" style="height: 380px" autoresize />
            </NCard>
          </NGridItem>
        </NGrid>
      </NSpin>
    </template>
  </div>
</template>
