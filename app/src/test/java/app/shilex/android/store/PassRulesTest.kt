package app.shilex.android.store

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64

class PassRulesTest {
    private val keys = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
    private val public = Base64.getEncoder().encodeToString(keys.public.encoded)

    private fun sign(text: String) = Base64.getEncoder().encodeToString(
        Signature.getInstance("SHA256withECDSA").run {
            initSign(keys.private)
            update(text.toByteArray())
            sign()
        },
    )

    @Test
    fun onlyABackendSignedUnexpiredReceiptCounts() {
        val hash = PassRules.tokenHash("token")
        val sig = sign(PassRules.receiptText("app.shilex.android", hash, 5_000))
        assertTrue(PassRules.receiptValid(public, "app.shilex.android", hash, 5_000, sig, now = 1_000))
        assertFalse(PassRules.receiptValid(public, "app.shilex.android", hash, 5_000, sig, now = 6_000)) // expired
        assertFalse(PassRules.receiptValid(public, "app.shilex.android", hash, 9_000, sig, now = 1_000)) // expiry edited
        assertFalse(PassRules.receiptValid(public, "other.app", hash, 5_000, sig, now = 1_000))
        assertFalse(PassRules.receiptValid("", "app.shilex.android", hash, 5_000, sig, now = 1_000)) // no backend key
        assertFalse(PassRules.receiptValid(public, "app.shilex.android", hash, 5_000, "bogus", now = 1_000))
    }

    @Test
    fun adsAreRareAndOnlyAtQuietMoments() {
        assertTrue(PassRules.adAllowed(quiet = true, adFree = false, lastShown = 0, shownToday = 0, now = PassRules.MIN_GAP_MS))
        assertFalse(PassRules.adAllowed(quiet = false, adFree = false, lastShown = 0, shownToday = 0, now = PassRules.MIN_GAP_MS))
        assertFalse(PassRules.adAllowed(quiet = true, adFree = true, lastShown = 0, shownToday = 0, now = PassRules.MIN_GAP_MS))
        assertFalse(PassRules.adAllowed(quiet = true, adFree = false, lastShown = 0, shownToday = PassRules.MAX_PER_DAY, now = PassRules.MIN_GAP_MS))
        assertFalse(PassRules.adAllowed(quiet = true, adFree = false, lastShown = 1_000, shownToday = 1, now = 2_000))
    }
}

/** A receipt made by server/verify-purchase/main.py (Python, test key) verifies in the app. */
class ServerReceiptTest {
    @Test
    fun pythonSignedReceiptVerifies() {
        val hash = PassRules.tokenHash("test-token")
        assertTrue(hash == "4c5dc9b7708905f77f5e5d16316b5dfb425e68cb326dcd55a860e90a7707031e")
        assertTrue(PassRules.receiptValid("MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEK6dYpej0vpKzDrKnMub3RpUImxQR/H+0TaMeZNb/Opk02mgHaZ4Dkp5mBObU62dQeP5LnVhClJprogqKB8BC6Q==", "app.shilex.android", hash, 4102444800000L, "MEUCIQClGOYSRkDNDW6PAy16By5f0RPEI0BIeIwwkgZhziiBzQIgGmWfTy655i9zc8LbjfDRplcQ35PUp14VBhBa55pS6JI=", now = 1_000L))
    }

    @Test
    fun fullScreenAdsAreRareAndNeverHandsFree() {
        val hour = 60 * 60_000L
        assertTrue(PassRules.interstitialAllowed(handsFree = false, adFree = false, actionsSince = 2, lastShown = 0, shownToday = 0, now = hour, lastTouch = hour - 5_000))
        // Never when the user can't tap to close it, never for pass holders.
        assertFalse(PassRules.interstitialAllowed(handsFree = true, adFree = false, actionsSince = 9, lastShown = 0, shownToday = 0, now = hour, lastTouch = hour - 5_000))
        assertFalse(PassRules.interstitialAllowed(handsFree = false, adFree = true, actionsSince = 9, lastShown = 0, shownToday = 0, now = hour, lastTouch = hour - 5_000))
        // At least two actions apart, 30 minutes apart, two a day.
        assertFalse(PassRules.interstitialAllowed(false, false, actionsSince = 1, lastShown = 0, shownToday = 0, now = hour, lastTouch = hour - 5_000))
        assertFalse(PassRules.interstitialAllowed(false, false, actionsSince = 5, lastShown = hour - 60_000, shownToday = 1, now = hour, lastTouch = hour - 5_000))
        assertFalse(PassRules.interstitialAllowed(false, false, actionsSince = 5, lastShown = 0, shownToday = 2, now = 10 * hour, lastTouch = 10 * hour - 5_000))
    }

    @Test
    fun fullScreenAdsOnlyRightAfterATouch() {
        val hour = 60 * 60_000L
        fun allowed(lastTouch: Long) = PassRules.interstitialAllowed(false, false, actionsSince = 2, lastShown = 0, shownToday = 0, now = hour, lastTouch = lastTouch)
        assertTrue(allowed(hour - 30_000))
        assertTrue(allowed(hour - PassRules.TOUCH_WINDOW_MS))
        // Voice only: never touched, or not for a while.
        assertFalse(allowed(0))
        assertFalse(allowed(hour - PassRules.TOUCH_WINDOW_MS - 1))
    }
}
