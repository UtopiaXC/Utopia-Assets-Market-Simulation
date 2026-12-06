<script setup lang="ts">
import { ref, computed, watch, onMounted, nextTick } from 'vue'
import {
  NCard,
  NGrid,
  NGridItem,
  NSelect,
  NSpace,
  NButton,
  NSpin,
  NStatistic,
  NTag,
  NAlert,
  NDivider,
  NText,
  NIcon,
  NInputNumber
} from 'naive-ui'
import { RefreshOutline, AnalyticsOutline } from '@vicons/ionicons5'
import VChart from 'vue-echarts'
import { use } from 'echarts/core'
import { CanvasRenderer } from 'echarts/renderers'
import { ScatterChart, LineChart, BarChart } from 'echarts/charts'
import {
  GridComponent,
  TooltipComponent,
  LegendComponent,
  MarkLineComponent,
  DataZoomComponent
} from 'echarts/components'
import { useSimulationStore } from '@/stores/simulation'
import { validationApi } from '@/services/api'
import { useCancellableFetch } from '@/composables/useCancellableFetch'
import { formatAxisNumber } from '@/utils/format'

// Register ECharts modules
use([
  CanvasRenderer,
  ScatterChart,
  LineChart,
  BarChart,
  GridComponent,
  TooltipComponent,
  LegendComponent,
  MarkLineComponent,
  DataZoomComponent
])

const store = useSimulationStore()
const activeModule = ref<'fat_tails' | 'volatility_clustering' | 'leverage_effect' | 'mean_reversion'>('fat_tails')
const selectedStockId = ref<number | null>(-1)
const logScaleDensity = ref(true)
const startDay = ref<number>(1)
const endDay = ref<number | null>(null)
let rangeDebounceTimer: ReturnType<typeof setTimeout> | null = null
let suppressRangeWatch = false

const { loading, data: validationData, fetch: fetchValidation } = useCancellableFetch<any>()

const maxValidationDays = computed(() => {
  return Math.max(1, Number(validationData.value?.totalDays || store.totalDays || 1))
})

// Module options for top dropdown
const moduleOptions = [
  { label: 'Fat Tails Validation', value: 'fat_tails' },
  { label: 'Volatility Clustering Validation', value: 'volatility_clustering' },
  { label: 'Leverage Effect Validation', value: 'leverage_effect' },
  { label: 'Mean Reversion Validation', value: 'mean_reversion' }
]

// Stock options for dropdown
const stockSelectOptions = computed(() => {
  const options = [
    { label: 'Market Composite Index', value: -1 }
  ]
  if (validationData.value?.availableStocks) {
    validationData.value.availableStocks.forEach((s: any) => {
      options.push({
        label: s.name || s.code,
        value: s.id
      })
    })
  }
  return options
})

// Load data
async function loadData() {
  if (!store.currentSimulation) return
  const result = await fetchValidation((signal) =>
    validationApi.getStylizedFacts(
      store.currentSimulation!,
      selectedStockId.value !== null && selectedStockId.value >= 0 ? selectedStockId.value : undefined,
      0,
      signal,
      startDay.value,
      endDay.value ?? undefined
    )
  )
  if (result && (endDay.value === null || endDay.value > Number(result.totalDays || 1))) {
    suppressRangeWatch = true
    endDay.value = Math.max(1, Number(result.totalDays || 1))
    await nextTick()
    suppressRangeWatch = false
  }
}

async function resetDayRange() {
  if (rangeDebounceTimer) clearTimeout(rangeDebounceTimer)
  suppressRangeWatch = true
  startDay.value = 1
  endDay.value = maxValidationDays.value
  await nextTick()
  suppressRangeWatch = false
  loadData()
}

watch(() => store.currentSimulation, async () => {
  selectedStockId.value = -1
  suppressRangeWatch = true
  startDay.value = 1
  endDay.value = null
  await nextTick()
  suppressRangeWatch = false
  loadData()
})

watch(selectedStockId, () => {
  loadData()
})

watch([startDay, endDay], () => {
  if (suppressRangeWatch) return
  if (rangeDebounceTimer) clearTimeout(rangeDebounceTimer)
  rangeDebounceTimer = setTimeout(() => {
    loadData()
  }, 300)
})

onMounted(() => {
  selectedStockId.value = -1
  loadData()
})

// ============================================================
// FAT TAILS CHARTS
// ============================================================

// 1. Normal Q-Q Plot
const qqPlotOption = computed(() => {
  const ft = validationData.value?.fatTails
  if (!ft || !ft.qqPlotPoints || ft.qqPlotPoints.length === 0) return {}

  const points = ft.qqPlotPoints
  const minVal = ft.qqReferenceLine?.[0] ?? -3.5
  const maxVal = ft.qqReferenceLine?.[1] ?? 3.5

  return {
    backgroundColor: 'transparent',
    title: {
      text: 'Normal Q-Q Plot',
      left: 10,
      top: 10,
      textStyle: { fontSize: 13, fontWeight: 'bold' }
    },
    tooltip: {
      trigger: 'item',
      formatter: (params: any) => {
        if (params.seriesType === 'scatter') {
          return `Theoretical: ${params.value[0]?.toFixed(4)}<br/>Empirical: ${params.value[1]?.toFixed(4)}`
        }
        return ''
      }
    },
    grid: {
      left: 55,
      right: 25,
      top: 50,
      bottom: 45,
      containLabel: true
    },
    xAxis: {
      type: 'value',
      name: 'Theoretical Quantile',
      nameLocation: 'middle',
      nameGap: 26,
      splitLine: { lineStyle: { type: 'dashed', opacity: 0.25 } },
      axisLabel: { formatter: (v: number) => formatAxisNumber(v) }
    },
    yAxis: {
      type: 'value',
      name: 'Standardized Sample Quantile',
      splitLine: { lineStyle: { type: 'dashed', opacity: 0.25 } },
      axisLabel: { formatter: (v: number) => formatAxisNumber(v) }
    },
    series: [
      {
        name: '45° Reference',
        type: 'line',
        data: [
          [minVal, minVal],
          [maxVal, maxVal]
        ],
        symbol: 'none',
        lineStyle: {
          color: '#e03131',
          width: 2,
          type: 'dashed'
        },
        silent: true
      },
      {
        name: 'Sample Quantiles',
        type: 'scatter',
        data: points,
        symbolSize: 5,
        itemStyle: {
          color: '#2080f0',
          opacity: 0.75
        }
      }
    ]
  }
})

