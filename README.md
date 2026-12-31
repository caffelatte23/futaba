<p align="center">
  <img src="extension/public/icon/128.png" width="76" alt="Futaba icon">
</p>

<h1 align="center">Futaba</h1>

<p align="center">
  <strong>Zero seconds to start writing. Organize later — or never.</strong><br>
  A personal idea notebook for Android and Chrome with real-time Firebase sync and a read-only MCP server.
</p>

<p align="center">
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-MIT-blue.svg" alt="License: MIT"></a>
  <img src="https://img.shields.io/badge/platform-Android%208%2B%20%7C%20Chrome-lightgrey.svg" alt="Platform: Android 8+ | Chrome">
  <img src="https://img.shields.io/badge/Kotlin%20%7C%20TypeScript-Monorepo-3178C6.svg" alt="Kotlin and TypeScript Monorepo">
</p>

---

Futaba (双葉) is a lightweight idea notebook designed to capture thoughts the moment they appear. Notes sync across the Android app and Chrome extension using your own Google account and Firebase project.

> [!NOTE]
> Futaba is built for personal use and is not distributed on app stores. To run it, provision your own Firebase project and build from source.

## Features

### Capture

- **Instant input** — Opens directly into the composer with automatic draft saving.
- **Quick entry points (Android)** — Capture from the home screen widget, Quick Settings tile, or Android share menu.
- **Browser capture (Chrome)** — Write from the extension popup or right-click selected text to save the quote and page URL via *"Add to Futaba"*.
- **Offline-first (Android)** — Write offline and sync automatically via Firestore local cache when reconnected.

### Organize

- **Inline `#labels`** — Tag notes by typing `#label` in the body or picking labels while composing (multiple labels per note).
- **Batch actions & pinning** — Pin important notes and multi-select notes for bulk labeling or deletion.
- **30-day trash** — Deleted notes can be restored for up to 30 days.

### Review & Export

- **Search & filter** — Full-text search and label-based filtering.
- **Rediscover past ideas** — Home screen widget (*"Old Note"*) surfaces a random note older than 30 days.
- **Link previews & export** — Automatically fetches page titles for `https://` links and exports notes to Markdown.

### AI Integration

- **Read-only MCP server** — Search and read your notes from Claude Code, Codex, and other MCP-compatible clients via the bundled [MCP server](mcp/README.md).

See [CHANGELOG.md](CHANGELOG.md) for release history.

## Getting Started

### Prerequisites

- **Android 8.0+ (API 26+)** device and Android SDK (for the Android app)
- **Google Chrome** (for the browser extension)
- **[mise](https://mise.jdx.dev/)** (manages Node.js, pnpm, Java, and Firebase CLI)
- A **Firebase project**

### 1. Install toolchain and dependencies

```sh
git clone https://github.com/caffelatte23/futaba.git
cd futaba
mise trust ./mise.toml
mise install
mise exec -- pnpm install
```

### 2. Configure Firebase

1. Create a project in the [Firebase Console](https://console.firebase.google.com/).
2. Enable **Google Sign-In** in Firebase Authentication.
3. Create a **Cloud Firestore** database in production mode.
4. Deploy the Firestore security rules (restricts read/write access to the authenticated owner):

```sh
mise exec -- firebase login
mise exec -- firebase deploy --only firestore --config firebase/firebase.json --project <your-project-id>
```

### 3. Build and install the Android app

1. Add an Android app with package name `io.github.caffelatte23.futaba` in Firebase and register your signing key's SHA-1 fingerprint.
2. Download `google-services.json` and place it at `android/app/google-services.json`.
3. Connect your Android device and install the debug build:

```sh
mise exec -- node scripts/gradlew.mjs installDebug
```

To build a signed release APK, copy `android/keystore.properties.example` to `android/keystore.properties` and run `assembleRelease` instead of `installDebug`. The APK is generated in `android/app/build/outputs/apk/release/`.

### 4. Build and load the Chrome extension

1. Add a Web app in your Firebase project.
2. Copy `extension/.env.example` to `extension/.env` and fill in your Firebase web config and Google OAuth web client ID.
3. In Google Cloud Console, add `https://cngnbcfpgboejngepilblodgccopmahc.chromiumapp.org/` to your OAuth client's authorized redirect URIs.
4. Build the extension:

```sh
mise exec -- pnpm --filter extension build
```

5. Open `chrome://extensions`, enable **Developer mode**, click **Load unpacked**, and select `extension/.output/chrome-mv3`.

## Project Structure

| Directory | Description |
| --- | --- |
| `android/` | Android app (Kotlin, Jetpack Compose, Material 3, Hilt, Glance) |
| `extension/` | Chrome extension (Manifest V3, WXT, TypeScript) |
| `mcp/` | Read-only MCP server for AI assistants (Node.js, TypeScript) |
| `firebase/` | Firestore security rules and rule tests |
| `spec/` | Shared `#label` parsing test cases for Android and Chrome extension |
| `scripts/` | Build and verification helper scripts |

## Development

Run all static checks, unit tests, and Firestore security rule tests:

```sh
mise exec -- pnpm check
```

Format all workspaces (TypeScript & Kotlin):

```sh
mise exec -- pnpm format
```

## License

[MIT License](LICENSE)

### Third-Party Notices

- Selected Android app icons are from Google's [Material Icons](https://github.com/google/material-design-icons) ([Apache License 2.0](https://www.apache.org/licenses/LICENSE-2.0)).
- `android/gradle/wrapper/` and `android/gradlew*` are from [Gradle](https://github.com/gradle/gradle) ([Apache License 2.0](https://www.apache.org/licenses/LICENSE-2.0)).
