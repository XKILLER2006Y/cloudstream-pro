## Summary

<!-- Describe what this PR changes and why. -->

Fixes / Related Issue: #

---

## Type of Change

- [ ] 🐛 Bug fix (non-breaking change which fixes an issue)
- [ ] ✨ New feature (non-breaking change which adds functionality)
- [ ] 🎨 Liquid Glass UI / Theme / UX polish
- [ ] 🎬 Media3 Player / Subtitles / Audio improvement
- [ ] 🌐 Network / DoH DNS / Security hardening
- [ ] 📚 Documentation / CI / Maintenance

---

## Verification Checklist

- [ ] `./gradlew :app:testPrereleaseDebugUnitTest` passes with 0 failures
- [ ] `./gradlew :app:lintPrereleaseDebug` passes with 0 errors
- [ ] `./gradlew :app:compileStableReleaseKotlin` compiles cleanly
- [ ] Any shared Phone + Android TV layout changes preserve strict ViewBinding tag/ID parity (`TvLayoutViewBindingParityTest`)
- [ ] True GPU Liquid Glass (`GlassHelper`, `LiquidGlassNavBar`) and Dark/Light contrast remain uncompromised
- [ ] Modal dialogs / bottom sheets clean up host backdrop blur properly on `ownHide()` / dismiss
- [ ] No API keys, signing keystores, or personal credentials are committed

---

## Screenshots / Screen Recording / Logs (if applicable)

<!-- Attach Phone and/or Android TV before/after screenshots here. -->
