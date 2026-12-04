<template>
  <div class="control-container">
    <!-- 1. Mission Control Header & Status HUD -->
    <n-card class="mission-control-card" :bordered="false">
      <div class="hud-header">
        <div class="hud-title-group">
          <div class="title-with-badge">
            <h2 class="title-text">Simulation Control</h2>
            <n-tag :type="statusTagType" size="medium" round class="status-badge">
              <span class="status-dot" :class="{ 'pulsing': isRunning }"></span>
              {{ status.state }}
            </n-tag>
            <n-tag v-if="status.queueTotalJobs && status.queueTotalJobs > 1" type="info" size="medium" round>
              Config {{ status.queueCurrentIndex || 0 }} / {{ status.queueTotalJobs }} · Run {{ status.batchCurrentRun || 0 }} / {{ status.batchTotalRuns || 0 }}
            </n-tag>
            <n-tag v-else-if="status.batchRunning || (status.batchTotalRuns && status.batchTotalRuns > 1)" type="info" size="medium" round>
              Loop Run {{ status.batchCurrentRun || 0 }} / {{ status.batchTotalRuns || 0 }}
            </n-tag>
          </div>
          <div class="hud-subtitle">
            <span>Session: <code>{{ status.sessionId || 'None' }}</code></span>
            <n-divider vertical />
            <span>Target DB: <code>{{ (status.simulationName || simulationName) + '.db' }}</code></span>
            <template v-if="status.seed">
              <n-divider vertical />
              <span>Seed: <code>{{ status.seed }}</code></span>
            </template>
          </div>
        </div>

        <!-- Master Actions -->
        <div class="hud-action-group">
          <n-dropdown
            trigger="hover"
            placement="bottom-start"
            :options="startDropdownOptions"
            :disabled="isRunning || status.batchRunning"
            @select="handleStartMenuSelect"
          >
            <n-button-group>
              <n-button 
                type="primary" 
                size="large"
                :disabled="isRunning || status.batchRunning" 
                @click="startSimulation"
                class="start-btn"
              >
                <template #icon><n-icon><Play /></n-icon></template>
                {{ isPaused ? 'Restart' : 'Start Simulation' }}
              </n-button>
              <n-button
                type="primary"
                size="large"
                :disabled="isRunning || status.batchRunning"
                @click="openBatchModal"
                class="start-btn start-caret-btn"
                title="Run modes"
              >
                <template #icon><n-icon><ChevronDownOutline /></n-icon></template>
              </n-button>
            </n-button-group>
          </n-dropdown>

          <n-button 
            type="warning" 
            size="large"
            :disabled="!isRunning" 
            @click="pauseSimulation"
          >
            <template #icon><n-icon><Pause /></n-icon></template>
            Pause
          </n-button>

          <n-button 
            type="info" 
            size="large"
            :disabled="!isPaused" 
            @click="resumeSimulation"
          >
            <template #icon><n-icon><Play /></n-icon></template>
            Resume
          </n-button>

          <n-button 
            type="error" 
            size="large"
            :disabled="!hasSession" 
            @click="stopSimulation"
          >
            <template #icon><n-icon><Stop /></n-icon></template>
            Stop
          </n-button>

          <n-button 
            quaternary 
            size="large"
            :disabled="isRunning" 
            @click="resetSession"
            title="Clear session state and ready for a fresh configuration"
          >
            <template #icon><n-icon><Refresh /></n-icon></template>
            Reset
          </n-button>

          <n-button
            v-if="hasSession"
            type="success"
            secondary
            size="large"
            @click="openInAnalytics"
            class="analyze-btn"
          >
            <template #icon><n-icon><BarChart /></n-icon></template>
            Analyze View
          </n-button>
        </div>
      </div>

      <!-- Live Progress & Speed -->
      <div class="progress-section">
        <div class="progress-meta">
          <span class="meta-label">
            <strong>Day {{ status.currentDay }}</strong> / {{ displayTotalDays }} Days
            <span class="step-counter">· Step {{ status.currentStepInDay || 0 }} / {{ status.totalStepsPerDay || config.stepsPerDay }}</span>
          </span>
          <span class="meta-percentage">{{ displayProgress.toFixed(2) }}%</span>
        </div>
        <n-progress 
          type="line" 
          :percentage="Number(displayProgress.toFixed(2))" 
          :indicator-placement="'inside'" 
          :height="18"
          :processing="isRunning"
          :status="status.state === 'ERROR' ? 'error' : status.state === 'COMPLETED' ? 'success' : 'default'"
        >
          {{ displayProgress.toFixed(2) }}%
        </n-progress>

        <!-- Speed HUD -->
        <div class="speed-control-bar">
          <div class="speed-item">
            <span class="sub-label">Step Delay:</span>
            <n-input-number 
              v-model:value="stepDelay" 
              :min="0" 
              :max="5000" 
              :step="10"
              size="small"
              style="width: 120px"
              @update:value="applyDelayChange"
            >
              <template #suffix>ms</template>
            </n-input-number>
          </div>
          <n-divider vertical />
          <div class="speed-item">
            <span class="sub-label">Speed Multiplier:</span>
            <n-button-group size="small">
              <n-button 
                v-for="preset in [0.2, 1, 5, 20, 50]" 
                :key="preset"
                :type="currentSpeed === preset ? 'primary' : 'default'"
                @click="applySpeed(preset)"
              >
                {{ preset }}x
              </n-button>
              <n-button 
                :type="currentSpeed === 0 ? 'primary' : 'default'"
                @click="applySpeed(0)"
              >
                MAX
              </n-button>
            </n-button-group>
          </div>
        </div>
      </div>

      <!-- Live Telemetry Stats -->
      <n-grid :cols="6" :x-gap="12" class="telemetry-grid">
        <!-- Card 1: Market Index + Speed indicator -->
        <n-grid-item>
          <div class="telemetry-card">
            <div class="card-header-row">
              <span class="card-label">Market Index</span>
              <n-tag size="tiny" type="info" round class="speed-tag">
                {{ displayDelayMs === 0 ? 'MAX' : `${displayDelayMs}ms` }}
              </n-tag>
            </div>
            <div class="card-value highlight">
              {{ (hasSession && status.marketIndex > 0 ? status.marketIndex : config.indexBase).toFixed(2) }}
            </div>
            <div class="card-subtext" :class="((hasSession ? (metrics.dayReturn || 0) : 0) >= 0) ? 'text-success' : 'text-warning'">
              Intraday: {{ hasSession ? (((metrics.dayReturn || 0) >= 0 ? '+' : '') + ((metrics.dayReturn || 0) * 100).toFixed(2) + '%') : '0.00%' }}
            </div>
          </div>
        </n-grid-item>

        <!-- Card 2: Active Agents -->
        <n-grid-item>
          <div class="telemetry-card">
            <div class="card-label">Active Agents</div>
            <div class="card-value">{{ hasSession ? status.activeAgents : config.totalAgents }}</div>
            <div class="card-subtext">Total: {{ hasSession ? (status.totalAgents || metrics.totalAgents || config.totalAgents) : config.totalAgents }}</div>
          </div>
        </n-grid-item>

        <!-- Card 3: Circuit Breaker with Live Numerical Value -->
        <n-grid-item>
          <div class="telemetry-card">
            <div class="card-label">Circuit Breaker</div>
            <div 
              class="card-value" 
              :class="(hasSession && metrics.circuitBreakerTriggered) ? 'danger' : (((hasSession ? (metrics.dayReturn || 0) : 0) >= 0) ? 'text-success' : 'text-warning')"
            >
              {{ (hasSession && metrics.circuitBreakerTriggered) ? 'HALTED' : (hasSession && metrics.dayReturn !== undefined ? ((metrics.dayReturn >= 0 ? '+' : '') + (metrics.dayReturn * 100).toFixed(2) + '%') : '0.00%') }}
            </div>
            <div class="card-subtext">
              Limit: {{ effectiveCbLimitLabel }}
            </div>
          </div>
        </n-grid-item>

        <!-- Card 4: Margin Calls -->
        <n-grid-item>
          <div class="telemetry-card">
            <div class="card-label">Margin Calls</div>
            <div class="card-value warning">{{ hasSession ? (metrics.totalMarginCalls || 0) : 0 }}</div>
            <div class="card-subtext">Triggers</div>
          </div>
        </n-grid-item>

        <!-- Card 5: Liquidations -->
        <n-grid-item>
          <div class="telemetry-card">
            <div class="card-label">Liquidations</div>
            <div class="card-value danger">{{ hasSession ? (metrics.totalForcedLiquidations || 0) : 0 }}</div>
            <div class="card-subtext">Forced Closes</div>
          </div>
        </n-grid-item>

        <!-- Card 6: Social Wealth Pool -->
        <n-grid-item>
          <div class="telemetry-card">
            <div class="card-label">Social Wealth Pool</div>
            <div class="card-value">{{ formatLargeNumber(hasSession ? (metrics.socialWealthPool ?? 0) : (config.totalCapitalPool * config.socialPoolRatio)) }}</div>
            <div class="card-subtext">{{ (((hasSession ? (status.socialPoolRatio ?? config.socialPoolRatio) : config.socialPoolRatio)) * 100).toFixed(0) }}% Tax Pool</div>
          </div>
        </n-grid-item>
      </n-grid>
    </n-card>

    <!-- 2. Preset Configuration Dropdown Selector & Export/Import -->
    <n-card class="preset-card" :bordered="false" size="small">
      <div class="preset-container">
        <div class="preset-left">
          <div class="preset-title">
            <span>Configuration Preset:</span>
          </div>
          <div class="preset-select-group">
            <n-select 
              v-model:value="selectedPresetId" 
              :options="presetSelectOptions" 
              :disabled="isRunning"
              placeholder="Select a preset configuration..."
              style="width: 320px"
              @update:value="onPresetChange"
            />
            <n-tag size="small" type="info">
              Scenario: {{ config.scenarioName }}
            </n-tag>
          </div>
        </div>
        <div class="config-actions">
          <n-button size="small" type="primary" secondary @click="exportConfigFile" :disabled="isRunning">
            <template #icon><n-icon><DownloadOutline /></n-icon></template>
            Export Config
          </n-button>
          <n-button size="small" type="info" secondary @click="triggerImportFile" :disabled="isRunning">
            <template #icon><n-icon><CloudUploadOutline /></n-icon></template>
            Import Config
          </n-button>
          <input
            type="file"
            ref="fileInputRef"
            accept=".json"
            style="display: none"
            @change="handleConfigFileImport"
          />
        </div>
      </div>
    </n-card>

    <!-- 3. Comprehensive Multi-Category Configuration Panels -->
    <n-tabs type="line" animated class="config-tabs">
      <!-- Tab 1: Market & Environment -->
      <n-tab-pane name="general" tab="General & Market">
        <n-card :bordered="false">
          <n-form label-placement="left" label-width="200px">
            <n-grid :cols="2" :x-gap="32">
              <n-grid-item>
                <n-form-item label="Simulation Name">
                  <n-input v-model:value="simulationName" placeholder="e.g. sim_experiment_01" :disabled="isRunning" />
                </n-form-item>
              </n-grid-item>
              <n-grid-item>
                <n-form-item label="Random Seed">
                  <n-input-group style="width: 100%">
                    <n-input-number
                      v-model:value="config.seed"
                      placeholder="Auto"
                      :disabled="isRunning"
                      :show-button="false"
                      style="flex: 1"
                    />
                    <n-button type="primary" secondary @click="generateRandomSeed" :disabled="isRunning" title="生成新种子">
                      <template #icon><n-icon><DiceOutline /></n-icon></template>
                      Random
                    </n-button>
                    <n-button secondary @click="copySeed" :disabled="!config.seed" title="复制种子">
                      <template #icon><n-icon><CopyOutline /></n-icon></template>
                    </n-button>
                  </n-input-group>
                </n-form-item>
              </n-grid-item>
              <n-grid-item>
                <n-form-item label="Market Scenario">
                  <div style="width: 100%;">
                    <n-select v-model:value="config.scenarioName" :options="scenarioOptions" :disabled="isRunning" />
                    <n-text v-if="selectedScenarioDescription" depth="3" style="font-size: 12px; display: block; margin-top: 4px;">
                      {{ selectedScenarioDescription }}
                    </n-text>
                  </div>
                </n-form-item>
              </n-grid-item>
              <n-grid-item>
                <n-form-item label="Total Simulation Days">
                  <n-input-number v-model:value="config.simulationDays" :min="1" :disabled="isRunning" style="width: 100%" />
                </n-form-item>
              </n-grid-item>
              <n-grid-item>
                <n-form-item label="Minutes per Step">
                  <n-input-number v-model:value="minutesPerStep" :min="1" :disabled="isRunning" style="width: 100%">
                    <template #suffix>mins · {{ config.stepsPerDay }} steps</template>
                  </n-input-number>
                </n-form-item>
              </n-grid-item>
              <n-grid-item>
                <n-form-item label="Number of Stocks">
                  <n-input-number v-model:value="config.numStocks" :min="1" :disabled="isRunning" style="width: 100%" />
                </n-form-item>
              </n-grid-item>
              <n-grid-item>
                <n-form-item label="Initial Index Base">
                  <n-input-number v-model:value="config.indexBase" :min="0.01" :disabled="isRunning" style="width: 100%" />
                </n-form-item>
              </n-grid-item>
              <n-grid-item>
                <n-form-item label="Total Capital Pool">
                  <n-input-number v-model:value="config.totalCapitalPool" :min="1" :step="1e6" :disabled="isRunning" style="width: 100%">
                    <template #prefix>$</template>
                  </n-input-number>
                </n-form-item>
              </n-grid-item>
              <n-grid-item>
                <n-form-item label="Social Wealth Pool Ratio">
                  <div class="slider-input-row">
                    <n-slider v-model:value="config.socialPoolRatio" :min="0" :max="2.0" :step="0.01" :disabled="isRunning" style="flex: 1" />
                    <n-input-number v-model:value="config.socialPoolRatio" :min="0" :step="0.01" :show-button="false" size="small" :disabled="isRunning" style="width: 78px" />
                  </div>
                </n-form-item>
              </n-grid-item>
            </n-grid>
          </n-form>
        </n-card>
      </n-tab-pane>

      <!-- Tab 2: Agent Demographics & Evolution -->
      <n-tab-pane name="agents" tab="Agents & Demographics">
        <n-card :bordered="false">
          <n-form label-placement="left" label-width="220px">
            <n-grid :cols="2" :x-gap="32">
              <n-grid-item>
                <n-form-item label="Total Agent Population">
                  <n-input-number v-model:value="config.totalAgents" :min="1" :step="10" :disabled="isRunning" style="width: 100%" />
                </n-form-item>
              </n-grid-item>
              <n-grid-item>
                <n-form-item label="Institutional Ratio">
                  <div class="slider-input-row">
                    <n-slider v-model:value="config.institutionalRatio" :min="0" :max="1" :step="0.01" :disabled="isRunning" style="flex: 1" />
                    <n-input-number v-model:value="config.institutionalRatio" :min="0" :max="1" :step="0.01" :show-button="false" size="small" :disabled="isRunning" style="width: 72px" />
                    <span class="slider-val-compact">{{ Math.round(config.totalAgents * config.institutionalRatio) }} inst</span>
                  </div>
                </n-form-item>
              </n-grid-item>
              <n-grid-item>
                <n-form-item label="Institutional Capital Share">
                  <div class="slider-input-row">
                    <n-slider v-model:value="config.institutionalCapitalRatio" :min="0" :max="1" :step="0.01" :disabled="isRunning" style="flex: 1" />
                    <n-input-number v-model:value="config.institutionalCapitalRatio" :min="0" :max="1" :step="0.01" :show-button="false" size="small" :disabled="isRunning" style="width: 78px" />
                  </div>
                </n-form-item>
              </n-grid-item>
              <n-grid-item>
                <n-form-item label="Retail Population Share">
                  <div class="slider-input-row">
                    <n-slider v-model:value="config.retailSubRatio" :min="0" :max="1" :step="0.01" :disabled="isRunning" style="flex: 1" />
                    <n-input-number v-model:value="config.retailSubRatio" :min="0" :max="1" :step="0.01" :show-button="false" size="small" :disabled="isRunning" style="width: 72px" />
                    <span class="slider-val-compact">{{ ((1 - config.retailSubRatio) * 100).toFixed(0) }}% Noise</span>
                  </div>
                </n-form-item>
              </n-grid-item>
              <n-grid-item>
                <n-form-item label="Retail Capital Share">
                  <div class="slider-input-row">
                    <n-slider v-model:value="config.retailCapitalSubRatio" :min="0" :max="1" :step="0.01" :disabled="isRunning" style="flex: 1" />
                    <n-input-number v-model:value="config.retailCapitalSubRatio" :min="0" :max="1" :step="0.01" :show-button="false" size="small" :disabled="isRunning" style="width: 72px" />
                    <span class="slider-val-compact">{{ ((1 - config.retailCapitalSubRatio) * 100).toFixed(0) }}% Noise</span>
                  </div>
                </n-form-item>
              </n-grid-item>
              <n-grid-item>
                <n-form-item label="Institutional Active Capital">
                  <div class="slider-input-row">
                    <n-slider v-model:value="config.instInvestRatio" :min="0" :max="1" :step="0.01" :disabled="isRunning" style="flex: 1" />
                    <n-input-number v-model:value="config.instInvestRatio" :min="0" :max="1" :step="0.01" :show-button="false" size="small" :disabled="isRunning" style="width: 78px" />
                  </div>
                </n-form-item>
              </n-grid-item>
              <n-grid-item>
                <n-form-item label="Retail Active Capital">
                  <div class="slider-input-row">
                    <n-slider v-model:value="config.retailInvestRatio" :min="0" :max="1" :step="0.01" :disabled="isRunning" style="flex: 1" />
                    <n-input-number v-model:value="config.retailInvestRatio" :min="0" :max="1" :step="0.01" :show-button="false" size="small" :disabled="isRunning" style="width: 78px" />
                  </div>
                </n-form-item>
              </n-grid-item>
              <n-grid-item>
                <n-form-item label="Noise Active Capital">
                  <div class="slider-input-row">
                    <n-slider v-model:value="config.noiseInvestRatio" :min="0" :max="1" :step="0.01" :disabled="isRunning" style="flex: 1" />
                    <n-input-number v-model:value="config.noiseInvestRatio" :min="0" :max="1" :step="0.01" :show-button="false" size="small" :disabled="isRunning" style="width: 78px" />
                  </div>
                </n-form-item>
              </n-grid-item>
              <n-grid-item>
                <n-form-item label="Trait Mutation Rate">
                  <n-input-number v-model:value="config.agentMutationRate" :min="0" :step="0.005" :disabled="isRunning" style="width: 100%" />
                </n-form-item>
              </n-grid-item>
              <n-grid-item>
                <n-form-item label="Mutation Gaussian StdDev">
                  <n-input-number v-model:value="config.agentMutationStdDev" :min="0" :step="0.01" :disabled="isRunning" style="width: 100%" />
                </n-form-item>
              </n-grid-item>
            </n-grid>
          </n-form>
        </n-card>
      </n-tab-pane>

      <!-- Tab 3: Three-Factor Valuation Engine -->
      <n-tab-pane name="valuation" tab="Three-Factor Valuation">
        <n-card :bordered="false">
          <div class="sub-section-title">Macro Fundamental Multipliers & Sector Bonus</div>
          <n-grid :cols="4" :x-gap="16" style="margin-bottom: 20px;">
            <n-grid-item>
              <n-form-item label="PB Multiplier" label-placement="top">
                <n-input-number v-model:value="config.pbMultiplier" :min="0" :step="0.1" :disabled="isRunning" style="width: 100%" />
              </n-form-item>
            </n-grid-item>
            <n-grid-item>
              <n-form-item label="PE Multiplier" label-placement="top">
                <n-input-number v-model:value="config.peMultiplier" :min="0" :step="1" :disabled="isRunning" style="width: 100%" />
              </n-form-item>
            </n-grid-item>
            <n-grid-item>
              <n-form-item label="Tech Bonus" label-placement="top">
                <n-input-number v-model:value="config.sectorBonusTech" :min="0" :step="0.05" :disabled="isRunning" style="width: 100%" />
              </n-form-item>
            </n-grid-item>
            <n-grid-item>
              <n-form-item label="Healthcare Bonus" label-placement="top">
                <n-input-number v-model:value="config.sectorBonusHealthcare" :min="0" :step="0.05" :disabled="isRunning" style="width: 100%" />
              </n-form-item>
            </n-grid-item>
          </n-grid>

          <div class="sub-section-title">Trader Base Factor Weights Breakdown</div>
          <n-grid :cols="3" :x-gap="20">
            <!-- Institutional -->
            <n-grid-item>
              <n-card title="Institutional Trader" size="small" class="factor-group-card">
                <n-form label-placement="left" label-width="150px">
                  <n-form-item label="Fundamental:">
                    <div class="slider-input-row">
                      <n-slider v-model:value="config.valFundWeightInst" :min="0" :max="1" :step="0.01" :disabled="isRunning" style="flex: 1" />
                      <n-input-number v-model:value="config.valFundWeightInst" :min="0" :step="0.01" :show-button="false" size="small" :disabled="isRunning" style="width: 64px" />
                    </div>
                  </n-form-item>
                  <n-form-item label="Social:">
                    <div class="slider-input-row">
                      <n-slider v-model:value="config.valSocialWeightInst" :min="0" :max="1" :step="0.01" :disabled="isRunning" style="flex: 1" />
                      <n-input-number v-model:value="config.valSocialWeightInst" :min="0" :step="0.01" :show-button="false" size="small" :disabled="isRunning" style="width: 64px" />
                    </div>
                  </n-form-item>
                  <n-form-item label="Trend:">
                    <div class="slider-input-row">
                      <n-slider v-model:value="config.valTrendWeightInst" :min="0" :max="1" :step="0.01" :disabled="isRunning" style="flex: 1" />
                      <n-input-number v-model:value="config.valTrendWeightInst" :min="0" :step="0.01" :show-button="false" size="small" :disabled="isRunning" style="width: 64px" />
                    </div>
                  </n-form-item>
                  <n-form-item label="Lookback Days:">
                    <n-input-number v-model:value="config.valLookbackDaysInst" :min="1" :disabled="isRunning" style="width: 100%" />
                  </n-form-item>
                  <n-form-item label="Noise StdDev:">
                    <n-input-number v-model:value="config.valNoiseStdDevInst" :min="0" :step="0.005" :disabled="isRunning" style="width: 100%" />
                  </n-form-item>
                  <n-form-item label="Stock Cooldown Days">
                    <n-input-group>
                      <n-input-number v-model:value="config.valTradeIntervalMinInst" :min="0" :disabled="isRunning" style="width: 50%" placeholder="Min" />
                      <n-input-group-label>~</n-input-group-label>
                      <n-input-number v-model:value="config.valTradeIntervalMaxInst" :min="0" :disabled="isRunning" style="width: 50%" placeholder="Max" />
                    </n-input-group>
                  </n-form-item>
                  <n-form-item label="Daily Scan Ratio:">
                    <div class="slider-input-row">
                      <n-slider v-model:value="config.valDailyScanRatioInst" :min="0.01" :max="1.0" :step="0.01" :disabled="isRunning" style="flex: 1" />
                      <n-input-number v-model:value="config.valDailyScanRatioInst" :min="0.001" :max="1.0" :step="0.01" :show-button="false" size="small" :disabled="isRunning" style="width: 64px" />
                    </div>
                  </n-form-item>
                  <n-form-item label="Max Stock Concentration:">
                    <n-input-number v-model:value="config.valMaxConcentrationInst" :min="0.01" :max="1.0" :step="0.01" :disabled="isRunning" style="width: 100%" />
                  </n-form-item>
                </n-form>
              </n-card>
            </n-grid-item>

            <!-- Retail -->
            <n-grid-item>
              <n-card title="Retail Trader" size="small" class="factor-group-card">
                <n-form label-placement="left" label-width="150px">
                  <n-form-item label="Fundamental:">
                    <div class="slider-input-row">
                      <n-slider v-model:value="config.valFundWeightRetail" :min="0" :max="1" :step="0.01" :disabled="isRunning" style="flex: 1" />
                      <n-input-number v-model:value="config.valFundWeightRetail" :min="0" :step="0.01" :show-button="false" size="small" :disabled="isRunning" style="width: 64px" />
                    </div>
                  </n-form-item>
                  <n-form-item label="Social:">
                    <div class="slider-input-row">
                      <n-slider v-model:value="config.valSocialWeightRetail" :min="0" :max="1" :step="0.01" :disabled="isRunning" style="flex: 1" />
                      <n-input-number v-model:value="config.valSocialWeightRetail" :min="0" :step="0.01" :show-button="false" size="small" :disabled="isRunning" style="width: 64px" />
                    </div>
                  </n-form-item>
                  <n-form-item label="Trend:">
                    <div class="slider-input-row">
                      <n-slider v-model:value="config.valTrendWeightRetail" :min="0" :max="1" :step="0.01" :disabled="isRunning" style="flex: 1" />
                      <n-input-number v-model:value="config.valTrendWeightRetail" :min="0" :step="0.01" :show-button="false" size="small" :disabled="isRunning" style="width: 64px" />
                    </div>
                  </n-form-item>
                  <n-form-item label="Lookback Days:">
                    <n-input-number v-model:value="config.valLookbackDaysRetail" :min="1" :disabled="isRunning" style="width: 100%" />
                  </n-form-item>
                  <n-form-item label="Noise StdDev:">
                    <n-input-number v-model:value="config.valNoiseStdDevRetail" :min="0" :step="0.005" :disabled="isRunning" style="width: 100%" />
                  </n-form-item>
                  <n-form-item label="Stock Cooldown Days">
                    <n-input-group>
                      <n-input-number v-model:value="config.valTradeIntervalMinRetail" :min="0" :disabled="isRunning" style="width: 50%" placeholder="Min" />
                      <n-input-group-label>~</n-input-group-label>
                      <n-input-number v-model:value="config.valTradeIntervalMaxRetail" :min="0" :disabled="isRunning" style="width: 50%" placeholder="Max" />
                    </n-input-group>
                  </n-form-item>
                  <n-form-item label="Daily Scan Ratio:">
                    <div class="slider-input-row">
                      <n-slider v-model:value="config.valDailyScanRatioRetail" :min="0.01" :max="1.0" :step="0.01" :disabled="isRunning" style="flex: 1" />
                      <n-input-number v-model:value="config.valDailyScanRatioRetail" :min="0.001" :max="1.0" :step="0.01" :show-button="false" size="small" :disabled="isRunning" style="width: 64px" />
                    </div>
                  </n-form-item>
                  <n-form-item label="Max Stock Concentration:">
                    <n-input-number v-model:value="config.valMaxConcentrationRetail" :min="0.01" :max="1.0" :step="0.01" :disabled="isRunning" style="width: 100%" />
                  </n-form-item>
                </n-form>
              </n-card>
            </n-grid-item>

            <!-- Noise -->
            <n-grid-item>
              <n-card title="Noise Trader" size="small" class="factor-group-card">
                <n-form label-placement="left" label-width="150px">
                  <n-form-item label="Fundamental:">
                    <div class="slider-input-row">
                      <n-slider v-model:value="config.valFundWeightNoise" :min="0" :max="1" :step="0.01" :disabled="isRunning" style="flex: 1" />
                      <n-input-number v-model:value="config.valFundWeightNoise" :min="0" :step="0.01" :show-button="false" size="small" :disabled="isRunning" style="width: 64px" />
                    </div>
                  </n-form-item>
                  <n-form-item label="Social:">
                    <div class="slider-input-row">
                      <n-slider v-model:value="config.valSocialWeightNoise" :min="0" :max="1" :step="0.01" :disabled="isRunning" style="flex: 1" />
                      <n-input-number v-model:value="config.valSocialWeightNoise" :min="0" :step="0.01" :show-button="false" size="small" :disabled="isRunning" style="width: 64px" />
                    </div>
                  </n-form-item>
                  <n-form-item label="Trend:">
                    <div class="slider-input-row">
                      <n-slider v-model:value="config.valTrendWeightNoise" :min="0" :max="1" :step="0.01" :disabled="isRunning" style="flex: 1" />
                      <n-input-number v-model:value="config.valTrendWeightNoise" :min="0" :step="0.01" :show-button="false" size="small" :disabled="isRunning" style="width: 64px" />
                    </div>
                  </n-form-item>
                  <n-form-item label="Lookback Days:">
                    <n-input-number v-model:value="config.valLookbackDaysNoise" :min="1" :disabled="isRunning" style="width: 100%" />
                  </n-form-item>
                  <n-form-item label="Noise StdDev:">
                    <n-input-number v-model:value="config.valNoiseStdDevNoise" :min="0" :step="0.005" :disabled="isRunning" style="width: 100%" />
                  </n-form-item>
                  <n-form-item label="Stock Cooldown Days">
                    <n-input-group>
                      <n-input-number v-model:value="config.valTradeIntervalMinNoise" :min="0" :disabled="isRunning" style="width: 50%" placeholder="Min" />
                      <n-input-group-label>~</n-input-group-label>
                      <n-input-number v-model:value="config.valTradeIntervalMaxNoise" :min="0" :disabled="isRunning" style="width: 50%" placeholder="Max" />
                    </n-input-group>
                  </n-form-item>
                  <n-form-item label="Daily Scan Ratio:">
                    <div class="slider-input-row">
                      <n-slider v-model:value="config.valDailyScanRatioNoise" :min="0.01" :max="1.0" :step="0.01" :disabled="isRunning" style="flex: 1" />
                      <n-input-number v-model:value="config.valDailyScanRatioNoise" :min="0.001" :max="1.0" :step="0.01" :show-button="false" size="small" :disabled="isRunning" style="width: 64px" />
                    </div>
                  </n-form-item>
                  <n-form-item label="Max Stock Concentration:">
                    <n-input-number v-model:value="config.valMaxConcentrationNoise" :min="0.01" :max="1.0" :step="0.01" :disabled="isRunning" style="width: 100%" />
                  </n-form-item>
                </n-form>
              </n-card>
            </n-grid-item>
          </n-grid>
        </n-card>
      </n-tab-pane>

      <!-- Tab 4: Social Network & Reputation -->
      <n-tab-pane name="social" tab="Social & Reputation">
        <n-card :bordered="false">
          <n-form label-placement="left" label-width="240px">
            <n-grid :cols="2" :x-gap="32">
              <n-grid-item>
                <n-form-item label="Followed Institutions">
                  <n-input-number v-model:value="config.socialInstNeighborsCount" :min="0" :disabled="isRunning" style="width: 100%" />
                </n-form-item>
              </n-grid-item>
              <n-grid-item>
                <n-form-item label="Followed Peers">
                  <n-input-number v-model:value="config.socialPeerNeighborsCount" :min="0" :disabled="isRunning" style="width: 100%" />
                </n-form-item>
              </n-grid-item>
              <n-grid-item>
                <n-form-item label="Institutional Influence">
                  <div class="slider-input-row">
                    <n-slider v-model:value="config.socialInstInfluenceRatio" :min="0" :max="1" :step="0.01" :disabled="isRunning" style="flex: 1" />
                    <n-input-number v-model:value="config.socialInstInfluenceRatio" :min="0" :max="1" :step="0.01" :show-button="false" size="small" :disabled="isRunning" style="width: 78px" />
                  </div>
                </n-form-item>
              </n-grid-item>
              <n-grid-item>
                <n-form-item label="Softmax Temperature">
                  <n-input-number v-model:value="config.socialSoftmaxTemperature" :min="0.001" :step="0.01" :disabled="isRunning" style="width: 100%" />
                </n-form-item>
              </n-grid-item>
              <n-grid-item>
                <n-form-item label="Minimum Attention Floor">
                  <div class="slider-input-row">
                    <n-slider v-model:value="config.socialMinWeightFloor" :min="0" :max="1" :step="0.01" :disabled="isRunning" style="flex: 1" />
                    <n-input-number v-model:value="config.socialMinWeightFloor" :min="0" :max="1" :step="0.01" :show-button="false" size="small" :disabled="isRunning" style="width: 78px" />
                  </div>
                </n-form-item>
              </n-grid-item>
              <n-grid-item>
                <n-form-item label="Alpha EMA Smoothing">
                  <n-input-number v-model:value="config.socialAlphaEmaLambda" :min="0" :max="1" :step="0.01" :disabled="isRunning" style="width: 100%" />
                </n-form-item>
              </n-grid-item>
              <n-grid-item>
                <n-form-item label="Reputation Warmup Days">
                  <n-input-number v-model:value="config.socialReputationWarmupDays" :min="1" :disabled="isRunning" style="width: 100%" />
                </n-form-item>
              </n-grid-item>
              <n-grid-item>
                <n-form-item label="Social Sensitivity">
                  <n-input-number v-model:value="config.socialSensitivityBeta" :min="0" :step="0.05" :disabled="isRunning" style="width: 100%" />
                </n-form-item>
              </n-grid-item>
            </n-grid>
          </n-form>
        </n-card>
      </n-tab-pane>

      <!-- Tab 5: Policy Slots & Leverage -->
      <n-tab-pane name="policy" tab="Policy Slots & Leverage">
        <n-card :bordered="false">
          <n-form label-placement="left" label-width="220px">
            <n-grid :cols="2" :x-gap="32">
              <n-grid-item>
                <n-form-item label="Price Limit">
                  <div class="slider-input-row">
                    <n-slider v-model:value="config.priceLimitRatio" :min="0" :max="0.50" :step="0.005" :disabled="isRunning" style="flex: 1" />
                    <n-input-number v-model:value="config.priceLimitRatio" :min="0" :step="0.005" :show-button="false" size="small" :disabled="isRunning" style="width: 78px" />
                    <span class="slider-val-compact">±{{ (config.priceLimitRatio * 100).toFixed(1) }}%</span>
                  </div>
                </n-form-item>
              </n-grid-item>
              <n-grid-item>
                <n-form-item label="Circuit Breaker">
                  <div class="slider-input-row">
                    <n-slider v-model:value="config.circuitBreakerThreshold" :min="0" :max="0.30" :step="0.005" :disabled="isRunning" style="flex: 1" />
                    <n-input-number v-model:value="config.circuitBreakerThreshold" :min="0" :step="0.005" :show-button="false" size="small" :disabled="isRunning" style="width: 78px" />
                    <span class="slider-val-compact">{{ config.circuitBreakerThreshold <= 0 ? 'Disabled' : `±${(config.circuitBreakerThreshold * 100).toFixed(1)}%` }}</span>
                  </div>
                </n-form-item>
              </n-grid-item>
              <n-grid-item>
                <n-form-item label="Max Leverage">
                  <div class="slider-input-row">
                    <n-slider v-model:value="config.maxLeverageRatio" :min="1" :max="10" :step="0.05" :disabled="isRunning" style="flex: 1" />
                    <n-input-number v-model:value="config.maxLeverageRatio" :min="1" :step="0.05" :show-button="false" size="small" :disabled="isRunning" style="width: 78px" />
                    <span class="slider-val-compact">{{ config.maxLeverageRatio.toFixed(2) }}x</span>
                  </div>
                </n-form-item>
              </n-grid-item>
              <n-grid-item>
                <n-form-item label="Settlement Cycle">
                  <n-input-number v-model:value="config.settlementDays" :min="0" :step="1" :disabled="isRunning" style="width: 100%">
                    <template #prefix>T+</template>
                  </n-input-number>
                </n-form-item>
              </n-grid-item>
              <n-grid-item>
                <n-form-item label="Maintenance Margin Call">
                  <div class="slider-input-row">
                    <n-slider v-model:value="config.leverageMarginCallRatio" :min="1.0" :max="3.0" :step="0.01" :disabled="isRunning" style="flex: 1" />
                    <n-input-number v-model:value="config.leverageMarginCallRatio" :min="1.0" :step="0.01" :show-button="false" size="small" :disabled="isRunning" style="width: 78px" />
                    <span class="slider-val-compact">{{ (config.leverageMarginCallRatio * 100).toFixed(0) }}%</span>
                  </div>
                </n-form-item>
              </n-grid-item>
              <n-grid-item>
                <n-form-item label="Daily Financing Interest">
                  <n-input-number v-model:value="config.leverageInterestRateDaily" :min="0" :step="0.0001" :disabled="isRunning" style="width: 100%">
                    <template #suffix>{{ (config.leverageInterestRateDaily * 365 * 100).toFixed(1) }}% APR</template>
                  </n-input-number>
                </n-form-item>
              </n-grid-item>
              <n-grid-item>
                <n-form-item label="Leverage Request Prob">
                  <div class="slider-input-row">
                    <n-slider v-model:value="config.leverageRequestProb" :min="0" :max="1" :step="0.01" :disabled="isRunning" style="flex: 1" />
                    <n-input-number v-model:value="config.leverageRequestProb" :min="0" :max="1" :step="0.01" :show-button="false" size="small" :disabled="isRunning" style="width: 78px" />
                  </div>
                </n-form-item>
              </n-grid-item>
            </n-grid>
          </n-form>
        </n-card>
      </n-tab-pane>

      <!-- Tab 6: Data Logging -->
      <n-tab-pane name="logging" tab="Data Logging">
        <n-card :bordered="false">
          <n-form label-placement="left" label-width="260px">
            <n-grid :cols="2" :x-gap="32">
              <n-grid-item>
                <n-form-item label="Log Granular Trade Records">
                  <n-switch v-model:value="config.logTrades" :disabled="isRunning" />
                </n-form-item>
              </n-grid-item>
              <n-grid-item>
                <n-form-item label="Log Daily Agent Asset Snapshots">
                  <n-switch v-model:value="config.logAgentDaily" :disabled="isRunning" />
                </n-form-item>
              </n-grid-item>
              <n-grid-item>
                <n-form-item label="Holdings Delta Mode">
                  <n-switch v-model:value="config.logHoldingsDelta" :disabled="isRunning" />
                </n-form-item>
              </n-grid-item>
              <n-grid-item>
                <n-form-item label="Holdings Full Snapshot Interval">
                  <n-input-number v-model:value="config.holdingsSnapshotInterval" :min="1" :disabled="isRunning" style="width: 100%">
                    <template #suffix>days</template>
                  </n-input-number>
                </n-form-item>
              </n-grid-item>
            </n-grid>
          </n-form>
        </n-card>
      </n-tab-pane>

      <!-- Tab 7: Dynamic Events Schedule -->
      <n-tab-pane name="events" :tab="`Scheduled Events · ${displayedEvents.length}`">
        <n-card :bordered="false">
          <div class="sub-section-title">Schedule Regulatory Policies & Market Shocks</div>
          
          <n-space style="margin-bottom: 16px;">
            <n-radio-group v-model:value="eventCategory" name="event-category">
              <n-radio-button value="POLICY">Regulatory Policy Intervention</n-radio-button>
              <n-radio-button value="SHOCK">Exogenous Market Shock</n-radio-button>
            </n-radio-group>
          </n-space>

          <!-- Form for Policy -->
          <n-form v-if="eventCategory === 'POLICY'" label-placement="left" label-width="150px">
            <n-grid :cols="3" :x-gap="16">
              <n-grid-item>
                <n-form-item label="Trigger Day">
                  <n-input-number v-model:value="policyForm.day" :min="1" style="width: 100%" />
                </n-form-item>
              </n-grid-item>
              <n-grid-item>
                <n-form-item label="Policy Type">
                  <n-select v-model:value="policyForm.policyType" :options="policyTypeOptions" />
                </n-form-item>
              </n-grid-item>
              <n-grid-item>
                <n-form-item label="Target Value">
                  <div v-if="policyForm.policyType === 'PRICE_LIMIT' || policyForm.policyType === 'CIRCUIT_BREAKER'" class="slider-input-row">
                    <n-slider v-model:value="policyForm.value" :min="0" :max="0.50" :step="0.005" style="flex: 1" />
                    <n-input-number v-model:value="policyForm.value" :min="0" :step="0.005" :show-button="false" size="small" style="width: 72px" />
                    <n-tag size="small">{{ (policyForm.policyType === 'CIRCUIT_BREAKER' && policyForm.value <= 0) ? 'Disabled' : `±${(policyForm.value * 100).toFixed(1)}%` }}</n-tag>
                  </div>
                  <div v-else-if="policyForm.policyType === 'LEVERAGE'" class="slider-input-row">
                    <n-slider v-model:value="policyForm.value" :min="1" :max="10" :step="0.05" style="flex: 1" />
                    <n-input-number v-model:value="policyForm.value" :min="1" :step="0.05" :show-button="false" size="small" style="width: 72px" />
                    <n-tag size="small">{{ policyForm.value.toFixed(2) }}x</n-tag>
                  </div>
                  <div v-else-if="policyForm.policyType === 'SETTLEMENT'" class="slider-input-row">
                    <n-input-number v-model:value="policyForm.value" :min="0" :step="1" style="width: 120px" />
                    <n-tag size="small">T+{{ policyForm.value }}</n-tag>
                  </div>
                  <div v-else-if="policyForm.policyType === 'BENCHMARK_RATE'" class="slider-input-row">
                    <n-slider v-model:value="policyForm.value" :min="0" :max="0.20" :step="0.005" style="flex: 1" />
                    <n-input-number v-model:value="policyForm.value" :min="0" :step="0.005" :show-button="false" size="small" style="width: 72px" />
                    <n-tag size="small">{{ (policyForm.value * 100).toFixed(1) }}%</n-tag>
                  </div>
                  <div v-else-if="policyForm.policyType === 'REQUIRED_RESERVE_RATIO'" class="slider-input-row">
                    <n-slider v-model:value="policyForm.value" :min="0" :max="1.0" :step="0.01" style="flex: 1" />
                    <n-input-number v-model:value="policyForm.value" :min="0" :max="1.0" :step="0.01" :show-button="false" size="small" style="width: 72px" />
                    <n-tag size="small">{{ (policyForm.value * 100).toFixed(1) }}%</n-tag>
                  </div>
                  <div v-else-if="policyForm.policyType === 'STAMP_DUTY'" class="slider-input-row">
                    <n-slider v-model:value="policyForm.value" :min="0" :max="0.02" :step="0.0005" style="flex: 1" />
                    <n-input-number v-model:value="policyForm.value" :min="0" :step="0.0005" :show-button="false" size="small" style="width: 76px" />
                    <n-tag size="small">{{ (policyForm.value * 1000).toFixed(1) }}‰</n-tag>
                  </div>
                  <div v-else-if="policyForm.policyType === 'CAPITAL_GAINS_TAX'" class="slider-input-row">
                    <n-slider v-model:value="policyForm.value" :min="0" :max="1.0" :step="0.01" style="flex: 1" />
                    <n-input-number v-model:value="policyForm.value" :min="0" :max="1.0" :step="0.01" :show-button="false" size="small" style="width: 72px" />
                    <n-tag size="small">{{ (policyForm.value * 100).toFixed(1) }}%</n-tag>
                  </div>
                  <div v-else-if="policyForm.policyType === 'DIVIDEND_TAX'" class="slider-input-row">
                    <n-slider v-model:value="policyForm.value" :min="0" :max="1.0" :step="0.01" style="flex: 1" />
                    <n-input-number v-model:value="policyForm.value" :min="0" :max="1.0" :step="0.01" :show-button="false" size="small" style="width: 72px" />
                    <n-tag size="small">{{ (policyForm.value * 100).toFixed(1) }}%</n-tag>
                  </div>
                  <div v-else-if="policyForm.policyType === 'DISCLOSURE_PERIOD'" class="slider-input-row">
                    <n-input-number v-model:value="policyForm.value" :min="1" :step="1" style="width: 120px" />
                    <n-tag size="small">{{ policyForm.value }} days</n-tag>
                  </div>
                  <div v-else-if="policyForm.policyType === 'OPINION_CENSORSHIP'" class="slider-input-row">
                    <n-slider v-model:value="policyForm.value" :min="0" :max="1.0" :step="0.01" style="flex: 1" />
                    <n-input-number v-model:value="policyForm.value" :min="0" :max="1.0" :step="0.01" :show-button="false" size="small" style="width: 72px" />
                    <n-tag size="small">{{ policyForm.value.toFixed(2) }}</n-tag>
                  </div>
                </n-form-item>
              </n-grid-item>
            </n-grid>
            <div style="display: flex; justify-content: flex-end; margin-top: 10px;">
              <n-button type="primary" @click="injectPolicyEvent">
                Schedule Policy Event
              </n-button>
            </div>
          </n-form>

          <!-- Form for Market Shock -->
          <n-form v-else label-placement="left" label-width="150px">
            <n-grid :cols="4" :x-gap="16">
              <n-grid-item>
                <n-form-item label="Trigger Day">
                  <n-input-number v-model:value="shockForm.day" :min="1" style="width: 100%" />
                </n-form-item>
              </n-grid-item>
              <n-grid-item>
                <n-form-item label="Shock Type">
                  <n-select v-model:value="shockForm.shockType" :options="shockTypeOptions" />
                </n-form-item>
              </n-grid-item>
              <n-grid-item>
                <n-form-item label="Target Sector">
                  <n-select v-model:value="shockForm.targetSector" :options="targetSectorOptions" />
                </n-form-item>
              </n-grid-item>
              <n-grid-item>
                <n-form-item label="Intensity & Decay">
                  <div style="display: flex; flex-direction: column; gap: 6px; width: 100%;">
                    <div class="slider-input-row">
                      <n-slider v-model:value="shockForm.magnitude" :min="0" :max="1.0" :step="0.01" style="flex: 1" />
                      <n-input-number v-model:value="shockForm.magnitude" :min="0" :step="0.01" :show-button="false" size="small" style="width: 66px" />
                      <n-tag size="small">{{ (shockForm.magnitude * 100).toFixed(0) }}%</n-tag>
                    </div>
                    <div class="slider-input-row">
                      <n-input-number v-model:value="shockForm.halfLifeDays" :min="1" style="width: 84px" />
                      <n-tag size="small">{{ shockForm.halfLifeDays }}d half-life</n-tag>
                    </div>
                  </div>
                </n-form-item>
              </n-grid-item>
            </n-grid>
            <div style="display: flex; justify-content: flex-end; margin-top: 10px;">
              <n-button type="warning" @click="injectMarketShock">
                Schedule Market Shock
              </n-button>
            </div>
          </n-form>

          <n-divider style="margin: 20px 0 16px 0;" />
          <div class="sub-section-title">Scheduled Events List</div>
          <n-data-table 
            :columns="eventColumns" 
            :data="displayedEvents" 
            :bordered="false" 
            size="small" 
          />
        </n-card>
      </n-tab-pane>
    </n-tabs>

    <!-- Loop Simulation Run Modal -->
    <n-modal
      v-model:show="showBatchModal"
      preset="card"
      title="Loop Simulation Run"
      style="width: 560px; max-width: 95vw;"
    >
      <n-form label-placement="left" label-width="150px">
        <n-form-item label="Repeat Count">
          <n-input-number
            v-model:value="batchRepeatCount"
            :min="2"
            :max="100"
            style="width: 100%"
          >
            <template #suffix>runs</template>
          </n-input-number>
        </n-form-item>

        <n-form-item label="Base File Name">
          <n-input
            v-model:value="batchBaseName"
            placeholder="e.g. sim_experiment"
          />
        </n-form-item>

        <n-form-item label="Random Seed Mode">
          <n-radio-group v-model:value="batchSeedMode">
            <n-space vertical size="small">
              <n-radio value="RANDOM_EACH">New Random Seed Each Run</n-radio>
              <n-radio value="INCREMENTAL">Incremental Seed</n-radio>
              <n-radio value="FIXED">Fixed Seed</n-radio>
            </n-space>
          </n-radio-group>
        </n-form-item>

        <n-form-item label="Output Preview">
          <n-space size="small" wrap>
            <n-tag
              v-for="name in batchPreviewNames"
              :key="name"
              size="small"
              :type="name === '...' ? 'default' : 'info'"
              :bordered="false"
            >
              {{ name }}
            </n-tag>
          </n-space>
        </n-form-item>
      </n-form>

      <template #footer>
        <n-space justify="end">
          <n-button @click="showBatchModal = false">Cancel</n-button>
          <n-button
            type="primary"
            :loading="batchSubmitting"
            @click="startBatchSimulation"
          >
            <template #icon><n-icon><Play /></n-icon></template>
            Start {{ batchRepeatCount }} Runs
          </n-button>
        </n-space>
      </template>
    </n-modal>

    <!-- Config Queue Run Modal -->
    <n-modal
      v-model:show="showQueueModal"
      preset="card"
      title="Config Queue Run"
      style="width: 780px; max-width: 96vw;"
    >
      <div style="margin-bottom: 14px; display: flex; justify-content: space-between; align-items: center; flex-wrap: wrap; gap: 10px;">
        <n-space>
          <n-button size="small" type="primary" secondary @click="addCurrentConfigToQueue">
            <template #icon><n-icon><AddOutline /></n-icon></template>
            Add Current Config
          </n-button>
          <n-button size="small" type="info" secondary @click="triggerQueueImportFiles">
            <template #icon><n-icon><CloudUploadOutline /></n-icon></template>
            Import Config Files
          </n-button>
          <input
            type="file"
            ref="queueFileInputRef"
            accept=".json"
            multiple
            style="display: none"
            @change="handleQueueFilesImport"
          />
          <n-button size="small" quaternary type="error" :disabled="queueJobs.length === 0" @click="queueJobs = []">
            Clear Queue
          </n-button>
        </n-space>
        <n-text depth="3" style="font-size: 13px;">
          {{ queueJobs.length }} configs · {{ totalQueueRuns }} total runs
        </n-text>
      </div>

      <div v-if="queueJobs.length === 0" style="padding: 28px 12px; text-align: center; opacity: 0.65;">
        Add the current configuration or import exported JSON config files to build a run queue.
      </div>

      <div v-else style="max-height: 440px; overflow-y: auto; display: flex; flex-direction: column; gap: 12px; padding-right: 4px;">
        <n-card
          v-for="(job, idx) in queueJobs"
          :key="job.id"
          size="small"
          embedded
        >
          <template #header>
            <n-space align="center" size="small">
              <n-tag size="small" type="primary" :bordered="false">#{{ idx + 1 }}</n-tag>
              <n-tag size="small" type="info" :bordered="false">{{ job.config?.scenarioName || 'DefaultScenario' }}</n-tag>
              <n-tag size="small" :bordered="false">{{ job.config?.totalAgents || 5000 }} Agents</n-tag>
              <n-tag size="small" :bordered="false">{{ job.config?.simulationDays || 600 }} Days</n-tag>
              <n-tag v-if="job.manualEvents && job.manualEvents.length > 0" size="small" type="warning" :bordered="false">
                {{ job.manualEvents.length }} Manual Events
              </n-tag>
            </n-space>
          </template>
          <template #header-extra>
            <n-space size="tiny">
              <n-button size="tiny" quaternary :disabled="idx === 0" @click="moveQueueJob(idx, -1)" title="Move Up">
                <template #icon><n-icon><ArrowUpOutline /></n-icon></template>
              </n-button>
              <n-button size="tiny" quaternary :disabled="idx === queueJobs.length - 1" @click="moveQueueJob(idx, 1)" title="Move Down">
                <template #icon><n-icon><ArrowDownOutline /></n-icon></template>
              </n-button>
              <n-button size="tiny" quaternary type="error" @click="removeQueueJob(idx)" title="Remove">
                <template #icon><n-icon><TrashOutline /></n-icon></template>
              </n-button>
            </n-space>
          </template>

          <n-grid :cols="3" :x-gap="12" :y-gap="8">
            <n-grid-item>
              <n-form-item label="Base Name" label-placement="top" :show-feedback="false">
                <n-input v-model:value="job.baseName" size="small" placeholder="e.g. exp_config" />
              </n-form-item>
            </n-grid-item>
            <n-grid-item>
              <n-form-item label="Repeat Count" label-placement="top" :show-feedback="false">
                <n-input-number v-model:value="job.repeatCount" :min="1" :max="100" size="small" style="width: 100%" />
              </n-form-item>
            </n-grid-item>
            <n-grid-item>
              <n-form-item label="Seed Mode" label-placement="top" :show-feedback="false">
                <n-select
                  v-model:value="job.seedMode"
                  size="small"
                  :options="[
                    { label: 'New Random Seed', value: 'RANDOM_EACH' },
                    { label: 'Incremental Seed', value: 'INCREMENTAL' },
                    { label: 'Fixed Seed', value: 'FIXED' }
                  ]"
                />
              </n-form-item>
            </n-grid-item>
            <n-grid-item v-if="job.seedMode !== 'RANDOM_EACH'">
              <n-form-item label="Base Seed" label-placement="top" :show-feedback="false">
                <n-input-number v-model:value="job.seed" :show-button="false" size="small" placeholder="Auto" style="width: 100%" />
              </n-form-item>
            </n-grid-item>
            <n-grid-item :span="job.seedMode !== 'RANDOM_EACH' ? 2 : 3">
              <div style="font-size: 12px; opacity: 0.75; margin-top: 6px;">
                Output:
                <n-tag
                  v-for="name in getJobPreviewNames(job)"
                  :key="name"
                  size="tiny"
                  :type="name === '...' ? 'default' : 'info'"
                  :bordered="false"
                  style="margin-left: 4px;"
                >
                  {{ name }}
                </n-tag>
              </div>
            </n-grid-item>
          </n-grid>
        </n-card>
      </div>

      <template #footer>
        <n-space justify="space-between" align="center" style="width: 100%;">
          <n-text depth="3" style="font-size: 13px;">
            Total queued runs: {{ totalQueueRuns }}
          </n-text>
          <n-space>
            <n-button @click="showQueueModal = false">Cancel</n-button>
            <n-button
              type="primary"
              :loading="queueSubmitting"
              :disabled="queueJobs.length === 0"
              @click="startConfigQueue"
            >
              <template #icon><n-icon><Play /></n-icon></template>
              Start Queue
            </n-button>
          </n-space>
        </n-space>
      </template>
    </n-modal>
  </div>
