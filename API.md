# מפת ה-API של mashgiach.tkpapps.com (צד המשגיח)

מופה ב-24/12/2026 מהאתר החי, מחשבון משגיח מחובר, ומקוד ה-JavaScript הציבורי של האתר.

סימון בעמודת "אומת":
- **חי**: הקריאה נצפתה או הורצה מול השרת, ומבנה התשובה אמיתי.
- **קוד**: נלקח מקוד האתר בלבד. הקריאה כותבת נתונים, ולכן לא הורצה.

המסמך בשורש הפרויקט ולא ב-`docs/`, כי `docs/` מתפרסמת כאתר ב-Vercel.

## 1. שתי שכבות

| שכבה | כתובת | הזדהות |
|---|---|---|
| שרת האתר (Next.js) | `https://mashgiach.tkpapps.com/api/...` | עוגיית ההתחברות בלבד |
| Supabase (קריאת נתונים) | `https://avgzxdfweopkmdldkivc.supabase.co` | כותרות `apikey` ו-`Authorization` |

כל הכתיבות עוברות דרך `/api`. בקוד מסכי המשגיח לא נמצאה כתיבה ישירה לטבלאות.

## 2. התחברות

האתר קורא ל-`supabase.auth.signInWithPassword`. לפי הפרוטוקול הרגיל של Supabase (לא נצפה כאן):

```http
POST {supabase}/auth/v1/token?grant_type=password
apikey: <anon key>
Content-Type: application/json

{"email":"...","password":"..."}
```

- התשובה כוללת `access_token`, `refresh_token`, `expires_at`, `user`.
- רענון: `POST /auth/v1/token?grant_type=refresh_token` עם `{"refresh_token":"..."}`.
- העוגייה: `sb-avgzxdfweopkmdldkivc-auth-token`. הערך הוא `base64-` ואחריו ה-session כ-JSON ב-base64url. כשהוא ארוך הוא מתפצל ל-`.0`, `.1` וכו'. מימוש פענוח קיים ב-`Supa.kt`.
- ה-anon key ציבורי ונמצא בקובצי ה-JS של האתר. `Supa.ensureKey` שולף אותו.
- `GET /auth/v1/user` מחזיר את המשתמש המחובר (חי).
- אחרי ההתחברות: `profiles.role` שווה `admin` מוביל ל-`/admin`, אחרת ל-`/inspector`.

הדרך הפשוטה לחיקוי: להתחבר באתר האמיתי בתוך WebView ולהשתמש בעוגייה, כמו שהאפליקציה כבר עושה.

## 3. כניסה ויציאה

### `POST /api/inspector/scan` (קוד)

```json
{
  "location_id": "<uuid>",
  "expected_action": "entry",
  "lat": 0.0,
  "lng": 0.0,
  "accuracy": 12.5,
  "gps_error": null
}
```

- `expected_action`: `entry` או `exit`.
- `gps_error`: `null`, `denied`, `timeout`, `unavailable`, `unsupported`.
- רישום שנשמר בלי קליטה נשלח בלי `gps_error`, ועם `client_ref` (UUID), `client_tapped_at` ו-`client_sent_at` (שניהם ISO ב-UTC).

שדות התשובה שהאתר קורא: `success`, `action_type`, `visit_log_id`, `location_id`, `has_checklist`, ובכישלון `code` ו-`distance` (מטרים). האתר בודק את `success` ולא את קוד ה-HTTP.

אחרי `exit` עם `has_checklist` עוברים ל-`/inspector/checklist?visit_log_id=...&location_id=...`.

| `code` | משמעות |
|---|---|
| `no_gps` | לא התקבל מיקום |
| `low_accuracy` | המיקום לא מדויק מספיק |
| `too_far` | רחוק מהמסעדה, ראו `distance` |
| `location_no_coords` | למסעדה לא הוגדר מיקום |
| `unauthorized` | לא משויך למקום |
| `forbidden` | רק משגיחים יכולים לרשום |
| `state_changed` | המצב השתנה בינתיים |
| `too_soon` | פחות מ-2 דקות מהפעולה הקודמת |
| `invalid_location` | המקום לא נמצא או לא פעיל |
| `offline_too_old` | נשלח אחרי יותר מ-12 שעות |
| `offline_out_of_order` | מוקדם מרישום אחר במקום |
| `offline_bad_time` | שעון הטלפון השתנה |
| `qr_removed` | סריקת QR כבר לא נתמכת |
| `error` | תקלה בשרת |

כללים בצד הלקוח (השרת בודק בעצמו):
- דיוק גרוע מ-300 מטר נדחה.
- מרחק מותר: `100 + min(accuracy, 50)` מטר, בנוסחת Haversine עם רדיוס 6,371 ק"מ.
- "בפנים" = הרישום האחרון הוא `entry`, בלי `auto_closed_at`, ולא עברו 12 שעות.

