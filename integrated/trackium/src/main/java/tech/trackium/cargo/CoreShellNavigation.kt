package tech.trackium.cargo

import android.app.Activity
import android.view.View

/** Host-owned presentation bridge. No wallet/command/Gateway capabilities. */
object CoreShellNavigation {
    fun interface Factory { fun create(activity: Activity): View }
    private var wallet: ((Activity) -> Unit)? = null
    private var factory: Factory? = null
    @JvmStatic fun install(value: Factory) { factory = value }
    @JvmStatic fun installWallet(value: java.util.function.Consumer<Activity>) { wallet = value::accept }
    fun hasWallet() = wallet != null
    fun openWallet(activity: Activity) { wallet?.invoke(activity) }
    @JvmStatic fun create(activity: Activity): View? = factory?.create(activity)
}