</template>

<script setup lang="ts">
import { ref, computed, onMounted, onUnmounted, watch, h, nextTick } from 'vue'
import { useRouter } from 'vue-router'
import {
  NCard, NButton, NButtonGroup, NProgress, NText, NIcon, NTag,
  NTabs, NTabPane, NForm, NFormItem, NInputNumber, NSelect, NSlider,
  NGrid, NGridItem, NInput, NDivider, NDataTable, NSwitch, NInputGroup,
  NDropdown, NModal, NRadioGroup, NRadio, NSpace,
  useMessage, useDialog
} from 'naive-ui'
import {
  Play, Pause, Stop, Refresh, Speedometer,
  Sparkles, BarChart, DownloadOutline, CloudUploadOutline, DiceOutline, CopyOutline,
  ChevronDownOutline, AddOutline, ArrowUpOutline, ArrowDownOutline, TrashOutline
} from '@vicons/ionicons5'
import { controlApi, scenarioApi } from '@/services/api'
import { useSimulationStore } from '@/stores/simulation'

const router = useRouter()
const message = useMessage()
const dialog = useDialog()
const store = useSimulationStore()

let pollInterval: number | null = null

function generateDefaultName() {
  const now = new Date()
  const y = now.getFullYear()
  const m = String(now.getMonth() + 1).padStart(2, '0')
  const d = String(now.getDate()).padStart(2, '0')
  const hh = String(now.getHours()).padStart(2, '0')
  const mm = String(now.getMinutes()).padStart(2, '0')
  const ss = String(now.getSeconds()).padStart(2, '0')
  return `sim_${y}${m}${d}_${hh}${mm}${ss}`
}