// 2. Log Return Density vs Normal Fit
const densityPlotOption = computed(() => {
  const ft = validationData.value?.fatTails
  if (!ft || !ft.histogramBins || ft.histogramBins.length === 0) return {}

  const bins = ft.histogramBins
  const isLog = logScaleDensity.value

  const categories = bins.map((b: any) => {
    const pct = b.binCenter * 100
    if (Math.abs(pct) < 0.001) return '0.0%'
    return (pct > 0 ? '+' : '') + pct.toFixed(2) + '%'
  })

  const sampleData = bins.map((b: any) => {
    if (isLog) {
      return b.count > 0 ? b.density : null
    }
    return b.density
  })

  const normalData = bins.map((b: any) => {
    if (isLog) {
      return Math.max(1e-4, b.normalDensity ?? 0)
    }
    return b.normalDensity ?? 0
  })

  let minPositive = 1.0
  bins.forEach((b: any) => {
    if (b.density > 0 && b.density < minPositive) {
      minPositive = b.density
    }
  })
  const yMin = isLog ? Math.max(0.01, Math.pow(10, Math.floor(Math.log10(minPositive)))) : 0

  return {
    backgroundColor: 'transparent',
    title: {
      text: isLog
        ? 'Log Return Density · Log Scale'
        : 'Log Return Distribution vs Normal Fit',
      left: 10,
      top: 10,
      textStyle: { fontSize: 13, fontWeight: 'bold' }
    },
    tooltip: {
      trigger: 'axis',
      axisPointer: { type: 'shadow' },
      formatter: (params: any) => {
        if (!params || params.length === 0) return ''
        const dataIndex = params[0].dataIndex
        const bin = bins[dataIndex]
        if (!bin) return ''
        const rangeStr = `[${(bin.binStart * 100).toFixed(3)}%, ${(bin.binEnd * 100).toFixed(3)}%]`
        let html = `<strong>Bin: ${rangeStr}</strong><br/>`
        html += `Count: ${bin.count} (${((bin.count / (validationData.value?.sampleSize || 1)) * 100).toFixed(2)}%)<br/>`
        html += `Sample Density: ${bin.count > 0 ? bin.density.toFixed(2) : '0'}<br/>`
        html += `Normal Fit: ${(bin.normalDensity ?? 0).toFixed(2)}`
        return html
      }
    },
    legend: {
      data: ['Sample Density', 'Normal Fit'],
      top: 12,
      right: 15
    },
    grid: {
      left: 55,
      right: 25,
      top: 55,
      bottom: 45,
      containLabel: true
    },
    xAxis: {
      type: 'category',
      name: 'Return',
      nameLocation: 'middle',
      nameGap: 26,
      data: categories,
      axisLabel: {
        interval: Math.max(1, Math.floor(bins.length / 7))
      }
    },
    yAxis: {
      type: isLog ? 'log' : 'value',
      name: 'Density',
      logBase: 10,
      min: isLog ? yMin : 0,
      splitLine: { lineStyle: { type: 'dashed', opacity: 0.25 } },
      axisLabel: { formatter: (v: number) => formatAxisNumber(v) }
    },
    series: [
      {
        name: 'Sample Density',
        type: 'bar',
        barWidth: '75%',
        data: sampleData,
        itemStyle: {
          color: 'rgba(32, 128, 240, 0.45)',
          borderColor: '#2080f0',
          borderWidth: 1
        }
      },
      {
        name: 'Normal Fit',
        type: 'line',
        data: normalData,
        smooth: true,
        symbol: 'none',
        lineStyle: {
          color: '#e03131',
          width: 2.2,
          type: 'dashed'
        }
      }
    ]
  }
})

// 3. Tail CCDF (Log-Log Complementary Cumulative Distribution)
const tailCcdfOption = computed(() => {
  const ft = validationData.value?.fatTails
  if (!ft || !ft.tailCcdfPoints || ft.tailCcdfPoints.length === 0) return {}

  const samplePoints = ft.tailCcdfPoints.map((p: any) => [p[0], p[1]])
  const normalPoints = ft.tailCcdfPoints.map((p: any) => [p[0], p[2]])

  return {
    backgroundColor: 'transparent',
    title: {
      text: 'Tail Distribution P(|R| > x) on Log-Log Scale',
      left: 10,
      top: 10,
      textStyle: { fontSize: 13, fontWeight: 'bold' }
    },
    tooltip: {
      trigger: 'axis',
      axisPointer: { type: 'cross' },
      formatter: (params: any) => {
        if (!params || params.length === 0) return ''
        const xVal = params[0].value[0]
        let html = `<strong>Return Magnitude |R|: ${(xVal * 100).toFixed(3)}%</strong><br/>`
        params.forEach((item: any) => {
          html += `${item.seriesName}: ${item.value[1]?.toExponential(3)}<br/>`
        })
        return html
      }
    },
    legend: {
      data: ['Empirical CCDF', 'Normal Gaussian CCDF'],
      top: 12,
      right: 15
    },
    grid: {
      left: 55,
      right: 25,
      top: 55,
      bottom: 45,
      containLabel: true
    },
    xAxis: {
      type: 'log',
      name: '|R|',
      nameLocation: 'middle',
      nameGap: 26,
      logBase: 10,
      splitLine: { lineStyle: { type: 'dashed', opacity: 0.25 } },
      axisLabel: { formatter: (v: number) => formatAxisNumber(v) }
    },
    yAxis: {
      type: 'log',
      name: 'CCDF',
      logBase: 10,
      min: 1e-4,
      max: 1,
      splitLine: { lineStyle: { type: 'dashed', opacity: 0.25 } },
      axisLabel: { formatter: (v: number) => formatAxisNumber(v) }
    },
    series: [
      {
        name: 'Empirical CCDF',
        type: 'line',
        data: samplePoints,
        symbolSize: 4,
        lineStyle: { width: 2.2, color: '#2080f0' },
        itemStyle: { color: '#2080f0' }
      },
      {
        name: 'Normal Gaussian CCDF',
        type: 'line',
        data: normalPoints,
        symbol: 'none',
        lineStyle: { width: 2, color: '#e03131', type: 'dashed' },
        itemStyle: { color: '#e03131' }
      }
    ]
  }
})

// 4. Daily Return Time Series & Outliers Timeline
const returnTimelineOption = computed(() => {
  const ft = validationData.value?.fatTails
  if (!ft || !ft.returnsTimeline || ft.returnsTimeline.length === 0) return {}

  const normalPts: any[] = []
  const outlierPts: any[] = []

  ft.returnsTimeline.forEach((pt: any) => {
    if (pt.isOutlier) {
      outlierPts.push([pt.day, pt.value])
    } else {
      normalPts.push([pt.day, pt.value])
    }
  })

  const threshold = 3.0 * (ft.stdDev || 0)

  return {
    backgroundColor: 'transparent',
    title: {
      text: 'Daily Log Returns & Extreme Outliers',
      left: 10,
      top: 10,
      textStyle: { fontSize: 13, fontWeight: 'bold' }
    },
    tooltip: {
      trigger: 'item',
      formatter: (params: any) => {
        return `Day ${params.value[0]}<br/>Return: ${(params.value[1] * 100).toFixed(4)}%`
      }
    },
    legend: {
      data: ['Regular Returns', 'Extreme Outliers'],
      top: 12,
      right: 15
    },
    grid: {
      left: 55,
      right: 25,
      top: 55,
      bottom: 45,
      containLabel: true
    },
    xAxis: {
      type: 'value',
      name: 'Trading Day',
      nameLocation: 'middle',
      nameGap: 26,
      splitLine: { lineStyle: { type: 'dashed', opacity: 0.25 } },
      axisLabel: { formatter: (v: number) => formatAxisNumber(v) }
    },
    yAxis: {
      type: 'value',
      name: 'Log Return',
      splitLine: { lineStyle: { type: 'dashed', opacity: 0.25 } },
      axisLabel: { formatter: (v: number) => (v * 100).toFixed(2) + '%' }
    },
    series: [
      {
        name: 'Regular Returns',
        type: 'scatter',
        data: normalPts,
        symbolSize: 3.5,
        itemStyle: { color: 'rgba(32, 128, 240, 0.65)' },
        markLine: {
          symbol: 'none',
          lineStyle: { type: 'dashed', color: '#e03131', width: 1.5 },
          data: [
            { yAxis: threshold, name: '+3σ' },
            { yAxis: -threshold, name: '-3σ' },
            { yAxis: 0, lineStyle: { color: '#aaa', type: 'solid' } }
          ]
        }
      },
      {
        name: 'Extreme Outliers',
        type: 'scatter',
        data: outlierPts,
        symbolSize: 7,
        itemStyle: { color: '#e03131', borderColor: '#ffffff', borderWidth: 1 }
      }
    ]
  }
})

// ============================================================
// VOLATILITY CLUSTERING CHARTS
// ============================================================

