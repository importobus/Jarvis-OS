# JARVIS OS — ChatGPT connection (development branch)

## Scope
Optional Sign in with ChatGPT integration; Gemini Live, CP07, Dynamic Island and existing task execution remain unchanged. This implementation does not access ChatGPT conversation history or memories.

## Code
- `ai/ChatGptOAuthTransaction.kt`: per-attempt PKCE, nonce, state, expiry/replay defense.
- `ai/ChatGptAuthorizationRequest.kt`: dynamic client registration and returning-client parameters.
- `ai/ChatGptOAuthCallback.kt`: strict one-use callback parsing.
- `ai/ChatGptSignInCoordinator.kt`: browser and loopback flow, code exchange, identity verification.
- `ai/ChatGptOidcDiscovery.kt` / `ChatGptIdTokenVerifier.kt`: trusted discovery and RS256 validation.
- `ai/ChatGptSecureStore.kt`: AES-GCM Android Keystore credential encryption.
- `ai/ChatGptTokenRefresh.kt` / `ChatGptRevocation.kt`: renewal and best-effort revocation.
- `ai/ChatGptModelCatalog.kt` / `ChatGptResponsesClient.kt`: scoped model discovery and Responses API.
- `ChatGptAccountActivity.kt`: user-initiated connection, disconnection, and inference smoke test.
- `SystemTabController.kt`: entry in System tab.

## Verification
The GitHub workflow `JARVIS Android verification` runs `:app:testDebugUnitTest :app:assembleDebug` on pushes to this branch. The implementation is NOT declared verified until the corresponding workflow finishes successfully and an Android device sign-in is tested. No device credentials are committed.

### Device acceptance
1. Open System > Continue with ChatGPT; sign in with the system browser.
2. First login receives and persists issued client ID; repeat login does not register a duplicate.
3. Declining plan permission shows connected identity without enabling plan inference.
4. Explicit smoke test discovers a model and receives a response; no request occurs automatically.
5. Restart app and verify the encrypted profile persists; refresh after access expiry.
6. Disconnect clears local credentials even when offline; revoke app access in ChatGPT settings if remote revocation fails.
7. Verify Gemini Live, CP07, overlays, emergency stop and existing tools remain unaffected.

## Known limitations / review gates
- First-run browser callback uses a loopback listener; validate compatibility on target Android/browser combinations.
- Login and inference have not been confirmed against a real eligible ChatGPT account.
- Token refresh must be integration-tested with real token rotation and scope changes.
- Current catalog chooses first `gpt-` model for an explicit smoke test; production should expose a user-selectable supported model.
- No automated instrumentation or end-to-end OAuth mock-server test yet.
- Do not merge to main or distribute release APK until CI and on-device verification pass.

Official reference: https://developers.openai.com/siwc/token-sharing-open-source/sign-in
