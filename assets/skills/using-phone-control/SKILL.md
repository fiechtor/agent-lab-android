---
name: using-phone-control
description: How to use your tools that open apps and change phone settings.
---
# Phone control

These notes cover only the tools you have. Whether a call waits for the owner's confirmation is set by this profile's grants.

- Change only what the owner asked for, and say what you changed.
- `phone_launch_app`: opens an installed app by its package name.
- `phone_open_deep_link`: opens a link or URI in the app that handles it.
- `phone_share_content`: opens the system share sheet with a text. The owner still chooses where it goes.
- `phone_send_intent`: starts another app with an Android intent. Use it only when you know the action the app accepts.
- `phone_get_now_playing`: shows what media is playing.
- `phone_media_control`: plays, pauses, stops or skips media.
- `phone_get_settings`: reads brightness, volume and connectivity.
- `phone_set_volume`: sets the volume of one stream: media, ring, alarm or notification.
- `phone_set_brightness`: sets the screen brightness.
- `phone_get_dnd_status`: shows whether Do Not Disturb is on.
- `phone_set_dnd_mode`: sets Do Not Disturb: off, priority, alarms or none.
- `phone_toggle_flashlight`: turns the flashlight on or off.
- `phone_set_flashlight_brightness`: sets how bright the flashlight is; zero turns it off.
- Opening a screen from the background can be refused by Android. If it is, ask the owner to open Agent Lab and try again.
