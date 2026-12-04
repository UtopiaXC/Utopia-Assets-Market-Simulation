import type { SimulationEventItem } from '@/stores/simulation'

export type EventCategory = 'POLICY' | 'SHOCK' | 'CIRCUIT_BREAKER' | 'OTHER'

export function getEventCategory(event: SimulationEventItem): EventCategory {
  const cat = (event.eventCategory || '').toUpperCase()
  if (cat === 'POLICY' || cat === 'SHOCK' || cat === 'CIRCUIT_BREAKER') {
    return cat
  }
  const raw = (event.eventType || '').toUpperCase()
  if (raw === 'POLICY_CHANGE' || raw === 'POLICY') return 'POLICY'
  if (raw === 'MARKET_SHOCK' || raw === 'SHOCK') return 'SHOCK'
  if (raw === 'CIRCUIT_BREAKER') return 'CIRCUIT_BREAKER'
  return 'OTHER'
}

export function getEventColor(category: EventCategory): string {
  switch (category) {
    case 'POLICY':
      return '#f59e0b'
    case 'SHOCK':
      return '#ef4444'
    case 'CIRCUIT_BREAKER':
      return '#a855f7'
    default:
      return '#38bdf8'
  }
}

export function getEventBadge(category: EventCategory): string {
  switch (category) {
    case 'POLICY':
      return 'P'
    case 'SHOCK':
      return 'S'
    case 'CIRCUIT_BREAKER':
      return 'CB'
    default:
      return 'E'
  }
}

export function formatEventShortLabel(event: SimulationEventItem): string {
  const cat = getEventCategory(event)
  const sub = (event.subtype || event.policyType || event.shockType || '').toUpperCase()

  if (cat === 'CIRCUIT_BREAKER') {
    if (typeof event.dayReturn === 'number') {
      return `CB ${(event.dayReturn * 100).toFixed(1)}%`
    }
    return 'CB Halt'
  }

  if (cat === 'POLICY') {
    const val = typeof event.value === 'number' ? event.value : Number(event.magnitude)
    switch (sub) {
      case 'PRICE_LIMIT':
        return isFinite(val) ? `P: Limit ±${(val * 100).toFixed(0)}%` : 'P: Price Limit'
      case 'CIRCUIT_BREAKER':
        return isFinite(val) ? (val <= 0 ? 'P: CB Off' : `P: CB ±${(val * 100).toFixed(1)}%`) : 'P: CB'
      case 'LEVERAGE':
        return isFinite(val) ? `P: Lev ${val.toFixed(1)}x` : 'P: Leverage'
      case 'SETTLEMENT':
        return isFinite(val) ? `P: T+${Math.round(val)}` : 'P: Settle'
      case 'STAMP_DUTY':
        return isFinite(val) ? `P: Stamp ${(val * 1000).toFixed(1)}‰` : 'P: Stamp Duty'
      case 'BENCHMARK_RATE':
        return isFinite(val) ? `P: Rate ${(val * 100).toFixed(2)}%` : 'P: Rate'
      case 'REQUIRED_RESERVE_RATIO':
        return isFinite(val) ? `P: RRR ${(val * 100).toFixed(1)}%` : 'P: RRR'
      case 'CAPITAL_GAINS_TAX':
        return isFinite(val) ? `P: CapTax ${(val * 100).toFixed(1)}%` : 'P: CapTax'
      case 'DIVIDEND_TAX':
        return isFinite(val) ? `P: DivTax ${(val * 100).toFixed(1)}%` : 'P: DivTax'
      case 'OPINION_CENSORSHIP':
        return isFinite(val) ? `P: Censor ${(val * 100).toFixed(0)}%` : 'P: Censor'
      case 'DISCLOSURE_PERIOD':
        return isFinite(val) ? `P: Discl ${Math.round(val)}d` : 'P: Discl'
      default:
        return sub ? `P: ${sub}` : 'Policy'
    }
  }

  if (cat === 'SHOCK') {
    const mag = typeof event.magnitude === 'number' ? event.magnitude : Number(event.value)
    switch (sub) {
      case 'SENTIMENT_CRASH':
        return isFinite(mag) ? `S: Crash -${(mag * 100).toFixed(0)}%` : 'S: Crash'
      case 'RATING_DOWNGRADE':
        return isFinite(mag) ? `S: Downgrade ${(mag * 100).toFixed(0)}%` : 'S: Downgrade'
      case 'LIQUIDITY_SQUEEZE':
        return isFinite(mag) ? `S: Squeeze ${(mag * 100).toFixed(0)}%` : 'S: Squeeze'
      case 'CAPITAL_INJECTION':
        return isFinite(mag) ? `S: Bailout +${(mag * 100).toFixed(0)}%` : 'S: Bailout'
      default:
        return sub ? `S: ${sub}` : 'Shock'
    }
  }

  return event.eventType || 'Event'
}

