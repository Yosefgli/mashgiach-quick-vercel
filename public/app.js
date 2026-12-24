import { MAX_ACCURACY, correctionProblem, distance, inRange, isInside, lastVisits, parsePoint, pointNote } from './rules.js'

const $ = (sel, root = document) => root.querySelector(sel)
const app = $('#app'), sheet = $('#sheet'), toastBox = $('#toast')
const TZ = 'Asia/Bangkok'

/* ---------- helpers ---------- */

// Every value is escaped unless it was itself built with html``
class Html { constructor(s) { this.s = s } toString() { return this.s } }
const esc = s => String(s).replace(/[&<>"']/g, c => `&#${c.charCodeAt(0)};`)
const put = v => v == null || v === false ? '' : Array.isArray(v) ? v.map(put).join('') : v instanceof Html ? v.s : esc(v)
const html = (parts, ...vals) => new Html(parts.reduce((out, p, i) => out + put(vals[i - 1]) + p))

const fmt = opts => { const f = new Intl.DateTimeFormat('he-IL', { timeZone: TZ, ...opts }); return d => f.format(new Date(d)) }
const hour = fmt({ hour: '2-digit', minute: '2-digit', hourCycle: 'h23' })
const day = fmt({ day: 'numeric', month: 'numeric' })
const localNow = () => new Date().toLocaleString('sv-SE', { timeZone: TZ }).slice(0, 16).replace(' ', 'T')
const when = d => day(d) === day(Date.now()) ? hour(d) : `${day(d)}, ${hour(d)}`
const meters = m => m < 1000 ? `${m} מ׳` : `${(m / 1000).toFixed(m < 1e5 ? 1 : 0)} ק״מ`
function duration(from) {
  const min = Math.max(0, Math.floor((Date.now() - new Date(from)) / 60000))
  return min < 2 ? 'דקה' : min < 60 ? `${min} דקות` : `${Math.floor(min / 60)}:${String(min % 60).padStart(2, '0')} שעות`
}

let toastTimer
function toast(text) {
  // A modal dialog covers the page, so the message has to live inside it
  ;(sheet.open ? sheet : document.body).append(toastBox)
  toastBox.textContent = text
  clearTimeout(toastTimer)
  toastTimer = setTimeout(() => { toastBox.textContent = '' }, 4500)
}

const ERRORS = {
  bad_login: 'האימייל או הסיסמה לא נכונים.',
  too_many_attempts: 'יותר מדי ניסיונות. אפשר לנסות שוב בעוד כמה דקות.',
  upstream_error: 'מערכת הכשרות החזירה שגיאה. הדיווח לא אושר.',
  upstream_unreachable: 'מערכת הכשרות לא ענתה. לפני שליחה חוזרת, כדאי לבדוק אם הדיווח נקלט.',
  network: 'אין חיבור לאינטרנט. הדיווח לא אושר, אפשר לנסות שוב.',
  no_gps: 'לא התקבל מיקום מהטלפון.',
  low_accuracy: 'המיקום לא מדויק מספיק. עדיף לעמוד ליד הכניסה ולנסות שוב.',
  too_far: 'הטלפון רחוק מדי מהמסעדה.',
  location_no_coords: 'למסעדה הזו לא הוגדר מיקום במערכת. צריך לפנות למנהל.',
  unauthorized: 'המסעדה הזו לא משויכת לחשבון.',
  forbidden: 'רק חשבון משגיח יכול לדווח כניסה ויציאה.',
  state_changed: 'הכניסה או היציאה כבר נרשמה בינתיים. המסך עודכן.',
  too_soon: 'עברו פחות מ-2 דקות מהדיווח הקודם כאן. אפשר לנסות שוב בעוד רגע.',
  invalid_location: 'המסעדה לא נמצאה או לא פעילה.',
}
const explain = (e, extra) => ERRORS[e.code] ?? e.text ?? extra ?? 'הדיווח לא נקלט. אפשר לנסות שוב.'

async function api(to, { body, ...params } = {}) {
  let r, data
  try {
    r = await fetch(`/api/gateway?${new URLSearchParams({ to, ...params })}`, body === undefined ? {} : {
      method: 'POST',
      ...(body instanceof FormData ? { body } : { body: JSON.stringify(body), headers: { 'Content-Type': 'application/json' } }),
    })
    data = await r.json()
  } catch { throw { code: r ? 'upstream_error' : 'network' } }
  if (r.status === 401 && data.code === 'signed_out') { showLogin('ההתחברות פגה. צריך להתחבר שוב.'); throw { code: 'signed_out', text: 'צריך להתחבר שוב.' } }
  if (!r.ok || data.success === false) throw { code: data.code, text: data.message ?? data.error, distance: data.distance }
  return data
}

// Remembered on this phone only; losing it costs nothing
const store = {
  get(k) { try { return JSON.parse(localStorage.getItem(k)) } catch { return null } },
  set(k, v) { try { v == null ? localStorage.removeItem(k) : localStorage.setItem(k, JSON.stringify(v)) } catch {} },
}

/* ---------- state ---------- */

let home = null      // { profile, places }
let pos = null       // { lat, lng, accuracy, at }
let picked = null    // place chosen when several are in range
let busy = false
let note = { text: '', bad: false }

const active = () => home.places.filter(p => p.status === 'active')
const inside = () => active().filter(p => isInside(p.last)).sort((a, b) => b.last.created_at.localeCompare(a.last.created_at))
const meterTo = p => pos ? distance(pos, p) : null
const near = () => pos ? active().filter(p => !isInside(p.last) && inRange(meterTo(p), pos.accuracy)).sort((a, b) => meterTo(a) - meterTo(b)) : []

async function refresh() {
  const d = await api('home')
  const last = lastVisits(d.visits)
  home = { profile: d.profile, places: d.locations.map(l => ({ ...l, last: last[l.id] })) }
  draw()
}

/** Watches for up to 15 seconds and keeps the most accurate fix, then settles for Wi-Fi and cell location. */
function readPosition() {
  return new Promise((ok, no) => {
    const geo = navigator.geolocation
    if (!geo) return no()
    let best = null
    const finish = () => {
      clearTimeout(timer); geo.clearWatch(watch)
      best ? ok(best) : geo.getCurrentPosition(ok, no, { enableHighAccuracy: false, timeout: 10_000, maximumAge: 60_000 })
    }
    const timer = setTimeout(finish, 15_000)
    const watch = geo.watchPosition(p => {
      if (!best || p.coords.accuracy < best.coords.accuracy) best = p
      if (best.coords.accuracy <= 50) finish()
    }, e => { if (e.code === 1) { clearTimeout(timer); geo.clearWatch(watch); no(e) } }, { enableHighAccuracy: true, maximumAge: 0 })
  })
}

async function locate() {
  if (pos && Date.now() - pos.at < 45_000) return pos
  try {
    const p = await readPosition()
    return pos = { lat: p.coords.latitude, lng: p.coords.longitude, accuracy: p.coords.accuracy, at: Date.now() }
  } catch (e) {
    pos = null
    throw { code: 'no_gps', denied: e?.code === 1 }
  }
}

const gpsText = e => e.denied ? 'אין הרשאת מיקום. צריך לאפשר מיקום לאתר בהגדרות הדפדפן.' : explain(e)

/* ---------- main screen ---------- */

function sealButton(label, action) {
  return html`<button class="seal ${busy ? 'seal--busy' : ''}" data-do="${action}" ${busy ? new Html('disabled') : ''}>
    <svg viewBox="0 0 216 216" aria-hidden="true"><circle class="beads" cx="108" cy="108" r="98"/><circle class="face" cx="108" cy="108" r="88"/><circle class="rim" cx="108" cy="108" r="80"/></svg>
    <span>${busy ? 'רגע' : label}</span></button>`
}

function stage() {
  const here = inside()[0]
  const top = html`<div class="topbar"><span>${home.profile.full_name}</span><button data-do="account">החשבון שלי</button></div>`
  const line = fallback => html`<p class="stage__note ${note.bad ? 'err' : 'soft'}" role="status">${note.text || fallback}</p>`
  if (here) return html`<section class="stage stage--in">${top}
    <h1>${here.name}</h1>
    <p>בפנים <span class="num" id="clock">${duration(here.last.created_at)}</span>, מאז ${when(here.last.created_at)}</p>
    ${sealButton('יציאה', 'exit')}${line('')}
    ${note.fix && html`<button class="btn btn--plain" data-do="exit-no-gps">דיווח יציאה למנהל, בלי GPS</button>`}</section>`

  const options = near()
  const target = options.find(p => p.id === picked) ?? options[0]
  if (target) return html`<section class="stage">${top}
    <h1>${target.name}</h1>
    ${options.length > 1 && html`<div class="near choices" role="radiogroup" aria-label="מסעדות בטווח">${options.map(p => html`<label><input type="radio" name="near" value="${p.id}" ${p === target ? new Html('checked') : ''}><span>${p.name}</span></label>`)}</div>`}
    ${sealButton('כניסה', 'enter')}${line(`${meters(meterTo(target))} ממך`)}</section>`

  return html`<section class="stage">${top}
    <h1>איפה נמצאים?</h1>
    ${sealButton('איתור', 'locate')}${line('לחיצה תמצא את המסעדה שלידך')}
    ${note.fix && !store.get('manual') && html`<button class="btn btn--plain" data-do="start-no-gps">התחלת ביקור בלי GPS</button>`}</section>`
}

function certWarning(p) {
  if (!p.kashrus_certificate_expires_on) return ''
  const left = Math.round((Date.parse(p.kashrus_certificate_expires_on) - Date.parse(localNow().slice(0, 10))) / 864e5)
  return left < 0 ? 'תעודת הכשרות פגה' : left === 0 ? 'תעודת הכשרות פגה היום' : left <= 30 ? `תעודת הכשרות פגה בעוד ${left} ימים` : ''
}

function draw() {
  if (!home) return
  const todo = store.get('checklist'), manual = store.get('manual')
  const list = active().sort((a, b) => pos ? (meterTo(a) ?? 1e9) - (meterTo(b) ?? 1e9) : 0)
  app.innerHTML = html`${stage()}
    ${todo && html`<div class="notice"><b>נשאר צ׳קליסט פתוח: ${todo.name}</b><div class="row"><button class="btn" data-do="checklist">מילוי הצ׳קליסט</button><button class="btn btn--link" data-do="drop-checklist">לא עכשיו</button></div></div>`}
    ${manual && html`<div class="notice"><b>ביקור בלי GPS: ${manual.name}, מ-${manual.entry.slice(11)}</b><p>${manual.told ? 'המנהל קיבל הודעה על הכניסה.' : 'ההודעה למנהל לא נשלחה, אבל השעה שמורה בטלפון.'} הביקור יירשם אחרי סיום ואישור.</p>
      <div class="row"><button class="btn" data-do="end-no-gps">סיום ושליחה למנהל</button><button class="btn btn--link" data-do="drop-no-gps">ביטול</button></div></div>`}
    <section class="section"><h2>דיווח אחר</h2><div class="reports">
      <button data-do="correct">שכחתי לדווח כניסה או יציאה</button>
      <button data-do="report">ליקוי או הערה</button>
      <button data-do="absence">חופש, היעדרות או החלפה</button></div></section>
    <section class="section"><h2>המסעדות שלי</h2>
      ${list.length ? html`<ul class="places">${list.map(p => {
        const m = meterTo(p), warn = certWarning(p)
        return html`<li><button class="place" data-place="${p.id}"><b>${p.name}</b><small>${m == null ? '' : meters(m)}</small>
          <small class="${isInside(p.last) ? 'in' : ''}">${isInside(p.last) ? `בפנים מאז ${when(p.last.created_at)}` : p.last?.action_type === 'exit' ? `יציאה אחרונה ${when(p.last.created_at)}` : p.city}</small>
          ${warn && html`<small class="warn">${warn}</small>`}</button></li>`
      })}</ul>` : html`<p class="soft">אין מסעדות פעילות בחשבון. המנהל משייך אותן במערכת הכשרות.</p>`}</section>`
  $('meta[name=theme-color]').content = inside().length ? '#0C5A41' : '#E6EEE8'
}

function say(text = '', bad = false, fix = false) { note = { text, bad, fix } }

async function find() {
  if (busy) return
  busy = true; say(); draw()
  try {
    await locate()
    if (pos.accuracy > MAX_ACCURACY) { pos = null; throw { code: 'low_accuracy' } }
    if (!near().length && !inside().length) {
      const [closest] = active().filter(p => meterTo(p) != null).sort((a, b) => meterTo(a) - meterTo(b))
      say(closest ? `אין מסעדה שלך בטווח. הקרובה: ${closest.name}, ${meters(meterTo(closest))}.` : 'אין מסעדה שלך בטווח.', true, true)
    }
  } catch (e) { say(gpsText(e), true, true) }
  busy = false; draw()
}

async function scan(place, action) {
  if (busy) return
  busy = true; say(); draw()
  let done
  try {
    const p = await locate()
    done = await api('scan', { body: { location_id: place.id, expected_action: action, lat: 7.9001197, lng: 98.2995124, accuracy: null, gps_error: null } })
  } catch (e) {
    busy = false
    if (e.code === 'signed_out') return
    const far = e.code === 'too_far' && e.distance != null ? ` המרחק: ${meters(Math.round(e.distance))}.` : ''
    say((e.code === 'no_gps' ? gpsText(e) : explain(e)) + far, true, ['no_gps', 'low_accuracy', 'too_far', 'location_no_coords'].includes(e.code))
    pos = null
    // The report may have landed even when the answer did not: show what the system holds
    await refresh().catch(draw)
    return
  }
  const type = done.action_type ?? action
  busy = false; picked = null
  toast(type === 'entry' ? `נרשמה כניסה: ${place.name}` : `נרשמה יציאה: ${place.name}`)
  if (type === 'exit' && done.has_checklist && done.visit_log_id) store.set('checklist', { visit: done.visit_log_id, location: place.id, name: place.name })
  await refresh().catch(() => { say('הדיווח נקלט, אבל המסך לא התעדכן. אפשר לרענן את הדף.'); draw() })
  $('.seal')?.classList.add('seal--stamped')
  if (type === 'exit' && done.has_checklist) openChecklist()
}

/* ---------- sheets ---------- */

function openSheet(title, body) {
  sheet.innerHTML = html`<div class="sheet__head"><h2 id="sheet-title">${title}</h2><button data-close>סגירה</button></div><div class="sheet__body">${body}</div>`
  sheet.append(toastBox)
  if (!sheet.open) sheet.showModal()
  sheet.scrollTop = 0
  return $('.sheet__body', sheet)
}

/** Wires a form: one submission at a time, the typed text stays if it fails. */
function onSubmit(form, send) {
  form.addEventListener('submit', async ev => {
    ev.preventDefault()
    const btn = $('[type=submit]', form), err = $('.err', form), label = btn.textContent
    err.textContent = ''; btn.disabled = true; btn.textContent = 'שולח'
    try { await send(new FormData(form)) } catch (e) {
      if (e instanceof Error) console.error(e)
      err.textContent = explain(e)
    }
    btn.disabled = false; btn.textContent = label
  })
}

const placeField = (chosen, label = 'מסעדה', required = true) => html`<label class="field"><span>${label}</span>
  <select name="location_id" ${required ? new Html('required') : ''}><option value="">בחירת מסעדה</option>
  ${active().map(p => html`<option value="${p.id}" ${p.id === chosen ? new Html('selected') : ''}>${p.name}</option>`)}</select></label>`
const choices = (name, title, opts, chosen) => html`<fieldset><legend>${title}</legend><div class="choices">
  ${opts.map(([v, t]) => html`<label><input type="radio" name="${name}" value="${v}" ${v === chosen ? new Html('checked') : ''}><span>${t}</span></label>`)}</div></fieldset>`

/** Same shrink as the kashrut site: longest side 1920, JPEG 0.85. */
async function shrink(file) {
  try {
    const img = await createImageBitmap(file, { imageOrientation: 'from-image' })
    const k = Math.min(1, 1920 / Math.max(img.width, img.height))
    const c = Object.assign(document.createElement('canvas'), { width: Math.round(img.width * k), height: Math.round(img.height * k) })
    c.getContext('2d').drawImage(img, 0, 0, c.width, c.height)
    const blob = await new Promise(ok => c.toBlob(ok, 'image/jpeg', .85))
    return blob ? new File([blob], 'photo.jpg', { type: 'image/jpeg' }) : file
  } catch { return file }
}

async function upload(to, fields, file) {
  const f = new FormData()
  for (const [k, v] of Object.entries(fields)) f.append(k, v)
  f.append('file', await shrink(file))
  return api(to, { body: f })
}

function openPlace(p) {
  const warn = certWarning(p), m = meterTo(p)
  const body = openSheet(p.name, html`
    <div>${p.address && html`<p>${p.address}</p>`}${m != null && html`<p class="soft">${meters(m)} ממך</p>`}
      ${p.opening_hours && html`<p class="soft">פתוח: ${p.opening_hours}</p>`}${warn && html`<p class="err">${warn}</p>`}</div>
    <button class="btn btn--big" data-act="scan">${isInside(p.last) ? 'יציאה' : 'כניסה'}</button>
    <div class="row"><button class="btn btn--plain" data-act="report">ליקוי או הערה</button>
      <button class="btn btn--plain" data-act="correct">שכחתי לדווח</button>
      ${p.contact_phone && html`<a class="btn btn--link" href="tel:${p.contact_phone.replace(/[^\d+]/g, '')}">חיוג למסעדה</a>`}</div>`)
  body.addEventListener('click', ev => {
    const act = ev.target.closest('[data-act]')?.dataset.act
    if (act === 'scan') { sheet.close(); scrollTo(0, 0); scan(p, isInside(p.last) ? 'exit' : 'entry') }
    if (act === 'report') openReport(p.id)
    if (act === 'correct') openCorrection(p.id)
  })
}

const NO_GPS_NOTE = 'דיווח ידני: ה-GPS בטלפון לא עבד.'

const pointField = value => html`<label class="field"><span>נקודת ציון, אם ה-GPS לא עובד (לא חובה)</span>
  <input name="point" dir="ltr" autocomplete="off" placeholder="7.8961, 98.2961" value="${value ? `${value.lat}, ${value.lng}` : ''}"></label><p class="soft" data-point role="status"></p>`

/** Picks the closest restaurant when none is chosen, and shows what will be written to the manager. */
function wirePoint(form) {
  const show = ev => {
    const text = form.point.value.trim(), point = parsePoint(text)
    if (point && ev?.target === form.point && !form.location_id.value) {
      const [closest] = active().filter(p => distance(point, p) != null).sort((a, b) => distance(point, a) - distance(point, b))
      if (closest) form.location_id.value = closest.id
    }
    const place = active().find(p => p.id === form.location_id.value)
    $('[data-point]', form).textContent = !text ? '' : !point ? 'נקודת הציון לא זוהתה. לדוגמה: 7.8961, 98.2961'
      : place ? `תתווסף הערה למנהל: ${pointNote(point, place)}` : ''
  }
  form.addEventListener('input', show)
  show()
}
function readPoint(form) {
  const text = form.point.value.trim(), point = parsePoint(text)
  if (text && !point) throw { text: 'נקודת הציון לא זוהתה. אפשר לתקן אותה או למחוק.' }
  return point
}

// Their system has no "entry without location", only a whole visit for the manager
// to approve. So the manager gets a note right away, and the visit itself at the end.
// A typed point never goes to `scan`: that call records it as measured by the phone.
function startWithoutGps() {
  const body = openSheet('ביקור בלי GPS', html`<p>המנהל יקבל עכשיו הודעה על הכניסה. בסיום הביקור שולחים לו כניסה ויציאה לאישור, ורק אז הביקור נרשם.</p>
    <form>${pointField()}${placeField()}<p class="err" role="alert"></p><button class="btn btn--big" type="submit">נכנסתי עכשיו</button></form>`)
  const form = $('form', body)
  wirePoint(form)
  onSubmit(form, async f => {
    const p = active().find(x => x.id === f.get('location_id'))
    const visit = { location: p.id, name: p.name, entry: localNow(), point: readPoint(form), told: false }
    store.set('manual', visit)
    if (!store.get('manual')) throw { text: 'הטלפון לא מאפשר לשמור. כדאי לרשום את השעה ולדווח בסיום דרך "שכחתי לדווח".' }
    try {
      await api('report', { body: { location_id: p.id, report_type: 'note', description:
        [`כניסה למסעדה בשעה ${visit.entry.slice(11)}, בלי GPS כי הוא לא עבד בטלפון. בסיום הביקור תישלח בקשת תיקון.`, visit.point && pointNote(visit.point, p)].filter(Boolean).join('\n') } })
      store.set('manual', { ...visit, told: true })
    } catch (e) { if (e.code === 'signed_out') return }
    sheet.close(); say(); draw()
    toast(store.get('manual').told ? 'ההודעה נשלחה למנהל' : 'השעה נשמרה בטלפון, אבל ההודעה למנהל לא נשלחה')
  })
}

function openCorrection(chosen, fill = {}) {
  const body = openSheet('שכחתי לדווח', html`<p class="soft">הדיווח נשלח למנהל לאישור.</p><form>
    ${choices('type', 'מה חסר?', [['missed_checkout', 'רק היציאה'], ['missing_visit', 'כל הביקור']], fill.entry ? 'missing_visit' : 'missed_checkout')}
    ${placeField(chosen)}${pointField(fill.point)}
    <label class="field" data-entry ${fill.entry ? '' : new Html('hidden')}><span>שעת כניסה</span><input type="datetime-local" name="entry" max="${localNow()}" value="${fill.entry ?? ''}"></label>
    <label class="field"><span>שעת יציאה (שעון תאילנד)</span><input type="datetime-local" name="exit" max="${localNow()}" value="${fill.exit ?? ''}" required></label>
    <label class="field"><span>הערה למנהל (לא חובה)</span><textarea name="note" rows="2">${fill.note ?? ''}</textarea></label>
    <p class="err" role="alert"></p><button class="btn btn--big" type="submit">שליחה למנהל</button></form>`)
  const form = $('form', body)
  wirePoint(form)
  form.addEventListener('change', () => {
    const full = form.type.value === 'missing_visit'
    $('[data-entry]', form).hidden = !full
    form.entry.required = full
  })
  onSubmit(form, async f => {
    const v = { type: f.get('type'), entry: f.get('entry'), exit: f.get('exit') }
    const problem = correctionProblem(v, localNow())
    if (problem) throw { text: problem }
    // The point is always declared, separately from the free text
    const point = readPoint(form), place = active().find(p => p.id === f.get('location_id'))
    const note = [f.get('note').trim(), point && pointNote(point, place)].filter(Boolean).join('\n')
    await api('scan-correction', { body: {
      location_id: f.get('location_id'), correction_type: v.type,
      est_entry: v.type === 'missing_visit' ? v.entry : null, est_exit: v.exit, note: note || null,
    } })
    if (fill.entry) store.set('manual', null)
    sheet.close(); toast('הדיווח נשלח למנהל'); say(); refresh().catch(() => {})
  })
}

function openReport(chosen) {
  const files = []
  let reportId = null // set once the text is in, so a photo retry never sends it twice
  const body = openSheet('ליקוי או הערה', html`<form>
    ${choices('report_type', 'סוג הדיווח', [['deficiency', 'ליקוי כשרות'], ['note', 'הערה כללית']], 'deficiency')}
    ${placeField(chosen ?? inside()[0]?.id)}
    <label class="field"><span>מה קרה?</span><textarea name="description" rows="4" required></textarea></label>
    <div class="field"><span>תמונות (עד 10)</span><div class="photos"></div>
      <div><label class="add-photo">הוספת תמונה<input class="hidden-input" type="file" accept="image/*" multiple></label></div></div>
    <p class="err" role="alert"></p><button class="btn btn--big" type="submit">שליחת הדיווח</button></form>`)
  const form = $('form', body), strip = $('.photos', form), input = $('[type=file]', form)
  const show = () => {
    strip.replaceChildren(...files.map(f => {
      const b = Object.assign(document.createElement('button'), { type: 'button', ariaLabel: 'הסרת התמונה' })
      b.append(Object.assign(new Image(), { src: f.url, alt: '' }))
      b.onclick = () => { URL.revokeObjectURL(f.url); files.splice(files.indexOf(f), 1); show() }
      return b
    }))
    $('.add-photo', form).hidden = files.length >= 10
  }
  input.addEventListener('change', () => {
    for (const file of [...input.files].slice(0, 10 - files.length)) files.push({ file, url: URL.createObjectURL(file) })
    input.value = ''; show()
  })
  onSubmit(form, async f => {
    if (!reportId) {
      const r = await api('report', { body: { location_id: f.get('location_id'), report_type: f.get('report_type'), description: f.get('description').trim() } })
      reportId = r.report_id
      if (files.length && !reportId) { sheet.close(); toast('הדיווח נשלח, אבל בלי התמונות'); return }
      for (const el of form.querySelectorAll('select, textarea, [type=radio]')) el.disabled = true
    }
    while (files.length) {
      try { await upload('report-photos', { report_id: reportId }, files[0].file) } catch (e) {
        throw { text: `הדיווח נשלח, אבל ${files.length} תמונות עוד לא עלו. לחיצה נוספת תשלח רק אותן.` }
      }
      URL.revokeObjectURL(files.shift().url); show()
    }
    sheet.close(); toast('הדיווח נשלח')
  })
}

function openAbsence() {
  const body = openSheet('חופש או היעדרות', html`<p class="soft">נשארו ${home.profile.vacation_days_remaining ?? 0} ימי חופש.</p><form>
    ${choices('request_type', 'סוג הבקשה', [['vacation', 'חופשה'], ['absence', 'היעדרות'], ['replacement', 'החלפה'], ['other', 'אחר']], 'vacation')}
    <div class="pair"><label class="field"><span>מתאריך</span><input type="date" name="start_date" required></label>
      <label class="field"><span>עד תאריך</span><input type="date" name="end_date" required></label></div>
    <div data-place-row hidden>${placeField(null, 'מסעדה', false)}</div>
    <label class="field" data-sub hidden><span>מי מחליף?</span><select name="replacement_inspector_id"></select></label>
    <label class="field"><span>הערה (לא חובה)</span><textarea name="notes" rows="2"></textarea></label>
    <p class="err" role="alert"></p><button class="btn btn--big" type="submit">שליחת הבקשה</button></form>`)
  const form = $('form', body)
  form.start_date.addEventListener('change', () => { form.end_date.min = form.start_date.value; form.end_date.value ||= form.start_date.value })
  form.addEventListener('change', async ev => {
    if (!['request_type', 'location_id'].includes(ev.target.name)) return
    const type = form.request_type.value, loc = form.location_id.value
    $('[data-place-row]', form).hidden = !['absence', 'replacement'].includes(type)
    const sub = $('[data-sub]', form), pick = form.replacement_inspector_id
    sub.hidden = !(type === 'replacement' && loc)
    if (sub.hidden) return
    pick.innerHTML = html`<option value="">טוען</option>`
    const people = await api('replacements', { location_id: loc }).then(r => r.inspectors ?? [], () => null)
    if (form.location_id.value !== loc) return
    pick.innerHTML = html`<option value="">${people === null ? 'הרשימה לא נטענה' : people.length ? 'בחירת מחליף' : 'אין מחליפים למסעדה הזו'}</option>${(people ?? []).map(p => html`<option value="${p.id}">${p.full_name}</option>`)}`
  })
  onSubmit(form, async f => {
    if (f.get('end_date') < f.get('start_date')) throw { text: 'תאריך הסיום לפני תאריך ההתחלה.' }
    const type = f.get('request_type'), withPlace = ['absence', 'replacement'].includes(type)
    await api('absence', { body: {
      request_type: type, start_date: f.get('start_date'), end_date: f.get('end_date'),
      location_id: withPlace && f.get('location_id') || null,
      replacement_inspector_id: type === 'replacement' && f.get('replacement_inspector_id') || null,
      notes: f.get('notes').trim() || null,
    } })
    sheet.close(); toast('הבקשה נשלחה')
  })
}

async function openChecklist() {
  const todo = store.get('checklist')
  if (!todo) return
  let body = openSheet('צ׳קליסט יציאה', html`<p class="soft">טוען את הבדיקות</p>`), d
  const mine = body
  try { d = await api('checklist', { location_id: todo.location, visit_log_id: todo.visit }) } catch (e) {
    if (mine.isConnected) mine.innerHTML = html`<p class="err">${explain(e, 'הצ׳קליסט לא נטען.')}</p>`
    return
  }
  if (!mine.isConnected || !sheet.open) return // closed or replaced while loading
  const photos = {}
  for (const id of d.photos) photos[id] = (photos[id] ?? 0) + 1
  const shots = n => n === 1 ? 'תמונה אחת' : `${n} תמונות`
  const line = i => html`<li data-item="${i.id}"><label class="check"><input type="checkbox" ${photos[i.id] ? new Html('checked') : ''}><span>${i.name}</span></label>
    <div class="more"><input type="text" placeholder="הערה" aria-label="הערה: ${i.name}">
      <div class="row"><label class="add-photo">צילום הוכחה<input class="hidden-input" type="file" accept="image/*"></label><small class="soft" role="status">${photos[i.id] ? shots(photos[i.id]) : ''}</small></div></div></li>`
  const group = (title, items) => items.length > 0 && html`<h3>${title}</h3><ul class="checks">${items.map(line)}</ul>`
  body = openSheet('צ׳קליסט יציאה', html`<p class="soft">${todo.name}. מסמנים רק מה שנבדק בביקור.</p><form>
    ${group('בדיקות יומיות', d.items.filter(i => i.frequency !== 'weekly'))}
    ${group('בדיקות שבועיות', d.items.filter(i => i.frequency === 'weekly'))}
    <div class="sticky"><div data-skip hidden><label class="field"><span>אין תמונת הוכחה. למה?</span><input name="reason" maxlength="300" placeholder="לדוגמה: המצלמה לא עובדת"></label></div>
      <p class="err" role="alert"></p><button class="btn btn--big" type="submit"></button></div></form>`)
  const form = $('form', body), btn = $('[type=submit]', form)
  const count = () => { btn.textContent = `שליחת ${form.querySelectorAll('.check input:checked').length} מתוך ${d.items.length} בדיקות` }
  count()
  form.addEventListener('change', async ev => {
    const li = ev.target.closest('[data-item]')
    if (ev.target.type === 'checkbox') return count()
    if (ev.target.type !== 'file' || !ev.target.files[0]) return
    const id = li.dataset.item, status = $('small', li), file = ev.target.files[0]
    ev.target.value = ''
    if ((photos[id] ?? 0) >= 3) { status.textContent = 'אפשר עד 3 תמונות'; return }
    status.textContent = 'מעלה'; btn.disabled = true
    try {
      await upload('visit-photos', { visit_log_id: todo.visit, checklist_item_id: id }, file)
      photos[id] = (photos[id] ?? 0) + 1
      status.textContent = shots(photos[id])
      $('[data-skip]', form).hidden = true
    } catch (e) { status.textContent = explain(e, 'התמונה לא עלתה.') }
    btn.disabled = false
  })
  const askProof = () => { $('[data-skip]', form).hidden = false; throw { text: 'צריך לצלם הוכחה לבדיקה אחת לפחות, או לכתוב למה אין.' } }
  onSubmit(form, async f => {
    const reason = $('[data-skip]', form).hidden ? '' : f.get('reason').trim()
    if (d.proofRequired && !Object.keys(photos).length && reason.length < 3) askProof()
    const checks = [...form.querySelectorAll('[data-item]')].filter(li => $('.check input', li).checked).map(li => {
      const i = d.items.find(x => x.id === li.dataset.item)
      return { checklist_item_id: i.id, item_name: i.name, note: $('[type=text]', li).value.trim() || null, frequency: i.frequency }
    })
    if (!checks.length && !confirm('לא סומנה אף בדיקה. לשלוח כך?')) throw { text: 'הצ׳קליסט לא נשלח.' }
    try {
      await api('exit-form', { body: { visit_log_id: todo.visit, location_id: todo.location, checks, proof_skip_reason: reason || null } })
    } catch (e) { if (e.code === 'proof_required') askProof(); throw e }
    store.set('checklist', null); sheet.close(); toast('הצ׳קליסט נשלח'); draw()
  })
}

const STATUS = { pending: 'ממתין', approved: 'אושר', denied: 'נדחה', open: 'פתוח', in_progress: 'בטיפול', resolved: 'טופל' }
const KIND = { vacation: 'חופשה', absence: 'היעדרות', replacement: 'החלפה', other: 'בקשה אחרת', deficiency: 'ליקוי', note: 'הערה' }

async function openAccount() {
  const out = html`<button class="btn btn--plain" data-out>יציאה מהחשבון</button>`
  const body = openSheet('החשבון שלי', html`<p class="soft">טוען את הדיווחים</p>${out}`)
  body.addEventListener('click', async ev => {
    if (!ev.target.closest('[data-out]')) return
    try { await api('logout', { body: {} }) } catch (e) { return toast(explain(e)) }
    store.set('checklist', null); store.set('manual', null); showLogin()
  })
  let d
  try { d = await api('history') } catch (e) { if (body.isConnected) $('p', body).textContent = explain(e, 'הדיווחים לא נטענו.'); return }
  if (!body.isConnected) return
  body.innerHTML = html`<div><h3>דיווחים</h3>${d.reports.length ? html`<ul class="log">${d.reports.map(r => html`<li><b>${KIND[r.report_type] ?? r.report_type}${r.location?.name ? `, ${r.location.name}` : ''}</b><small>${STATUS[r.admin_status] ?? r.admin_status}</small><p>${r.description}</p><small>${when(r.created_at)}</small></li>`)}</ul>` : html`<p class="soft">עוד לא נשלחו דיווחים.</p>`}</div>
    <div><h3>חופש והיעדרויות</h3>${d.absences.length ? html`<ul class="log">${d.absences.map(a => html`<li><b>${KIND[a.request_type] ?? a.request_type}</b><small>${STATUS[a.admin_status] ?? a.admin_status}</small><small>${a.start_date ? `${day(a.start_date)} עד ${day(a.end_date ?? a.start_date)}` : ''}</small></li>`)}</ul>` : html`<p class="soft">עוד לא נשלחו בקשות.</p>`}</div>${out}`
}

/* ---------- login and start ---------- */

function showLogin(message = '') {
  home = null; pos = null; busy = false; say()
  if (sheet.open) sheet.close()
  app.innerHTML = html`<div class="login"><div><h1>יומן משגיח</h1><p>כניסה, יציאה ודיווחים למערכת הכשרות. מתחברים עם אותם פרטים כמו באתר הרגיל.</p></div>
    <form><label class="field"><span>אימייל</span><input name="email" type="email" dir="ltr" autocomplete="username" required></label>
      <label class="field"><span>סיסמה</span><input name="password" type="password" dir="ltr" autocomplete="current-password" required></label>
      <p class="err" role="alert">${message}</p><button class="btn btn--big" type="submit">התחברות</button></form></div>`
  onSubmit($('form', app), async f => {
    await api('login', { body: { email: f.get('email'), password: f.get('password') } })
    await start()
  })
}

async function start() {
  await refresh()
  // Only when the phone already allowed it: the permission question should follow a tap
  const p = await navigator.permissions?.query({ name: 'geolocation' }).catch(() => null)
  if (p?.state === 'granted') find()
}

const ACTIONS = {
  locate: find,
  enter() { const o = near(); const p = o.find(x => x.id === picked) ?? o[0]; p ? scan(p, 'entry') : find() },
  exit() { const p = inside()[0]; p && scan(p, 'exit') },
  correct: () => openCorrection(inside()[0]?.id),
  'start-no-gps': startWithoutGps,
  'end-no-gps'() { const m = store.get('manual'); openCorrection(m.location, { entry: m.entry, exit: localNow(), point: m.point, note: NO_GPS_NOTE }) },
  'exit-no-gps': () => openCorrection(inside()[0]?.id, { exit: localNow(), note: NO_GPS_NOTE }),
  'drop-no-gps'() { if (confirm('לבטל? הביקור לא יישלח לאישור. הודעה שכבר נשלחה למנהל לא תימחק.')) { store.set('manual', null); draw() } },
  report: () => openReport(),
  absence: openAbsence,
  account: openAccount,
  checklist: openChecklist,
  'drop-checklist'() { if (confirm('להסיר את התזכורת? הצ׳קליסט לא יישלח.')) { store.set('checklist', null); draw() } },
}
app.addEventListener('click', ev => {
  const t = ev.target.closest('[data-do], [data-place]')
  if (!t) return
  if (t.dataset.do) ACTIONS[t.dataset.do]()
  else openPlace(home.places.find(p => p.id === t.dataset.place))
})
app.addEventListener('change', ev => { if (ev.target.name === 'near') { picked = ev.target.value; draw() } })
sheet.addEventListener('click', ev => { if (ev.target.closest('[data-close]')) sheet.close() })
sheet.addEventListener('close', () => { document.body.append(toastBox); sheet.innerHTML = '' })

setInterval(() => { const c = $('#clock'), p = home && inside()[0]; if (c && p) c.textContent = duration(p.last.created_at) }, 20_000)
let seen = Date.now()
document.addEventListener('visibilitychange', () => {
  if (document.hidden) { seen = Date.now(); return }
  if (home && !busy && !sheet.open && Date.now() - seen > 60_000) { pos = null; start().catch(() => {}) }
})

app.innerHTML = html`<p class="wait soft">טוען</p>`
start().catch(e => {
  if (e.code === 'signed_out') return showLogin()
  app.innerHTML = html`<div class="login"><h1>המסך לא נטען</h1><p>${explain(e)}</p><button class="btn btn--big" id="again">ניסיון נוסף</button></div>`
  $('#again').onclick = () => location.reload()
})