// 1. ACF of Raw Returns
const rawAcfOption = computed(() => {
  const vc = validationData.value?.volatilityClustering
  if (!vc || !vc.lags || vc.lags.length === 0) return {}

  const lags = vc.lags
  const acf = vc.rawReturnsAcf || []
  const upperBand = vc.upperConfidenceBand
  const lowerBand = vc.lowerConfidenceBand

  return {
    backgroundColor: 'transparent',
    title: {
      text: 'ACF of Raw Returns',
      left: 10,
      top: 10,
      textStyle: { fontSize: 13, fontWeight: 'bold' }
    },
    tooltip: {
      trigger: 'axis',
      axisPointer: { type: 'shadow' }
    },
    legend: {
      data: ['Raw Return ACF'],
      top: 12,
      right: 15
    },
    grid: {
      left: 55,
      right: 25,
      top: 55,
      bottom: 45,
      containLabel: true
    },
    xAxis: {
      type: 'category',
      name: 'Lag',
      nameLocation: 'middle',
      nameGap: 26,
      data: lags,
      axisLabel: { interval: 4 }
    },
    yAxis: {
      type: 'value',
      name: 'Autocorrelation',
      min: -0.4,
      max: 0.6,
      splitLine: { lineStyle: { type: 'dashed', opacity: 0.25 } },
      axisLabel: { formatter: (v: number) => formatAxisNumber(v) }
    },
    series: [
      {
        name: 'Raw Return ACF',
        type: 'bar',
        data: acf,
        barMaxWidth: 12,
        itemStyle: {
          color: (params: any) => {
            const val = params.value
            return val > upperBand || val < lowerBand ? '#e03131' : '#2080f0'
          }
        },
        markLine: {
          symbol: 'none',
          lineStyle: { type: 'dashed', color: '#888' },
          data: [
            { yAxis: upperBand, name: '+1.96/√N' },
            { yAxis: lowerBand, name: '-1.96/√N' },
            { yAxis: 0, lineStyle: { color: '#aaa', type: 'solid' } }
          ]
        }
      }
    ]
  }
})

// 2. ACF of Absolute & Squared Returns
const absAcfOption = computed(() => {
  const vc = validationData.value?.volatilityClustering
  if (!vc || !vc.lags || vc.lags.length === 0) return {}

  const lags = vc.lags
  const absAcf = vc.absReturnsAcf || []
  const sqAcf = vc.squaredReturnsAcf || []
  const upperBand = vc.upperConfidenceBand

  return {
    backgroundColor: 'transparent',
    title: {
      text: 'ACF of Absolute & Squared Returns',
      left: 10,
      top: 10,
      textStyle: { fontSize: 13, fontWeight: 'bold' }
    },
    tooltip: {
      trigger: 'axis'
    },
    legend: {
      data: ['Absolute |R_t| ACF', 'Squared R_t² ACF'],
      top: 12,
      right: 15
    },
    grid: {
      left: 55,
      right: 25,
      top: 55,
      bottom: 45,
      containLabel: true
    },
    xAxis: {
      type: 'category',
      name: 'Lag',
      nameLocation: 'middle',
      nameGap: 26,
      data: lags,
      axisLabel: { interval: 4 }
    },
    yAxis: {
      type: 'value',
      name: 'Autocorrelation',
      splitLine: { lineStyle: { type: 'dashed', opacity: 0.25 } },
      axisLabel: { formatter: (v: number) => formatAxisNumber(v) }
    },
    series: [
      {
        name: 'Absolute |R_t| ACF',
        type: 'line',
        data: absAcf,
        smooth: true,
        symbolSize: 4,
        lineStyle: { width: 2.2, color: '#18a058' },
        itemStyle: { color: '#18a058' },
        markLine: {
          symbol: 'none',
          lineStyle: { type: 'dashed', color: '#888' },
          data: [
            { yAxis: upperBand, name: '+1.96/√N' },
            { yAxis: 0, lineStyle: { color: '#aaa', type: 'solid' } }
          ]
        }
      },
      {
        name: 'Squared R_t² ACF',
        type: 'line',
        data: sqAcf,
        smooth: true,
        symbolSize: 4,
        lineStyle: { width: 1.8, color: '#f59e0b', type: 'dashed' },
        itemStyle: { color: '#f59e0b' }
      }
    ]
  }
})

// 3. Conditional Volatility Dynamics Timeline
const volTimelineOption = computed(() => {
  const vc = validationData.value?.volatilityClustering
  if (!vc || !vc.volatilityTimeline || vc.volatilityTimeline.length === 0) return {}

  const absPoints = vc.volatilityTimeline.map((p: any) => [p.day, p.absReturn])
  const rollPoints = vc.volatilityTimeline.map((p: any) => [p.day, p.rollingVol])

  return {
    backgroundColor: 'transparent',
    title: {
      text: 'Volatility Timeline: Daily |R_t| vs 20-Day Rolling Volatility',
      left: 10,
      top: 10,
      textStyle: { fontSize: 13, fontWeight: 'bold' }
    },
    tooltip: {
      trigger: 'axis'
    },
    legend: {
      data: ['Daily |R_t|', '20-Day Rolling Volatility'],
      top: 12,
      right: 15
    },
    grid: {
      left: 55,
      right: 25,
      top: 55,
      bottom: 45,
      containLabel: true
    },
    xAxis: {
      type: 'value',
      name: 'Trading Day',
      nameLocation: 'middle',
      nameGap: 26,
      splitLine: { lineStyle: { type: 'dashed', opacity: 0.25 } },
      axisLabel: { formatter: (v: number) => formatAxisNumber(v) }
    },
    yAxis: {
      type: 'value',
      name: 'Volatility Magnitude',
      splitLine: { lineStyle: { type: 'dashed', opacity: 0.25 } },
      axisLabel: { formatter: (v: number) => (v * 100).toFixed(2) + '%' }
    },
    series: [
      {
        name: 'Daily |R_t|',
        type: 'bar',
        barMaxWidth: 6,
        data: absPoints,
        itemStyle: { color: 'rgba(150, 150, 150, 0.4)' }
      },
      {
        name: '20-Day Rolling Volatility',
        type: 'line',
        data: rollPoints,
        smooth: true,
        symbol: 'none',
        lineStyle: { width: 2.2, color: '#18a058' }
      }
    ]
  }
})

// 4. ARCH Lag-1 Phase Space & Regression Fit
const archScatterOption = computed(() => {
  const vc = validationData.value?.volatilityClustering
  if (!vc || !vc.archScatterPoints || vc.archScatterPoints.length === 0) return {}

  const points = vc.archScatterPoints
  const trend = vc.archTrendLine || []

  return {
    backgroundColor: 'transparent',
    title: {
      text: 'ARCH Lag-1 Phase Plot: e_{t}^2 vs e_{t-1}^2',
      left: 10,
      top: 10,
      textStyle: { fontSize: 13, fontWeight: 'bold' }
    },
    tooltip: {
      trigger: 'item',
      formatter: (params: any) => {
        if (params.seriesType === 'scatter') {
          return `e_{t-1}²: ${params.value[0]?.toExponential(3)}<br/>e_t²: ${params.value[1]?.toExponential(3)}`
        }
        return ''
      }
    },
    legend: {
      data: ['Variance Phase Points', 'OLS Trend Line'],
      top: 12,
      right: 15
    },
    grid: {
      left: 55,
      right: 25,
      top: 55,
      bottom: 45,
      containLabel: true
    },
    xAxis: {
      type: 'value',
      name: 'Lag-1 Squared Residual',
      nameLocation: 'middle',
      nameGap: 26,
      splitLine: { lineStyle: { type: 'dashed', opacity: 0.25 } },
      axisLabel: { formatter: (v: number) => formatAxisNumber(v) }
    },
    yAxis: {
      type: 'value',
      name: 'Current Squared Residual',
      splitLine: { lineStyle: { type: 'dashed', opacity: 0.25 } },
      axisLabel: { formatter: (v: number) => formatAxisNumber(v) }
    },
    series: [
      {
        name: 'Variance Phase Points',
        type: 'scatter',
        data: points,
        symbolSize: 4.5,
        itemStyle: { color: 'rgba(245, 158, 11, 0.7)' }
      },
      {
        name: 'OLS Trend Line',
        type: 'line',
        data: trend,
        symbol: 'none',
        lineStyle: { width: 2, color: '#e03131', type: 'dashed' },
        silent: true
      }
    ]
  }
})

// ============================================================
// LEVERAGE EFFECT CHARTS
// ============================================================

