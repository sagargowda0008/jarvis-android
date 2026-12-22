package app.shilex.android.store

import android.app.Activity
import android.content.Context
import kotlinx.coroutines.flow.StateFlow

/**
 * Play build: no ads, Play pass kept for compatibility.
 */
object Store {
    @Volatile private var pass: PlayPass? = null

    val state: StateFlow<PassState> get() = passFor(null).state

    private fun passFor(context: Context?): PlayPass =
        pass ?: synchronized(this) { pass ?: PlayPass(context!!.applicationContext).also { pass = it } }

    /** App start: billing connects, a saved receipt applies offline. */
    fun start(context: Context) {
        passFor(context).connect()
    }

    /** Back on screen: re-check purchases (pending ones completing, refunds, expiry). */
    fun refresh(context: Context) = passFor(context).refresh()

    fun buy(activity: Activity): String? = passFor(activity).buy(activity)

    fun privacyOptionsRequired(context: Context): Boolean = false

    fun showPrivacyOptions(activity: Activity) = Unit

    const val ADS = false
}
