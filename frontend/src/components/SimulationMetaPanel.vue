<script setup lang="ts">
import { computed, h } from 'vue'
import {
  NCard,
  NCollapse,
  NCollapseItem,
  NTabs,
  NTabPane,
  NDataTable,
  NDescriptions,
  NDescriptionsItem,
  NTag,
  NSpace,
  NAlert,
  NEmpty
} from 'naive-ui'
import type { SimulationEventItem, SimulationMetaInfo } from '@/stores/simulation'
import {
  getEventCategory,
  getEventColor,
  formatEventParamSummary
} from '@/utils/eventMarkers'

const props = withDefaults(defineProps<{
  meta: SimulationMetaInfo | null
  config: Record<string, any> | null
  events: SimulationEventItem[]
  title?: string
}>(), {
  title: 'Simulation Metadata & Events'
})

const executedCount = computed(() =>
  props.events.filter(e => e.executed !== false).length
)

const pendingCount = computed(() =>
  props.events.filter(e => e.executed === false).length
)

function fmtPct(v: any, digits = 2): string {
  if (v === null || v === undefined || isNaN(Number(v))) return '-'
  return (Number(v) * 100).toFixed(digits) + '%'
}

function fmtNum(v: any, digits = 2): string {
  if (v === null || v === undefined || isNaN(Number(v))) return '-'
  const num = Number(v)
  if (Math.abs(num) >= 1e9) return (num / 1e9).toFixed(2) + ' B'
  if (Math.abs(num) >= 1e6) return (num / 1e6).toFixed(2) + ' M'
  if (Math.abs(num) >= 1e3 && !Number.isInteger(num)) return num.toFixed(digits)
  return Number.isInteger(num) ? String(num) : num.toFixed(digits)
}

function fmtRaw(v: any): string {
  if (v === null || v === undefined || v === '') return '-'
  if (typeof v === 'boolean') return v ? 'Enabled' : 'Disabled'
  return String(v)
}

function fmtDuration(ms: any): string {
  if (ms === null || ms === undefined || isNaN(Number(ms)) || Number(ms) <= 0) return '-'
  const totalSec = Number(ms) / 1000
  if (totalSec < 60) return `${totalSec.toFixed(2)} s`
  const mins = Math.floor(totalSec / 60)
  const secs = (totalSec % 60).toFixed(1)
  return `${mins}m ${secs}s`
}

function fmtMb(mb: any): string {
  if (mb === null || mb === undefined || isNaN(Number(mb)) || Number(mb) <= 0) return '-'
  const val = Number(mb)
  if (val >= 1024) return `${(val / 1024).toFixed(2)} GB`
  return `${val.toFixed(1)} MB`
}

const eventColumns = [
  { title: 'Day', key: 'day', width: 70, sorter: (a: any, b: any) => a.day - b.day },
  {
    title: 'Source',
    key: 'source',
    width: 100,
    render: (row: SimulationEventItem) => {
      const src = row.source || 'SYSTEM'
      const type = src === 'MANUAL' ? 'info' : src === 'SCENARIO' ? 'warning' : 'default'
      return h(NTag, { size: 'small', type, bordered: false }, { default: () => src })
    }
  },
  {
    title: 'Category',
    key: 'category',
    width: 130,
    render: (row: SimulationEventItem) => {
      const cat = getEventCategory(row)
      const color = getEventColor(cat)
      return h(
        NTag,
        {
          size: 'small',
          style: { backgroundColor: `${color}22`, color, borderColor: color }
        },
        { default: () => cat }
      )
    }
  },
  {
    title: 'Subtype',
    key: 'subtype',
    width: 170,
    render: (row: SimulationEventItem) =>
      row.subtype || row.policyType || row.shockType || row.eventType || '-'
  },
  {
    title: 'Parameters',
    key: 'params',
    width: 210,
    render: (row: SimulationEventItem) => formatEventParamSummary(row)
  },
  {
    title: 'Status',
    key: 'status',
    width: 100,
    render: (row: SimulationEventItem) => {
      const isExec = row.executed !== false
      return h(
        NTag,
        { size: 'small', type: isExec ? 'success' : 'default' },
        { default: () => (isExec ? 'EXECUTED' : 'PENDING') }
      )
    }
  },
  {
    title: 'Description',
    key: 'description',
    ellipsis: { tooltip: true }
  }
]

interface ConfigItem {
  label: string
  value: string
}

