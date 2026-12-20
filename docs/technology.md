# Fortuna technology choices

This document says how the [architecture](architecture.md) will be built. It gives a recommendation for each layer, the reason, and the main alternative.

One requirement shapes every choice: everything behind the user interface is written once, in a form that can be reused on platforms beyond Android. Only the screens and the device integration are specific to a platform.

Library status below is as of October 2026. Sources are listed at the end.

## Decisions at a glance

| Area | Choice | Main alternative |
|---|---|---|
| Shared code | Kotlin Multiplatform core | Rust core with generated bindings |
| Storage | One encrypted document, held in memory while unlocked | SQLite with SQLCipher |
| Encryption | AES-256-GCM through `cryptography-kotlin` | libsodium bindings |
| Key from PIN | PBKDF2, then wrapped by a hardware-backed device key | Argon2id |
| Recovery phrase | Twelve words from the BIP39 word list | Random code in groups of characters |
| Serialization | `kotlinx.serialization`, JSON | CBOR or Protocol Buffers |
| Dates | `kotlinx-datetime` calendar dates | None |
| Money and rates | Integer minor units and exact whole-number arithmetic, behind our own types | Floating point (rejected) |
| Files | Okio | `kotlinx-io` |
| Android interface | Jetpack Compose | Compose Multiplatform from the start |
| Charts | Vico | Hand-drawn on a Compose canvas |
| Tests | `kotlin.test` in the shared core | Kotest |
| Build and checks | Gradle with Kotlin DSL, GitHub Actions | None |

## Shared core and platform shell

```mermaid
flowchart TB
    subgraph shell["Android app"]
        UI["Compose interface<br/>screens and view models"]
        AD["Android adapters<br/>Keystore, biometrics, files, lifecycle"]
    end
    subgraph core["Shared core, Kotlin Multiplatform"]
        USE["Use cases<br/>recording, insights, backup, lock"]
        DOM["Domain<br/>entities, rules, calculations"]
        STORE["Encrypted document store"]
        KEYS["Key handling<br/>data key, PIN, recovery phrase"]
        PORTS["Ports<br/>interfaces a platform implements"]
    end
    UI --> USE
    USE --> DOM
    USE --> STORE
    USE --> KEYS
    STORE --> PORTS
    KEYS --> PORTS
    AD -. implements .-> PORTS
```

The shared core holds every architecture component except Presentation. A platform supplies two things: an interface, and a small set of adapters for what only the device can do.

| Architecture component | Where it lives |
|---|---|
| Presentation | Platform: Jetpack Compose on Android |
| Recording, Insights, Backup and import | Shared core, as use cases |
| Domain model | Shared core |
| Encrypted store | Shared core, writing through a file port |
| Key and app lock | Shared core for the logic; platform adapter for the hardware-backed key and biometrics |
| Lock state | Shared core for the format; platform adapter for where the file sits |

### Ports

A port is an interface the core defines and each platform implements. These are the only places the core touches the device.

| Port | What it does | Android implementation |
|---|---|---|
| Device key | Wraps and unwraps a small secret with a key that cannot leave the device | Android Keystore, StrongBox where available |
| Biometric gate | Releases a secret only after a biometric check | `androidx.biometric` with a Keystore key |
| Private files | Reads and replaces files in the app's own storage | App-private directory through Okio |
| Document picker | Lets the user choose where to save or open a file | Storage Access Framework |
| App lifecycle | Tells the core when the app leaves the foreground | `ProcessLifecycleOwner` |
| Clock | Supplies today's date, the time since the device started, and which start-up this is | System clock, `SystemClock.elapsedRealtime` and the boot count |

Screen privacy (hiding figures in the app switcher) is handled in the Android interface with `FLAG_SECURE`, not through a port, because the core never draws anything. It applies to release builds; debug builds leave it off, so screens can be captured during development. One screen lifts it even in a release build: S-03, which shows the recovery phrase, so the user can keep the words as a screenshot if they choose.

## Shared code: Kotlin Multiplatform

**Recommendation.** Write the core as a Kotlin Multiplatform module with all code in the common source set.

**Why.**

