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
