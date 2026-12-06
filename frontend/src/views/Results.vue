<script setup lang="ts">
import { ref, onMounted, h } from 'vue'
import { 
  NCard, 
  NDataTable, 
  NButton, 
  NSpace, 
  NIcon, 
  NText, 
  NModal, 
  NInput,
  useMessage,
  useDialog
} from 'naive-ui'
import { 
  Refresh, 
  TrashOutline, 
  CreateOutline
} from '@vicons/ionicons5'
import { simulationApi } from '@/services/api'
import { useSimulationStore } from '@/stores/simulation'
import { formatFileSize } from '@/utils/format'

const message = useMessage()
const dialog = useDialog()
const store = useSimulationStore()

// State
const loading = ref(false)
const simulationResults = ref<any[]>([])

// Rename State
const showRenameModal = ref(false)
const renameValue = ref('')
const currentRenameName = ref('')

function fmtDurationMs(ms: any): string {
  if (ms === null || ms === undefined || isNaN(Number(ms)) || Number(ms) <= 0) return '-'
  const totalSec = Number(ms) / 1000
  if (totalSec < 60) return `${totalSec.toFixed(2)} s`
  const mins = Math.floor(totalSec / 60)
  const secs = (totalSec % 60).toFixed(1)
  return `${mins}m ${secs}s`
}

// Columns
const columns = [
  { 
    title: 'Name', 
    key: 'name',
    sorter: 'default'
  },
  {
    title: 'Agents',
    key: 'numAgents',
    width: 100,
    sorter: (row1: any, row2: any) => (row1.numAgents || 0) - (row2.numAgents || 0),
    render: (row: any) => row.numAgents ? row.numAgents.toLocaleString() : '-'
  },
  { 
    title: 'Days', 
    key: 'days',
    width: 100,
    sorter: (row1: any, row2: any) => (row1.days || 0) - (row2.days || 0),
    render: (row: any) => `${row.days || 0} Days`
  },
  {
    title: 'Duration',
    key: 'durationMs',
    width: 110,
    sorter: (row1: any, row2: any) => (row1.durationMs || 0) - (row2.durationMs || 0),
    render: (row: any) => fmtDurationMs(row.durationMs)
  },
  {
    title: 'Peak CPU',
    key: 'peakCpuLoad',
    width: 105,
    sorter: (row1: any, row2: any) => (row1.peakCpuLoad || 0) - (row2.peakCpuLoad || 0),
    render: (row: any) => row.peakCpuLoad > 0 ? `${Number(row.peakCpuLoad).toFixed(1)}%` : '-'
  },
  {
    title: 'Peak Mem',
    key: 'peakProcessMemoryMb',
    width: 115,
    sorter: (row1: any, row2: any) => (row1.peakProcessMemoryMb || 0) - (row2.peakProcessMemoryMb || 0),
    render: (row: any) => row.peakProcessMemoryMb > 0 ? `${Number(row.peakProcessMemoryMb).toFixed(1)} MB` : '-'
  },
  {
    title: 'DB Size',
    key: 'size',
    width: 110,
    sorter: (row1: any, row2: any) => (row1.size || 0) - (row2.size || 0),
    render: (row: any) => formatFileSize(row.size || 0)
  },
  { 
    title: 'Created', 
    key: 'created',
    sorter: (row1: any, row2: any) => new Date(row1.lastModified).getTime() - new Date(row2.lastModified).getTime()
  },
  { 
    title: 'Action', 
    key: 'action',
    width: 160,
    render: (row: any) => {
      return h(NSpace, null, {
        default: () => [
          h(NButton, {
            size: 'small',
            onClick: () => openRenameModal(row.name)
          }, { icon: () => h(NIcon, null, { default: () => h(CreateOutline) }) }),
          h(NButton, {
            size: 'small',
            type: 'error',
            ghost: true,
            onClick: () => deleteResult(row.name)
          }, { icon: () => h(NIcon, null, { default: () => h(TrashOutline) }) })
        ]
      })
    }
  }
]

async function loadResults() {
  loading.value = true
  try {
    const data = await simulationApi.listSimulations() as any[]
    simulationResults.value = data.map((sim: any) => ({
      name: sim.name,
      numAgents: sim.numAgents ?? null,
      days: sim.days || 0,
      durationMs: sim.durationMs ?? null,
      peakCpuLoad: sim.peakCpuLoad ?? null,
      peakProcessMemoryMb: sim.peakProcessMemoryMb ?? null,
      size: sim.size || 0,
      created: new Date(sim.lastModified).toLocaleString(),
      lastModified: sim.lastModified
    }))
  } catch (error) {
    message.error('Failed to load simulation results')
  } finally {
    loading.value = false
  }
}

function openRenameModal(name: string) {
  currentRenameName.value = name
  renameValue.value = name.replace('.db', '')
  showRenameModal.value = true
}

async function confirmRename() {
  if (!renameValue.value) return
  
  try {
    await simulationApi.renameSimulation(currentRenameName.value, renameValue.value)
    message.success('Renamed successfully')
    showRenameModal.value = false
    loadResults()
    // Refresh global store list too
    store.fetchSimulations()
  } catch (error: any) {
    message.error(error.response?.data?.error || 'Rename failed')
  }
}

function deleteResult(name: string) {
  dialog.warning({
    title: 'Confirm Delete',
    content: `Are you sure you want to delete "${name}"? This cannot be undone.`,
    positiveText: 'Delete',
    negativeText: 'Cancel',
    onPositiveClick: async () => {
      try {
        await simulationApi.deleteSimulation(name)
        message.success('Deleted successfully')
        loadResults()
        store.fetchSimulations()
      } catch (error: any) {
        message.error(error.response?.data?.error || 'Delete failed')
      }
    }
  })
}

onMounted(() => {
  loadResults()
})
</script>

<template>
  <div>
    <h1 style="margin-bottom: 24px">Simulation Results</h1>
    
    <NCard>
      <template #header>
        <NSpace justify="space-between">
          <span>Manage Results</span>
          <NButton size="small" @click="loadResults" :loading="loading">
            <template #icon>
              <NIcon><Refresh /></NIcon>
            </template>
            Refresh
          </NButton>
        </NSpace>
      </template>
      
      <NDataTable
        :columns="columns"
        :data="simulationResults"
        :loading="loading"
        :pagination="{ pageSize: 10 }"
      />
    </NCard>
    
    <!-- Rename Modal -->
    <NModal
      v-model:show="showRenameModal"
      preset="dialog"
      title="Rename Simulation"
      positive-text="Confirm"
      negative-text="Cancel"
      @positive-click="confirmRename"
      @negative-click="showRenameModal = false"
    >
      <NInput 
        v-model:value="renameValue" 
        placeholder="Enter new name" 
        @keyup.enter="confirmRename"
      />
    </NModal>
  </div>
</template>
