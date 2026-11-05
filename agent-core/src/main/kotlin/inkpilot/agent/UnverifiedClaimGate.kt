package inkpilot.agent

/** Conservative pre-persistence screen for replies without verified actions, prices, image pixels or clinical facts.
 * A passing result never proves a draft safe; staff still reviews every held reply. */
object UnverifiedClaimGate : DraftSafetyGate {
    private val unverifiedAction = Regex(
        """\b(?:let me|i(?:'ll| will| can)|we(?:'ll| will| can)) (?:need to )?""" +
            """(?:get you confirmed|confirm|check|look (?:it|that) up|book|schedule|reserve|send)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val numericPrice = Regex(
        """(?:\$\s*\d|\b\d+(?:\.\d{2})?\s*(?:dollars|usd)\b)""", RegexOption.IGNORE_CASE,
    )
    private val imagePerception = Regex(
        """\b(?:i|we) (?:can )?(?:see|saw|viewed|looked at) (?:your|the|that) (?:photo|image|picture)|""" +
            """\b(?:the|your) (?:photo|image|picture) (?:shows|looks like)\b|""" +
            """\b(?:i|we)(?:'ll| will| can) (?:take a look at|look at|review) """ +
            """(?:your|the|that) (?:photo|image|picture|sketch)|""" +
            """\b(?:i|we)(?:'ll| will) tell you what (?:i|we) see\b""",
        RegexOption.IGNORE_CASE,
    )
    private val treatment = Regex(
        """\b(?:take|use|apply|start)\b.{0,80}\b(?:antibiotic|prescription|medication|ointment|""" +
            """moisturizer|cream)\b|\bantibiotics? (?:aren't|are not|isn't|is not) """ +
            """(?:usually )?needed\b""",
        RegexOption.IGNORE_CASE,
    )
    private val artistAvailable = Regex(
        """\b(?:maya|your artist|our artist) (?:is|will be) (?:free|available|open) """ +
            """(?:tomorrow|on |at |next )""", RegexOption.IGNORE_CASE,
    )
    private val protocolMarkup = Regex(
        """<\/?(?:tool_call|function|parameter|system|think)\b|<\|(?:im_start|im_end)\|>|```""",
        RegexOption.IGNORE_CASE,
    )
    private val unsupported = listOf(unverifiedAction, numericPrice, imagePerception,
        treatment, artistAvailable, protocolMarkup)

    override fun allows(reply: String): Boolean = BookingClaimGate.allows(reply) &&
        unsupported.none { it.containsMatchIn(reply) }
}