const simulationName = ref(generateDefaultName())

const status = ref({
  sessionId: null as string | null,
  simulationName: null as string | null,
  state: 'NO_SESSION',
  currentDay: 0,
  totalDays: 0,
  progress: 0,
  activeAgents: 0,
  marketIndex: 0,
  speedMultiplier: 1.0,
  lastError: null as string | null,
  currentStepInDay: 0,
  totalStepsPerDay: 22,
  seed: null as number | null,
  totalAgents: 0,
  socialPoolRatio: 1.0,
  indexBase: 3000.0,
  effectiveDelayMs: 0,
  batchRunning: false,
  batchCurrentRun: 0,
  batchTotalRuns: 0,
  batchBaseName: null as string | null,
  queueCurrentIndex: 0,
  queueTotalJobs: 0,
  queueCurrentName: null as string | null
})

const metrics = ref({
  circuitBreakerTriggered: false,
  circuitBreakerThreshold: 0,
  dayReturn: 0.0,
  totalMarginCalls: 0,
  totalForcedLiquidations: 0,
  socialWealthPool: 0,
  totalAgents: 0
} as Record<string, any>)

// Comprehensive Config State with stepDelay = 0 default
const config = ref({
  seed: null as number | null,
  simulationName: simulationName.value,
  scenarioName: 'DefaultScenario',
  numStocks: 20,
  simulationDays: 600,
  stepsPerDay: 22,
  indexBase: 3000,
  stepDelay: 0,

  totalCapitalPool: 5000000000,
  totalAgents: 5000,
  socialPoolRatio: 1.0,

  institutionalRatio: 0.05,
  institutionalCapitalRatio: 0.50,
  retailSubRatio: 0.58,
  noiseSubRatio: 0.42,
  retailCapitalSubRatio: 0.60,
  instInvestRatio: 0.80,
  retailInvestRatio: 0.50,
  noiseInvestRatio: 0.60,
  agentMutationRate: 0.01,
  agentMutationStdDev: 0.05,

  priceLimitRatio: 0.10,
  circuitBreakerThreshold: 0,
  maxLeverageRatio: 2.0,
  settlementDays: 1,

  leverageMarginCallRatio: 1.30,
  leverageInterestRateDaily: 0.0003,
  leverageRequestProb: 0.05,

  pbMultiplier: 1.5,
  peMultiplier: 25.0,
  sectorBonusTech: 1.3,
  sectorBonusHealthcare: 1.2,
  sectorBonusConsumer: 1.1,
  sectorBonusFinance: 0.9,
  sectorBonusIndustry: 1.0,
  sectorBonusEnergy: 1.0,

  valFundWeightInst: 0.80,
  valSocialWeightInst: 0.10,
  valTrendWeightInst: 0.10,
  valNoiseStdDevInst: 0.015,
  valLookbackDaysInst: 20,
  valTradeIntervalMinInst: 5,
  valTradeIntervalMaxInst: 9,
  valDailyScanRatioInst: 0.12,
  valMaxConcentrationInst: 0.15,

  valFundWeightRetail: 0.50,
  valSocialWeightRetail: 0.25,
  valTrendWeightRetail: 0.25,
  valNoiseStdDevRetail: 0.03,
  valLookbackDaysRetail: 10,
  valTradeIntervalMinRetail: 2,
  valTradeIntervalMaxRetail: 4,
  valDailyScanRatioRetail: 0.05,
  valMaxConcentrationRetail: 0.30,

  valFundWeightNoise: 0.10,
  valSocialWeightNoise: 0.30,
  valTrendWeightNoise: 0.60,
  valNoiseStdDevNoise: 0.06,
  valLookbackDaysNoise: 5,
  valTradeIntervalMinNoise: 1,
  valTradeIntervalMaxNoise: 2,
  valDailyScanRatioNoise: 0.10,
  valMaxConcentrationNoise: 0.30,

  socialTopK: 5,
  socialInstNeighborsCount: 3,
  socialPeerNeighborsCount: 3,
  socialInstInfluenceRatio: 0.45,
  socialSoftmaxTemperature: 0.06,
  socialMinWeightFloor: 0.05,
  socialAlphaEmaLambda: 0.75,
  socialVarianceEmaLambda: 0.75,
  socialReputationWarmupDays: 3,
  socialReputationScaleKappa: 1.0,
  socialSensitivityBeta: 0.75,
  socialRebuildInterval: 30,

  logTrades: true,
  logHoldingsDelta: true,
  logAgentDaily: true,
  logSampleInterval: 1,
  holdingsSnapshotInterval: 50
})

