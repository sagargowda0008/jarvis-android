package app.shilex.android.store

import android.app.Activity
import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * GitHub APK: no ads and no Play billing.
 */
object Store {
    val state: StateFlow<PassState> = MutableStateFlow(PassState(adFree = true, canBuy = false))

    fun start(context: Context) = Unit

    fun refresh(context: Context) = Unit

    fun buy(activity: Activity): String? = null

    fun privacyOptionsRequired(context: Context): Boolean = false

    fun showPrivacyOptions(activity: Activity) = Unit

    const val ADS = false
}
