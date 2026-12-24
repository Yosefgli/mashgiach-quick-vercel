// A stand-in for the kashrut system, with made-up data, for `npm run demo` and the tests.
import { createServer } from 'node:http'

const uid = '00000000-0000-4000-8000-000000000001'
const id = n => `10000000-0000-4000-8000-${String(n).padStart(12, '0')}`
export const jwt = (exp = Math.floor(Date.now() / 1000) + 3600) =>
  ['{"alg":"none"}', JSON.stringify({ sub: uid, email: 'demo@example.com', exp, role: 'authenticated' }), 'x'].map(s => Buffer.from(s).toString('base64url')).join('.')

export function demoSystem() {
  const log = [], visits = [], photos = []
  const place = (n, name, lat, lng, more) => ({ id: id(n), name, city: 'פוקט', address: `Demo Rd ${n}, Patong`, status: 'active', lat, lng, contact_phone: '0000000000', opening_hours: 'א-ה 11:00-00:00', kashrus_certificate_expires_on: '2099-12-31', ...more })
  const places = [
    place(1, 'מסעדת הדגמה', 7.8960, 98.2960),
    place(2, 'פיצה לדוגמה', 7.8964, 98.2963, { kashrus_certificate_expires_on: new Date(Date.now() + 9 * 864e5).toISOString().slice(0, 10) }),
    place(3, 'קונדיטוריה לניסיון', 7.8804, 98.3923),
  ]
  const items = ['הדלקת אש', 'בדיקת ירק עלים', 'בדיקת אורז', 'הפרשת חלה', 'בדיקת מקררים'].map((name, i) => ({ id: id(100 + i), name, frequency: i === 4 ? 'weekly' : 'daily' }))
  const reports = [{ id: id(300), report_type: 'deficiency', description: 'חסה הגיעה בלי סימון ספק', admin_status: 'in_progress', created_at: new Date(Date.now() - 864e5).toISOString(), location: { name: places[0].name } }]
  const absences = []

  const server = createServer(async (req, res) => {
    const chunks = []
    for await (const c of req) chunks.push(c)
    const raw = Buffer.concat(chunks).toString('latin1')
    const url = new URL(req.url, 'http://x'), path = url.pathname
    let body
    try { body = JSON.parse(Buffer.concat(chunks).toString()) } catch {}
    log.push({ method: req.method, path, query: url.search, headers: req.headers, body, raw })
    const send = (status, data) => { res.writeHead(status, { 'Content-Type': 'application/json' }); res.end(JSON.stringify(data)) }

    if (path === '/auth/v1/token') {
      if (body.password === 'wrong') return send(400, { error_code: 'invalid_credentials' })
      return send(200, { access_token: jwt(), refresh_token: 'fresh', expires_at: Math.floor(Date.now() / 1000) + 3600 })
    }
    if (path === '/auth/v1/logout') return send(204, {})
    const table = /^\/rest\/v1\/(\w+)/.exec(path)?.[1]
    if (table) return send(200, {
      profiles: { full_name: 'משגיח לדוגמה', role: 'inspector', vacation_days_remaining: 14 },
      inspector_locations: places.map(location => ({ location })),
      visit_logs: [...visits].reverse(),
      checklist_items: url.searchParams.get('location_id') === 'is.null' ? items : [],
      absence_requests: absences, deficiency_reports: reports,
    }[table] ?? [])

    if (!req.headers.cookie?.includes('auth-token=base64-')) { res.writeHead(307, { Location: '/login' }); return res.end() }
    switch (path.replace('/api/inspector/', '')) {
      case 'scan': {
        const v = { id: id(200 + visits.length), action_type: body.expected_action, location_id: body.location_id, created_at: new Date().toISOString(), auto_closed_at: null }
        visits.push(v)
        return send(200, { success: true, action_type: v.action_type, visit_log_id: v.id, location_id: v.location_id, has_checklist: v.action_type === 'exit' })
      }
      case 'app-settings': return send(200, { require_proof_photo: true })
      case 'visit-photos':
        if (req.method === 'POST') photos.push({ id: id(400 + photos.length), checklist_item_id: /name="checklist_item_id"\r\n\r\n([\w-]+)/.exec(raw)?.[1] })
        return send(200, req.method === 'POST' ? photos.at(-1) : photos)
      case 'report': reports.unshift({ id: id(301 + reports.length), ...body, admin_status: 'open', created_at: new Date().toISOString(), location: places.find(p => p.id === body.location_id) }); return send(200, { report_id: reports[0].id })
      case 'absence': absences.unshift({ id: id(500 + absences.length), ...body, admin_status: 'pending', created_at: new Date().toISOString() }); return send(200, { success: true })
      case 'replacements': return send(200, { inspectors: [{ id: id(600), full_name: 'מחליף לדוגמה' }] })
      default: return send(200, { success: true })
    }
  })
  return { server, log }
}
