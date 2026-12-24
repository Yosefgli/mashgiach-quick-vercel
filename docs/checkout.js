'use strict';

const byId = id => document.getElementById(id);
const day = byId('day');
const hour = byId('hour');
const point = byId('point');
const go = byId('continue');
const copy = byId('copy');
const site = byId('inspector');
const android = /Android/i.test(navigator.userAgent) || navigator.userAgentData?.platform === 'Android';

const clock = new Intl.DateTimeFormat('sv-SE', {
  timeZone: 'Asia/Bangkok', year: 'numeric', month: '2-digit', day: '2-digit',
  hour: '2-digit', minute: '2-digit', hourCycle: 'h23'
});
function bangkok(ms = Date.now()) {
  const parts = Object.fromEntries(clock.formatToParts(ms).map(p => [p.type, p.value]));
  return parts.year + '-' + parts.month + '-' + parts.day + 'T' + parts.hour + ':' + parts.minute;
}
function refresh() {
  const now = Date.now();
  const stamp = bangkok(now);
  byId('now').textContent = stamp.slice(11);
  day.max = stamp.slice(0, 10);
  byId('today').setAttribute('aria-pressed', day.value === day.max);
  byId('yesterday').setAttribute('aria-pressed', day.value === bangkok(now - 86400000).slice(0, 10));
}
function changed() {
  refresh();
  byId('error').textContent = '';
  byId('feedback').textContent = '';
  byId('manual').hidden = true;
  go.href = site.href;
}
day.value = bangkok().slice(0, 10);
byId('today').onclick = () => { day.value = bangkok().slice(0, 10); changed(); };
byId('yesterday').onclick = () => { day.value = bangkok(Date.now() - 86400000).slice(0, 10); changed(); };
byId('checkout').addEventListener('input', changed);
refresh();
setInterval(refresh, 15000);

function invalid(input, message) {
  byId('error').textContent = message;
  input.focus();
  return null;
}
function read() {
  changed();
  if (!day.value || day.value.length !== 10) return invalid(day, 'יש לבחור תאריך יציאה תקין.');
  if (!hour.value || hour.value.length !== 5) return invalid(hour, 'יש לבחור שעת יציאה.');
  const at = day.value + 'T' + hour.value;
  if (at > bangkok()) return invalid(hour, 'מועד היציאה לא יכול להיות בעתיד לפי שעון בנגקוק.');
  const params = new URLSearchParams({at});
  let text = 'יציאה בתאריך ' + day.value.split('-').reverse().join('/') + ' בשעה ' + hour.value + ' (בנגקוק)';
  const raw = point.value.trim();
  if (raw) {
    const pair = raw.split(/\s*,\s*|\s+/);
    const [lat, lng] = pair.map(Number);
    if (pair.length !== 2 || pair.some(s => !/^[+-]?(?:\d+(?:\.\d+)?|\.\d+)$/.test(s)) ||
        Math.abs(lat) > 90 || Math.abs(lng) > 180) {
      return invalid(point, 'יש להזין קו רוחב וקו אורך מופרדים בפסיק, או להשאיר את השדה ריק.');
    }
    params.set('point', lat + ',' + lng);
    text += '\nמיקום המסעדה ' + lat + ', ' + lng;
  }
  return {params, text};
}

if (!android) {
  byId('places').hidden = true;
  go.textContent = 'העתקה ופתיחת המערכת ↗';
  go.target = '_blank';
  go.rel = 'noopener noreferrer';
  byId('help').textContent = 'במחשב יש להזין במערכת את הפרטים שהועתקו. ב־Android אפשר להעביר את המועד ישירות לאפליקציה המעודכנת.';
}

go.addEventListener('click', event => {
  const draft = read();
  if (!draft) { event.preventDefault(); return; }
  if (!android) {
    copyDetails(draft.text);
    return;
  }
  go.href = 'intent://visit/missed-checkout?' + draft.params.toString() +
    '#Intent;scheme=mashgiachquick;package=com.shaya.mashgiach;S.browser_fallback_url=' +
    encodeURIComponent(site.href) + ';end';
});
byId('checkout').addEventListener('submit', event => {
  event.preventDefault();
  if (android) go.click(); else copy.click();
});
copy.addEventListener('click', () => {
  const draft = read();
  if (draft) copyDetails(draft.text);
});
async function copyDetails(text) {
  try {
    await navigator.clipboard.writeText(text);
    byId('feedback').textContent = 'הפרטים הועתקו. להשלמת הדיווח יש למלא אותם במערכת.';
  } catch {
    const manual = byId('manual');
    manual.value = text;
    manual.hidden = false;
    manual.select();
    byId('feedback').textContent = 'אפשר להעתיק את הפרטים מהשדה הבא.';
  }
}