interface ConfigGroup {
  title: string
  items: ConfigItem[]
}

const configGroups = computed<ConfigGroup[]>(() => {
  const c = props.config
  if (!c) return []

  return [
    {
      title: '0. Process Execution & Resource Telemetry',
      items: [
        { label: 'Total Wall Time', value: fmtDuration(props.meta?.durationMs) },
        { label: 'Process CPU Time', value: fmtDuration(props.meta?.processCpuTimeMs) },
        { label: 'Peak Process CPU', value: props.meta?.peakCpuLoad !== undefined && props.meta?.peakCpuLoad !== null ? `${Number(props.meta.peakCpuLoad).toFixed(1)}%` : '-' },
        { label: 'Avg Process CPU', value: props.meta?.avgCpuLoad !== undefined && props.meta?.avgCpuLoad !== null ? `${Number(props.meta.avgCpuLoad).toFixed(1)}%` : '-' },
        { label: 'Peak Heap Memory', value: fmtMb(props.meta?.peakHeapMemoryMb) },
        { label: 'Peak Process Memory', value: fmtMb(props.meta?.peakProcessMemoryMb) },
        { label: 'Logical CPU Cores', value: fmtRaw(props.meta?.availableProcessors) },
        { label: 'Start Time', value: fmtRaw(props.meta?.startTime) },
        { label: 'End Time', value: fmtRaw(props.meta?.endTime) }
      ]
    },
    {
      title: '1. Market & Runtime',
      items: [
        { label: 'Simulation Name', value: fmtRaw(c.simulationName) },
        { label: 'Scenario', value: fmtRaw(c.scenarioName ?? props.meta?.scenarioName) },
        { label: 'Seed', value: fmtRaw(c.seed ?? props.meta?.seed) },
        { label: 'Num Stocks', value: fmtRaw(c.numStocks ?? props.meta?.numStocks) },
        { label: 'Simulation Days', value: fmtRaw(c.simulationDays ?? props.meta?.simulationDays) },
        { label: 'Steps per Day', value: fmtRaw(c.stepsPerDay ?? props.meta?.stepsPerDay) },
        { label: 'Index Base', value: fmtNum(c.indexBase) },
        { label: 'Step Delay', value: `${fmtRaw(c.stepDelay)} ms` }
      ]
    },
    {
      title: '2. Economy & Agent Population',
      items: [
        { label: 'Total Capital Pool', value: fmtNum(c.totalCapitalPool) },
        { label: 'Total Agents', value: fmtRaw(c.totalAgents ?? props.meta?.numAgents) },
        { label: 'Social Pool Ratio', value: fmtPct(c.socialPoolRatio) },
        { label: 'Institutional Ratio', value: fmtPct(c.institutionalRatio) },
        { label: 'Inst Capital Ratio', value: fmtPct(c.institutionalCapitalRatio) },
        { label: 'Retail Sub-Ratio', value: fmtPct(c.retailSubRatio) },
        { label: 'Noise Sub-Ratio', value: fmtPct(c.noiseSubRatio) },
        { label: 'Retail Capital Sub-Ratio', value: fmtPct(c.retailCapitalSubRatio) },
        { label: 'Inst Invest Ratio', value: fmtPct(c.instInvestRatio) },
        { label: 'Retail Invest Ratio', value: fmtPct(c.retailInvestRatio) },
        { label: 'Noise Invest Ratio', value: fmtPct(c.noiseInvestRatio) },
        { label: 'Mutation Rate', value: fmtPct(c.agentMutationRate) },
        { label: 'Mutation StdDev', value: fmtNum(c.agentMutationStdDev, 3) }
      ]
    },
    {
      title: '3. Initial Policy & Leverage Risk',
      items: [
        { label: 'Price Limit Ratio', value: fmtPct(c.priceLimitRatio) },
        { label: 'Circuit Breaker Threshold', value: Number(c.circuitBreakerThreshold) <= 0 ? 'Disabled' : fmtPct(c.circuitBreakerThreshold) },
        { label: 'Max Leverage Ratio', value: fmtNum(c.maxLeverageRatio) + 'x' },
        { label: 'Settlement Rule', value: c.settlementDays !== undefined ? `T+${c.settlementDays}` : '-' },
        { label: 'Margin Call Ratio', value: fmtPct(c.leverageMarginCallRatio) },
        { label: 'Daily Interest Rate', value: fmtPct(c.leverageInterestRateDaily, 4) },
        { label: 'Leverage Request Prob', value: fmtPct(c.leverageRequestProb) }
      ]
    },
    {
      title: '4. Valuation & Sector Multipliers',
      items: [
        { label: 'PB Multiplier', value: fmtNum(c.pbMultiplier) },
        { label: 'PE Multiplier', value: fmtNum(c.peMultiplier) },
        { label: 'Tech Bonus', value: fmtNum(c.sectorBonusTech) },
        { label: 'Healthcare Bonus', value: fmtNum(c.sectorBonusHealthcare) },
        { label: 'Consumer Bonus', value: fmtNum(c.sectorBonusConsumer) },
        { label: 'Finance Bonus', value: fmtNum(c.sectorBonusFinance) },
        { label: 'Industry Bonus', value: fmtNum(c.sectorBonusIndustry) },
        { label: 'Energy Bonus', value: fmtNum(c.sectorBonusEnergy) }
      ]
    },
    {
      title: '5. Institutional Valuation & Frequency',
      items: [
        { label: 'Fund Weight', value: fmtPct(c.valFundWeightInst) },
        { label: 'Social Weight', value: fmtPct(c.valSocialWeightInst) },
        { label: 'Trend Weight', value: fmtPct(c.valTrendWeightInst) },
        { label: 'Noise StdDev', value: fmtNum(c.valNoiseStdDevInst, 4) },
        { label: 'Lookback Days', value: fmtRaw(c.valLookbackDaysInst) },
        { label: 'Cooldown Days', value: `${fmtRaw(c.valTradeIntervalMinInst)} - ${fmtRaw(c.valTradeIntervalMaxInst)}` },
        { label: 'Daily Scan Ratio', value: fmtPct(c.valDailyScanRatioInst) },
        { label: 'Max Concentration', value: fmtPct(c.valMaxConcentrationInst) }
      ]
    },
    {
      title: '6. Retail Valuation & Frequency',
      items: [
        { label: 'Fund Weight', value: fmtPct(c.valFundWeightRetail) },
        { label: 'Social Weight', value: fmtPct(c.valSocialWeightRetail) },
        { label: 'Trend Weight', value: fmtPct(c.valTrendWeightRetail) },
        { label: 'Noise StdDev', value: fmtNum(c.valNoiseStdDevRetail, 4) },
        { label: 'Lookback Days', value: fmtRaw(c.valLookbackDaysRetail) },
        { label: 'Cooldown Days', value: `${fmtRaw(c.valTradeIntervalMinRetail)} - ${fmtRaw(c.valTradeIntervalMaxRetail)}` },
        { label: 'Daily Scan Ratio', value: fmtPct(c.valDailyScanRatioRetail) },
        { label: 'Max Concentration', value: fmtPct(c.valMaxConcentrationRetail) }
      ]
    },
    {
      title: '7. Noise Trader Valuation & Frequency',
      items: [
        { label: 'Fund Weight', value: fmtPct(c.valFundWeightNoise) },
        { label: 'Social Weight', value: fmtPct(c.valSocialWeightNoise) },
        { label: 'Trend Weight', value: fmtPct(c.valTrendWeightNoise) },
        { label: 'Noise StdDev', value: fmtNum(c.valNoiseStdDevNoise, 4) },
        { label: 'Lookback Days', value: fmtRaw(c.valLookbackDaysNoise) },
        { label: 'Cooldown Days', value: `${fmtRaw(c.valTradeIntervalMinNoise)} - ${fmtRaw(c.valTradeIntervalMaxNoise)}` },
        { label: 'Daily Scan Ratio', value: fmtPct(c.valDailyScanRatioNoise) },
        { label: 'Max Concentration', value: fmtPct(c.valMaxConcentrationNoise) }
      ]
    },
    {
      title: '8. Social Network & Reputation',
      items: [
        { label: 'Social Top-K', value: fmtRaw(c.socialTopK) },
        { label: 'Inst Neighbors', value: fmtRaw(c.socialInstNeighborsCount) },
        { label: 'Peer Neighbors', value: fmtRaw(c.socialPeerNeighborsCount) },
        { label: 'Inst Influence Ratio', value: fmtPct(c.socialInstInfluenceRatio) },
        { label: 'Softmax Temperature', value: fmtNum(c.socialSoftmaxTemperature, 4) },
        { label: 'Min Weight Floor', value: fmtNum(c.socialMinWeightFloor, 4) },
        { label: 'Alpha EMA Lambda', value: fmtNum(c.socialAlphaEmaLambda, 3) },
        { label: 'Variance EMA Lambda', value: fmtNum(c.socialVarianceEmaLambda, 3) },
        { label: 'Reputation Warmup Days', value: fmtRaw(c.socialReputationWarmupDays) },
        { label: 'Reputation Scale Kappa', value: fmtNum(c.socialReputationScaleKappa, 3) },
        { label: 'Sensitivity Beta', value: fmtNum(c.socialSensitivityBeta, 3) },
        { label: 'Rebuild Interval Days', value: fmtRaw(c.socialRebuildInterval) }
      ]
    },
    {
      title: '9. Data Logging',
      items: [
        { label: 'Log Trades', value: fmtRaw(c.logTrades) },
        { label: 'Log Holdings Delta', value: fmtRaw(c.logHoldingsDelta) },
        { label: 'Log Agent Daily', value: fmtRaw(c.logAgentDaily) },
        { label: 'Log Sample Interval', value: fmtRaw(c.logSampleInterval) },
        { label: 'Snapshot Interval Days', value: fmtRaw(c.holdingsSnapshotInterval) }
      ]
    }
  ]
})
</script>

