# OpenCode bundle

This folder is populated by `scripts/fetch-binaries.sh` before building the APK.

The script downloads the OpenCode source at the pinned tag, builds it with host Bun
and copies the server bundle here. `BunEngineManager` looks for one of these entry
points (in order) inside the app's private `filesDir/opencode` directory:

1. `entrypoint.js`
2. `dist/index.js`
3. `index.js`
4. `index.ts`
5. `opencode.js`

The engine launches the entry with:

```
libbun.so run <entrypoint> serve --hostname 127.0.0.1 --port 4096
```

Do not edit this folder by hand. If the app shows `error_engine_entry_missing`,
run `scripts/fetch-binaries.sh --skip-native --force` and rebuild.