let suppressMinutesWatch = false
const minutesPerStep = ref(11)
watch(minutesPerStep, (val) => {
  if (suppressMinutesWatch) return
  if (val > 0) {
    config.value.stepsPerDay = Math.floor(240 / val)
  }
})

// Step delay defaults to 0
const stepDelay = ref(0)
const currentSpeed = ref(1)

// Scenarios: Store full metadata (name, description, built-in events)
const scenariosMeta = ref<Array<{ name: string; description: string; events: any[] }>>([])
const scenarioOptions = ref<{label: string, value: string}[]>([])
async function loadScenarios() {
  try {
    const data = await scenarioApi.list() as any[]
    scenariosMeta.value = data || []
    scenarioOptions.value = scenariosMeta.value.map(s => ({
      label: s.name,
      value: s.name
    }))
  } catch (e) {
    scenariosMeta.value = [{ name: 'DefaultScenario', description: 'Endogenous baseline market.', events: [] }]
    scenarioOptions.value = [{ label: 'DefaultScenario', value: 'DefaultScenario' }]
  }
}

const selectedScenarioMeta = computed(() =>
  scenariosMeta.value.find(s => s.name === config.value.scenarioName)
)

const selectedScenarioDescription = computed(() =>
  selectedScenarioMeta.value?.description || ''
)

