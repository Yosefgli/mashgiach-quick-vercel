// The kashrut system's own rules, used here only to show the right button.
// Their server checks every report again.
export const MAX_ACCURACY = 300
const VISIT_MS = 12 * 3600_000

export const isInside = (v, now = Date.now()) =>
  !!v && v.action_type === 'entry' && !v.auto_closed_at && now - new Date(v.created_at) <= VISIT_MS

export function distance(a, b) {
  if (b.lat == null || b.lng == null) return null
  const rad = d => d * Math.PI / 180
  const h = Math.sin(rad(b.lat - a.lat) / 2) ** 2 +
    Math.cos(rad(a.lat)) * Math.cos(rad(b.lat)) * Math.sin(rad(b.lng - a.lng) / 2) ** 2
  return Math.round(12742e3 * Math.atan2(Math.sqrt(h), Math.sqrt(1 - h)))
}

export const inRange = (meters, accuracy) => meters != null && meters <= 100 + Math.min(accuracy ?? 0, 50)

/** Newest visit of each place. Rows arrive newest first. */
export function lastVisits(visits) {
  const last = {}
  for (const v of visits) if (v.location_id) last[v.location_id] ??= v
  return last
}

export function correctionProblem({ type, entry, exit }, nowLocal) {
  if (!exit || (type === 'missing_visit' && !entry)) return 'חסרה שעה.'
  if (exit > nowLocal) return 'שעת היציאה עוד לא הגיעה.'
  if (type === 'missing_visit' && entry >= exit) return 'הכניסה צריכה להיות לפני היציאה.'
  return ''
}
