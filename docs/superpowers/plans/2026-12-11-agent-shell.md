# Nexus autonomous device shell implementation plan

> **For agentic workers:** Use superpowers:executing-plans for this continuation. Steps use checkbox syntax.

**Goal:** A local model executes the owner's commands through builtin shell, Shizuku, Termux or root and receives the actual result without a second Nexus confirmation.

**Architecture:** Keep the existing AI-core → AgentToolCallProtocol → NexusAgentToolRuntime → BridgeGateway pipeline. Register shell transports in the local model catalogue, expose explicit transport selection, and return separate output streams and exit status on success and failure. FileTool remains the existing documents.* provider implementation.

**Tech stack:** Kotlin, Android API 26–35, coroutines, Shizuku API 13, optional Termux RUN_COMMAND, su, Gradle 8.13.

**Spec:** The owner's eight-point request in the current chat. Existing approved design uses the app's shared runtime and persistent OS permissions, no command allowlist or per-action approval. This is a continuation in the existing dedicated checkout with its working Android toolchain.

## Global constraints

- Voice and text use the same local registry and dispatcher.
- Preserve existing models, speech assets, UI and selected-folder operations.
- An execution is attempted once. A failed command may already have changed files, so do not silently repeat it on a second backend.
- Choose builtin → Shizuku → Termux → root among transports suitable for the requested operation. Explicit backend selection overrides priority.
- No default command timeout. Optional timeout belongs to the caller. Builtin/Shizuku cancellation stops the owned process session. Explicitly detached jobs are independent. Direct su also depends on root-manager lifecycle semantics. Termux RUN_COMMAND has no cancellation endpoint: stop awaiting, invalidate the callback and report that the process may continue.
- Android, Shizuku and the root manager perform their own authorization; Nexus adds no second permission decision.
- Termux remains optional; builtin, Shizuku and root do not depend on it. Use its documented exported API.

## Review focus

- The local prompt must actually list privileged tools and accept the same call on the voice path.
- Nonzero exit must retain stdout, stderr, UID and backend for the next model turn.
- A Shizuku disconnect must finish with an error, not hang indefinitely waiting for a Binder.
- Concurrent Termux calls must receive their own result, and cancellation must remove callbacks.
- UID 2000 must never be reported as root; a missing su must return a tool error.

## Task 1 — restore model access and result propagation

- [x] Reproduce hidden shell IDs and discarded failure data in NexusShellToolsTest. Both failed on the original compiled code.
- [x] Update NexusDeviceToolRuntime, BridgeContracts, BridgeGateway and NexusAgentToolLoop.
- [x] Register shell.exec, shizuku.shell, termux.exec and root.shell for the local model; preserve shell.query compatibility.
- [x] Add actual shell examples to AgentToolCallProtocol.
- [x] Run focused unit tests.

## Task 2 — implement backend contracts

- [x] Add shared shell arguments, explicit routing and separate stdout/stderr capture.
- [x] Update Shizuku UserService protocol, interruption and Binder connection handling.
- [x] Keep direct su execution and honest root identity reporting.
- [x] Add Termux RUN_COMMAND PendingIntent callback with per-request correlation and system permission setup UI.
- [x] Add process, routing, callback and error regression tests.

## Task 3 — build and verify

- [x] Add Android integration tests for local-model dispatch, builtin commands and available privileged transport.
- [x] Run unit tests and assemble the ARM64 APK with the existing signing identity as 0.8.7 / 15.
- [x] Verify signature, version, archive alignment and installed assets.
- [x] Obtain a fresh code review, resolve material findings and run affected checks.
- [x] Document modules, Kotlin examples, Android setup and test evidence; publish the source changes and provide the APK.

## Review decisions

- The independent review found a cwd fall-through, a timeout excluding pipe-drain time, a post-execution root UID check, missing Termux UID and service cancellation cleanup. Each is addressed by implementation and regression coverage.
- Termux uses its official API instead of a private process supervisor. Cancellation reports execution-unknown; it never claims remote termination. This keeps optional integration compatible with normal Termux installations.
- Legacy unit tests still expected removed command-length, endpoint, settings-key and branch-name policies. Update their contracts to the owner's already requested behavior and continue testing actual API results and malformed input.
- A live Qwen3 1.7B check exposed a malformed closing tag on an otherwise correct root call. Two new regression tests reproduced the early termination. The loop now returns format errors to the model for correction, keeps completed actions and propagates cancellation. The same live model corrected the root call with the final feedback. A follow-up review found no material issues.

## CI regressions found during final verification

- Android shell, voice-document and shared-runtime tests passed on the emulator. Later inference tests reported process termination. The previous complete logcat proves Android lowmemorykiller killed Nexus at roughly 2.9 GB RSS plus swap; the native bridge eagerly reserved the model's full metadata context even for short input.
- [x] Allocate native context on demand and grow for input and generation without an artificial final context/token cap; verify cache, sampling and cancellation. Preserve original decode batch boundaries during replay and reuse complete prefix batches. Both host tests and all four unchanged NativeContextE2ETest assertions passed on Android in the final 17a87c8 run.
- [x] Fix the independently observed Mesh shutdown race in ConcurrentHashMap values iteration; retain concurrent-confirmation coverage. Also reproduce and fix the independent confirmation/ready-state race; all 25 MeshNodeTest checks passed in the full Gradle run.
- [x] Make CI collect logcat/process-exit diagnostics on early exit/cancellation and reject instrumentation crashes even when adb exits zero. Four checks use actual saved success/crash/failure reports.
- [x] Rebuild and verify the resulting APK and publish the final source and test evidence. Local build and Android-test compilation passed; 532 unit tests passed without failures (Windows: 499 passed / 33 skipped; Linux: 503 passed / 29 skipped). All four final GitHub workflows succeeded, including full emulator and ASan lifecycle. APK signature, 16 KB alignment, all offline assets and updated JNI verified; final APK SHA-256 is 2ff592bf98b85daf950c6778a47b987fa112c321740500ab6b137d0c60409aa3.
