# opensec-pi-todo 2.13.2 (vendored, pinned)

The upstream todo extension, bundled so a profile can keep a task list. Files are copied
unchanged from the npm tarball:

- Package: `opensec-pi-todo@2.13.2` (Apache-2.0, see `LICENSE` and `NOTICE`)
- Tarball: https://registry.npmjs.org/opensec-pi-todo/-/opensec-pi-todo-2.13.2.tgz
- Tarball SHA-256: `afd353becebadbc20a0602c79372ad364c1e07bdfc2c6bcbc050b095de9b231e`

Only `dist-bun/` and `locales/` are kept: the extension entry reads its locales from the
package root, so the directory layout matters. `Engine.start` copies this directory into the
profile's agent directory and loads `dist-bun/index.js` with `-e`.

To update: download the new tarball, check the digest, replace the files and this note.