// 1. Lead-Lag Cross-Correlation L(tau)
const leadLagLeverageOption = computed(() => {
  const le = validationData.value?.leverageEffect
  if (!le || !le.leadLagTaus || le.leadLagTaus.length === 0) return {}

  const taus: number[] = le.leadLagTaus
  const corrs: number[] = le.leadLagCorrelations || []
  const upperBand = le.upperConfidenceBand ?? 0
  const lowerBand = le.lowerConfidenceBand ?? 0

  return {
    backgroundColor: 'transparent',
    title: {
      text: 'Lead-Lag Cross-Correlation',
      left: 10,
      top: 10,
      textStyle: { fontSize: 13, fontWeight: 'bold' }
    },
    tooltip: {
      trigger: 'axis',
      axisPointer: { type: 'shadow' },
      formatter: (params: any) => {
        if (!params || params.length === 0) return ''
        const p = params[0]
        const tau = taus[p.dataIndex]
        const dir = tau > 0 ? 'Forward Lead' : (tau < 0 ? 'Backward Check' : 'Contemporaneous')
        return `<strong>Lag τ = ${tau}</strong> · ${dir}<br/>Corr: ${Number(p.value).toFixed(4)}<br/>95% CI: ±${upperBand.toFixed(4)}`
      }
    },
    legend: {
      data: ['Lead-Lag Correlation'],
      top: 12,
      right: 15
    },
    grid: {
      left: 55,
      right: 25,
      top: 55,
      bottom: 45,
      containLabel: true
    },
    xAxis: {
      type: 'category',
      name: 'Lag τ',
      nameLocation: 'middle',
      nameGap: 26,
      data: taus
    },
    yAxis: {
      type: 'value',
      name: 'Correlation',
      scale: true,
      splitLine: { lineStyle: { type: 'dashed', opacity: 0.25 } },
      axisLabel: { formatter: (v: number) => formatAxisNumber(v) }
    },
    series: [
      {
        name: 'Lead-Lag Correlation',
        type: 'bar',
        data: corrs,
        barMaxWidth: 14,
        itemStyle: {
          color: (params: any) => {
            const tau = taus[params.dataIndex]
            const val = Number(params.value)
            if (tau > 0 && val < lowerBand) return '#e03131'
            if (tau > 0 && val < 0) return '#f59e0b'
            if (val > upperBand || val < lowerBand) return '#f59e0b'
            return '#2080f0'
          }
        },
        markLine: {
          symbol: 'none',
          lineStyle: { type: 'dashed', color: '#888' },
          data: [
            { yAxis: upperBand, name: '+95% CI' },
            { yAxis: lowerBand, name: '-95% CI' },
            { yAxis: 0, lineStyle: { color: '#aaa', type: 'solid' } }
          ]
        }
      }
    ]
  }
})

// 2. News Impact Curve
const newsImpactCurveOption = computed(() => {
  const le = validationData.value?.leverageEffect
  if (!le || !le.nicScatterPoints || le.nicScatterPoints.length === 0) return {}

  return {
    backgroundColor: 'transparent',
    title: {
      text: 'News Impact Curve',
      left: 10,
      top: 10,
      textStyle: { fontSize: 13, fontWeight: 'bold' }
    },
    tooltip: {
      trigger: 'item',
      formatter: (params: any) => {
        if (params.seriesType === 'scatter') {
          return `Prev Return z: ${params.value[0]?.toFixed(3)}<br/>Next |R_t|: ${(params.value[1] * 100)?.toFixed(3)}%`
        }
        return ''
      }
    },
    legend: {
      data: ['Daily Realized |R_t|', 'Negative Shock Fit', 'Positive Shock Fit'],
      top: 12,
      right: 15
    },
    grid: {
      left: 55,
      right: 25,
      top: 55,
      bottom: 45,
      containLabel: true
    },
    xAxis: {
      type: 'value',
      name: 'Standardized Shock z_{t-1}',
      nameLocation: 'middle',
      nameGap: 26,
      splitLine: { lineStyle: { type: 'dashed', opacity: 0.25 } },
      axisLabel: { formatter: (v: number) => formatAxisNumber(v) }
    },
    yAxis: {
      type: 'value',
      name: 'Next-Day |R_t|',
      splitLine: { lineStyle: { type: 'dashed', opacity: 0.25 } },
      axisLabel: { formatter: (v: number) => (v * 100).toFixed(2) + '%' }
    },
    series: [
      {
        name: 'Daily Realized |R_t|',
        type: 'scatter',
        data: le.nicScatterPoints,
        symbolSize: 4,
        itemStyle: { color: 'rgba(32, 128, 240, 0.45)' },
        markLine: {
          symbol: 'none',
          lineStyle: { type: 'dashed', color: '#888', width: 1 },
          data: [{ xAxis: 0 }]
        }
      },
      {
        name: 'Negative Shock Fit',
        type: 'line',
        data: le.nicNegativeFitCurve || [],
        smooth: true,
        symbol: 'none',
        lineStyle: { width: 2.5, color: '#e03131' },
        itemStyle: { color: '#e03131' }
      },
      {
        name: 'Positive Shock Fit',
        type: 'line',
        data: le.nicPositiveFitCurve || [],
        smooth: true,
        symbol: 'none',
        lineStyle: { width: 2.5, color: '#18a058' },
        itemStyle: { color: '#18a058' }
      }
    ]
  }
})

// 3. Post-Shock Volatility Trajectory
const postShockProfileOption = computed(() => {
  const le = validationData.value?.leverageEffect
  if (!le || !le.eventHorizons || le.eventHorizons.length === 0) return {}

  return {
    backgroundColor: 'transparent',
    title: {
      text: 'Post-Shock Volatility Trajectory',
      left: 10,
      top: 10,
      textStyle: { fontSize: 13, fontWeight: 'bold' }
    },
    tooltip: {
      trigger: 'axis',
      formatter: (params: any) => {
        if (!params || params.length === 0) return ''
        let html = `<strong>Horizon Day +${params[0].axisValue}</strong><br/>`
        params.forEach((p: any) => {
          html += `${p.seriesName}: ${(Number(p.value) * 100).toFixed(3)}%<br/>`
        })
        return html
      }
    },
    legend: {
      data: ['After Extreme Drop', 'After Extreme Rise'],
      top: 12,
      right: 15
    },
    grid: {
      left: 55,
      right: 25,
      top: 55,
      bottom: 45,
      containLabel: true
    },
    xAxis: {
      type: 'category',
      name: 'Days After Shock',
      nameLocation: 'middle',
      nameGap: 26,
      data: le.eventHorizons.map((h: number) => `+${h}`)
    },
    yAxis: {
      type: 'value',
      name: 'Mean |R_{t+j}|',
      scale: true,
      splitLine: { lineStyle: { type: 'dashed', opacity: 0.25 } },
      axisLabel: { formatter: (v: number) => (v * 100).toFixed(2) + '%' }
    },
    series: [
      {
        name: 'After Extreme Drop',
        type: 'line',
        data: le.postDropProfile || [],
        smooth: true,
        symbolSize: 6,
        lineStyle: { width: 2.5, color: '#e03131' },
        itemStyle: { color: '#e03131' }
      },
      {
        name: 'After Extreme Rise',
        type: 'line',
        data: le.postRiseProfile || [],
        smooth: true,
        symbolSize: 6,
        lineStyle: { width: 2.5, color: '#18a058' },
        itemStyle: { color: '#18a058' }
      }
    ]
  }
})