<template>
  <NCard size="small" style="margin-bottom: 24px">
    <template #header>
      <NSpace align="center" justify="space-between">
        <span>{{ title }}</span>
        <NSpace size="small">
          <NTag v-if="meta?.scenarioName || config?.scenarioName" type="info" size="small">
            Scenario: {{ config?.scenarioName || meta?.scenarioName }}
          </NTag>
          <NTag v-if="meta?.seed !== undefined" size="small" :bordered="false">
            Seed: {{ meta.seed }}
          </NTag>
          <NTag v-if="meta?.numAgents !== undefined" size="small" :bordered="false">
            Agents: {{ meta.numAgents }}
          </NTag>
          <NTag v-if="meta?.numStocks !== undefined" size="small" :bordered="false">
            Stocks: {{ meta.numStocks }}
          </NTag>
          <NTag v-if="meta?.simulationDays !== undefined" size="small" :bordered="false">
            Days: {{ meta.simulationDays }}
          </NTag>
          <NTag
            :type="executedCount > 0 ? 'warning' : 'default'"
            size="small"
          >
            {{ executedCount }} Executed · {{ pendingCount }} Pending
          </NTag>
        </NSpace>
      </NSpace>
    </template>

    <NCollapse>
      <NCollapseItem title="View Parameters & Events" name="details">
        <NTabs type="line" animated>
          <NTabPane name="events" :tab="`Events · ${events.length}`">
            <NDataTable
              v-if="events.length > 0"
              :columns="eventColumns"
              :data="events"
              :bordered="false"
              size="small"
              :pagination="{ pageSize: 10 }"
            />
            <NEmpty v-else description="No scenario, policy, or shock events recorded in this database." />
          </NTabPane>

          <NTabPane name="config" tab="Run Configuration">
            <template v-if="config">
              <div style="display: flex; flex-direction: column; gap: 16px;">
                <div v-for="group in configGroups" :key="group.title">
                  <div style="font-weight: 600; margin-bottom: 8px; opacity: 0.9;">
                    {{ group.title }}
                  </div>
                  <NDescriptions bordered size="small" :column="4" label-placement="left">
                    <NDescriptionsItem
                      v-for="item in group.items"
                      :key="item.label"
                      :label="item.label"
                    >
                      {{ item.value }}
                    </NDescriptionsItem>
                  </NDescriptions>
                </div>
              </div>
            </template>
            <NAlert v-else type="info" title="Legacy Database">
              This database file does not contain full serialized run configuration (`config_json`). Basic metadata:
              Scenario={{ meta?.scenarioName || '-' }}, Seed={{ meta?.seed ?? '-' }},
              Stocks={{ meta?.numStocks ?? '-' }}, Agents={{ meta?.numAgents ?? '-' }},
              Days={{ meta?.simulationDays ?? '-' }}, Steps/Day={{ meta?.stepsPerDay ?? '-' }}.
            </NAlert>
          </NTabPane>
        </NTabs>
      </NCollapseItem>
    </NCollapse>
  </NCard>
</template>
