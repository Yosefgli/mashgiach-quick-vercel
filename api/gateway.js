// The only server code: keeps the inspector's session in an HttpOnly cookie and
// passes a fixed list of calls to the kashrut system. Nothing is stored here.
const SITE = process.env.SITE_URL || 'https://mashgiach.tkpapps.com'
const SB = process.env.SUPABASE_URL || 'https://avgzxdfweopkmdldkivc.supabase.co'
// Public browser key, shipped in the kashrut site's own scripts. Not a secret.
const KEY = process.env.SUPABASE_ANON_KEY || 'eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.eyJpc3MiOiJzdXBhYmFzZSIsInJlZiI6ImF2Z3p4ZGZ3ZW9wa21kbGRraXZjIiwicm9sZSI6ImFub24iLCJpYXQiOjE3NzkwODU3NDQsImV4cCI6MjA5NDY2MTc0NH0.NYCNHLuR1dZ7h3_J4LYW32CQzXAuMEKXayHNUZUWZvs'
const SITE_COOKIE = 'sb-avgzxdfweopkmdldkivc-auth-token'
const UUID = /^[0-9a-f-]{36}$/i

// Calls sent on as they are to {SITE}/api/inspector/{name}
const PASS = {
  scan: ['POST'],
  'scan-correction': ['POST'],
  'exit-form': ['POST'],
  'visit-photos': ['POST'],
  report: ['POST'],
  'report-photos': ['POST'],
  absence: ['POST'],
  replacements: ['GET'],
  'certificate-url': ['GET'],
}

class Fail extends Error {
  constructor(status, code) { super(code); this.status = status; this.code = code }
}

const json = (status, body, cookie) => new Response(JSON.stringify(body), {
  status,
  headers: {
    'Content-Type': 'application/json; charset=utf-8',
    'Cache-Control': 'no-store',
    ...(cookie && { 'Set-Cookie': cookie }),
  },
})

const b64 = v => Buffer.from(JSON.stringify(v)).toString('base64url')
const unb64 = s => { try { return JSON.parse(Buffer.from(s, 'base64url').toString()) } catch { return null } }
const claims = token => unb64(token.split('.')[1] ?? '') ?? {}

const cookieFor = s => `session=${s ? b64(s) : ''}; Path=/api; HttpOnly; Secure; SameSite=Strict; Max-Age=${s ? 180 * 86400 : 0}`

function readSession(req) {
  const raw = /(?:^|;\s*)session=([^;]+)/.exec(req.headers.get('cookie') ?? '')?.[1]
  const s = raw && unb64(raw)
  return s?.at && s?.rt ? s : null
}

async function call(url, init = {}) {
  try {
    return await fetch(url, { redirect: 'manual', signal: AbortSignal.timeout(25_000), ...init })
  } catch {
    throw new Fail(504, 'upstream_unreachable')
  }
}

async function token(grant, body) {
  const r = await call(`${SB}/auth/v1/token?grant_type=${grant}`, {
    method: 'POST',
    headers: { apikey: KEY, 'Content-Type': 'application/json' },
    body: JSON.stringify(body),
  })
  if (r.status === 429) throw new Fail(429, 'too_many_attempts')
  if (r.status >= 500) throw new Fail(502, 'upstream_error')
  if (!r.ok) throw new Fail(401, grant === 'password' ? 'bad_login' : 'signed_out')
  const t = await r.json()
  return { at: t.access_token, rt: t.refresh_token, exp: t.expires_at ?? claims(t.access_token).exp }
}

// PostgREST read with the inspector's own rights
async function rows(s, path, one) {
  const r = await call(`${SB}/rest/v1/${path}`, {
    headers: {
      apikey: KEY,
      Authorization: `Bearer ${s.at}`,
      Accept: one ? 'application/vnd.pgrst.object+json' : 'application/json',
    },
  })
  if (r.status === 401) throw new Fail(401, 'signed_out')
  if (!r.ok) throw new Fail(502, 'upstream_error')
  return r.json()
}

// The kashrut site expects its own session cookie
function siteHeaders(s) {
  const c = claims(s.at)
  const session = {
    access_token: s.at, refresh_token: s.rt, expires_at: s.exp, token_type: 'bearer',
    expires_in: Math.max(0, s.exp - Math.floor(Date.now() / 1000)),
    user: { id: c.sub, email: c.email, aud: c.aud, role: c.role, app_metadata: c.app_metadata, user_metadata: c.user_metadata },
  }
  return { Accept: 'application/json', Origin: SITE, Referer: `${SITE}/inspector`, Cookie: `${SITE_COOKIE}=base64-${b64(session)}` }
}

async function pass(s, req, name, params) {
  const headers = siteHeaders(s)
  const init = { method: req.method, headers }
  if (req.method === 'POST') {
    headers['Content-Type'] = req.headers.get('content-type') ?? 'application/json'
    init.body = await req.arrayBuffer()
  }
  const r = await call(`${SITE}/api/inspector/${name}${params.size ? `?${params}` : ''}`, init)
  if (r.status === 401 || (r.status >= 300 && r.status < 400)) throw new Fail(401, 'signed_out')
  const text = await r.text()
  let body
  try { body = text ? JSON.parse(text) : {} } catch { throw new Fail(502, 'upstream_error') }
  return [r.status === 204 ? 200 : r.status, body]
}