// 4. Bouchaud Normalized Leverage Decay
const normalizedLeverageOption = computed(() => {
  const le = validationData.value?.leverageEffect
  if (!le || !le.leadLagTaus || le.leadLagTaus.length === 0) return {}

  return {
    backgroundColor: 'transparent',
    title: {
      text: 'Normalized Leverage Function',
      left: 10,
      top: 10,
      textStyle: { fontSize: 13, fontWeight: 'bold' }
    },
    tooltip: {
      trigger: 'axis',
      formatter: (params: any) => {
        if (!params || params.length === 0) return ''
        const p = params[0]
        return `<strong>Lag τ = ${p.axisValue}</strong><br/>Normalized Index: ${Number(p.value).toFixed(4)}`
      }
    },
    legend: {
      data: ['Normalized Leverage'],
      top: 12,
      right: 15
    },
    grid: {
      left: 55,
      right: 25,
      top: 55,
      bottom: 45,
      containLabel: true
    },
    xAxis: {
      type: 'category',
      name: 'Lag τ',
      nameLocation: 'middle',
      nameGap: 26,
      data: le.leadLagTaus
    },
    yAxis: {
      type: 'value',
      name: 'Normalized Index',
      scale: true,
      splitLine: { lineStyle: { type: 'dashed', opacity: 0.25 } },
      axisLabel: { formatter: (v: number) => formatAxisNumber(v) }
    },
    series: [
      {
        name: 'Normalized Leverage',
        type: 'line',
        data: le.normalizedLeverage || [],
        smooth: true,
        symbolSize: 5,
        lineStyle: { width: 2.2, color: '#f59e0b' },
        itemStyle: { color: '#f59e0b' },
        markLine: {
          symbol: 'none',
          lineStyle: { color: '#aaa', type: 'solid' },
          data: [{ yAxis: 0 }]
        }
      }
    ]
  }
})

// ==================== Part IV: Fundamental Mean Reversion Chart Options ====================
// 1. Price vs Fundamental Value & Mispricing Deviation D_t
const priceVsFundamentalOption = computed(() => {
  const mr = validationData.value?.meanReversion
  if (!mr || !mr.days || mr.days.length === 0) return {}

  const devPct = (mr.deviationSeries || []).map((v: number) => Number((v * 100).toFixed(3)))

  return {
    backgroundColor: 'transparent',
    title: {
      text: 'Market Price vs Fundamental Value Anchor',
      left: 10,
      top: 10,
      textStyle: { fontSize: 13, fontWeight: 'bold' }
    },
    tooltip: {
      trigger: 'axis',
      formatter: (params: any) => {
        if (!params || params.length === 0) return ''
        let html = `<strong>Day ${params[0].axisValue}</strong><br/>`
        params.forEach((p: any) => {
          if (p.seriesName === 'Deviation D_t') {
            const val = Number(p.value)
            const sign = val > 0 ? '+' : ''
            html += `${p.seriesName}: ${sign}${val.toFixed(2)}%<br/>`
          } else {
            html += `${p.seriesName}: ${Number(p.value).toFixed(2)}<br/>`
          }
        })
        return html
      }
    },
    legend: {
      data: ['Price P_t', 'Fundamental F_t', 'Deviation D_t'],
      top: 12,
      right: 15
    },
    grid: {
      left: 55,
      right: 55,
      top: 55,
      bottom: 65,
      containLabel: true
    },
    dataZoom: [
      { type: 'inside', xAxisIndex: 0 },
      { type: 'slider', xAxisIndex: 0, height: 18, bottom: 10 }
    ],
    xAxis: {
      type: 'category',
      data: mr.days,
      name: 'Trading Day',
      nameLocation: 'middle',
      nameGap: 24
    },
    yAxis: [
      {
        type: 'value',
        name: 'Price / Value',
        scale: true,
        splitLine: { lineStyle: { type: 'dashed', opacity: 0.25 } },
        axisLabel: { formatter: (v: number) => formatAxisNumber(v) }
      },
      {
        type: 'value',
        name: 'Deviation %',
        scale: true,
        splitLine: { show: false },
        axisLabel: { formatter: (v: number) => `${v.toFixed(1)}%` }
      }
    ],
    series: [
      {
        name: 'Price P_t',
        type: 'line',
        yAxisIndex: 0,
        data: mr.priceSeries || [],
        symbol: 'none',
        lineStyle: { width: 2.0, color: '#2080f0' },
        itemStyle: { color: '#2080f0' }
      },
      {
        name: 'Fundamental F_t',
        type: 'line',
        yAxisIndex: 0,
        data: mr.fundamentalSeries || [],
        symbol: 'none',
        lineStyle: { width: 2.0, type: 'dashed', color: '#f59e0b' },
        itemStyle: { color: '#f59e0b' }
      },
      {
        name: 'Deviation D_t',
        type: 'line',
        yAxisIndex: 1,
        data: devPct,
        symbol: 'none',
        lineStyle: { width: 1.2, color: '#18a058' },
        areaStyle: { color: 'rgba(24, 160, 88, 0.14)' },
        itemStyle: { color: '#18a058' },
        markLine: {
          symbol: 'none',
          lineStyle: { color: '#999', type: 'dashed' },
          data: [{ yAxis: 0 }]
        }
      }
    ]
  }
})

// 2. Reversion Phase Diagram: ΔD_t vs D_{t-1} (Ornstein-Uhlenbeck / Dickey-Fuller Fit)
const reversionPhaseOption = computed(() => {
  const mr = validationData.value?.meanReversion
  if (!mr || !mr.phaseScatterPoints || mr.phaseScatterPoints.length === 0) return {}

  return {
    backgroundColor: 'transparent',
    title: {
      text: 'Mean Reversion Phase Space',
      left: 10,
      top: 10,
      textStyle: { fontSize: 13, fontWeight: 'bold' }
    },
    tooltip: {
      trigger: 'item',
      formatter: (params: any) => {
        if (params.seriesType === 'scatter') {
          return `Prev Deviation D_{t-1}: ${(params.value[0] * 100)?.toFixed(2)}%<br/>Daily Change ΔD_t: ${(params.value[1] * 100)?.toFixed(2)}%`
        }
        return ''
      }
    },
    legend: {
      data: ['Daily Transition', 'OU Linear Fit'],
      top: 12,
      right: 15
    },
    grid: {
      left: 55,
      right: 25,
      top: 55,
      bottom: 45,
      containLabel: true
    },
    xAxis: {
      type: 'value',
      name: 'Lag Deviation D_{t-1}',
      nameLocation: 'middle',
      nameGap: 26,
      splitLine: { lineStyle: { type: 'dashed', opacity: 0.25 } },
      axisLabel: { formatter: (v: number) => `${(v * 100).toFixed(1)}%` }
    },
    yAxis: {
      type: 'value',
      name: 'Change ΔD_t',
      splitLine: { lineStyle: { type: 'dashed', opacity: 0.25 } },
      axisLabel: { formatter: (v: number) => `${(v * 100).toFixed(1)}%` }
    },
    series: [
      {
        name: 'Daily Transition',
        type: 'scatter',
        data: mr.phaseScatterPoints,
        symbolSize: 4,
        itemStyle: { color: 'rgba(32, 128, 240, 0.45)' },
        markLine: {
          symbol: 'none',
          lineStyle: { color: '#888', type: 'dashed', width: 1 },
          data: [{ xAxis: 0 }, { yAxis: 0 }]
        }
      },
      {
        name: 'OU Linear Fit',
        type: 'line',
        data: mr.phaseFitLine || [],
        symbol: 'none',
        lineStyle: { width: 2.5, color: '#e03131' },
        itemStyle: { color: '#e03131' }
      }
    ]
  }
})

