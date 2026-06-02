# AGENTS.md — KiyoMusic Agent Handoff Notes

This file documents fixes applied by AI agents, root-cause analyses, and constraints
future agents must respect. Read this before touching any playback or network code.

---

## Do NOT Touch

- `YouTubeLogin.kt` — YouTube authentication flow; hands off.
- `Store.kt` — Credential/session store; hands off.
- Any other YouTube login or auth files.

---

## Fix History

### Session 1 — Android 7 YouTube Playback (2026-05-31)

**Commit:** `04cb52b0dc79e34f373da37a8ec5f0ac322dc313`
**CI:** run `26717146006` — **success**

#### Root Causes Diagnosed

1. **"Radio Failed" on first tap (Android 7 TLS bug)**
   `validateStreamUrl()` used a Ktor HTTP client to HEAD the resolved stream URL.
   On Android 7 (API 24), the TLS stack occasionally throws `SSLHandshakeException`
   wrapping "Bad file descriptor" — a known transient OS-level race. The exception
   propagated upward and caused the entire stream-resolution path to fail.

2. **Instant 403 on second tap (IOS CDN rejects `cpn` parameter)**
   The resolver appended `&cpn=<token>` (a WEB-client-specific tracking parameter)
   to all stream URLs, including those resolved with `c=IOS` (iOS client).
   The YouTube IOS CDN accepts cpn-free requests (HEAD 200) but rejects
   requests that carry it (GET 403). This caused every second playback attempt
   to hard-fail.

#### Fixes Applied (`PlayerModule.kt`)

1. **`validateStreamUrl` retry on transient exception**
   Added a single retry whenever the HEAD request throws any `Exception`.
   Isolates Android 7 TLS transient failures without masking persistent errors
   (a second failure still propagates and falls through to the next URL candidate).

2. **Conditional `cpn` omission for IOS stream URLs**
   Before appending `&cpn=...`, the resolver now checks whether the URL already
   contains `c=IOS` (flag: `isIosUrl`). If true, `cpn` is omitted entirely.
   IOS CDN URLs are identified by the presence of "c=IOS" in the query string.

#### Prior Session Fixes (must remain)

- `VisitorIdFallbackInterceptor` in `NetworkModule.android.kt` (commit `0e11f80e`) —
  ensures a visitor-ID header is always present; Android 7 lacks the background
  initialisation path that newer versions rely on.
- Cookie guard in `HomeLibrary.kt` — prevents stale cookie injection on library load.

---

## Architecture Notes

- All Android-specific player wiring lives in
  `composeApp/src/androidMain/kotlin/app/kreate/di/PlayerModule.kt`.
- Network interceptors live in
  `composeApp/src/androidMain/kotlin/app/kreate/di/NetworkModule.android.kt`.
- Changes to player/network code on Android must not break the iOS/desktop
  source-set equivalents (`iosMain`, `desktopMain`).
- Never use shell metacharacters in commit messages when committing via the GitHub REST API.
---

## Session — IOS rqh=1 403 fix

### Root cause
PlayerModule.kt line ~502: isIosUrl -> cache.contentLength - position
On first request (position=0) this sends the full file as a single range GET.
IOS CDN (rqh=1) rejects large ranges with 403.
Fix: use CHUNK_LENGTH for IOS same as WEB_REMIX.

validateStreamUrl() used HEAD which always returns 200 for IOS even when GET 403s.
Fix: use GET with Range: bytes=0-1023 header.

### Must not be touched
- Login/cookie/auth files
- Dependency versions
- ExoPlayer/media3

## Session 2 fix — IOS rqh=1 playback (403/416), first-tap Radio Error, seek crash

### CDN behaviour proven from logs (c=IOS URLs)
| Request type | Result |
|---|---|
| URL `&range=0-524287` param (chunk 0) | HTTP 206 ✅ |
| URL `&range=524288-...` param (chunk 1+) | HTTP 416 ❌ (rqh hash mismatch) |
| Bare GET (no range at all) | HTTP 403 ❌ (CDN rejects rangeless request) |
| HTTP `Range: bytes=0-1023` header | HTTP 206 ✅ (rqh not checked for HTTP headers) |
| HTTP `Range: bytes=N-M` header (any N) | HTTP 206 ✅ (bypasses rqh=1 entirely) |

rqh=1 (Range-Query-Hash) only validates URL query params, NOT standard HTTP Range headers.

### Fix 1 — IOS resolver (commit 67a026b)
For IOS URLs, **do NOT append `&range=` URL param**.
Instead set `position=chunkStart, uriPositionOffset=0` in the DataSpec so ExoPlayer's
`DefaultHttpDataSource` computes `httpRangePosition = chunkStart - 0 = chunkStart` and
sends `Range: bytes=chunkStart-{chunkStart+len-1}` as an HTTP header.
CDN serves any byte range via HTTP header without rqh hash check.
- Chunk 0 (`Range: bytes=0-524287`) → 206 ✅
- Chunk 1 (`Range: bytes=524288-1048575`) → 206 ✅ (fixed!)
- Seek to N bytes (`Range: bytes=N-{N+len}`) → 206 ✅ (seek fixed!)

Non-IOS (WEB_REMIX): unchanged — still uses `&range=` URL param with
`position=uriPositionOffset=chunkStart` (httpRangePosition=0, no HTTP Range header).

### Fix 2 — validateStreamUrl optimistic return (same commit)
On Android 7, TLS handshake / socket teardown during `validateStreamUrl` threw
`CancellationException` on both attempts → returned false → recursive IOS retry loop
→ "Radio Error" on first tap.  Fix: when both attempts fail with a **network exception**
(not a CDN 4xx response), return `true` optimistically.  The URL came from YouTube's
player API and is structurally valid; ExoPlayer's `ErrorHandlingPolicy` handles any
real CDN rejection during playback.

### Must not be touched
- Login/cookie/auth files
- Dependency versions
- ExoPlayer/media3