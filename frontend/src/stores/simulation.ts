import { defineStore } from 'pinia'
import { ref, computed } from 'vue'
import axios from 'axios'
import { simulationApi, marketApi } from '@/services/api'

export interface SimulationFile {
    name: string
    path: string
    lastModified: number
    size: number
    days?: number
    numAgents?: number
    durationMs?: number
    peakCpuLoad?: number
    peakHeapMemoryMb?: number
    peakProcessMemoryMb?: number
}

export interface SimulationEventItem {
    eventId?: string
    id?: number
    day: number
    eventType: string
    eventCategory?: string
    subtype?: string
    source?: string
    value?: number
    magnitude?: number
    halfLifeDays?: number
    targetSector?: string
    targetTraderId?: number
    dayReturn?: number
    threshold?: number
    description?: string
    executed?: boolean
    status?: string
    [key: string]: any
}

export interface SimulationMetaInfo {
    id?: number
    seed?: number
    startTime?: string
    endTime?: string
    scenarioName?: string
    numStocks?: number
    numAgents?: number
    simulationDays?: number
    stepsPerDay?: number
    durationMs?: number
    processCpuTimeMs?: number
    peakCpuLoad?: number
    avgCpuLoad?: number
    peakHeapMemoryMb?: number
    peakProcessMemoryMb?: number
    availableProcessors?: number
}

export const useSimulationStore = defineStore('simulation', () => {
    // State
    const simulations = ref<SimulationFile[]>([])
    const currentSimulation = ref<string | null>(null)
    const currentDay = ref<number>(1)
    const totalDays = ref<number>(100)
    const simulationMeta = ref<SimulationMetaInfo | null>(null)
    const simulationConfig = ref<Record<string, any> | null>(null)
    const simulationEvents = ref<SimulationEventItem[]>([])
    const loading = ref<boolean>(false)
    const error = ref<string | null>(null)

    // Getters
    const isConnected = computed(() => currentSimulation.value !== null)

    const currentSimulationInfo = computed(() => {
        if (!currentSimulation.value) return null
        return simulations.value.find(s => s.name === currentSimulation.value)
    })

    const executedEvents = computed(() =>
        simulationEvents.value.filter(e => e.executed !== false)
    )

    // Actions
    async function fetchSimulations() {
        loading.value = true
        error.value = null
        try {
            const data = await simulationApi.listSimulations()
            simulations.value = data as unknown as SimulationFile[]
        } catch (e: any) {
            if (axios.isCancel(e)) {
                return
            }
            error.value = e.message || 'Failed to fetch simulations'
            console.error('Failed to fetch simulations:', e)
        } finally {
            loading.value = false
        }
    }

    async function selectSimulation(fileName: string) {
        loading.value = true
        error.value = null
        try {
            currentSimulation.value = fileName

            // Get total days and full simulation metadata/config/events
            const [daysRes, infoRes] = await Promise.allSettled([
                marketApi.getTotalDays(fileName),
                simulationApi.getSimulationInfo(fileName)
            ])

            if (daysRes.status === 'fulfilled') {
                const daysData = daysRes.value as unknown as { totalDays: number }
                totalDays.value = daysData.totalDays || 100
            } else {
                totalDays.value = 100
            }
            currentDay.value = 1

            if (infoRes.status === 'fulfilled') {
                const infoData = infoRes.value as unknown as {
                    meta?: SimulationMetaInfo | null
                    config?: Record<string, any> | null
                    events?: SimulationEventItem[]
                }
                simulationMeta.value = infoData.meta || null
                simulationConfig.value = infoData.config || null
                simulationEvents.value = infoData.events || []
            } else {
                simulationMeta.value = null
                simulationConfig.value = null
                simulationEvents.value = []
            }
        } catch (e: any) {
            if (axios.isCancel(e)) {
                return
            }
            error.value = e.message || 'Failed to connect to simulation'
            currentSimulation.value = null
            console.error('Failed to select simulation:', e)
        } finally {
            loading.value = false
        }
    }

    function setDay(day: number) {
        if (day >= 1 && day <= totalDays.value) {
            currentDay.value = day
        }
    }

    function disconnect() {
        currentSimulation.value = null
        currentDay.value = 1
        totalDays.value = 100
        simulationMeta.value = null
        simulationConfig.value = null
        simulationEvents.value = []
    }

    async function switchToSimulation(fileName: string) {
        await fetchSimulations()
        // If fileName doesn't end with .db, append it or find matching name
        let target = fileName
        if (!target.endsWith('.db')) {
            target = target + '.db'
        }
        await selectSimulation(target)
    }

    return {
        // State
        simulations,
        currentSimulation,
        currentDay,
        totalDays,
        simulationMeta,
        simulationConfig,
        simulationEvents,
        loading,
        error,
        // Getters
        isConnected,
        currentSimulationInfo,
        executedEvents,
        // Actions
        fetchSimulations,
        selectSimulation,
        switchToSimulation,
        setDay,
        disconnect
    }
})