// 3. Deviation Autocorrelation Decay vs Theoretical AR(1) / OU Curve
const deviationAcfOption = computed(() => {
  const mr = validationData.value?.meanReversion
  if (!mr || !mr.acfLags || mr.acfLags.length === 0) return {}

  return {
    backgroundColor: 'transparent',
    title: {
      text: 'Mispricing Autocorrelation Decay',
      left: 10,
      top: 10,
      textStyle: { fontSize: 13, fontWeight: 'bold' }
    },
    tooltip: {
      trigger: 'axis',
      formatter: (params: any) => {
        if (!params || params.length === 0) return ''
        let html = `<strong>Lag k = ${params[0].axisValue}</strong><br/>`
        params.forEach((p: any) => {
          html += `${p.seriesName}: ${Number(p.value).toFixed(4)}<br/>`
        })
        return html
      }
    },
    legend: {
      data: ['Empirical ACF', 'Theoretical OU Decay'],
      top: 12,
      right: 15
    },
    grid: {
      left: 55,
      right: 25,
      top: 55,
      bottom: 45,
      containLabel: true
    },
    xAxis: {
      type: 'category',
      name: 'Lag k (Days)',
      nameLocation: 'middle',
      nameGap: 26,
      data: mr.acfLags
    },
    yAxis: {
      type: 'value',
      name: 'Autocorrelation',
      min: (val: any) => Math.min(-0.2, Math.floor(val.min * 10) / 10),
      max: 1.0,
      splitLine: { lineStyle: { type: 'dashed', opacity: 0.25 } }
    },
    series: [
      {
        name: 'Empirical ACF',
        type: 'bar',
        data: mr.deviationAcf || [],
        itemStyle: { color: '#2080f0' },
        markLine: {
          symbol: 'none',
          lineStyle: { type: 'dashed', color: '#888' },
          data: [
            { yAxis: mr.acfUpperBand ?? 0.1, name: '+95% CI' },
            { yAxis: mr.acfLowerBand ?? -0.1, name: '-95% CI' },
            { yAxis: 0, lineStyle: { color: '#aaa', type: 'solid' } }
          ]
        }
      },
      {
        name: 'Theoretical OU Decay',
        type: 'line',
        data: mr.theoreticalOuAcf || [],
        smooth: true,
        symbolSize: 5,
        lineStyle: { width: 2.2, color: '#f59e0b' },
        itemStyle: { color: '#f59e0b' }
      }
    ]
  }
})

// 4. Extreme Mispricing Post-Event Convergence Profile
const mispricingConvergenceOption = computed(() => {
  const mr = validationData.value?.meanReversion
  if (!mr || !mr.eventHorizons || mr.eventHorizons.length === 0) return {}

  const overPct = (mr.overvaluedProfile || []).map((v: number) => Number((v * 100).toFixed(3)))
  const underPct = (mr.undervaluedProfile || []).map((v: number) => Number((v * 100).toFixed(3)))

  return {
    backgroundColor: 'transparent',
    title: {
      text: 'Extreme Mispricing Convergence Path',
      left: 10,
      top: 10,
      textStyle: { fontSize: 13, fontWeight: 'bold' }
    },
    tooltip: {
      trigger: 'axis',
      formatter: (params: any) => {
        if (!params || params.length === 0) return ''
        let html = `<strong>Horizon Day +${params[0].axisValue}</strong><br/>`
        params.forEach((p: any) => {
          const val = Number(p.value)
          const sign = val > 0 ? '+' : ''
          html += `${p.seriesName}: ${sign}${val.toFixed(2)}%<br/>`
        })
        return html
      }
    },
    legend: {
      data: ['After Overvaluation', 'After Undervaluation'],
      top: 12,
      right: 15
    },
    grid: {
      left: 55,
      right: 25,
      top: 55,
      bottom: 45,
      containLabel: true
    },
    xAxis: {
      type: 'category',
      name: 'Days After Mispricing Peak',
      nameLocation: 'middle',
      nameGap: 26,
      data: mr.eventHorizons.map((h: number) => `+${h}`)
    },
    yAxis: {
      type: 'value',
      name: 'Mean D_{t+h} %',
      scale: true,
      splitLine: { lineStyle: { type: 'dashed', opacity: 0.25 } },
      axisLabel: { formatter: (v: number) => `${v.toFixed(1)}%` }
    },
    series: [
      {
        name: 'After Overvaluation',
        type: 'line',
        data: overPct,
        smooth: true,
        symbolSize: 6,
        lineStyle: { width: 2.5, color: '#e03131' },
        itemStyle: { color: '#e03131' }
      },
      {
        name: 'After Undervaluation',
        type: 'line',
        data: underPct,
        smooth: true,
        symbolSize: 6,
        lineStyle: { width: 2.5, color: '#18a058' },
        itemStyle: { color: '#18a058' },
        markLine: {
          symbol: 'none',
          lineStyle: { color: '#999', type: 'dashed' },
          data: [{ yAxis: 0 }]
        }
      }
    ]
  }
})
</script>