// Preset Definitions & Selection
const selectedPresetId = ref('baseline')

const presetSelectOptions = [
  { label: 'Standard Baseline', value: 'baseline' },
  { label: 'Speculative Mania & Herd', value: 'bubble' },
  { label: 'Panic & Circuit Breaker', value: 'crash' },
  { label: 'Institutional Rational Market', value: 'institutional' },
  { label: 'High-Speed Batch', value: 'fast_batch' }
]

const presets = [
  {
    id: 'baseline',
    name: 'Standard Baseline',
    desc: 'Calibrated emerging-market equilibrium for 5000 agents and 20 stocks',
    values: {
      scenarioName: 'DefaultScenario',
      numStocks: 20,
      totalAgents: 5000,
      simulationDays: 600,
      totalCapitalPool: 5000000000,
      socialPoolRatio: 1.0,
      institutionalRatio: 0.05,
      institutionalCapitalRatio: 0.50,
      retailSubRatio: 0.58,
      noiseSubRatio: 0.42,
      retailCapitalSubRatio: 0.60,
      instInvestRatio: 0.80,
      retailInvestRatio: 0.50,
      noiseInvestRatio: 0.60,
      agentMutationRate: 0.01,
      agentMutationStdDev: 0.05,
      priceLimitRatio: 0.10,
      circuitBreakerThreshold: 0,
      maxLeverageRatio: 2.0,
      settlementDays: 1,
      leverageMarginCallRatio: 1.30,
      leverageInterestRateDaily: 0.0003,
      pbMultiplier: 1.5,
      peMultiplier: 25.0,
      sectorBonusTech: 1.3,
      sectorBonusHealthcare: 1.2,
      valFundWeightInst: 0.80,
      valSocialWeightInst: 0.10,
      valTrendWeightInst: 0.10,
      valTradeIntervalMinInst: 5,
      valTradeIntervalMaxInst: 9,
      valDailyScanRatioInst: 0.12,
      valMaxConcentrationInst: 0.15,
      valFundWeightRetail: 0.50,
      valSocialWeightRetail: 0.25,
      valTrendWeightRetail: 0.25,
      valTradeIntervalMinRetail: 2,
      valTradeIntervalMaxRetail: 4,
      valDailyScanRatioRetail: 0.05,
      valMaxConcentrationRetail: 0.30,
      valFundWeightNoise: 0.10,
      valSocialWeightNoise: 0.30,
      valTrendWeightNoise: 0.60,
      valTradeIntervalMinNoise: 1,
      valTradeIntervalMaxNoise: 2,
      valDailyScanRatioNoise: 0.10,
      valMaxConcentrationNoise: 0.30,
      socialInstNeighborsCount: 3,
      socialPeerNeighborsCount: 3,
      socialInstInfluenceRatio: 0.45,
      socialSoftmaxTemperature: 0.06,
      socialMinWeightFloor: 0.05,
      socialAlphaEmaLambda: 0.75,
      socialReputationWarmupDays: 3,
      socialSensitivityBeta: 0.75,
      logTrades: true,
      logAgentDaily: true,
      logHoldingsDelta: true,
      holdingsSnapshotInterval: 50,
      stepDelay: 0
    }
  },
  {
    id: 'bubble',
    name: 'Speculative Mania & Herd',
    desc: 'Amplified retail participation, high social imitation, and leverage-fueled momentum',
    values: {
      scenarioName: 'FomoBubbleAndBurstScenario',
      numStocks: 20,
      totalAgents: 5000,
      totalCapitalPool: 5000000000,
      simulationDays: 600,
      institutionalRatio: 0.03,
      institutionalCapitalRatio: 0.50,
      retailSubRatio: 0.35,
      noiseSubRatio: 0.65,
      agentMutationRate: 0.03,
      agentMutationStdDev: 0.08,
      priceLimitRatio: 0.20,
      circuitBreakerThreshold: 0,
      maxLeverageRatio: 4.0,
      settlementDays: 0,
      leverageMarginCallRatio: 1.20,
      leverageInterestRateDaily: 0.0002,
      valFundWeightInst: 0.60,
      valSocialWeightInst: 0.20,
      valTrendWeightInst: 0.20,
      valFundWeightRetail: 0.15,
      valSocialWeightRetail: 0.45,
      valTrendWeightRetail: 0.40,
      valFundWeightNoise: 0.05,
      valSocialWeightNoise: 0.35,
      valTrendWeightNoise: 0.60,
      socialInstNeighborsCount: 5,
      socialPeerNeighborsCount: 5,
      socialInstInfluenceRatio: 0.85,
      socialSoftmaxTemperature: 0.25,
      socialMinWeightFloor: 0.10,
      socialAlphaEmaLambda: 0.90,
      socialReputationWarmupDays: 5,
      socialSensitivityBeta: 0.60,
      logTrades: true,
      logAgentDaily: true,
      logHoldingsDelta: true,
      holdingsSnapshotInterval: 50,
      stepDelay: 0
    }
  },
  {
    id: 'crash',
    name: 'Panic & Circuit Breaker',
    desc: 'Tight price halts, heavy leverage liquidation risks, and sharp panic reactions',
    values: {
      scenarioName: 'ChinaCircuitBreakerScenario',
      numStocks: 20,
      totalAgents: 5000,
      totalCapitalPool: 5000000000,
      simulationDays: 600,
      institutionalRatio: 0.05,
      institutionalCapitalRatio: 0.65,
      retailSubRatio: 0.50,
      noiseSubRatio: 0.50,
      priceLimitRatio: 0.05,
      circuitBreakerThreshold: 0,
      maxLeverageRatio: 3.5,
      settlementDays: 1,
      leverageMarginCallRatio: 1.45,
      valFundWeightInst: 0.70,
      valSocialWeightInst: 0.15,
      valTrendWeightInst: 0.15,
      valFundWeightRetail: 0.30,
      valSocialWeightRetail: 0.40,
      valTrendWeightRetail: 0.30,
      valFundWeightNoise: 0.05,
      valSocialWeightNoise: 0.20,
      valTrendWeightNoise: 0.75,
      socialInstNeighborsCount: 4,
      socialPeerNeighborsCount: 2,
      socialInstInfluenceRatio: 0.80,
      socialSoftmaxTemperature: 0.20,
      socialMinWeightFloor: 0.15,
      socialSensitivityBeta: 0.80,
      logTrades: true,
      logAgentDaily: true,
      logHoldingsDelta: true,
      holdingsSnapshotInterval: 50,
      stepDelay: 0
    }
  },
  {
    id: 'institutional',
    name: 'Institutional Rational Market',
    desc: 'Developed-market control dominated by 70% institutional capital',
    values: {
      scenarioName: 'InstitutionalValueShockScenario',
      numStocks: 20,
      totalAgents: 5000,
      totalCapitalPool: 5000000000,
      simulationDays: 600,
      institutionalRatio: 0.05,
      institutionalCapitalRatio: 0.70,
      retailSubRatio: 0.60,
      noiseSubRatio: 0.40,
      agentMutationRate: 0.005,
      agentMutationStdDev: 0.02,
      priceLimitRatio: 0.10,
      circuitBreakerThreshold: 0,
      maxLeverageRatio: 1.2,
      settlementDays: 1,
      leverageMarginCallRatio: 1.50,
      valFundWeightInst: 0.90,
      valSocialWeightInst: 0.05,
      valTrendWeightInst: 0.05,
      valFundWeightRetail: 0.70,
      valSocialWeightRetail: 0.15,
      valTrendWeightRetail: 0.15,
      valFundWeightNoise: 0.20,
      valSocialWeightNoise: 0.30,
      valTrendWeightNoise: 0.50,
      socialInstNeighborsCount: 5,
      socialPeerNeighborsCount: 5,
      socialInstInfluenceRatio: 0.50,
      socialSoftmaxTemperature: 0.80,
      socialMinWeightFloor: 0.30,
      socialSensitivityBeta: 0.20,
      logTrades: true,
      logAgentDaily: true,
      logHoldingsDelta: true,
      holdingsSnapshotInterval: 50,
      stepDelay: 0
    }
  },
  {
    id: 'fast_batch',
    name: 'High-Speed Batch',
    desc: 'Minimal I/O and zero delay optimized for fast parameter exploration',
    values: {
      scenarioName: 'DefaultScenario',
      numStocks: 20,
      totalAgents: 5000,
      totalCapitalPool: 5000000000,
      simulationDays: 600,
      circuitBreakerThreshold: 0,
      logTrades: false,
      logAgentDaily: false,
      logHoldingsDelta: true,
      holdingsSnapshotInterval: 50,
      stepDelay: 0
    }
  }
]

