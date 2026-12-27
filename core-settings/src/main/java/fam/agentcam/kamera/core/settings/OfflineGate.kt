package fam.agentcam.kamera.core.settings

import okhttp3.Interceptor
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * P0 Red Line #3: Offline-first 0-byte outbound hard fuse.
 *
 * All outbound network traffic is blocked by default. Callers may only permit
 * outbound requests when the user has explicitly enabled BYOK cloud features
 * or initiated an explicit model transfer in an eligible build.
 */
object OfflineGate {
    private val byokEnabled = AtomicBoolean(false)
    private val explicitModelDownloadEnabled = AtomicBoolean(false)

    val isByokEnabled: Boolean
        get() = byokEnabled.get()

    val isModelDownloadAllowed: Boolean
        get() = explicitModelDownloadEnabled.get()

    fun setByokEnabled(enabled: Boolean) {
        byokEnabled.set(enabled)
    }

    fun setModelDownloadAllowed(allowed: Boolean) {
        explicitModelDownloadEnabled.set(allowed)
    }

    fun isRequestAllowed(purpose: Purpose): Boolean = when (purpose) {
        Purpose.BYOK -> byokEnabled.get()
        Purpose.MODEL_DOWNLOAD -> explicitModelDownloadEnabled.get()
    }

    enum class Purpose {
        BYOK,
        MODEL_DOWNLOAD,
    }
}

class OfflineGateException(message: String) : IOException(message)

class OfflineGateInterceptor(
    private val purpose: OfflineGate.Purpose,
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        if (!OfflineGate.isRequestAllowed(purpose)) {
            throw OfflineGateException(
                "OfflineGate blocked outbound request (${purpose.name}): ${chain.request().url.host}"
            )
        }
        return chain.proceed(chain.request())
    }
}