const uuidParam = (params, key) => {
  const v = params.get(key) ?? ''
  if (!UUID.test(v)) throw new Fail(400, 'bad_request')
  return v
}

const READ = {
  async home(s, uid) {
    const [profile, links, visits] = await Promise.all([
      rows(s, `profiles?select=full_name,role,vacation_days_remaining&id=eq.${uid}`, true),
      rows(s, `inspector_locations?select=location:locations(id,name,city,address,status,lat,lng,contact_phone,opening_hours,kashrus_certificate_expires_on)&inspector_id=eq.${uid}`),
      rows(s, `visit_logs?select=id,action_type,location_id,created_at,auto_closed_at&inspector_id=eq.${uid}&internal_status=in.(success,gps_mismatch)&order=created_at.desc&limit=50`),
    ])
    return { profile, visits, locations: links.map(l => l.location).filter(Boolean) }
  },
  async checklist(s, uid, params) {
    const loc = uuidParam(params, 'location_id')
    const visit = uuidParam(params, 'visit_log_id')
    const items = where => rows(s, `checklist_items?select=id,name,frequency&active=eq.true&location_id=${where}&order=sort_order.asc`)
    const extra = async path => {
      const r = await call(`${SITE}/api/inspector/${path}`, { headers: siteHeaders(s) })
      return r.ok ? r.json().catch(() => null) : null
    }
    const [own, settings, photos] = await Promise.all([
      items(`eq.${loc}`), extra('app-settings'), extra(`visit-photos?visit_log_id=${visit}`),
    ])
    return {
      items: own.length ? own : await items('is.null'),
      proofRequired: !!settings?.require_proof_photo,
      photos: (Array.isArray(photos) ? photos : []).map(p => p.checklist_item_id).filter(Boolean),
    }
  },
  async history(s, uid) {
    const [absences, reports] = await Promise.all([
      rows(s, `absence_requests?select=id,request_type,start_date,end_date,admin_status,created_at&inspector_id=eq.${uid}&order=created_at.desc&limit=20`),
      rows(s, `deficiency_reports?select=id,report_type,description,admin_status,created_at,location:locations(name)&inspector_id=eq.${uid}&order=created_at.desc&limit=20`),
    ])
    return { absences, reports }
  },
}

async function handle(req) {
  const params = new URL(req.url, 'http://x').searchParams
  const to = params.get('to') ?? ''
  params.delete('to')

  // Browsers always send Origin on POST; another site must not act for the inspector
  if (req.method === 'POST') {
    const origin = req.headers.get('origin')
    const host = req.headers.get('x-forwarded-host') ?? req.headers.get('host')
    if (!origin || !host || new URL(origin).host !== host) throw new Fail(403, 'bad_origin')
  }

  if (to === 'login' && req.method === 'POST') {
    const { email, password } = await req.json().catch(() => ({}))
    if (typeof email !== 'string' || typeof password !== 'string') throw new Fail(400, 'bad_request')
    return json(200, { ok: true }, cookieFor(await token('password', { email: email.trim(), password })))
  }

  let s = readSession(req)
  if (to === 'logout' && req.method === 'POST') {
    if (s) await call(`${SB}/auth/v1/logout?scope=local`, { method: 'POST', headers: { apikey: KEY, Authorization: `Bearer ${s.at}` } }).catch(() => {})
    return json(200, { ok: true }, cookieFor(null))
  }
  if (!s) throw new Fail(401, 'signed_out')

  let cookie
  if (s.exp - Date.now() / 1000 < 120) {
    s = await token('refresh_token', { refresh_token: s.rt })
    cookie = cookieFor(s)
  }

  // From here on a renewed session must reach the browser even if the call itself fails
  try {
    if (Object.hasOwn(READ, to) && req.method === 'GET') {
      const uid = claims(s.at).sub
      if (!UUID.test(uid ?? '')) throw new Fail(401, 'signed_out')
      return json(200, await READ[to](s, uid, params), cookie)
    }
    if (Object.hasOwn(PASS, to) && PASS[to].includes(req.method)) {
      const [status, body] = await pass(s, req, to, params)
      return json(status, body, cookie)
    }
    throw new Fail(404, 'not_found')
  } catch (e) {
    if (e instanceof Fail) return json(e.status, { code: e.code }, e.status === 401 ? cookieFor(null) : cookie)
    throw e
  }
}

async function safe(req) {
  try {
    return await handle(req)
  } catch (e) {
    if (e instanceof Fail) return json(e.status, { code: e.code }, e.code === 'signed_out' ? cookieFor(null) : undefined)
    console.error(e)
    return json(500, { code: 'error' })
  }
}

export default { fetch: safe }