- The project is already Kotlin, so there is one language across the core and the Android interface.
- Kotlin Multiplatform is stable on Android, iOS, desktop and server. Web through Kotlin/Wasm is in beta.
- The Android app uses the core as an ordinary Kotlin library, with no bridging layer.

**Alternative: a Rust core.** Rust compiles to every platform including the web, has a strong cryptography ecosystem, and exposes itself to Kotlin and Swift through generated bindings (UniFFI). It costs a second language, a bindings layer between the core and every interface, and a more complex build. It would be worth reconsidering only if the web became the main platform or a non-Kotlin team took over the core. For the web as a possible third platform, Kotlin's own web support is enough.

**How portability is enforced.**

- The core depends only on libraries that publish for all Kotlin targets.
- The core declares three targets from the start: Android, JVM and one native target (Linux). The native target exists to prove on every change that nothing Android-only or JVM-only has crept in. It can be compiled on the build server without a Mac.
- iOS is the next platform. Its target is added when that work starts, because compiling it requires a Mac.

**Structure.** Start with two modules and split the core later only if it grows:

- `core`: the shared module, with packages that mirror the architecture layers (domain, store, keys, use cases, ports).
- `androidApp`: the Compose interface and the Android adapters.

## Storage: one encrypted document

**Recommendation.** Keep all data as a single encrypted file. On unlock, the core decrypts it and holds the whole dataset in memory. On every change, it writes a new encrypted file and swaps it in place of the old one. On lock, it discards the data key and the dataset from memory.

**Why.**

- **The data is tiny.** Fifty sources updated monthly for twenty years is 12,000 snapshots, about a megabyte at most. Everything shown is calculated from the whole history anyway.
- **It is the most portable option.** It needs only file access and a cryptography library, both available on every Kotlin target. There is no native database to build and link per platform.
- **It matches the architecture directly.**
  - All-or-nothing changes come free, because the file is replaced in one step.
  - The backup file is the same format as the store, with the recovery-locked key attached.
  - Replacing the data key means writing the file once with a new key.
  - The format version is one field in the header.

**Alternative: SQLite with SQLCipher.** This is the conventional choice and scales to large datasets. It is the weaker option for a portable core: SQLCipher is a native library that has to be built and linked separately on each platform, and its vendor said in March 2025 that it does not officially support iOS through Kotlin Multiplatform. Community setups exist but add build complexity and risk for no benefit at this data size.

**What we give up.**

- The whole file is rewritten on each change. At this size that is not noticeable.
- There are no database queries. Calculations run over in-memory collections.
- Changes to the data format are handled in code, reading old versions and writing the current one.

**When to revisit.** If open banking brings in transaction-level data, the dataset could grow by orders of magnitude. The store sits behind an interface in the core, so it can be replaced by a database without touching the rest.

**File handling.** Okio provides file access on every target and an atomic move, which is what makes the swap safe: write the new file beside the old one, then move it into place. Okio guarantees the target never ends up holding part of a file. On Windows file systems the move can fail after removing the old file, so on start the core recovers a new file left waiting. `kotlinx-io` is the official alternative but is still in alpha.

## Cryptography

**Library.** `cryptography-kotlin` gives one Kotlin interface over each platform's own, audited cryptography: the JDK provider on Android and desktop, CryptoKit and CommonCrypto on Apple platforms, OpenSSL on Linux and Windows, and WebCrypto in browsers. It covers what the design needs (AES-GCM, PBKDF2, HKDF, HMAC, SHA-2) and no cryptographic primitive is written by hand. On Apple platforms its two providers are used together, because AES-GCM comes from one and PBKDF2 from the other. It is still before version 1.0, so its use is kept behind a small wrapper in the core.

**How the architecture's keys map to primitives.**

