# Contributing to CloudStream Pro

Thank you for helping improve **CloudStream Pro** (`XKILLER2006Y/cloudstream-pro`)! Before opening a pull request or issue, please read the guidelines below.

> **Important Scope Notice:** CloudStream Pro includes **zero built-in video sources**. Do not open issues or PRs requesting new streaming providers or reporting broken third-party extensions in this repository.

---

## Development Prerequisites

- **JDK:** 17 (Temurin recommended)
- **Android SDK:** `compileSdk 37`, `targetSdk 36`, `minSdk 24`
- **Optional Local Keys (`local.properties`):**
  - `tmdb.key=<your_tmdb_v3_api_key>` — Enables live **Discover (TMDB)** fallback cards inside Genre Search locally.

---

## Required Verification Before Opening a PR

Run the full verification suite locally against the `prereleaseDebug` variant:

```bash
./gradlew :library:compileAndroidMain :library:compileKotlinJvm :shared:compileAndroidMain :desktopApp:compileKotlinJvm :app:compilePrereleaseDebugKotlin :app:compilePrereleaseDebugAndroidTestKotlin :app:compileStableReleaseKotlin :app:testPrereleaseDebugUnitTest :library:jvmTest :app:lintPrereleaseDebug
```

To assemble a local test APK:

```bash
./gradlew :app:assemblePrereleaseDebug
```

### Mandatory Project Standards

1. **Phone & Android TV Layout Parity (`TvLayoutViewBindingParityTest`):**
   - `SearchFragment` and other shared fragments bind phone and TV XML layouts through a single ViewBinding class. Every view ID in `fragment_*` must match its `fragment_*_tv` counterpart with the **exact same XML tag name** and `@+id/...`.
2. **Preserve True GPU Liquid Glass (`GlassHelper` & `LiquidGlassNavBar`):**
   - Do not bypass or disable AGSL shader refraction, `RenderEffect` backdrop blur, or light/dark adaptive glass surfaces. Any modal or `BottomSheetDialog` using host backdrop blur must coordinate through `GlassHelper` (`DialogBlurController` / `ownShow` / `ownHide`) so blur never gets stuck after navigation.
3. **Zero Kotlin Compiler Warnings & Zero Lint Errors:**
   - Keep code clean across `:library`, `:shared`, and `:app`. Never swallow `CancellationException` inside coroutine handlers.
4. **No Hardcoded Secrets:**
   - Never commit keystores (`.jks`), API keys (`TMDB_API_KEY`, `OPENSUBTITLES_KEY`), or credentials. Use `local.properties` locally and GitHub Secrets in CI.

---

## Pull Request Process

1. Fork the repository and branch from `main` (e.g. `feat/my-improvement` or `fix/issue-123`).
2. Keep commits focused with clear Conventional Commit prefixes (`feat:`, `fix:`, `docs:`, `ci:`, `refactor:`).
3. Fill out every section of `.github/PULL_REQUEST_TEMPLATE.md`, attaching Phone/TV screenshots for UI changes.
4. Ensure all GitHub Actions checks (**CloudStream Pro CI**, **CodeQL**, **Dependency Review**) pass cleanly before review.