export function formatEventParamSummary(event: SimulationEventItem): string {
  const parts: string[] = []
  if (typeof event.value === 'number') {
    parts.push(`value=${event.value}`)
  } else if (typeof event.magnitude === 'number') {
    parts.push(`magnitude=${event.magnitude}`)
  }
  if (typeof event.halfLifeDays === 'number' && event.halfLifeDays > 0) {
    parts.push(`halfLife=${event.halfLifeDays}d`)
  }
  if (event.targetSector && event.targetSector !== 'ALL') {
    parts.push(`sector=${event.targetSector}`)
  }
  if (typeof event.targetTraderId === 'number' && event.targetTraderId >= 0) {
    parts.push(`trader=${event.targetTraderId}`)
  }
  if (typeof event.dayReturn === 'number') {
    parts.push(`return=${(event.dayReturn * 100).toFixed(2)}%`)
  }
  if (typeof event.threshold === 'number') {
    parts.push(`threshold=±${(event.threshold * 100).toFixed(2)}%`)
  }
  return parts.length > 0 ? parts.join(', ') : '-'
}

function escapeHtml(text: string): string {
  return text
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
}

function getPrimaryEvent(eventsOnDay: SimulationEventItem[]): SimulationEventItem {
  const priority: Record<EventCategory, number> = {
    CIRCUIT_BREAKER: 3,
    SHOCK: 2,
    POLICY: 1,
    OTHER: 0
  }
  let best = eventsOnDay[0]
  let bestScore = priority[getEventCategory(best)]
  for (let i = 1; i < eventsOnDay.length; i++) {
    const score = priority[getEventCategory(eventsOnDay[i])]
    if (score > bestScore) {
      best = eventsOnDay[i]
      bestScore = score
    }
  }
  return best
}

export function formatEventTooltipHtml(eventsOnDay: SimulationEventItem[], simName?: string): string {
  if (!eventsOnDay || eventsOnDay.length === 0) return ''
  const day = eventsOnDay[0].day
  const header = simName
    ? `<div style="font-weight:700;margin-bottom:4px;">[${escapeHtml(simName)}] Day ${day}</div>`
    : `<div style="font-weight:700;margin-bottom:4px;">Day ${day} Market Events</div>`

  const rows = eventsOnDay.map(e => {
    const cat = getEventCategory(e)
    const color = getEventColor(cat)
    const badge = getEventBadge(cat)
    const title = escapeHtml(formatEventShortLabel(e))
    const desc = e.description ? `<div style="opacity:0.85;font-size:11px;margin-top:2px;">${escapeHtml(e.description)}</div>` : ''
    const source = e.source ? `<span style="opacity:0.65;font-size:11px;margin-left:6px;">(${escapeHtml(e.source)})</span>` : ''
    return (
      `<div style="margin-top:4px;padding-left:6px;border-left:3px solid ${color};">` +
      `<span style="display:inline-block;background:${color};color:#fff;font-weight:700;font-size:10px;padding:0 4px;border-radius:3px;margin-right:5px;">${badge}</span>` +
      `<strong>${title}</strong>${source}${desc}` +
      `</div>`
    )
  }).join('')

  return `<div style="max-width:300px;white-space:normal;line-height:1.4;">${header}${rows}</div>`
}

