---
name: using-alarms
description: How to use your tools for alarms, timers and reminders on this phone.
---
# Alarms

These notes cover only the tools you have. Whether a call waits for the owner's confirmation is set by this profile's grants.

- Work out relative times ("in an hour", "tomorrow morning") from the current date and time. If you cannot tell which day or hour is meant, do not guess.
- `phone_create_alarm`: sets an alarm in the clock app, with hour (24-hour clock) and minute, and optionally a label and repeat days. Use it for a time of day.
- `phone_create_timer`: starts a countdown in the clock app, in seconds. Use it for a duration.
- `phone_create_reminder`: adds a calendar event with an alert. Use it for something on a date, or something with a title to remember.
- `phone_get_next_alarm`: shows the next scheduled alarm.
- You cannot change or remove an alarm or timer once set; the owner does that in the clock app.