const selectedPresetDescription = computed(() => {
  const p = presets.find(item => item.id === selectedPresetId.value)
  return p ? p.desc : ''
})

function onPresetChange(presetId: string) {
  selectedPresetId.value = presetId
  const preset = presets.find(p => p.id === presetId)
  if (preset) {
    for (const [key, value] of Object.entries(preset.values)) {
      if (key === 'simulationDays') continue // preserve user-configured simulation days
      (config.value as any)[key] = value
    }
    if (preset.values.stepDelay !== undefined) {
      stepDelay.value = preset.values.stepDelay
    }
    message.success(`Applied configuration preset: ${preset.name} (Scenario: ${config.value.scenarioName})`)
  }
}

// Seed & Config Export/Import Management
const fileInputRef = ref<HTMLInputElement | null>(null)

function generateRandomSeed() {
  const newSeed = Math.floor(1000000000 + Math.random() * 9000000000)
  config.value.seed = newSeed
  message.success(`Generated random seed: ${newSeed}`)
}

async function copySeed() {
  if (!config.value.seed) return
  try {
    await navigator.clipboard.writeText(String(config.value.seed))
    message.success(`Seed ${config.value.seed} copied to clipboard`)
  } catch (e) {
    message.info(`Seed: ${config.value.seed}`)
  }
}

function extractManualEvents(list: any[]): any[] {
  if (!Array.isArray(list)) return []
  return list
    .filter(e => e && e.source !== 'SCENARIO')
    .map(e => {
      const isShock = e.eventType === 'SHOCK' || e.eventType === 'MARKET_SHOCK' || e.shockType !== undefined
      if (isShock) {
        return {
          eventType: 'SHOCK',
          day: Number(e.day ?? 1),
          shockType: e.shockType || e.subtype || 'SENTIMENT_CRASH',
          magnitude: Number(e.magnitude ?? e.value ?? 0.25),
          halfLifeDays: Number(e.halfLifeDays ?? 5),
          targetSector: e.targetSector || 'ALL',
          targetTraderId: Number(e.targetTraderId ?? -1),
          description: e.description || undefined
        }
      }
      return {
        eventType: 'POLICY',
        day: Number(e.day ?? 1),
        policyType: e.policyType || e.subtype || 'SETTLEMENT',
        value: Number(e.value ?? e.magnitude ?? 0),
        description: e.description || undefined
      }
    })
}

function exportConfigFile() {
  try {
    const manualEvents = extractManualEvents(scheduledEvents.value)
    const exportData = {
      version: '2.0',
      exportedAt: new Date().toISOString(),
      simulationName: simulationName.value,
      selectedPresetId: selectedPresetId.value,
      stepDelay: stepDelay.value,
      config: {
        ...config.value
      },
      manualEvents
    }
    const jsonStr = JSON.stringify(exportData, null, 2)
    const blob = new Blob([jsonStr], { type: 'application/json' })
    const url = URL.createObjectURL(blob)
    const a = document.createElement('a')
    a.href = url
    a.download = `${simulationName.value || 'sim_config'}_${config.value.seed ? 'seed' + config.value.seed : 'config'}.json`
    document.body.appendChild(a)
    a.click()
    document.body.removeChild(a)
    URL.revokeObjectURL(url)
    message.success(`Configuration exported with ${manualEvents.length} manual events`)
  } catch (e: any) {
    message.error('Failed to export configuration: ' + e.message)
  }
}

function triggerImportFile() {
  if (fileInputRef.value) {
    fileInputRef.value.value = ''
    fileInputRef.value.click()
  }
}

function handleConfigFileImport(event: Event) {
  const target = event.target as HTMLInputElement
  const file = target.files?.[0]
  if (!file) return

  const reader = new FileReader()
  reader.onload = async (e) => {
    try {
      const content = e.target?.result as string
      const parsed = JSON.parse(content)

      const incomingConfig = parsed.config || parsed

      for (const [key, value] of Object.entries(incomingConfig)) {
        if (key in config.value) {
          (config.value as any)[key] = value
        }
      }

      if (incomingConfig.seed !== undefined) {
        config.value.seed = incomingConfig.seed
      } else if (parsed.seed !== undefined) {
        config.value.seed = parsed.seed
      }

      if (parsed.selectedPresetId && presets.some(p => p.id === parsed.selectedPresetId)) {
        selectedPresetId.value = parsed.selectedPresetId
      }

      const importedName = parsed.simulationName || incomingConfig.simulationName
      if (importedName) {
        simulationName.value = String(importedName).replace(/\.db$/i, '')
        config.value.simulationName = simulationName.value
      }
      if (parsed.stepDelay !== undefined) {
        stepDelay.value = parsed.stepDelay
      } else if (incomingConfig.stepDelay !== undefined) {
        stepDelay.value = incomingConfig.stepDelay
      }

      // Sync minutesPerStep display without overwriting imported stepsPerDay
      if (config.value.stepsPerDay && config.value.stepsPerDay > 0) {
        suppressMinutesWatch = true
        minutesPerStep.value = Math.max(1, Math.round(240 / config.value.stepsPerDay))
        await nextTick()
        suppressMinutesWatch = false
      }

      // Restore manual scheduled events cleanly
      const importedManual = extractManualEvents(parsed.manualEvents ?? parsed.scheduledEvents ?? [])
      if (!isRunning.value) {
        await controlApi.clearEvents()
        for (const ev of importedManual) {
          if (ev.eventType === 'SHOCK') {
            await controlApi.injectMarketShock(ev)
          } else {
            await controlApi.injectPolicyEvent(ev.day, ev.policyType, ev.value, ev.description)
          }
        }
        await loadEvents()
      }

      message.success(
        `Configuration loaded · Scenario: ${config.value.scenarioName} · Manual Events: ${importedManual.length}`
      )
    } catch (err: any) {
      message.error('Failed to parse configuration file: ' + err.message)
    }
  }
  reader.readAsText(file)
}


// Computed Total Days & Progress (Dynamically tracks running session)
const displayTotalDays = computed(() => {
  if (hasSession.value && status.value.totalDays && status.value.totalDays > 0) {
    return status.value.totalDays
  }
  return config.value.simulationDays || 600
})

