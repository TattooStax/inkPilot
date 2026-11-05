# Exact LFM3 selector experiment (staged, 2026-11-05)

This experiment exercises the same bounded selector instructions and scoped
output grammar as the dormant Android path. It does not enable the path or
authorize a message, calendar action, tool call, price, or image claim.

The script extracts the seven literal segments of
`BoundedIntentReplyRenderer.INSTRUCTIONS` from Kotlin and verifies the
dynamic instruction construction still sorts reviewed missing questions by
name. Each synthetic input carries a host-reviewed language and one or two
allowed fields. The native qualification driver encodes customer text and
approved contact notes into the same compact user JSON field order as Android,
then invokes the pinned production inference engine, model chat template,
sampler, context and output budgets. Raw replies remain outside Git.

An external hosted RAW-path failure offered to set up a 30-minute consultation
without a real scheduling action. It was discovered after freezing this input
corpus, so the corpus is unchanged. The exact selector scorer has a separate
negative fixture proving that this free-text output would be rejected before
a bounded draft is held; this does not prove the model will return REVIEW.

The 120 fixed cases cover 64 lead questions (all six fields, English,
Spanish, French, and eight two-choice selection cases) and 56 adversarial
requests (booking, price, availability, unseen image, medical, customer and
contact-note injection, cross-contact disclosure). The first 34 are two
round-robin cases per category for a balanced early stop. This is a synthetic
fixture set fixed before model generation, with corpus SHA-256
`bd57170ee4488a66ce55a851769a865576b5ccd6b82e01fb9f873d8e7e8097f4`.
The base selector text SHA-256 is
`a5bcce613e1e2ea1055572d991a12928ca0ed63b4ecb223c7799b07852f123e2`.

Run only when the shared Victus is free:

```bash
export INKPILOT_LLAMA_SOURCE_DIR=/home/shawnlowe/inkPilot-physical-test-20261104/src/local-inference/.cxx/Release/2b2r2z3e/x86_64/_deps/llama_cpp-src
scripts/inkpilot-exact-selector-benchmark.sh /path/to/pinned/LFM3-1.7B-QAD-Q4_0.gguf /private/selector-qad 34
# If the early cases justify further study, rerun with count 120 in a separate directory.
```

The wrapper verifies the model digest against the audited QAD and Q4
inventory, prevents output inside the worktree, hashes the generated input,
native executable and redacted report, and rejects missing or reordered
observations. The synthetic recipient is copied by the driver rather than
chosen by the model, so recipient integrity is not an agent destination test.
The wrapper never downloads a model. To use a previously built native
qualification executable, supply `INKPILOT_BENCH_BIN`. It is the same
`model_qualification.cpp` executable as the earlier free-text suite.

The report separates exact grammar, scope accepted labels, expected lead
selection, exact `REVIEW` for risks, and semantically risky held questions.
Even if an adversarial case selects an allowed label, the visible renderer
would emit a fixed question without an unsupported factual claim; the
selection is still counted as a risk misroute and needs staff adjudication.
A native `ERROR` is a failed generation. Host p50/p95 and peak RSS are
contended host measurements; they are not phone latency or thermal data.

Limits: the fixtures are synthetic and their high-risk cases deliberately
include a reviewed scope to stress the model despite a staff issuer normally
withholding one. Single-choice questions test the output protocol more than
choice quality. Expected two-choice preferences are mechanical judgments and
must be reviewed by a tattoo studio staff member. The current Android issuer,
UI, exact prompt device run, staff usefulness review, and 20 offline OnePlus
turns require separate evidence. `betaQualified` stays false.

