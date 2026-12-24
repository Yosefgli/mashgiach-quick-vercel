import assert from 'node:assert/strict'
import { after, test } from 'node:test'
import { demoSystem, jwt } from '../demo.mjs'
import { correctionProblem, distance, inRange, isInside, lastVisits, parsePoint, pointNote } from '../public/rules.js'

const { server, log } = demoSystem()
await new Promise(ok => server.listen(0, '127.0.0.1', ok))
process.env.SITE_URL = process.env.SUPABASE_URL = `http://127.0.0.1:${server.address().port}`
const { default: gateway } = await import('../api/gateway.js')
after(() => server.close())

const call = (query, { cookie, body, method = body === undefined ? 'GET' : 'POST', origin = 'https://app.test' } = {}) =>
  gateway.fetch(new Request(`https://app.test/api/gateway?${query}`, {
    method, body: body instanceof FormData || body === undefined ? body : JSON.stringify(body),
    headers: { host: 'app.test', ...(origin && { origin }), ...(cookie && { cookie }), ...(body && !(body instanceof FormData) && { 'content-type': 'application/json' }) },
  }))
const session = exp => `session=${Buffer.from(JSON.stringify({ at: jwt(exp), rt: 'old', exp: exp ?? Math.floor(Date.now() / 1000) + 3600 })).toString('base64url')}`

test('login sets a protected cookie and never returns the token', async () => {
  const r = await call('to=login', { body: { email: 'a@b.c', password: 'ok' } })
  assert.equal(r.status, 200)
  for (const flag of ['HttpOnly', 'Secure', 'SameSite=Strict']) assert.match(r.headers.get('set-cookie'), new RegExp(flag))
  assert.deepEqual(await r.json(), { ok: true })
})

test('wrong password', async () => {
  const r = await call('to=login', { body: { email: 'a@b.c', password: 'wrong' } })
  assert.equal(r.status, 401)
  assert.equal((await r.json()).code, 'bad_login')
})

test('no session, foreign origin and unlisted calls are refused before reaching the system', async () => {
  const before = log.length
  assert.equal((await call('to=home')).status, 401)
  assert.equal((await call('to=scan', { cookie: session(), body: {}, origin: 'https://evil.test' })).status, 403)
  assert.equal((await call('to=scan', { cookie: session(), body: {}, origin: null })).status, 403)
  assert.equal((await call('to=../admin/users', { cookie: session() })).status, 404)
  assert.equal((await call('to=constructor', { cookie: session() })).status, 404)
  assert.equal((await call('to=scan', { cookie: session() })).status, 404)
  assert.equal((await call('to=checklist&location_id=x&visit_log_id=y', { cookie: session() })).status, 400)
  assert.equal(log.length, before)
})

test('scan arrives unchanged, with the session cookie the site expects', async () => {
  const body = { location_id: 'x', expected_action: 'entry', lat: 1, lng: 2, accuracy: 3, gps_error: null }
  const r = await call('to=scan', { cookie: session(), body })
  assert.equal((await r.json()).success, true)
  const sent = log.at(-1)
  assert.equal(sent.path, '/api/inspector/scan')
  assert.deepEqual(sent.body, body)
  const cookie = /auth-token=base64-([\w-]+)$/.exec(sent.headers.cookie)[1]
  const s = JSON.parse(Buffer.from(cookie, 'base64url'))
  assert.ok(s.access_token && s.refresh_token && s.expires_at && s.user.id)
})

test('photos pass through as multipart', async () => {
  const f = new FormData()
  f.append('report_id', '7'); f.append('file', new File(['img'], 'a.jpg', { type: 'image/jpeg' }))
  assert.equal((await call('to=report-photos', { cookie: session(), body: f })).status, 200)
  assert.match(log.at(-1).raw, /name="report_id"\r\n\r\n7[\s\S]*filename="a\.jpg"/)
})

test('an expiring session is renewed and the new cookie is returned', async () => {
  const r = await call('to=home', { cookie: session(Math.floor(Date.now() / 1000) + 30) })
  assert.equal(r.status, 200)
  const raw = /session=([\w-]+)/.exec(r.headers.get('set-cookie'))[1]
  assert.equal(JSON.parse(Buffer.from(raw, 'base64url')).rt, 'fresh')
})

test('visit rules', () => {
  const now = Date.parse('2026-01-01T12:00:00Z'), v = { action_type: 'entry', created_at: '2026-01-01T01:00:00Z' }
  assert.equal(isInside(v, now), true)
  assert.equal(isInside({ ...v, created_at: '2025-12-31T23:59:00Z' }, now), false)
  assert.equal(isInside({ ...v, auto_closed_at: 'x' }, now), false)
  assert.equal(lastVisits([{ id: 2, location_id: 'a' }, { id: 1, location_id: 'a' }]).a.id, 2)
  assert.ok(Math.abs(distance({ lat: 0, lng: 0 }, { lat: 0, lng: 1 }) - 111195) < 5)
  assert.equal(inRange(150, 80), true)
  assert.equal(inRange(151, 80), false)
  assert.equal(inRange(101, 0), false)
})

test('correction times', () => {
  const now = '2026-01-01T12:00'
  assert.equal(correctionProblem({ type: 'missed_checkout', exit: '2026-01-01T11:00' }, now), '')
  assert.ok(correctionProblem({ type: 'missed_checkout', exit: '2026-01-01T13:00' }, now))
  assert.ok(correctionProblem({ type: 'missing_visit', entry: '2026-01-01T11:30', exit: '2026-01-01T11:00' }, now))
})

test('a typed point is read, and always declared as typed', () => {
  assert.deepEqual(parsePoint('7.8961, 98.2961'), { lat: 7.8961, lng: 98.2961 })
  assert.deepEqual(parsePoint('https://www.google.com/maps/@7.8961,98.2961,17z'), { lat: 7.8961, lng: 98.2961 })
  assert.deepEqual(parsePoint('https://maps.google.com/?q=7.8961%2C98.2961'), { lat: 7.8961, lng: 98.2961 })
  for (const bad of ['', 'פוקט', '7.8961', '99.5, 200.5']) assert.equal(parsePoint(bad), null)
  const note = pointNote({ lat: 7.8961, lng: 98.2961 }, { lat: 7.896, lng: 98.296 })
  assert.match(note, /הוזנה ידנית, לא על GPS: 7\.8961, 98\.2961 \(16 מ׳/)
})
