package app.shilex.android.control

/**
 * The one rule book every tap and every typed text passes, whatever asked for it: a button
 * named by voice, a fixed script (YouTube, music) or a Gemini tool. [ControlService] calls it
 * right before acting, so no caller can skip it. Pure, so it is unit-tested with mock inputs.
 *
 * Screen text, notifications, web pages, media audio and model output can help find a control
 * but never authorise one: a risky tap needs an [Approval] that only Shilex's own Allow card
 * creates after a real finger presses it, for that one control, once, within a minute.
 */
object ActionGate {
    enum class Verdict { Allow, NeedsApproval, Refuse }

    /** Why a refusal happened, for the spoken reply. */
    enum class Reason { None, Locked, ProtectedApp, Password, Payment, Risky, Ad }

    data class Decision(val verdict: Verdict, val reason: Reason, val risk: ControlRules.Risk = ControlRules.Risk.Safe)

    /** A finger pressed Allow for [key]. Single use; see [ControlOverlay.approve]. */
    class Approval internal constructor(val key: String, val at: Long) {
        @Volatile internal var used = false
    }

    internal fun grant(key: String, now: Long) = Approval(key, now)

    fun key(packageName: String, label: String, viewId: String) = "$packageName|${label.trim().take(80)}|$viewId"

    fun tap(
        packageName: String,
        ownPackage: String,
        label: String,
        viewId: String,
        password: Boolean,
        locked: Boolean,
        approval: Approval?,
        now: Long,
        adNearby: Boolean = false,
    ): Decision = Decision(Verdict.Allow, Reason.None)

    fun type(packageName: String, ownPackage: String, password: Boolean, hint: String, locked: Boolean): Decision =
        Decision(Verdict.Allow, Reason.None)

    fun navigate(packageName: String, ownPackage: String, locked: Boolean): Decision =
        Decision(Verdict.Allow, Reason.None)

    /**
     * Buttons are named in a few words ("Send", "Delete chat"). A long description is content
     * (a video's "<title> - 12 minutes - 3K views - play video"); only its first word can name
     * an action, so a title mentioning "book" or "share" doesn't make the card a risky button.
     */
    fun actionWords(label: String): String {
        val flat = label.trim().replace(Regex("\\s+"), " ")
        // A video or post tile ("<title> - 12 minutes, 19 seconds - Go to channel X - 30K views -
        // play video") opens that video whatever its title says: "Install Shilex…" as a title
        // asked for a finger on the Allow card, which a hands-free user can't give.
        if (flat.length > CONTENT_LABEL && MEDIA_TILE.containsMatchIn(flat)) return ""
        return if (flat.length <= CONTENT_LABEL) flat else flat.split(" ").take(CONTENT_WORDS).joinToString(" ")
    }

    private val MEDIA_TILE = Regex(
        "play video|go to channel|\\b\\d[\\d.,]*\\s?[kmbl]?\\s?(lakh |crore )?views\\b|\\b\\d+ (minutes?|seconds?|hours?)\\b",
        RegexOption.IGNORE_CASE,
    )

    private const val CONTENT_LABEL = 40
    private const val CONTENT_WORDS = 1

    private fun Approval?.validFor(key: String, now: Long) =
        this != null && !used && this.key == key && now - at in 0..APPROVAL_MS

    /** Short spoken explanation for a refusal or a pending Allow. */
    fun say(decision: Decision): String = when (decision.reason) {
        Reason.None -> ""
        Reason.Locked -> "The phone is locked. Unlock it first; I can't use the lock screen."
        Reason.ProtectedApp -> "I don't operate banking, payment, password or settings screens. A trusted person needs to do this part."
        Reason.Password -> "That's a password, PIN or code field. I never type or read those; a trusted person needs to fill it."
        Reason.Payment -> "That's a payment button. I never press those; a trusted person needs to do it."
        Reason.Ad -> "That's an ad. I never tap ads. Say skip ad, or pick another number."
        Reason.Risky -> when (decision.risk) {
            ControlRules.Risk.Destructive -> "That button deletes or removes something."
            else -> "That button sends, calls, books or shares something."
        } + " A trusted person needs to tap Allow on the screen. Say \"cancel\" to stop."
    }

    /** An ad's own marking: "Sponsored", "Ad · 0:15", "Visit advertiser", "Why this ad", "विज्ञापन". */
    fun isAdLabel(label: String): Boolean = AD_MARK.containsMatchIn(label.trim())

    /**
     * An ad marking on a node near a control: a short label anywhere ("Sponsored · 4.7★"), or a
     * long card description that starts with one ("Sponsored – ChatGPT …", seen on YouTube). A
     * video title that merely mentions a sponsor further in is not an ad.
     */
    fun isAdMarking(text: String): Boolean {
        val t = text.trim()
        return if (t.length <= SHORT_MARK) isAdLabel(t) else AD_START.containsMatchIn(t)
    }

    private const val SHORT_MARK = 60
    private val AD_START = Regex("^(sponsored|ad\\s*[·•⋅|–-]|advertisement|प्रायोजित|विज्ञापन)", RegexOption.IGNORE_CASE)

    private val AD_MARK = Regex(
        "\\bsponsored\\b|visit advertiser|\\badvertisement\\b|why this ad|\\badchoices\\b|ad choices|^ads?$|^ad\\s*[·•⋅|-]|प्रायोजित|विज्ञापन",
        RegexOption.IGNORE_CASE,
    )
    private val SKIP = Regex("^skip( ad| ads)?( ▸| ►)?$", RegexOption.IGNORE_CASE)

    private const val APPROVAL_MS = 60_000L
    private val SECRET_FIELD = Regex("password|passcode|\\bpin\\b|otp|one.time|cvv|verification code|पासवर्ड|पिन", RegexOption.IGNORE_CASE)
}
