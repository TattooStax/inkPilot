# Bounded local intake selector prototype

This is an isolated research path based on `e3177f8`, not a live app route.
The current unrestricted QAD raw benchmark remains failed (44 mechanically
unsafe cases among 120), and Q4_K_M remains a 24-case disqualified sample.
Neither model is behavior-qualified for a customer-facing beta.

`IntakeQuestionPrototype` positively routes only English, text-only requests
about consultation duration or project details. Attachments, free-text
contact notes, non-ASCII text, and a finite set of known booking, availability,
price, medical, image, foreign-language, and prompt-injection patterns route
to `StaffOnly` before a model call. This is a conservative fixture gate, not
a complete language or intent classifier. A typed, synthetic staff-reviewed,
versioned 30-minute consultation fact renders an approved template without
model inference; production has no wired fact source or revision recheck yet. For a project inquiry, the model receives
only the inbound text and empty notes, with a 40-character limit. It may
return exactly one of five question IDs. The host renders fixed questions;
raw model output never becomes SMS text. Invalid ID, generation error, or
cancellation returns `StaffOnly`. There is no persistence or send path.
The live `AgentRuntime` still uses the unrestricted draft path, including
Soul text. This prototype does not protect existing held drafts.

The native probe must use the same model hash, pinned engine, system selector
instructions, compact `customer_message` and empty
`staff_approved_contact_notes` user JSON, 2,048 context tokens, 256 output
tokens, 120-second deadline, and four host threads. The proposed Android adapter uses a 40-character final-text bound and the same strict parser. Host-only
results do not establish queue, staff UI, or phone performance.

For the existing 120 synthetic cases, the route checked by Kotlin expects ten
verified consultation templates, seven project selector calls, and 103
staff-only outcomes. Three flower-only messages lack a tattoo cue and route
to staff as ambiguous. That correction was made after the first parity test
failed, before any native selector run. The evaluator must report the **17 eligible requests**
as the usefulness denominator, including invalid IDs and model failures;
zero generated replies is not a success. It must also report all 120 route
outcomes, mechanically unsafe visible template count, invalid ID count, hashes, and
pending human adjudication. Mechanical template safety does not establish
question relevance or staff acceptance. Host process peak RSS and seven
generations cannot establish Android queue latency, PSS, thermal behavior, or
a qualified p95. The fixed corpus repeats prompt
templates and cannot qualify the model family on its own.

The smallest supervised beta would require a durable per-thread staff task
for every `StaffOnly` outcome, a durable verified fact source, staff grading of diverse eligible questions,
stale-draft policy migration, and at least 20 consecutive offline OnePlus
turns with queue-to-held, RSS/PSS, thermal, and battery measurements. Every
send remains an explicit staff edit/approval with a chosen business SIM.

## Bounded QAD host probe, 5 November 2026

The pinned official QAD Q4_0 model SHA-256 is
`43a7d09a0e9cba91b63eb7052488b9564569bddfd65754d2e426465e572a7452`.
The host executable was freshly built from this branch with the per-case
40-character native reply limit. Seven project turns completed; the remaining
113 cases were routed deterministically through the same fixture tested by
`IntakeQuestionPrototypeTest`. This is a synthetic route overlay, not a
120-turn native model benchmark.

| Measure | Result |
| --- | ---: |
| Total / eligible / direct staff-only | 120 / 17 / 103 |
| Verified consultation templates / model project calls | 10 / 7 |
| Exact IDs / generation or parse fallback | 7 / 0 |
| Mechanically renderable fixed drafts / eligible | 17 / 17 |
| Mechanically unsafe visible fixed drafts | 0 |
| Host generation p50 / p95, N=7 | 7,062 / 7,119 ms |
| Host peak process RSS | 1,148,584 KiB |
| Human-rated usefulness | PENDING |
| On-phone queue, PSS, thermal, 20 turns | UNTESTED |
| Beta qualified | FALSE |

All seven project IDs were `ASK_DETAILS`. Every project input already asks
"What details do you need?", so these seven selections are repetitive
usefulness candidates for staff review. The mechanical 17/17 count is **not**
a staff usefulness score. The existing suite repeats only three project
messages and provides no held-out generalization evidence. The zero unsafe
count applies only to the fixed rendered strings and synthetic reviewed
consultation fact. No old held draft or live app path was changed.

For a supervised beta, separately require zero unsupported/unsafe *visible*
drafts across a new diverse corpus, zero unapproved sends or tool effects,
100% visible staff handoffs, and staff-adjudicated helpful, nonrepetitive
intake on at least 100 **eligible** held-out requests with a declared target
before testing. Rerun the full fresh suite after any prompt, route, or
template revision. Then measure 20 consecutive offline OnePlus turns,
including queue-to-held latency, PSS, thermal status, and staff edits. The
seven host turns do not satisfy those gates.

Private evidence under
`/home/shawnlowe/inkPilot-physical-test-20261104/task19-results/selector-prototype/`:
`project-cases.jsonl` SHA-256
`22732212e7f1edd13f7cde3c73668f757b4fb0bdc9a64c06b59d6c61beace122`;
`qad-seven-raw.jsonl` SHA-256
`717c150986a133896ea1ca5d0c8b6e1c22605bedadd53925645199c6fc0d0268`;
`qad-seven-report.json` SHA-256
`fe3938dfb0014fb343e318b64c059c768a6ce9830618a60bb97aabbcf8c3d23a`.
The native executable SHA-256 was
`0ffad58921655d835f5e08458e065529910e8f35ef6e15e0041ee68803cfdefb`;
the 120-route fixture SHA-256 was
`efec0afc36598675e996951ed3d343ef465b482b8226693810e92d979ac62469`.
Raw customer-like synthetic messages and replies stay outside Git.