| Architecture term | Implementation |
|---|---|
| Data key | Random 256-bit key. Encrypts the document with AES-256-GCM, using a fresh random nonce on every write. |
| Copy locked by the PIN | The data key encrypted under a key derived from the PIN with PBKDF2, and then wrapped again by the device key. The PBKDF2 round count is measured on the device whenever a PIN is set, to take about a quarter of a second, and never falls below 100,000. |
| Copy locked by the recovery phrase | The data key encrypted under a key derived from the phrase with PBKDF2, at a fixed 100,000 rounds so a backup opens equally on any device. What is fed in is the phrase's 16 secret bytes, written as 32 hex characters because the JDK takes PBKDF2 passwords as text, not the typed words, so case, spacing or the word list can never change the key. Not tied to the device, so it works after a move. |
| Copy for biometric unlock | The data key encrypted with AES-GCM under an Android Keystore key that needs a strong biometric check for every use and is voided when fingerprints or faces change. Kept in its own small file, not in the lock state, so turning it off is deleting that file. |
| Lock state | A small file holding the locked copies, their salts and settings, and the failed-attempt count. |
| Backup file | Header, the copy locked by the recovery phrase, and the encrypted document. |

The file header (format version, salts, key derivation settings) is authenticated along with the data, so a damaged or altered file is rejected before anything is read from it. The byte layout of version 1 is documented with the code that writes it, `EncryptedFile` in the core.

**PIN strength.** A PIN is short, so no key derivation function can protect it once an attacker can guess offline. The protection comes from the device key: it never leaves the phone's secure hardware, so every guess has to be made on that phone, where the growing delay applies. Two consequences:

- The PIN is digits only, with a minimum of six digits.
- On a phone that has been rooted or otherwise compromised, the delay can be bypassed and a short PIN can be guessed. The recovery phrase does not have this weakness.

**Argon2id** is the stronger function for deriving keys from passwords, and `cryptography-kotlin` does not provide it. It would add a native library on every platform. PBKDF2 is acceptable here because the PIN relies on the device key and the recovery phrase is already long and random. This should be revisited for any platform without a hardware-backed key store, such as the web.

**Recovery phrase.** Twelve words chosen from the 2,048-word BIP39 list give 128 bits of randomness and include a checksum that catches most writing mistakes. The word list is held in the core. The checksum is the first bits of a SHA-256 hash, which comes from the cryptography wrapper like every other primitive. The alternative, a random code in groups of characters, is easier to implement but harder to copy down correctly.

## Data representation

- **Money.** Amounts are stored as whole numbers of the currency's smallest unit (pence, cents), so they are exact. Floating point is never used for money. The currencies offered, and the number of decimal places of each, come from a fixed list built into the core and taken from ISO 4217.
- **Exchange rates.** Stored as decimal text exactly as typed, with which way round it was entered, and limited to 15 digits with at most 12 after the point. Conversion multiplies or divides with exact whole-number arithmetic written in the core, then rounds once. Those limits keep the divisor below 10^18, so a short hand-written multiply and long division are all that is needed. `kotlin-multiplatform-bignum` was the planned library, but its last release was in July 2024 and built with Kotlin 2.0, so the core does without it.
- **Rounding.** One rule, applied in one place: convert, then round half-up to the base currency's smallest unit. Negative amounts round half away from zero, so converting −x always gives minus the conversion of x and transfers still cancel.
- **Dates.** Calendar dates with no time or time zone, using `kotlinx-datetime`. A snapshot belongs to a day, wherever the user is.
- **Serialization.** The dataset is written as JSON with `kotlinx.serialization` before encryption. JSON is easy to inspect when debugging and easy to migrate between format versions. Size is not a concern.
- **Import template.** A CSV file, which every spreadsheet application opens and which can be read in shared code. Spreadsheet-native formats would need a JVM-only library.

## User interface

