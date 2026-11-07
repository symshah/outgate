# OutGate Family — Progress Log

One entry per task, newest last. Format: task id, status, files changed, how tested, known issues.

Branch: `family` (from `ui/modern-indigo-style`).

---

## 2026-11-07

### 0.4 Protocol files — DONE
- Files: `protocol/message.schema.json`, `protocol/policy.schema.json`, `protocol/messages.md`, `protocol/examples/{hello,policy,command,ack,events,apps,live,live_on,live_off,heartbeat}.json` (10 examples)
- How: all 10 examples validated with `jsonschema` (policy example vs policy.schema.json, rest vs message.schema.json) — 10/10 PASS.
- Known issues: `hello.pub_key` in the example is a marked placeholder (88-char base64 shape); real key generated at agent first run.

### 0.2 Baseline — DONE
- Files: `docs/baseline.md` (new)
- How: `DOTNET_ROLL_FORWARD=LatestMajor G:\tools\dotnet\dotnet test tests\Outbound.Tests\Outbound.Tests.csproj` → **129/129 passed, 0 failed, 4 s**.
- Branch `family` created from `ui/modern-indigo-style` @ `008a0f2`.

### 0.3 Android toolchain — DONE (SDK via user's Android Studio)
- JDK 17 (Temurin 17.0.21) installed at `G:\tools\jdk17`.
- SDK: using existing Android Studio SDK at `C:\Users\THE M\AppData\Local\Android\Sdk` (API 36, build-tools 36.0.0, platform-tools adb 1.0.41) per user — download of a second SDK to `G:\android\sdk` was aborted.
- REMAINING: user to connect the spare test phone with USB debugging so `adb devices` lists it (needed for 1.1's install check).

### 1.1 Agent scaffold — DONE (build verified; install pending phone)
- Files (all new): `android/agent/{settings,build}.gradle.kts`, `gradle.properties`, `.gitignore`, `gradlew`/`gradlew.bat` + `gradle/wrapper/`, `app/build.gradle.kts`, `app/proguard-rules.pro`, `app/src/main/AndroidManifest.xml`, `MainActivity.kt`, `ui/AgentScreen.kt`, `res/values/{strings,themes}.xml`
- Package `com.outgate.family.agent`, minSdk 29, compile/target 36, Compose (BOM 2025.05.01), AGP 8.9.2, Kotlin 2.1.21, Gradle 8.11.1 wrapper.
- Check: `gradlew.bat assembleDebug` → **BUILD SUCCESSFUL (1m 6s), app-debug.apk (25.6MB)**. Install step pending — test phone not yet connected (`adb devices` empty).
- Env note: builds need `JAVA_HOME=G:\tools\jdk17\jdk-17.0.21+9` + `ANDROID_HOME=C:\Users\THE M\AppData\Local\Android\Sdk` (user's Android Studio SDK, API 36).

### 0.1 Map OutGate — DONE
- Files: `docs/outgate-map.md` (new), `docs/PRD.md` (new — converted from "Outbound Family — PRD v1.docx")
- How: full read of solution layout, Core engine/rules/policy/store classes, MainWindow page/render wiring, App startup, IPC/ctl/MCP surfaces.
- Every mapped item has a class name + file path (see outgate-map.md).
- Known issues: none.
