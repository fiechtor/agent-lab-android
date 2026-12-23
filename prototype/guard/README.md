# PROTOTYPE: cc-safety-net as a shell guard on the phone (issue #27). Throwaway, not part of Agent Lab.

A probe app (`nl.fiechtor.probe`, its own data, a fake key) runs the bundled engine; a driver on the Mac
plays the model. Tested with cc-safety-net 2.11.0.

    ./build.sh <unpacked cc-safety-net package> && adb install -r build/probe.apk
    python3 drive.py       # rule coverage, confirmations, evasions, the package's own extension
    python3 override.py    # settings file planted in the workspace

`drive.py` as committed skips the `cp -r` case when running for real: copying the app's files into the
workspace recursed until the driver timed out.

## Findings
- Loads and runs on engine 1.1.7, both the package's Pi extension and `checkCommand` from our own gate.
- A hit can be an `extension_ui_request` confirm: denied blocks, confirmed runs. The timeout was not tested.
- 71 static cases: 25 of 39 that should stop did, 30 of 32 ordinary commands passed.
- Gets past it: wildcards, searching or copying a parent folder, paths built from variables, script files,
  `/proc/*/environ`, the `/mnt/sdcard` alias (not in the protected list here).
- `AGENT_LAB_KEY` can be left out of the shell's environment; `/proc/$PPID/environ` still shows it.
- A `.cc-safety-net/policy.json` in the workspace can switch all protection off.
  `CC_SAFETY_NET_PROJECT_TIGHTEN_ONLY=1` stops that.

## Verdict
Keep it, with the limits above. The decision is in the closing comment of issue #27.