- **Android.** Jetpack Compose, as already chosen, with view models. The interface calls the core's use cases and observes its state through Kotlin flows. Navigation is a small stack of screens held in a view model, so it survives the lock screen being placed over the app; a navigation library can replace it if the screens outgrow it.
- **Amounts and dates on screen.** Each amount is written the way its own currency's country writes it: £100,000.00 for pounds, ₹1,00,000.00 for rupees, whatever the phone's region. Where the phone's own country uses the currency, its style is used; euros, shared by many countries, follow the phone's language where it is a euro country's (100.000,00 € in German) and Ireland's style otherwise. Amounts are typed in the same style as they are shown, and a rate in its quote currency's. Dates follow the phone's region. The core keeps exact amounts; formatting is only how they are shown.
- **Responsive layout.** Every screen adapts to the width of its window, not to the kind of device, using Material's width classes: compact under 600dp, medium to 840dp, expanded beyond. Phones, foldables folded and unfolded, tablets, split screen and landscape all follow the same rules. Text and forms keep a readable width; a screen made of an explanation and an action shows them side by side on an expanded window, or on a medium one too short to stack them. From the dashboard on, wide windows get a navigation rail instead of a bottom bar, and lists show their details beside them where it helps. Folding, unfolding and rotating keep what was typed and where the user is. Tests check screens at phone, foldable and tablet sizes.
- **PIN entry.** The PIN is typed on the app's own number pad, never the phone's keyboard, so no keyboard app sees it. Each key press gives a light haptic tick through the system's own key-tap feedback, which is felt only on a phone with a vibration motor and while touch feedback is on in the phone's settings.
- **Calls to the core.** The interface makes every call to the session on one background thread of its own, in order, so the screens never wait on slow work such as deriving the PIN's key.
- **Reuse later.** Compose Multiplatform is stable on Android, iOS and desktop, and is in beta on the web. It runs the same Compose code, so the Android interface can be moved to it when a second platform is added. Until then, plain Jetpack Compose keeps the project simpler.
- **Charts.** The net worth timeline and source history need a line chart. Vico was chosen in step 21: it works with Compose, publishes for Android, iOS, desktop and web, is past version 1.0 and actively maintained, and gives axes, a press-to-read marker and theming from Material 3. Koalaplot was the other candidate, still before version 1.0. The chart sits behind one composable, `ValueChart`, so it can be swapped.

## Android specifics

- **No network permission.** The app does not request the `INTERNET` permission, so the operating system itself prevents it from opening any network connection. The future network features would have to add it, which is a visible change.
- **No automatic cloud backup.** `allowBackup` is off, and data extraction rules exclude the app's files from cloud backup and device-to-device transfer.
- **Device key.** An AES key in the Android Keystore, in StrongBox when the phone has it and in the trusted execution environment otherwise. It does not require the phone itself to be unlocked: the app PIN and the device key already guard the data, and on some phones such a key is destroyed when the phone's own screen lock is removed or changed, which would force a recovery with the phrase.
- **Private files.** The app's no-backup directory, which only the app can read and the system never copies.
- **Auto-lock in the background.** While the app is away, a timer asks the core to check for auto-lock at the end of each grace period, so the data key leaves memory on time rather than when the user returns.
- **Biometrics.** `androidx.biometric` 1.1.0, the stable release, with the Keystore key set to require a strong biometric check for each use. Its prompt is a fragment, so the activity is a `FragmentActivity`.
- **Sharing a picture (future).** The picture is drawn by the app from the same composables as the screen, with amounts replaced when hidden, saved as a temporary file and handed to the share sheet through a `FileProvider`. No permission is needed, and the app still has no network access.
- **Bug reports.** A report is an email the user sends from their own email app, opened with `ACTION_SENDTO` and filled in, so no permission or network access is needed. A crash is caught by the app's handler for uncaught errors and saved in the app's private files as the kind of error and its code locations, without its message. Release builds shrink and rename code, so their crash locations are matched to the source using the mapping file kept with each release.
- **Backup and import files.** The Storage Access Framework lets the user pick a location without the app needing any storage permission.
- **AI agent file handoff (future).** Versioned JSON files produced and read by the shared core (`kotlinx.serialization`): a structure-only export (zero amounts), an opt-in full data export, and a change-request batch. Android receives shared or opened change-request files via `ACTION_SEND` / `ACTION_VIEW` intent filters into the normal lock-gated preview screen, still needing no storage or `INTERNET` permission. Live connectors (a JVM/Linux MCP server & CLI on `core`, and Android AppFunctions via `androidx.appfunctions`) are deferred to a later stage.
- **SDK levels.** Minimum SDK 26 (Android 8.0), with compile and target SDK 37 (Android 17). The minimum was raised from 24 so that PBKDF2 with SHA-256 can come from the platform, which was not certain on 24 and 25. StrongBox and data extraction rules apply on newer versions and fall back safely on older ones.

## Testing and build

