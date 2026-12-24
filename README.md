# כניסה מהירה (Mashgiach quick check-in)

## Deploying the website

Import the repository into Vercel from the root directory. The `vercel.json` file
selects the static site in `docs/` as the output. No build step, passwords, API keys
or environment variables are needed. For a local preview run `python -m http.server 8080 --bind 127.0.0.1 --directory docs`.

The website prepares a missed checkout and opens the existing inspector portal.
Chrome on Android can hand the details to the updated Android app below.
On a computer, copy the details and complete the form in the official portal.
The page itself never signs in or submits an attendance record.

## Android app

Small Android app for one-tap entry/exit in the mashgiach system (mashgiach.tkpapps.com).

- Signs in once inside the app on the real site (WebView); the session cookie is reused.
- Places list comes from the snapshot the site itself keeps in localStorage.
- A tap reads the phone's real location (cached fix up to 60 s old, else a fresh fix), applies the
  site's own distance rule (100 m + accuracy up to 50 m), then POSTs the same body the site sends
  to `/api/inspector/scan`: `location_id, expected_action, lat, lng, accuracy, gps_error`.
  The server keeps doing its own GPS check.
- No signal: kept on the phone and sent later with `client_ref, client_tapped_at, client_sent_at`, like the site.
- Exit with a checklist: the notification opens the site's checklist page.
- Home-screen buttons per restaurant (long-press a restaurant).
- Missed checkout (שכחתי לצאת) is available from the main menu or by long-pressing a restaurant.
  Pick the restaurant by name or paste latitude, longitude to sort the list by distance on the phone.
  Select the actual exit date and time in Bangkok time and submit for manager approval.
  This requires a connection and sends a missed_checkout correction without GPS data.

### Browser and Android

On Android, the page opens the installed app using a package-specific intent. A link can
prefill a Bangkok date, time and optional point for sorting. The app handles sign-in,
restaurant selection and explicit submission through the existing correction form.
The web fallback opens the official inspector portal. On desktop the page copies details
to the clipboard for manual entry there. It never receives the inspector session.

The Android build is separate from Vercel. The GitHub Actions workflow produces an unsigned
APK for signing outside the repository.
