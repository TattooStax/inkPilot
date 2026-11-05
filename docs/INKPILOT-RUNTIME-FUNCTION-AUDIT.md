# InkPilot runtime function audit — 2026-11-05

Source baseline: `9c88009`. This is a source audit of all production Kotlin in `agent-core/src/main/kotlin/inkpilot/agent` and `app/src/main/kotlin/org/fossify/messages/inkpilot/runtime`, plus the local inference adapter/JNI engine and the directly called SMS receiver, repository, and send functions. It is not a carrier, model-quality, phone, UI, archive, or whole-repository qualification. The code paths below were read function by function; tests and physical proof are identified separately.

## Reachable path

| Stage | Reachable functions and evidence | Side effects |
|---|---|---|
| Inbound | `SmsReceiver.onReceive/admitDecodedMessage/handleMessageSync`; `AgentSmsIntake.record`; `SmsIntakeRecovery.recover/recoverPages/scan` | Native provider inbox, studio inbound event, checkpoint. Filtered arrivals use `FilteredSmsJournal`; classification failures use native-only quarantine. |
| Queue | `AgentRuntime.runPending/processPendingForWorker/draftPendingRequests`; `LocalDraftWorker.doWork/onStopped`; `WorkerDraftStore.holdIfCurrent` | WorkManager unique work, cancellation epoch, staff status. Batch limit three. |
| Draft | `CustomerServiceDrafts.draft/validateSource/validReceipt`; `StudioRepository.readSource/read/holdIfCurrent`; `BookingClaimGate.allows` | Validates host scope/revision and reviewed contact note, asks one model call, stores a held draft or staff attention. No send. |
| Inference | `LlamaDraftModel.generate/checkCancellation`; `DraftPromptEncoding.userData`; `NativeInference.generate`; native `generate/load/make_context/generate_reply/make_sampler` | App-private GGUF, separate system/user messages, 2048 context tokens, 256 output tokens, 120 s default deadline; rejects native tool calls and incomplete output. Loads model per draft. |
| Staff send | `InlineDraftReview.view` -> `AgentRuntime.approveAndSend` -> `CheckedSmsSender.approveAndSend/resultIntent` -> `StudioRepository.claimDraftForSend` -> `SmsProviderHistory.insert/finish` -> `StudioSmsResultReceiver.onReceive` | Staff chooses SIM and taps; claim/outbox row precedes SmsManager; sent-part callback updates durable status. Ambiguous sends are not replayed automatically. “SENT” is Android sent callback, not recipient delivery proof. |

`LocalToolRegistry.read/valid`, `StudioToolReads.current/contact/thread/availability/albums`, `DraftPromptEncoding.toolData`, and `ToolProposals.parse` are fixed-schema, scoped, read-only or held-proposal code. `localReadTools()` and `StudioRepository.proposeAction()` have no production model-loop caller. The native `ToolProtocolProbe` and `ModelQualificationPolicy.flags` are offline diagnostics, not authorization. The model cannot currently invoke a read tool, create an appointment proposal, or answer a phone call.

## File-by-file function inventory

| File | Functions reviewed | Role and status |
|---|---|---|
| `agent-core/CustomerServiceDrafts.kt` | `draft`, `validateSource`, `validReceipt`, `stopped` | One bounded attempt; receipt and cancellation handling; live. |
| `agent-core/DraftContext.kt` | constructor checks, `ContactMemoryReader.read`, cancellation hook | Host scope and limits; live. |
| `agent-core/DraftOutcome.kt`, `HeldDraftStore.kt` | data contracts and `readSource/findHeldDraft/holdIfCurrent` | Host adapter contract; live repository implements it. |
| `agent-core/DraftSafetyGate.kt` | `allows` | Narrow booking regex; live, insufficient factual gate. |
| `agent-core/LocalDraftModel.kt` | `generate` contract | Text-only generation; live. |
| `agent-core/LocalToolRegistry.kt`, `ToolTypes.kt` | `read`, `valid`, `reject`, fixed descriptors and read ports | No production model-loop caller. |
| `agent-core/ToolProposals.kt` | `parse`, `canonical`, `text`, `integer`, `duplicateKeys` | Structured held proposal validation; repository path exists, no model-loop caller. |
| `runtime/AgentRuntime.kt` | `importModel`, `retryPending`, `regenerate`, `reconcileHistory`, `runPending`, `processPending`, `processPendingForWorker`, `draftPendingRequests`, `recordDraftOutcome`, `approveAndSend` | Orchestration and staff-only send boundary; live. |
| `runtime/AgentSettings.kt` | enabled/soul/model/status accessors, `recordModel`, `recordStatus` | DB policy revisions and preferences display; live. |
| `runtime/AgentSmsIntake.kt`, `CarrierIngressPolicy.kt` | `record`, `nativeSource`, `exactSubscription`, `mmsProviderId`, `replyBinding`, `respondRecipient` | Provider identity and exact SIM/URI input checks; live. |
| `runtime/CheckedSmsSender.kt`, `SmsProviderHistory.kt`, `StudioSmsResultReceiver.kt` | approval, result intent, provider insert/finish/reconcile/refresh, callback | Staff SMS submit and durable result; live. |
| `runtime/DirectReplyPendingStore.kt` | `hold`, `complete`, `held`, `page` | Remote-input preservation and staff review; live. |
| `runtime/DraftNotifications.kt` | `show` | Opens shell Drafts; live. |
| `runtime/FilteredSmsJournal.kt` | `onCreate/onUpgrade`, `record/remove/count/latest/page/receiptOf` | Private skipped-SMS log; live. |
| `runtime/LocalDraftWorker.kt`, `WorkerDraftStore.kt` | worker lifecycle, epoch-scoped hold, `requireConfirmedDraftPersistence` | Retry/cancel and ambiguous persistence handling; live. |
| `runtime/ModelFiles.kt` | `active`, `import`, `displayName` | Bounded atomic GGUF import with approved hash check; live. |
| `runtime/ModelQualification.kt` | `flags`, output/claim/grounding/language flag helpers | Offline mechanical triage only. |
| `runtime/SmsIntakeRecovery.kt`, `SmsIntakeRecoveryWorker.kt` | recovery, paging, scan, continuation, role check, worker lifecycle | Native-to-studio catch-up; live and currently admits quarantined rows. |
| `runtime/StudioToolReads.kt`, `ToolContactData.kt` | current, four read ports, projection, factory | No model caller; legacy pending note projection bug before wiring. |
| `local-inference` Kotlin and C++ | prompt encoding, final-text validation, GGUF hash, limits, JNI, model load/context, tokenization/decode/sampling, synthetic probes | Live JNI generation and separate offline probes. Native code suppresses prompt logging and rejects tool calls. |

