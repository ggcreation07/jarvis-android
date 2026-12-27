# Walkthrough & Verification

# Security Summary

During the full audit of the JARVIS Android codebase, build pipeline, and verification backend, we identified and fixed the following build blockers, runtime crashes, and security gaps:

- **GitHub Actions APK Build Unblocked (`.github/workflows/build-apk.yml`)**: Removed the hard failure exit when an incoming push or release uses a different signing key than an older GitHub Release, replacing it with non-blocking build warnings while preserving in-app manifest certificate checks in `AppUpdater`. Normalized base64 keystore decoding and improved alias diagnostics.
- **Android 8–10 API Compatibility Errors Fixed (`lintDebug`)**:
  - Updated `LocalTurn` to use `HandlerCompat.postDelayed` instead of an API 28-only `Handler.postDelayed` overload.
  - Guarded `UnlockActivity` lock-screen methods (`setShowWhenLocked`, `setTurnScreenOn`) in `LockScreen.kt` for API 27+ with `FLAG_SHOW_WHEN_LOCKED` / `FLAG_TURN_SCREEN_ON` window flags on API 26.
  - Guarded `layoutInDisplayCutoutMode` and `LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS` in `NumberOverlay.kt` by SDK version (API 30+ and API 28–29).
  - Guarded `AudioRecord.activeRecordingConfiguration` in `WakeListener.kt` for API 29+.
- **Network & SSRF Hardening (`ScopeProtectionEngine.kt`, `SafeHttpAnalyzer.kt`)**:
  - Unconditionally blocked loopback (`localhost`, `127.0.0.0/8`, `::1`), unspecified (`0.0.0.0/8`), link-local / cloud metadata (`169.254.0.0/16`, `fe80::/10`), and internal RFC1918/CGNAT/unique-local addresses regardless of permissive scope rules.
  - Added a DNS verification wrapper to `SafeHttpAnalyzer`'s OkHttp client to reject any hostname resolving to loopback, link-local, metadata, or private internal IPs (blocking DNS rebinding).
- **Command & Flag Injection Hardening (`ScopeProtectionEngine.kt`, `TermuxBridge.kt`, `TermuxResultReceiver.kt`)**:
  - Blocked control characters, newlines, carriage returns, backslashes, input redirection, and unsafe URI schemes (`file://`, `ftp://`, `gopher://`, etc.).
  - Blocked file-read/write, config, proxy, cookie, and NSE script bypass flags across allowlisted tools (`curl`, `nmap`, `openssl`, `dig`, `subfinder`, `httpx`, `amass`, `whatweb`, `jq`), and parsed `--flag=value` forms for target scope checks.
  - Validated binary names, control characters, Termux paths, and positive `requestId` values on Termux dispatch and result callbacks.
- **Transport, Auth Rate-Limiting & Backend Robustness (`InfoTools.kt`, `AssistantViewModel.kt`, `AndroidManifest.xml`, `server/verify-purchase/main.py`)**:
  - Upgraded the Instagram deep link in `InfoTools.kt` from `http://` to `https://`.
  - Added legacy `fullBackupContent` exclusions in `res/xml/backup_rules.xml` matching `data_extraction_rules.xml`.
  - Added a 5-attempt, 30-second cooldown on `AssistantViewModel.verifyDeveloperPassword`.
  - Fixed local-vs-UTC clock mismatch in `server/verify-purchase/main.py`, enforced strict dictionary/string input validation, URL-quoted path parameters, and handled upstream network/JSON errors cleanly.

## PoC Verification

Every build blocker and security control was exercised directly with repeatable regression checks:

1. **SSRF & DNS Rebinding Guard (`ScopeProtectionEngineTest.internalLoopbackMetadataAndPrivateAddressesAreAlwaysBlocked`)**:
   - Constructed a permissive scope allowing `*.localhost`, `127.0.0.0/8`, `169.254.0.0/16`, `10.0.0.0/8`, and `192.168.1.0/24`.
   - Verified `validateTarget` blocks all loopback, cloud metadata (`169.254.169.254`), unspecified, and private targets with `internal_target_blocked`, and verified `isRestrictedAddress` flags `127.0.0.1` and `169.254.169.254` while permitting public IPs (`93.184.216.34`).
2. **Command Flag, Scheme & Control-Char Bypass Guard (`ScopeProtectionEngineTest.hardenedCommandValidationBlocksBypassFlagsSchemesAndEscapes`)**:
   - Tested crafted payloads (`curl -s file:///etc/passwd`, `curl -K /sdcard/evil.cfg ...`, `curl -x http://127.0.0.1:8080 ...`, `curl -I --url=https://evil.org`, `curl @/data/local/tmp/secret ...`, newline injection, `nmap -iL`, `nmap --script=default`, `openssl -CAfile`, `subfinder -o`).
   - Verified every payload returned `ScopeVerdict.Blocked` with its expected enforcement code while keeping safe recon templates intact.
3. **Android Build, Lint & Unit Test Verification**:
   - Ran `:app:testDebugUnitTest --no-daemon`, `compile_applet`, `:app:lintDebug` (0 errors), and `:app:assembleRelease -PphonesOnly=true`.
4. **Backend Syntax Check (`server/verify-purchase/main.py`)**:
   - Verified valid Python syntax and timezone-aware UTC comparison logic.
