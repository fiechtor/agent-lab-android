# Stay on build.sh, Java and hand-built views

The app is built by `build.sh` (`aapt2`, `javac`, `d8`), written in Java, with views built in code. We keep it that way for the next version, phone tools included: droid-mcp's `core` and `files` modules build this way and were called from Pi on the phone (#14). Jetpack Compose, which would force Gradle and Kotlin, was turned down, as was Gradle only for its dependency handling.

## Consequences

- Dependencies are a hash-pinned list. Version alignment and manifest entries are done by hand.
- `build.sh` must dex dependencies once and reuse the result. Without that, d8 takes about 60 of 79 seconds in the Docker build on an Apple silicon Mac (today's build without droid-mcp: 21 s). Dexing only the app code took 9 s; the cached build itself has not been built or timed.

## Reopen if

- a needed library will not build or run through `build.sh`,
- a needed library can only be used from Kotlin, or
- a repeat build still takes more than a minute.