<template>
  <div class="validation-container">
    <!-- Header Control Bar -->
    <NCard class="header-card" :bordered="false" size="small">
      <div class="header-wrapper">
        <div class="header-left">
          <NSpace align="center" size="small">
            <h2 class="title">Stylized Facts Validation</h2>
          </NSpace>
        </div>
        <div class="header-right">
          <NSpace align="center" size="medium">
            <NSelect
              v-model:value="activeModule"
              :options="moduleOptions"
              style="width: 240px;"
            />
            <NSelect
              v-model:value="selectedStockId"
              :options="stockSelectOptions"
              style="width: 240px;"
              placeholder="Select Asset Series"
            />
            <NSpace align="center" size="small">
              <NText depth="2" style="font-size: 13px;">From Day</NText>
              <NInputNumber
                v-model:value="startDay"
                :min="1"
                :max="Math.max(1, (endDay ?? maxValidationDays) - 5)"
                size="small"
                style="width: 88px;"
              />
              <NText depth="2" style="font-size: 13px;">To Day</NText>
              <NInputNumber
                :value="endDay ?? maxValidationDays"
                @update:value="(v: number | null) => { if (v !== null) endDay = v }"
                :min="Math.min(maxValidationDays, startDay + 5)"
                :max="maxValidationDays"
                size="small"
                style="width: 88px;"
              />
              <NButton size="small" secondary @click="resetDayRange">
                All Days
              </NButton>
            </NSpace>
            <NButton type="primary" secondary @click="loadData">
              <template #icon>
                <NIcon><RefreshOutline /></NIcon>
              </template>
              Refresh
            </NButton>
          </NSpace>
        </div>
      </div>
    </NCard>

    <!-- Main Content Container with Loading Spinner -->
    <NSpin :show="loading">
      <div class="content-body" style="min-height: 520px;">
        <!-- Overview Status Bar -->
        <NCard v-if="validationData" class="overview-bar" size="small" :bordered="false">
          <NSpace justify="space-between" align="center">
            <NSpace align="center" size="large">
              <span><strong>Target:</strong> {{ validationData.targetName }}</span>
              <span><strong>Total Days:</strong> {{ validationData.totalDays }}</span>
              <span><strong>Sample Size:</strong> {{ validationData.sampleSize }}</span>
            </NSpace>
            <NSpace align="center">
              <NButton
                v-if="activeModule === 'fat_tails'"
                size="small"
                secondary
                :type="logScaleDensity ? 'primary' : 'default'"
                @click="logScaleDensity = !logScaleDensity"
              >
                {{ logScaleDensity ? 'Log Scale Density: ON' : 'Log Scale Density: OFF' }}
              </NButton>
            </NSpace>
          </NSpace>
        </NCard>

        <!-- ========================================== -->
        <!-- MODULE 1: FAT TAILS VALIDATION             -->
        <!-- ========================================== -->
        <template v-if="activeModule === 'fat_tails'">
          <!-- Fat Tails KPI Card -->
          <NCard title="Part I: Fat Tails" :bordered="false" class="stat-card" style="margin-top: 14px;">
            <template #header-extra>
              <NTag
                :type="validationData?.fatTails?.isFatTail ? 'success' : 'warning'"
                round
                size="small"
              >
                {{ validationData?.fatTails?.isFatTail ? 'Fat Tails Confirmed' : 'Normal or Weak Tails' }}
              </NTag>
            </template>
            <NGrid :cols="7" :x-gap="12" :y-gap="12">
              <NGridItem>
                <NStatistic label="Excess Kurtosis">
                  <template #default>
                    <NText :type="validationData?.fatTails?.excessKurtosis > 0 ? 'success' : 'default'">
                      {{ validationData?.fatTails?.excessKurtosis?.toFixed(4) ?? '-' }}
                    </NText>
                  </template>
                </NStatistic>
              </NGridItem>
              <NGridItem>
                <NStatistic label="Jarque-Bera Stat">
                  {{ validationData?.fatTails?.jbStat?.toFixed(2) ?? '-' }}
                </NStatistic>
              </NGridItem>
              <NGridItem>
                <NStatistic label="JB Test p-value">
                  <template #default>
                    <NText :type="validationData?.fatTails?.jbPValue < 0.05 ? 'error' : 'default'">
                      {{ validationData?.fatTails?.jbPValue < 1e-4 ? '< 0.0001' : validationData?.fatTails?.jbPValue?.toFixed(4) ?? '-' }}
                    </NText>
                  </template>
                </NStatistic>
              </NGridItem>
              <NGridItem>
                <NStatistic label="Skewness">
                  {{ validationData?.fatTails?.skewness?.toFixed(4) ?? '-' }}
                </NStatistic>
              </NGridItem>
              <NGridItem>
                <NStatistic label="Mean Return">
                  {{ validationData?.fatTails?.mean?.toFixed(6) ?? '-' }}
                </NStatistic>
              </NGridItem>
              <NGridItem>
                <NStatistic label="Volatility">
                  {{ validationData?.fatTails?.stdDev?.toFixed(6) ?? '-' }}
                </NStatistic>
              </NGridItem>
              <NGridItem>
                <NStatistic label="Outliers">
                  <template #default>
                    <NText :type="validationData?.fatTails?.outlierCount > 0 ? 'warning' : 'default'">
                      {{ validationData?.fatTails?.outlierCount ?? 0 }}
                    </NText>
                  </template>
                </NStatistic>
              </NGridItem>
            </NGrid>
            <NDivider style="margin: 12px 0;" />
            <NAlert
              :type="validationData?.fatTails?.isFatTail ? 'success' : 'info'"
              :bordered="false"
              size="small"
            >
              {{ validationData?.fatTails?.verdict || 'Calculating statistics...' }}
            </NAlert>
          </NCard>

          <!-- Fat Tails 4 Visualizations (2x2 Grid) -->
          <NGrid :cols="24" :x-gap="16" :y-gap="16" style="margin-top: 16px;">
            <NGridItem :span="12">
              <NCard :bordered="false" class="chart-card">
                <VChart :option="qqPlotOption" autoresize style="height: 380px; width: 100%;" />
              </NCard>
            </NGridItem>
            <NGridItem :span="12">
              <NCard :bordered="false" class="chart-card">
                <VChart :option="densityPlotOption" autoresize style="height: 380px; width: 100%;" />
              </NCard>
            </NGridItem>
            <NGridItem :span="12">
              <NCard :bordered="false" class="chart-card">
                <VChart :option="tailCcdfOption" autoresize style="height: 380px; width: 100%;" />
              </NCard>
            </NGridItem>
            <NGridItem :span="12">
              <NCard :bordered="false" class="chart-card">
                <VChart :option="returnTimelineOption" autoresize style="height: 380px; width: 100%;" />
              </NCard>
            </NGridItem>
          </NGrid>
        </template>

        <!-- ========================================== -->
        <!-- MODULE 2: VOLATILITY CLUSTERING VALIDATION -->
        <!-- ========================================== -->
        <template v-else-if="activeModule === 'volatility_clustering'">
          <!-- Volatility Clustering KPI Card -->
          <NCard title="Part II: Volatility Clustering" :bordered="false" class="stat-card" style="margin-top: 14px;">
            <template #header-extra>
              <NTag
                :type="validationData?.volatilityClustering?.hasArchEffect ? 'success' : 'warning'"
                round
                size="small"
              >
                {{ validationData?.volatilityClustering?.hasArchEffect ? 'Clustering Confirmed' : 'No ARCH Effect' }}
              </NTag>
            </template>
            <NGrid :cols="6" :x-gap="12" :y-gap="12">
              <NGridItem>
                <NStatistic label="ARCH-LM Stat">
                  {{ validationData?.volatilityClustering?.archLmStat?.toFixed(2) ?? '-' }}
                </NStatistic>
              </NGridItem>
              <NGridItem>
                <NStatistic label="ARCH-LM p-value">
                  <template #default>
                    <NText :type="validationData?.volatilityClustering?.archLmPValue < 0.05 ? 'error' : 'default'">
                      {{ validationData?.volatilityClustering?.archLmPValue < 1e-4 ? '< 0.0001' : validationData?.volatilityClustering?.archLmPValue?.toFixed(4) ?? '-' }}
                    </NText>
                  </template>
                </NStatistic>
              </NGridItem>
              <NGridItem>
                <NStatistic label="ARCH Test Lags">
                  {{ validationData?.volatilityClustering?.archLags ?? '-' }}
                </NStatistic>
              </NGridItem>
              <NGridItem>
                <NStatistic label="Raw Return ACF1">
                  {{ validationData?.volatilityClustering?.rawReturnsAcf?.[0]?.toFixed(4) ?? '-' }}
                </NStatistic>
              </NGridItem>
              <NGridItem>
                <NStatistic label="Absolute ACF1">
                  <template #default>
                    <NText type="success">
                      {{ validationData?.volatilityClustering?.absReturnsAcf?.[0]?.toFixed(4) ?? '-' }}
                    </NText>
                  </template>
                </NStatistic>
              </NGridItem>
              <NGridItem>
                <NStatistic label="95% CI Band">
                  ±{{ validationData?.volatilityClustering?.upperConfidenceBand?.toFixed(4) ?? '-' }}
                </NStatistic>
              </NGridItem>
            </NGrid>
            <NDivider style="margin: 12px 0;" />
            <NAlert
              :type="validationData?.volatilityClustering?.hasArchEffect ? 'success' : 'info'"
              :bordered="false"
              size="small"
            >
              {{ validationData?.volatilityClustering?.verdict || 'Calculating statistics...' }}
            </NAlert>
          </NCard>

          <!-- Volatility Clustering 4 Visualizations (2x2 Grid) -->
          <NGrid :cols="24" :x-gap="16" :y-gap="16" style="margin-top: 16px;">
            <NGridItem :span="12">
              <NCard :bordered="false" class="chart-card">
                <VChart :option="rawAcfOption" autoresize style="height: 380px; width: 100%;" />
              </NCard>
            </NGridItem>
            <NGridItem :span="12">
              <NCard :bordered="false" class="chart-card">
                <VChart :option="absAcfOption" autoresize style="height: 380px; width: 100%;" />
              </NCard>
            </NGridItem>
            <NGridItem :span="12">
              <NCard :bordered="false" class="chart-card">
                <VChart :option="volTimelineOption" autoresize style="height: 380px; width: 100%;" />
              </NCard>
            </NGridItem>
            <NGridItem :span="12">
              <NCard :bordered="false" class="chart-card">
                <VChart :option="archScatterOption" autoresize style="height: 380px; width: 100%;" />
              </NCard>
            </NGridItem>
          </NGrid>
        </template>

        <!-- ========================================== -->
        <!-- MODULE 3: LEVERAGE EFFECT VALIDATION       -->
        <!-- ========================================== -->
        <template v-else-if="activeModule === 'leverage_effect'">
          <!-- Leverage Effect KPI Card -->
          <NCard title="Part III: Leverage Effect" :bordered="false" class="stat-card" style="margin-top: 14px;">
            <template #header-extra>
              <NTag
                :type="validationData?.leverageEffect?.hasLeverageEffect ? 'success' : 'warning'"
                round
                size="small"
              >
                {{ validationData?.leverageEffect?.hasLeverageEffect ? 'Leverage Effect Confirmed' : 'Symmetric Volatility' }}
              </NTag>
            </template>
            <NGrid :cols="6" :x-gap="12" :y-gap="12">
              <NGridItem>
                <NStatistic label="Lag-1 Leverage">
                  <template #default>
                    <NText :type="validationData?.leverageEffect?.lag1Correlation < 0 ? 'success' : 'default'">
                      {{ validationData?.leverageEffect?.lag1Correlation?.toFixed(4) ?? '-' }}
                    </NText>
                  </template>
                </NStatistic>
              </NGridItem>
              <NGridItem>
                <NStatistic label="Asymmetry Gamma">
                  <template #default>
                    <NText :type="validationData?.leverageEffect?.asymmetricGamma > 0 ? 'success' : 'default'">
                      {{ validationData?.leverageEffect?.asymmetricGamma?.toFixed(4) ?? '-' }}
                    </NText>
                  </template>
                </NStatistic>
              </NGridItem>
              <NGridItem>
                <NStatistic label="Gamma Test p-value">
                  <template #default>
                    <NText :type="validationData?.leverageEffect?.gammaPValue < 0.05 ? 'error' : 'default'">
                      {{ validationData?.leverageEffect?.gammaPValue < 1e-4 ? '< 0.0001' : validationData?.leverageEffect?.gammaPValue?.toFixed(4) ?? '-' }}
                    </NText>
                  </template>
                </NStatistic>
              </NGridItem>
              <NGridItem>
                <NStatistic label="Drop-to-Rise Vol Ratio">
                  <template #default>
                    <NText :type="validationData?.leverageEffect?.volatilityAsymmetryRatio > 1.2 ? 'success' : 'default'">
                      {{ validationData?.leverageEffect?.volatilityAsymmetryRatio !== undefined ? `${validationData.leverageEffect.volatilityAsymmetryRatio.toFixed(2)}x` : '-' }}
                    </NText>
                  </template>
                </NStatistic>
              </NGridItem>
              <NGridItem>
                <NStatistic label="Min Forward Corr">
                  {{ validationData?.leverageEffect?.minForwardCorrelation !== undefined ? `${validationData.leverageEffect.minForwardCorrelation.toFixed(4)} @ τ=${validationData.leverageEffect.minForwardLag}` : '-' }}
                </NStatistic>
              </NGridItem>
              <NGridItem>
                <NStatistic label="Decay Half-Life">
                  {{ validationData?.leverageEffect?.decayHalfLifeDays >= 0 ? `${validationData.leverageEffect.decayHalfLifeDays.toFixed(1)} Days` : 'N/A' }}
                </NStatistic>
              </NGridItem>
            </NGrid>
            <NDivider style="margin: 12px 0;" />
            <NAlert
              :type="validationData?.leverageEffect?.hasLeverageEffect ? 'success' : 'info'"
              :bordered="false"
              size="small"
            >
              {{ validationData?.leverageEffect?.verdict || 'Calculating statistics...' }}
            </NAlert>
          </NCard>

          <!-- Leverage Effect 4 Visualizations (2x2 Grid) -->
          <NGrid :cols="24" :x-gap="16" :y-gap="16" style="margin-top: 16px;">
            <NGridItem :span="12">
              <NCard :bordered="false" class="chart-card">
                <VChart :option="leadLagLeverageOption" autoresize style="height: 380px; width: 100%;" />
              </NCard>
            </NGridItem>
            <NGridItem :span="12">
              <NCard :bordered="false" class="chart-card">
                <VChart :option="newsImpactCurveOption" autoresize style="height: 380px; width: 100%;" />
              </NCard>
            </NGridItem>
            <NGridItem :span="12">
              <NCard :bordered="false" class="chart-card">
                <VChart :option="postShockProfileOption" autoresize style="height: 380px; width: 100%;" />
              </NCard>
            </NGridItem>
            <NGridItem :span="12">
              <NCard :bordered="false" class="chart-card">
                <VChart :option="normalizedLeverageOption" autoresize style="height: 380px; width: 100%;" />
              </NCard>
            </NGridItem>
          </NGrid>
        </template>

        <!-- ==================== Part IV: Fundamental Mean Reversion ==================== -->
        <template v-else-if="activeModule === 'mean_reversion'">
          <NCard
            :bordered="false"
            class="stat-card"
            title="Part IV: Fundamental Mean Reversion (Deviation D_t = (P_t - F_t) / F_t)"
          >
            <template #header-extra>
              <NTag
                :type="validationData?.meanReversion?.hasMeanReversion ? 'success' : 'warning'"
                size="medium"
                round
              >
                {{ validationData?.meanReversion?.hasMeanReversion ? 'Mean Reversion Confirmed' : 'No Significant Reversion' }}
              </NTag>
            </template>
            <NGrid :cols="6" :x-gap="12" :y-gap="12">
              <NGridItem>
                <NStatistic label="ADF t-statistic">
                  <template #default>
                    <NText :type="validationData?.meanReversion?.adfStat < validationData?.meanReversion?.adfCritical5Pct ? 'success' : 'default'">
                      {{ validationData?.meanReversion?.adfStat?.toFixed(3) ?? '-' }}
                    </NText>
                  </template>
                </NStatistic>
              </NGridItem>
              <NGridItem>
                <NStatistic label="AR(1) Persistence φ">
                  <template #default>
                    <NText :type="validationData?.meanReversion?.ar1Phi > 0 && validationData?.meanReversion?.ar1Phi < 1 ? 'success' : 'default'">
                      {{ validationData?.meanReversion?.ar1Phi?.toFixed(4) ?? '-' }}
                    </NText>
                  </template>
                </NStatistic>
              </NGridItem>
              <NGridItem>
                <NStatistic label="Reversion Half-Life">
                  {{ validationData?.meanReversion?.halfLifeDays >= 0 ? `${validationData.meanReversion.halfLifeDays.toFixed(1)} Days` : 'N/A' }}
                </NStatistic>
              </NGridItem>
              <NGridItem>
                <NStatistic label="Mean Deviation D_t">
                  {{ validationData?.meanReversion?.meanDeviation !== undefined ? `${(validationData.meanReversion.meanDeviation * 100).toFixed(2)}%` : '-' }}
                </NStatistic>
              </NGridItem>
              <NGridItem>
                <NStatistic label="10d Convergence">
                  <template #default>
                    <NText :type="validationData?.meanReversion?.convergenceRatio10d > 0.15 ? 'success' : 'default'">
                      {{ validationData?.meanReversion?.convergenceRatio10d !== undefined ? `${(validationData.meanReversion.convergenceRatio10d * 100).toFixed(1)}%` : '-' }}
                    </NText>
                  </template>
                </NStatistic>
              </NGridItem>
              <NGridItem>
                <NStatistic label="Reversion Speed -γ">
                  {{ validationData?.meanReversion?.reversionSpeed?.toFixed(4) ?? '-' }}
                </NStatistic>
              </NGridItem>
            </NGrid>
            <NDivider style="margin: 12px 0;" />
            <NAlert
              :type="validationData?.meanReversion?.hasMeanReversion ? 'success' : 'info'"
              :bordered="false"
              size="small"
            >
              {{ validationData?.meanReversion?.verdict || 'Calculating statistics...' }}
            </NAlert>
          </NCard>

          <!-- Mean Reversion 4 Visualizations (2x2 Grid) -->
          <NGrid :cols="24" :x-gap="16" :y-gap="16" style="margin-top: 16px;">
            <NGridItem :span="12">
              <NCard :bordered="false" class="chart-card">
                <VChart :option="priceVsFundamentalOption" autoresize style="height: 380px; width: 100%;" />
              </NCard>
            </NGridItem>
            <NGridItem :span="12">
              <NCard :bordered="false" class="chart-card">
                <VChart :option="reversionPhaseOption" autoresize style="height: 380px; width: 100%;" />
              </NCard>
            </NGridItem>
            <NGridItem :span="12">
              <NCard :bordered="false" class="chart-card">
                <VChart :option="deviationAcfOption" autoresize style="height: 380px; width: 100%;" />
              </NCard>
            </NGridItem>
            <NGridItem :span="12">
              <NCard :bordered="false" class="chart-card">
                <VChart :option="mispricingConvergenceOption" autoresize style="height: 380px; width: 100%;" />
              </NCard>
            </NGridItem>
          </NGrid>
        </template>
      </div>
    </NSpin>
  </div>
</template>

<style scoped>
.validation-container {
  padding: 16px;
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.header-card {
  border-radius: 8px;
}

.header-wrapper {
  display: flex;
  justify-content: space-between;
  align-items: center;
  flex-wrap: wrap;
  gap: 12px;
}

.header-left {
  display: flex;
  align-items: center;
}

.title {
  margin: 0;
  font-size: 18px;
  font-weight: 600;
}

.overview-bar {
  border-radius: 8px;
  background-color: var(--n-color);
  margin-top: 14px;
}

.stat-card {
  border-radius: 8px;
}

.chart-card {
  border-radius: 8px;
}
</style>
