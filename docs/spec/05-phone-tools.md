# Phone tools

## In the first version (#18)

- Your files: browse, search, read, write, move, delete (shared storage only)
- Notifications: read all apps', reply, dismiss, press buttons
- Calendar, contacts, SMS
- Alarms, timers and reminders
- Location
- Phone controls: opening apps and links, sharing, media playback, volume and brightness, do-not-disturb, flashlight
- Web: `web_search` and `fetch_webpage`

Left out: call log and calls, driving the screen, root or Shizuku commands, camera, QR and recognition, and the rest of droid-mcp.

Web tools count as reading but default to Ask, not Allow (the owner can still set them to Allow per profile): with reading files and location on Allow, instructions hidden in a page or search result could otherwise make an agent put private data into a fetched address without confirmation. The confirmation shows the full address or query.

## How (#6, #8, #14)

- droid-mcp 0.20.0, built by `build.sh` with a hash-pinned dependency list, no Ktor or Netty. Dex dependencies once and reuse the result; a repeat build over a minute reopens ADR 0001.
- A bridge extension registers each granted tool and forwards calls to the app as `extension_ui_request`. Names are `phone_…`; no other extension may use the prefix.
- Register tools one by one: `core` also has composite tools (`message_contact`, `daily_briefing` and others) that must not slip in.
- Android permissions are requested when a grant is switched on. If one is missing during a session, Android's dialog appears; no answer in time, or the app not on screen, fails the call and names the permission.
- Opening apps, links and alarm screens needs Agent Lab in the foreground.
- Web search is the app's own (#126), under droid-mcp's name and arguments: droid-mcp's passed DuckDuckGo's CAPTCHA page off as no results. A query goes to DuckDuckGo; if that is blocked or finds nothing, also to Mwmbl and Wikipedia (English and Dutch), which need no key or account. The result names its source and what failed; finding nothing is an error naming each source and why. Blocks are not worked around. Mwmbl allows 1 request a second and 1,000 a month without a key, and its results are CC BY-NC-SA 4.0 (https://developer.mwmbl.org/terms/). The web module adds OkHttp and jsoup.
- Merging AAR manifests and packaging Java resources are not done yet and some modules may need them.
- Only `browse_files` has run on the phone.