function groupEventsByDay(events: SimulationEventItem[]): Map<number, SimulationEventItem[]> {
  const grouped = new Map<number, SimulationEventItem[]>()
  for (const ev of events) {
    if (ev.executed === false) continue
    const day = Number(ev.day)
    if (!Number.isFinite(day)) continue
    const list = grouped.get(day) || []
    list.push(ev)
    grouped.set(day, list)
  }
  return grouped
}

export function buildSingleSimEventMarkLine(
  events: SimulationEventItem[],
  days: Array<number | string>,
  showLabel: boolean = true
) {
  if (!events || events.length === 0 || !days || days.length === 0) return undefined

  const dayIndexMap = new Map<number, number>()
  days.forEach((d, idx) => {
    const num = Number(d)
    if (Number.isFinite(num)) {
      dayIndexMap.set(num, idx)
    }
  })

  const grouped = groupEventsByDay(events)
  const lineData: any[] = []

  grouped.forEach((eventsOnDay, day) => {
    const xIndex = dayIndexMap.get(day)
    if (xIndex === undefined) return

    const primary = getPrimaryEvent(eventsOnDay)
    const color = getEventColor(getEventCategory(primary))
    const labelText = eventsOnDay.length > 1
      ? `${formatEventShortLabel(primary)} (+${eventsOnDay.length - 1})`
      : formatEventShortLabel(primary)

    lineData.push({
      xAxis: xIndex,
      lineStyle: {
        color,
        type: 'dashed',
        width: 1.5,
        opacity: 0.85
      },
      label: {
        show: showLabel,
        formatter: labelText,
        position: 'insideEndTop',
        color: '#ffffff',
        backgroundColor: color,
        padding: [2, 6],
        borderRadius: 3,
        fontSize: 10,
        fontWeight: 'bold'
      },
      tooltip: {
        trigger: 'item',
        confine: true,
        formatter: () => formatEventTooltipHtml(eventsOnDay)
      }
    })
  })

  if (lineData.length === 0) return undefined

  return {
    symbol: ['none', 'circle'],
    symbolSize: 6,
    silent: false,
    animation: false,
    data: lineData
  }
}

export function buildCompareCurveEventMarkPoints(
  simLabel: string,
  simColor: string,
  events: SimulationEventItem[],
  days: Array<number | string>,
  yValues: Array<number | null | undefined>
) {
  if (!events || events.length === 0 || !days || days.length === 0 || !yValues || yValues.length === 0) {
    return undefined
  }

  const dayIndexMap = new Map<number, number>()
  days.forEach((d, idx) => {
    const num = Number(d)
    if (Number.isFinite(num)) {
      dayIndexMap.set(num, idx)
    }
  })

  const grouped = groupEventsByDay(events)
  const points: any[] = []

  grouped.forEach((eventsOnDay, day) => {
    const xIndex = dayIndexMap.get(day)
    if (xIndex === undefined || xIndex >= yValues.length) return
    const rawY = yValues[xIndex]
    const yVal = rawY !== null && rawY !== undefined ? Number(rawY) : NaN
    if (!Number.isFinite(yVal)) return

    const primary = getPrimaryEvent(eventsOnDay)
    const category = getEventCategory(primary)
    const catColor = getEventColor(category)
    const badge = eventsOnDay.length > 1
      ? `${getEventBadge(category)}+`
      : getEventBadge(category)

    points.push({
      name: `${simLabel} D${day}`,
      coord: [xIndex, yVal],
      symbol: 'pin',
      symbolSize: category === 'CIRCUIT_BREAKER' ? 30 : 26,
      itemStyle: {
        color: simColor,
        borderColor: catColor,
        borderWidth: 2.5,
        shadowBlur: 6,
        shadowColor: 'rgba(0, 0, 0, 0.5)'
      },
      label: {
        show: true,
        formatter: badge,
        color: '#ffffff',
        fontSize: 9,
        fontWeight: 'bold'
      },
      tooltip: {
        trigger: 'item',
        confine: true,
        formatter: () => formatEventTooltipHtml(eventsOnDay, simLabel)
      }
    })
  })

  if (points.length === 0) return undefined

  return {
    silent: false,
    animation: false,
    data: points
  }
}