- **Core tests.** Written with `kotlin.test` in the shared source set and run on the JVM, where they are fast. The domain rules and the change breakdown are the first things tested, using the worked examples in the architecture as test cases.
- **Format tests.** A stored file from each format version is kept in the repository and must always decrypt and load.
- **Build.** Gradle with the Kotlin DSL and a version catalog for dependencies. The catalog, `gradle/libs.versions.toml`, is the one place versions are set.
- **Checks on every pull request.** GitHub Actions runs the core tests, compiles the native target, and builds a debug version of the Android app that can be downloaded and installed.
- **Device tests.** The app's adapter tests, and the core's tests again, run on emulators at Android 8.0 and Android 16 from a separate Device tests workflow, started by hand rather than on every pull request, because emulators are slow. Pull requests still compile the app's device tests.
- **Signing of debug builds.** Every debug build is signed with one fixed key, held as a GitHub secret named `DEBUG_KEYSTORE_BASE64`, so each build installs over the last without losing the app's data. Without the secret the build still passes, signed with a throwaway key. Debug builds use the package `app.arpits.fortuna.debug`, so they can sit beside the Play build on one phone.
- **Signing of release builds.** The app is `app.arpits.fortuna` on Play, which holds the key that signs what users install. Bundles are uploaded signed with an upload key, kept on the developer's computer and named in `keystore.properties`, which is not in the repository. Without that file a release build is left unsigned.

## Other platforms

The planned order is Android first, then iOS, then possibly the web. What a new platform needs: an interface, and implementations of the six ports. The core is reused unchanged.

| Platform | Interface | Device key | Private files | Notes |
|---|---|---|---|---|
| iOS (next) | Compose Multiplatform or SwiftUI | Keychain with Secure Enclave | App directory through Okio | Needs a Mac to build |
| Web (possible) | Compose Multiplatform (beta) | None that is hardware-backed | Browser storage, since Okio has no file access in browsers | Needs its own unlock design, see below |
| Desktop (not planned) | Compose Multiplatform | The operating system's credential store | App directory through Okio | Protection is weaker than on a phone |

**iOS** fits the design as it stands. A six-digit PIN is protected the same way as on Android, by a key that cannot leave the device.

**The web** does not, in one respect. A browser has no hardware-backed key store, so the stored file would be protected by the PIN alone, and there are only a million six-digit PINs, few enough for anyone who copies the file to try them all. The digits-only PIN therefore applies to Android and iOS. A web version would need a different way to unlock, such as a passkey or a long passphrase, designed before that work starts. The rest of the core, including storage and the backup format, carries over.

## Risks

- **Libraries before version 1.0.** `cryptography-kotlin` and Koalaplot may change their interfaces. Each is used behind our own wrapper.
- **Portability is only proven for targets that are compiled.** The Linux target catches most problems. iOS-specific ones will only show when an iOS target is added.
- **The single-document store has a size ceiling.** It is comfortable for snapshots and would not be for transactions.
- **A PIN on a compromised phone can be guessed.** This is stated under PIN strength and should be explained to the user at setup.
- **The digits-only PIN does not carry over to the web.** A web version needs its own unlock design.

## Sources

- [Stability of supported platforms, Kotlin Multiplatform](https://kotlinlang.org/docs/multiplatform/supported-platforms.html)
- [Compose Multiplatform 1.8.0: Compose for iOS is stable](https://blog.jetbrains.com/kotlin/2025/05/compose-multiplatform-1-8-0-released-compose-multiplatform-for-ios-is-stable-and-production-ready/)
- [Compose Multiplatform 1.9.0: Compose for web goes beta](https://blog.jetbrains.com/kotlin/2025/09/compose-multiplatform-1-9-0-compose-for-web-beta/)
- [SQLCipher and Kotlin Multiplatform on iOS, Zetetic forum](https://discuss.zetetic.net/t/sqlcipher-encryption-not-applied-to-room-database-for-ios/6875)
- [cryptography-kotlin](https://klibs.io/project/whyoleg/cryptography-kotlin)
- [kotlinx-io](https://github.com/kotlin/kotlinx-io)
- [Koalaplot](https://klibs.io/project/KoalaPlot/koalaplot-core)
- [Vico](https://klibs.io/organization/patrykandpatrick)
- [Android Keystore system](https://developer.android.com/privacy-and-security/keystore)
