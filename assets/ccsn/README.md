# cc-safety-net 2.11.0 (vendored, pinned)

The command guard library our gate calls before a `bash` tool call. Files are copied
unchanged from the npm tarball:

- Package: `cc-safety-net@2.11.0` (MIT, see `LICENSE`)
- Tarball: https://registry.npmjs.org/cc-safety-net/-/cc-safety-net-2.11.0.tgz
- Tarball SHA-256: `62f8264a8da9d286bf7977ec5f76c1e6eb2151b15dbb72cfe2be12c06719faab`

Only `dist/api.js`, the one chunk it imports (`dist/chunks/index-6a6qw7b0.js`), `package.json`
and `LICENSE` are kept. `Engine.start` copies this directory into the profile's agent
directory next to `gate.js`, which imports `./ccsn/api.js` and calls `checkCommand`.

To update: download the new tarball, check the digest, replace the files and this note.