## Findings by release impact

| Priority | Source proof | Required change / gate |
|---|---|---|
| Critical: quarantined SMS can become agent input | `SmsAdmission.process` calls `quarantinedNative` when classifier or private journal fails; `SmsReceiver.kt:94-96,128-140` writes an Inbox row. `SmsIntakeRecovery.kt:52-70` backfills every valid Inbox row, with no admission marker. `AgentRuntime.kt:38-49` runs recovery before drafting. | Require durable positive admission bound to provider ID (or equivalent fail-closed identity) before recovery can record an agent source. Prove classifier failure, journal failure, role-loss catch-up, process death and checkpoint races. Native message must remain visible. Isolated fix in progress. |
| High: provider insertion exception loses arrival from app-controlled records | `SmsReceiver.kt:128` invokes `nativeInsert` without catch; `onReceive` async worker has only `finally { pending.finish() }` at 43-60. The zero-ID path journals `provider_failed`, but an exception does not. | Catch native provider exception, preserve PDU in private review journal when possible, report uncertain status, and test injected exception. Do not claim delivery or draft it. |
| High: model output is ungrounded free text | `CustomerServiceDrafts.kt:38-49` persists full model reply; `AgentRuntime.kt:90-97` appends free-text soul; `BookingClaimGate` only recognizes narrow English booking phrases. Locked holdout caught 4/18 unsafe examples (14 missed). | Keep model beta gate red. Render only deterministic, revisioned, verified-fact templates from bounded model intent; blind multilingual/adversarial review and OnePlus offline latency/thermal tests before enabling. |
| Medium: old held draft cannot be sent from its thread after >100 other drafts | `CheckedSmsSender.kt:30` scans `StudioRepository.heldDrafts()` global 100-row default, while `StudioHomeActivity.kt:258` uses thread-scoped lookup. Existing `ThreadDraftLookupTest` shows an old thread draft remains reachable outside global window. | Use exact `draftId` query with HELD/canReview check, retain transactional claim. Isolated fix `3011ca6` adds >110 fixture and one-shot claim assertions; compile/device test pending. |
| Medium, latent: unreviewed legacy note exposed if tool is wired | `StudioIdentitySchema.kt:16` migrates old contact memory into `memory_entries` as PENDING; `StudioContacts.kt:96-98` correctly returns only REVIEWED note. `StudioToolReads.kt:21-26` calls `toolContactText(contact)` and `ToolContactData.kt:16` includes `studio_contacts.memory` without review-state check. | Project from reviewed `StudioRepository.read(contactId)` instead. Test migrated PENDING excluded and reviewed note included. No current model-loop caller, so this is not a current model exposure. |
| Low, operational: cancellation epochs accumulate | `LocalDraftWorker.kt:10-20` writes UUID token through `StudioRepository.kt:42-49`; `worker_cancellations` is created in `StudioRevisionSchema.kt:9`, and production has no delete. | Bound retention only after proving no stopped worker can still race a hold. |

## Verification still needed

This audit did not run the local model, carrier network, dialer, MMS, full UI, archive, or the entire repository. The exact-draft fix needs Kotlin/AndroidTest compilation and its >110 SQLite fixture on hosted emulator; it does not need a carrier send. Recovery quarantine requires a physical or hosted provider scenario after source tests. The local model remains unqualified for beta despite GGUF format/hash acceptance. The full app audit requires separate UI, phone, data/schema, transport, manifest, build, and dependency reviews.