### `POST /api/inspector/scan-correction` (קוד)

```json
{
  "location_id": "<uuid>",
  "correction_type": "missed_checkout",
  "est_entry": null,
  "est_exit": "2026-12-24T18:30",
  "note": null
}
```

- `missed_checkout`: שכחתי לצאת, `est_entry` תמיד `null`.
- `missing_visit`: ביקור שלא תועד, שני הזמנים חובה בטופס.
- הזמנים בלי אזור זמן, כפי שיוצאים משדה `datetime-local`. האפליקציה שולחת שעון בנגקוק.
- כישלון: קוד HTTP לא תקין ו-`error` עם טקסט להצגה.

## 4. צ'קליסט יציאה

### `POST /api/inspector/exit-form` (קוד)

```json
{
  "visit_log_id": "<uuid>",
  "location_id": "<uuid>",
  "checks": [
    {"checklist_item_id": "<uuid>", "item_name": "...", "note": null, "frequency": "daily"}
  ],
  "proof_skip_reason": null
}
```

- שולחים רק סעיפים שסומנו. מערך ריק אפשרי.
- `frequency` מועתק מהסעיף. האתר מבחין רק בין `weekly` לכל ערך אחר; `daily` כאן הוא דוגמה.
- הצלחה: `success: true`. אם `code` הוא `proof_required`, חסרה תמונת הוכחה: מעלים תמונה, או שולחים שוב עם `proof_skip_reason` (3 עד 300 תווים בטופס).

### קריאות נלוות

| קריאה | גוף / פרמטרים | תשובה | אומת |
|---|---|---|---|
| `GET /api/inspector/app-settings` | | `{require_proof_photo: bool}` | חי |
| `GET /api/inspector/visit-photos` | `?visit_log_id=` | מערך; האתר קורא `id`, `url`, `checklist_item_id` | חי (חזר ריק) |
| `POST /api/inspector/visit-photos` | multipart: `visit_log_id`, `file`, ולהוכחה גם `checklist_item_id` | אובייקט התמונה; בכישלון `message` | קוד |
| `DELETE /api/inspector/visit-photos` | `?id=` | | קוד |
| `POST /api/inspector/visit-photo-counts` | `{"ids":["<visit_log_id>"]}` | `{"<visit_log_id>": מספר}`; קריאה בלבד | חי (חזר ריק) |

מגבלות בטופס: 10 תמונות לביקור, 3 הוכחות לסעיף.

## 5. דיווחים והיעדרויות

| קריאה | גוף / פרמטרים | תשובה | אומת |
|---|---|---|---|
| `POST /api/inspector/report` | `{location_id, report_type, description}` | `{report_id}` | קוד |
| `POST /api/inspector/report-photos` | multipart: `report_id`, `file` (עד 10) | `{id, url}` | קוד |
| `DELETE /api/inspector/report-photos` | `?id=` | | קוד |
| `POST /api/inspector/absence` | `{request_type, start_date, end_date, location_id, replacement_inspector_id, notes}` | נבדק רק קוד ה-HTTP | קוד |
| `GET /api/inspector/replacements` | `?location_id=` | `{inspectors: [{id, full_name}]}` | חי |

- `report_type`: `deficiency` או `note`.
- `request_type`: `vacation`, `absence`, `replacement`, `other`. תאריכים בפורמט `YYYY-MM-DD`. שדה ריק נשלח כ-`null`.

## 6. דף מקום ונוהל

| קריאה | גוף / פרמטרים | תשובה | אומת |
|---|---|---|---|
| `GET /api/inspector/procedure` | `?location_id=` | `{location, checks[], photos[]}` | חי |
| `PATCH /api/inspector/procedure` | `location_id` ועוד אחד מ-`opening_hours`, `kashrus_procedure`, `menu_text` | השדות המעודכנים | קוד |
| `POST /api/inspector/procedure-checks` | `{location_id, checklist_item_id}` | כולל `note` | קוד |
| `PATCH /api/inspector/procedure-checks` | `{location_id, checklist_item_id, note}` | | קוד |
| `DELETE /api/inspector/procedure-checks` | `?location_id=&checklist_item_id=` | | קוד |
| `GET /api/inspector/procedure-photos` | `?location_id=` | `[{id, location_id, photo_path, note, sort_order, created_at, url}]` | חי |
| `POST /api/inspector/procedure-photos` | multipart: `location_id`, `file`, `note` (רשות) | אובייקט התמונה; בכישלון `error` | קוד |
| `PATCH /api/inspector/procedure-photos` | `{id, note}` | | קוד |
| `DELETE /api/inspector/procedure-photos` | `?id=` | | קוד |
| `GET /api/inspector/menu-files` | `?location_id=` | `[{id, file_name, mime, size_bytes, created_at, url}]` | חי |
| `POST /api/inspector/menu-files` | multipart: `location_id`, `file` (תמונה או PDF, עד 20) | אובייקט הקובץ; בכישלון `error` | קוד |
| `DELETE /api/inspector/menu-files` | `?id=` | | קוד |
| `GET /api/inspector/certificate-url` | `?location_id=` | `{url}` | חי |
| `GET /api/inspector/contract-url` | | `{url}` | קוד |