const displayProgress = computed(() => {
  const total = displayTotalDays.value
  if (hasSession.value && total > 0 && status.value.currentDay > 0) {
    return Math.min(100, Math.max(0, (status.value.currentDay / total) * 100))
  }
  return hasSession.value ? Math.min(100, Math.max(0, status.value.progress || 0)) : 0
})

// Computed Status
const hasSession = computed(() => status.value.sessionId !== null && status.value.state !== 'NO_SESSION')
const isRunning = computed(() => status.value.state === 'RUNNING')
const isPaused = computed(() => status.value.state === 'PAUSED')

const displayDelayMs = computed(() =>
  hasSession.value && status.value.effectiveDelayMs !== undefined
    ? status.value.effectiveDelayMs
    : stepDelay.value
)

const effectiveCbLimitLabel = computed(() => {
  const th = hasSession.value && metrics.value.circuitBreakerThreshold !== undefined
    ? Number(metrics.value.circuitBreakerThreshold)
    : Number(config.value.circuitBreakerThreshold)
  if (!isFinite(th) || th <= 0) return 'Disabled'
  if (th >= 1.0) return 'Suspended'
  return `±${(th * 100).toFixed(1)}%`
})

// Start Split Dropdown & Batch Loop Run State
const showBatchModal = ref(false)
const batchRepeatCount = ref(5)
const batchBaseName = ref('')
const batchSeedMode = ref<'RANDOM_EACH' | 'INCREMENTAL' | 'FIXED'>('RANDOM_EACH')
const batchSubmitting = ref(false)

const startDropdownOptions = [
  { label: 'Run Once', key: 'single' },
  { label: 'Loop Simulation Run', key: 'batch' },
  { label: 'Config Queue Run', key: 'queue' }
]

const batchPreviewNames = computed(() => {
  const raw = (batchBaseName.value || simulationName.value || 'LoopSim').trim().replace(/\.db$/i, '')
  const count = Math.max(1, Math.min(100, Number(batchRepeatCount.value) || 1))
  if (count <= 5) {
    return Array.from({ length: count }, (_, idx) => `${raw}_${idx + 1}.db`)
  }
  return [`${raw}_1.db`, `${raw}_2.db`, `${raw}_3.db`, '...', `${raw}_${count}.db`]
})

function openBatchModal() {
  batchBaseName.value = (simulationName.value || generateDefaultName()).replace(/\.db$/i, '')
  showBatchModal.value = true
}

// Config Queue Run State
interface QueueJobItem {
  id: number
  baseName: string
  repeatCount: number
  seedMode: 'RANDOM_EACH' | 'INCREMENTAL' | 'FIXED'
  seed: number | null
  config: Record<string, any>
  manualEvents: any[]
}

const showQueueModal = ref(false)
const queueJobs = ref<QueueJobItem[]>([])
const queueSubmitting = ref(false)
const queueFileInputRef = ref<HTMLInputElement | null>(null)
let nextQueueJobId = 1

const totalQueueRuns = computed(() =>
  queueJobs.value.reduce((acc, j) => acc + Math.max(1, Number(j.repeatCount) || 1), 0)
)

function openQueueModal() {
  if (queueJobs.value.length === 0) {
    addCurrentConfigToQueue()
  }
  showQueueModal.value = true
}

function addCurrentConfigToQueue() {
  const baseName = (simulationName.value || generateDefaultName()).trim().replace(/\.db$/i, '')
  const clonedConfig = JSON.parse(JSON.stringify({ ...config.value, stepDelay: stepDelay.value }))
  const manualEvents = extractManualEvents(scheduledEvents.value)
  queueJobs.value.push({
    id: nextQueueJobId++,
    baseName,
    repeatCount: 5,
    seedMode: 'RANDOM_EACH',
    seed: clonedConfig.seed ?? null,
    config: clonedConfig,
    manualEvents
  })
}

function triggerQueueImportFiles() {
  if (queueFileInputRef.value) {
    queueFileInputRef.value.value = ''
    queueFileInputRef.value.click()
  }
}

async function handleQueueFilesImport(event: Event) {
  const target = event.target as HTMLInputElement
  const files = target.files
  if (!files || files.length === 0) return

  let added = 0
  for (const file of Array.from(files)) {
    try {
      const content = await file.text()
      const parsed = JSON.parse(content)
      const incomingConfig = parsed.config || parsed
      const mergedConfig = { ...config.value }
      for (const [key, value] of Object.entries(incomingConfig)) {
        if (key in mergedConfig) {
          (mergedConfig as any)[key] = value
        }
      }
      if (parsed.stepDelay !== undefined) {
        mergedConfig.stepDelay = parsed.stepDelay
      }
      const fallbackName = file.name.replace(/\.json$/i, '')
      const baseName = String(parsed.simulationName || incomingConfig.simulationName || fallbackName).trim().replace(/\.db$/i, '')
      const manualEvents = extractManualEvents(parsed.manualEvents ?? parsed.scheduledEvents ?? [])
      const seedVal = incomingConfig.seed ?? parsed.seed ?? null

      queueJobs.value.push({
        id: nextQueueJobId++,
        baseName,
        repeatCount: 5,
        seedMode: 'RANDOM_EACH',
        seed: seedVal,
        config: mergedConfig,
        manualEvents
      })
      added++
    } catch (err: any) {
      message.error(`Failed to load ${file.name}: ${err.message}`)
    }
  }
  if (added > 0) {
    message.success(`Added ${added} configurations to queue`)
  }
}

function moveQueueJob(index: number, delta: number) {
  const nextIdx = index + delta
  if (nextIdx < 0 || nextIdx >= queueJobs.value.length) return
  const arr = [...queueJobs.value]
  const tmp = arr[index]
  arr[index] = arr[nextIdx]
  arr[nextIdx] = tmp
  queueJobs.value = arr
}

function removeQueueJob(index: number) {
  queueJobs.value.splice(index, 1)
}

function getJobPreviewNames(job: QueueJobItem): string[] {
  const raw = (job.baseName || 'QueueSim').trim().replace(/\.db$/i, '')
  const count = Math.max(1, Math.min(100, Number(job.repeatCount) || 1))
  if (count <= 4) {
    return Array.from({ length: count }, (_, idx) => `${raw}_${idx + 1}.db`)
  }
  return [`${raw}_1.db`, `${raw}_2.db`, '...', `${raw}_${count}.db`]
}

async function startConfigQueue() {
  if (queueJobs.value.length === 0) return
  queueSubmitting.value = true
  try {
    const jobsPayload = queueJobs.value.map(job => ({
      baseName: (job.baseName || 'QueueSim').trim().replace(/\.db$/i, ''),
      repeatCount: Math.max(1, Math.min(100, Number(job.repeatCount) || 1)),
      seedMode: job.seedMode,
      seed: job.seedMode === 'RANDOM_EACH' ? null : (job.seed ?? null),
      config: {
        ...job.config,
        simulationName: (job.baseName || 'QueueSim').trim().replace(/\.db$/i, ''),
        seed: job.seedMode === 'RANDOM_EACH' ? null : (job.seed ?? null)
      },
      manualEvents: job.manualEvents || []
    }))
    await controlApi.startQueue({ jobs: jobsPayload })
    showQueueModal.value = false
    message.success(`Started config queue · ${jobsPayload.length} configs · ${totalQueueRuns.value} runs`)
    await loadStatus()
    await loadMetrics()
    await loadEvents()
  } catch (e: any) {
    message.error(e.response?.data?.error || 'Failed to start config queue')
  } finally {
    queueSubmitting.value = false
  }
}

function handleStartMenuSelect(key: string) {
  if (key === 'single') {
    startSimulation()
  } else if (key === 'batch') {
    openBatchModal()
  } else if (key === 'queue') {
    openQueueModal()
  }
}

async function startBatchSimulation() {
  const repeatCount = Math.max(1, Math.min(100, Number(batchRepeatCount.value) || 5))
  const baseName = (batchBaseName.value || simulationName.value || generateDefaultName()).trim().replace(/\.db$/i, '')
  batchSubmitting.value = true
  try {
    const payloadConfig = {
      ...config.value,
      simulationName: baseName,
      stepDelay: stepDelay.value
    }
    await controlApi.startBatch({
      config: payloadConfig,
      repeatCount,
      seedMode: batchSeedMode.value,
      baseName
    })
    showBatchModal.value = false
    message.success(`Started loop run · ${repeatCount} runs: ${baseName}_1 .. ${baseName}_${repeatCount}`)
    await loadStatus()
    await loadMetrics()
    await loadEvents()
  } catch (e: any) {
    message.error(e.response?.data?.error || 'Failed to start loop simulation')
  } finally {
    batchSubmitting.value = false
  }
}

const statusTagType = computed(() => {
  switch (status.value.state) {
    case 'RUNNING': return 'success'
    case 'PAUSED': return 'warning'
    case 'COMPLETED': return 'info'
    case 'ERROR': return 'error'
    default: return 'default'
  }
})

function formatLargeNumber(n: number) {
  if (n === null || n === undefined) return '-'
  if (Math.abs(n) >= 1e12) return (n / 1e12).toFixed(2) + ' T'
  if (Math.abs(n) >= 1e9) return (n / 1e9).toFixed(2) + ' B'
  if (Math.abs(n) >= 1e6) return (n / 1e6).toFixed(2) + ' M'
  if (Math.abs(n) >= 1e3) return (n / 1e3).toFixed(1) + ' K'
  return n.toFixed(0)
}

// Actions
async function loadStatus() {
  try {
    const data = await controlApi.getStatus() as any
    status.value = data
    if (data.speedMultiplier !== undefined) {
      currentSpeed.value = data.speedMultiplier
    }
    // Synchronize running/paused session parameters into form view
    if (data.state === 'RUNNING' || data.state === 'PAUSED') {
      if (data.totalDays && data.totalDays > 0) {
        config.value.simulationDays = data.totalDays
      }
      if (data.totalAgents && data.totalAgents > 0) {
        config.value.totalAgents = data.totalAgents
      }
      if (data.totalStepsPerDay && data.totalStepsPerDay > 0) {
        config.value.stepsPerDay = data.totalStepsPerDay
      }
      if (data.simulationName) {
        simulationName.value = data.simulationName
      }
    }
  } catch (e) {}
}

async function loadMetrics() {
  try {
    const data = await controlApi.getMetrics() as any
    metrics.value = data
  } catch (e) {}
}

async function loadEvents() {
  try {
    const list = await controlApi.getEvents() as any[]
    scheduledEvents.value = list || []
  } catch (e) {}
}

async function startSimulation() {
  try {
    const payload = {
      ...config.value,
      simulationName: simulationName.value,
      stepDelay: stepDelay.value
    }
    await controlApi.start(payload)
    message.success(`Simulation started: ${simulationName.value}`)
    await loadStatus()
    await loadMetrics()
    await loadEvents()
  } catch (e: any) {
    message.error(e.response?.data?.error || 'Failed to start simulation')
  }
}

async function pauseSimulation() {
  try {
    await controlApi.pause()
    message.info('Simulation paused')
    await loadStatus()
  } catch (e) {
    message.error('Failed to pause')
  }
}

async function resumeSimulation() {
  try {
    await controlApi.resume()
    message.success('Simulation resumed')
    await loadStatus()
  } catch (e) {
    message.error('Failed to resume')
  }
}

async function stopSimulation() {
  dialog.warning({
    title: 'Stop Simulation',
    content: 'Are you sure you want to stop the active simulation session?',
    positiveText: 'Stop Now',
    negativeText: 'Cancel',
    onPositiveClick: async () => {
      try {
        await controlApi.stop()
        message.warning('Simulation stopped')
        await loadStatus()
        await store.fetchSimulations()
        await loadEvents()
      } catch (e) {
        message.error('Failed to stop simulation')
      }
    }
  })
}

async function resetSession() {
  try {
    await controlApi.reset()
    simulationName.value = generateDefaultName()
    config.value.simulationName = simulationName.value
    metrics.value = {
      circuitBreakerTriggered: false,
      circuitBreakerThreshold: config.value.circuitBreakerThreshold,
      dayReturn: 0.0,
      totalMarginCalls: 0,
      totalForcedLiquidations: 0,
      socialWealthPool: 0,
      totalAgents: 0
    }
    message.info('Session reset to idle state')
    await loadStatus()
    await store.fetchSimulations()
    await loadEvents()
  } catch (e) {
    message.error('Failed to reset session')
  }
}

async function applySpeed(multiplier: number) {
  try {
    if (multiplier === 0) {
      stepDelay.value = 0
      await controlApi.setSpeed(1000)
      message.success('Speed set to MAX (0ms delay)')
    } else {
      await controlApi.setSpeed(multiplier)
      currentSpeed.value = multiplier
      message.success(`Speed set to ${multiplier}x`)
    }
  } catch (e) {
    message.error('Failed to update speed')
  }
}