ל-`procedure-checks` אין GET (מחזיר 405). את הסימונים קוראים מ-`procedure`.

מבנה `procedure`:
- `location`: `id, name, opening_hours, inspector_arrival_time, arrival_time, arrival_time_friday, working_days, kashrus_procedure, menu_text, kashrut_type`
- `checks[]`: `id, checklist_item_id, name, frequency, note, sort_order`
- `photos[]`: `id, note, url`

## 7. התראות (קוד)

| קריאה | גוף |
|---|---|
| `POST /api/push/subscribe` | `PushSubscription.toJSON()` של הדפדפן |
| `DELETE /api/push/subscribe` | `{"endpoint":"..."}` |

## 8. קריאות ישירות מ-Supabase (חי)

בסיס: `{supabase}/rest/v1/`. כותרות: `apikey: <anon key>`, `Authorization: Bearer <access_token>`.

| מסך | קריאה |
|---|---|
| בית | `profiles?select=*&id=eq.{uid}` עם `Accept: application/vnd.pgrst.object+json` |
| בית | `inspector_locations?select=location_id,location:locations(id,name,city,address,status,lat,lng,kashrus_certificate_expires_on)&inspector_id=eq.{uid}` |
| בית | `visit_logs?select=id,action_type,location_id,created_at,auto_closed_at&inspector_id=eq.{uid}&internal_status=in.(success,gps_mismatch)&order=created_at.desc&limit=50` |
| מקום | `locations?select=*&id=eq.{location_id}` |
| מקום | `inspector_locations?select=id&inspector_id=eq.{uid}&location_id=eq.{location_id}` |
| מקום | `visit_logs?select=*&location_id=eq.{location_id}&inspector_id=eq.{uid}&internal_status=in.(success,gps_mismatch)&order=created_at.desc&limit=10` |
| מקום, צ'קליסט | `checklist_items?select=*&active=eq.true&location_id=eq.{location_id}&order=sort_order.asc` |
| מקום, צ'קליסט | אם חזר ריק: אותה קריאה עם `location_id=is.null` (הרשימה הכללית) |
| פרופיל | `absence_requests?select=id,request_type,start_date,end_date,admin_status,created_at&inspector_id=eq.{uid}&order=created_at.desc&limit=20` |
| פרופיל | `deficiency_reports?select=id,report_type,description,admin_status,created_at,location:locations(name)&inspector_id=eq.{uid}&order=created_at.desc&limit=20` |

שדות:
- `profiles`: `id, full_name, role, start_date, vacation_days_remaining, contract_url, created_at, updated_at`
- `visit_logs`: `id, inspector_id, location_id, action_type, device_lat, device_lng, device_accuracy_m, distance_meters, internal_status, gps_check, scan_method, manual_correction, auto_closed_at, reminder_sent_at, proof_skip_reason, client_ref, client_tapped_at, synced_at, qr_code_scanned, created_at`
- `checklist_items`: `id, name, active, sort_order, location_id, frequency, procedure_note, created_at`
- `admin_status`: בהיעדרות `pending, approved, denied`; בדיווח `open, in_progress, resolved`

## 9. אחסון מקומי בדפדפן

| מפתח | תוכן |
|---|---|
| `mashgiach:snap:{uid}` | `{name, locations[], savedAt}`, כולל `lastVisit` לכל מקום |
| `mashgiach:queue:{uid}` | רישומים שממתינים לקליטה; ניסיון שליחה כל 30 שניות |
| `mashgiach:failed:{uid}` | רישומים שנדחו, עם `code` |
| `mashgiach:lastUser` | מזהה המשתמש האחרון |

## 10. תמונות

לפני העלאה האתר ממיר ל-JPEG באיכות 0.85, צלע ארוכה עד 1920 פיקסלים (2400 בתפריט).

## 11. דוגמה

```bash
curl "https://mashgiach.tkpapps.com/api/inspector/procedure?location_id=$LOCATION_ID" \
  -H "Accept: application/json" \
  -H "Cookie: $COOKIE"
```

## מה לא מופה

- מסכי `/admin`: החשבון הוא של משגיח.
- קודי HTTP ותשובות מדויקות של קריאות הכתיבה.
- זה API פנימי ולא מתועד. הוא יכול להשתנות בכל עדכון של האתר.