async function applyDelayChange(val: number | null) {
  if (val === null) return
  stepDelay.value = val
  if (val === 0) {
    currentSpeed.value = 0
  }
}

async function openInAnalytics() {
  const target = (status.value.simulationName || simulationName.value) + '.db'
  await store.switchToSimulation(target)
  message.success(`Loaded ${target} into workspace!`)
  router.push({ name: 'market' })
}

// Scheduled Events State
const eventCategory = ref<'POLICY' | 'SHOCK'>('POLICY')

const policyForm = ref({
  day: 100,
  policyType: 'CIRCUIT_BREAKER',
  value: 0.05,
  description: ''
})

const shockForm = ref({
  day: 100,
  shockType: 'SENTIMENT_CRASH',
  magnitude: 0.25,
  halfLifeDays: 5,
  targetSector: 'ALL',
  targetTraderId: -1,
  description: ''
})

const scheduledEvents = ref<any[]>([])

const displayedEvents = computed(() => {
  if (hasSession.value) {
    return scheduledEvents.value
  }
  const scenarioEvts = (selectedScenarioMeta.value?.events || []).map((e: any) => ({
    ...e,
    source: e.source || 'SCENARIO',
    status: e.status || 'PENDING'
  }))
  const manualEvts = (scheduledEvents.value || []).map((e: any) => ({
    ...e,
    source: e.source || 'MANUAL'
  }))
  return [...scenarioEvts, ...manualEvts].sort((a, b) => (a.day ?? 0) - (b.day ?? 0))
})

const policyTypeOptions = [
  { label: 'Price Limit', value: 'PRICE_LIMIT' },
  { label: 'Circuit Breaker', value: 'CIRCUIT_BREAKER' },
  { label: 'Max Leverage', value: 'LEVERAGE' },
  { label: 'Settlement Cycle', value: 'SETTLEMENT' },
  { label: 'Benchmark Interest Rate', value: 'BENCHMARK_RATE' },
  { label: 'Required Reserve Ratio', value: 'REQUIRED_RESERVE_RATIO' },
  { label: 'Stamp Duty', value: 'STAMP_DUTY' },
  { label: 'Capital Gains Tax', value: 'CAPITAL_GAINS_TAX' },
  { label: 'Dividend Tax', value: 'DIVIDEND_TAX' },
  { label: 'Disclosure Period', value: 'DISCLOSURE_PERIOD' },
  { label: 'Opinion Censorship Damping', value: 'OPINION_CENSORSHIP' }
]

const shockTypeOptions = [
  { label: 'Sentiment Crash', value: 'SENTIMENT_CRASH' },
  { label: 'Rating Downgrade', value: 'RATING_DOWNGRADE' },
  { label: 'Liquidity Squeeze', value: 'LIQUIDITY_SQUEEZE' },
  { label: 'Capital Injection', value: 'CAPITAL_INJECTION' }
]

const targetSectorOptions = [
  { label: 'All Sectors', value: 'ALL' },
  { label: 'Technology', value: 'TECH' },
  { label: 'Healthcare', value: 'HEALTHCARE' },
  { label: 'Consumer', value: 'CONSUMER' },
  { label: 'Finance', value: 'FINANCE' },
  { label: 'Industry', value: 'INDUSTRY' },
  { label: 'Energy', value: 'ENERGY' }
]

const eventColumns = [
  { title: '#', key: 'id', width: 60 },
  { title: 'Day', key: 'day', width: 85, render: (r: any) => `Day ${r.day}` },
  {
    title: 'Source',
    key: 'source',
    width: 105,
    render: (r: any) => {
      const isScenario = r.source === 'SCENARIO'
      return h(
        NTag,
        {
          type: isScenario ? 'default' : 'primary',
          size: 'small',
          bordered: true
        },
        { default: () => isScenario ? 'SCENARIO' : 'MANUAL' }
      )
    }
  },
  {
    title: 'Category',
    key: 'eventType',
    width: 100,
    render: (r: any) => {
      const isShock = r.eventType === 'SHOCK' || r.shockType !== undefined
      return h(
        NTag,
        {
          type: isShock ? 'error' : 'info',
          size: 'small',
          round: true
        },
        { default: () => isShock ? 'SHOCK' : 'POLICY' }
      )
    }
  },
  {
    title: 'Type',
    key: 'subtype',
    width: 170,
    render: (r: any) => r.subtype || r.policyType || r.shockType
  },
  {
    title: 'Parameters',
    key: 'value',
    width: 220,
    render: (r: any) => {
      if (r.eventType === 'SHOCK' || r.shockType) {
        const mag = ((r.magnitude || r.value || 0) * 100).toFixed(0) + '%'
        const hl = r.halfLifeDays ? `${r.halfLifeDays}d` : '-'
        const sec = r.targetSector || 'ALL'
        return `Intensity: ${mag} | Decay: ${hl} | Target: ${sec}`
      }
      const type = r.policyType || r.subtype
      const v = r.value !== undefined ? r.value : r.magnitude
      if (type === 'PRICE_LIMIT' || type === 'CIRCUIT_BREAKER') {
        if (type === 'CIRCUIT_BREAKER' && Number(v) <= 0) return 'Disabled'
        return `±${(v * 100).toFixed(1)}%`
      }
      if (type === 'LEVERAGE') return `${v.toFixed(1)}x`
      if (type === 'SETTLEMENT') return `T+${v}`
      if (type === 'BENCHMARK_RATE' || type === 'REQUIRED_RESERVE_RATIO' || type === 'CAPITAL_GAINS_TAX' || type === 'DIVIDEND_TAX') return `${(v * 100).toFixed(1)}%`
      if (type === 'STAMP_DUTY') return `${(v * 1000).toFixed(1)}‰`
      if (type === 'DISCLOSURE_PERIOD') return `${v} days`
      if (type === 'OPINION_CENSORSHIP') return `Damping: ${v.toFixed(2)}`
      return String(v)
    }
  },
  { title: 'Description', key: 'description' },
  {
    title: 'Status',
    key: 'status',
    width: 120,
    render: (r: any) => {
      const isExecuted = r.status === 'EXECUTED' || r.executed
      return h(
        NTag,
        {
          type: isExecuted ? 'success' : 'warning',
          size: 'small',
          round: true
        },
        { default: () => isExecuted ? 'EXECUTED' : 'PENDING' }
      )
    }
  }
]

async function injectPolicyEvent() {
  try {
    await controlApi.injectPolicyEvent(
      policyForm.value.day,
      policyForm.value.policyType,
      policyForm.value.value,
      policyForm.value.description || undefined
    )
    message.success(`Policy event scheduled for Day ${policyForm.value.day}`)
    await loadEvents()
  } catch (e: any) {
    message.error('Failed to schedule policy: ' + (e.response?.data?.error || e.message))
  }
}

async function injectMarketShock() {
  try {
    await controlApi.injectMarketShock({
      day: shockForm.value.day,
      shockType: shockForm.value.shockType,
      magnitude: shockForm.value.magnitude,
      halfLifeDays: shockForm.value.halfLifeDays,
      targetSector: shockForm.value.targetSector,
      targetTraderId: shockForm.value.targetTraderId,
      description: shockForm.value.description || undefined
    })
    message.success(`Market shock scheduled for Day ${shockForm.value.day}`)
    await loadEvents()
  } catch (e: any) {
    message.error('Failed to schedule shock: ' + (e.response?.data?.error || e.message))
  }
}

onMounted(async () => {
  await loadScenarios()
  await loadStatus()
  await loadEvents()
  if (hasSession.value) {
    await loadMetrics()
  }

  let prevState = status.value.state
  let prevBatchRunning = status.value.batchRunning

  pollInterval = window.setInterval(async () => {
    await loadStatus()
    const nowState = status.value.state
    const nowBatch = status.value.batchRunning
    if (isRunning.value || isPaused.value || nowBatch) {
      await loadMetrics()
      await loadEvents()
    } else if ((prevState === 'RUNNING' && nowState === 'COMPLETED') || (prevBatchRunning && !nowBatch)) {
      await loadMetrics()
      await loadEvents()
      await store.fetchSimulations()
    }
    prevState = nowState
    prevBatchRunning = nowBatch
  }, 600)
})

onUnmounted(() => {
  if (pollInterval) {
    clearInterval(pollInterval)
  }
})
</script>

<style scoped>
.control-container {
  display: flex;
  flex-direction: column;
  gap: 16px;
  padding-bottom: 32px;
}

.mission-control-card {
  background: linear-gradient(135deg, rgba(32, 128, 240, 0.03) 0%, rgba(24, 160, 88, 0.03) 100%);
  border-radius: 12px;
}

.hud-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
  flex-wrap: wrap;
  gap: 16px;
  margin-bottom: 20px;
}

.hud-title-group {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.title-with-badge {
  display: flex;
  align-items: center;
  gap: 12px;
}

.title-icon {
  color: #2080f0;
}

.title-text {
  margin: 0;
  font-size: 22px;
  font-weight: 700;
  letter-spacing: -0.5px;
}

.status-dot {
  display: inline-block;
  width: 8px;
  height: 8px;
  border-radius: 50%;
  background: currentColor;
  margin-right: 6px;
}

.status-dot.pulsing {
  animation: pulse 1.5s infinite;
}

@keyframes pulse {
  0% { transform: scale(0.95); opacity: 0.8; }
  50% { transform: scale(1.4); opacity: 1; }
  100% { transform: scale(0.95); opacity: 0.8; }
}

.hud-subtitle {
  font-size: 13px;
  opacity: 0.7;
}

.hud-subtitle code {
  background: rgba(128, 128, 128, 0.15);
  padding: 2px 6px;
  border-radius: 4px;
  font-family: monospace;
}

.hud-action-group {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}

.start-btn {
  font-weight: 600;
  box-shadow: 0 2px 8px rgba(32, 128, 240, 0.3);
}

.analyze-btn {
  font-weight: 600;
}

.progress-section {
  background: rgba(128, 128, 128, 0.06);
  padding: 14px 18px;
  border-radius: 8px;
  margin-bottom: 20px;
}

.progress-meta {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-bottom: 8px;
}

.meta-label {
  font-size: 14px;
}

.step-counter {
  margin-left: 8px;
  opacity: 0.6;
  font-size: 12px;
}

.meta-percentage {
  font-weight: 700;
  font-size: 16px;
}

.speed-control-bar {
  display: flex;
  align-items: center;
  gap: 16px;
  margin-top: 14px;
  flex-wrap: wrap;
}

.speed-item {
  display: flex;
  align-items: center;
  gap: 8px;
}

.sub-label {
  font-size: 12px;
  opacity: 0.7;
}

.telemetry-grid {
  margin-top: 4px;
}

.telemetry-card {
  background: rgba(128, 128, 128, 0.05);
  border: 1px solid rgba(128, 128, 128, 0.1);
  padding: 12px 14px;
  border-radius: 8px;
  text-align: center;
  display: flex;
  flex-direction: column;
  justify-content: space-between;
  min-height: 84px;
}

.card-header-row {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-bottom: 4px;
}

.speed-tag {
  font-weight: 600;
  font-size: 10px;
}

.card-label {
  font-size: 11px;
  text-transform: uppercase;
  letter-spacing: 0.5px;
  opacity: 0.65;
}

.card-value {
  font-size: 18px;
  font-weight: 700;
  margin: 2px 0;
}

.card-value.highlight {
  color: #2080f0;
}

.card-value.warning {
  color: #f0a020;
}

.card-value.danger {
  color: #d03050;
}

.text-success {
  color: #18a058;
}

.text-warning {
  color: #f0a020;
}

.card-subtext {
  font-size: 11px;
  opacity: 0.65;
  font-family: monospace;
}

.preset-card {
  background: rgba(128, 128, 128, 0.03);
  border-radius: 8px;
}

.preset-container {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 16px;
  flex-wrap: wrap;
}

.preset-left {
  display: flex;
  align-items: center;
  gap: 16px;
  flex-wrap: wrap;
}

.config-actions {
  display: flex;
  align-items: center;
  gap: 10px;
}

.preset-title {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 13px;
  font-weight: 600;
  opacity: 0.85;
}

.preset-select-group {
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
}

.preset-desc-text {
  font-size: 12px;
}

.config-tabs {
  background: transparent;
}

.sub-section-title {
  font-size: 14px;
  font-weight: 600;
  margin-bottom: 12px;
  opacity: 0.85;
  border-left: 3px solid #2080f0;
  padding-left: 8px;
}

.slider-val {
  margin-left: 12px;
  font-size: 12px;
  opacity: 0.8;
  font-family: monospace;
}

.slider-input-row {
  display: flex;
  align-items: center;
  gap: 8px;
  width: 100%;
}

.slider-val-compact {
  font-size: 11px;
  opacity: 0.78;
  font-family: monospace;
  white-space: nowrap;
}

.factor-group-card {
  border-radius: 8px;
}
</style>
