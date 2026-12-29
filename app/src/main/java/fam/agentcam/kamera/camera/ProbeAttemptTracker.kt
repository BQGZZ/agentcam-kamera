package fam.agentcam.kamera.camera

/**
 * Pure-JVM per-key attempt gate for read-only diagnostics that must never spam logs.
 *
 * - A key is retried after failure ([markFailed] releases its in-flight slot) up to [maxAttemptsPerKey].
 * - Once [markCompleted] is called, the key is never admitted again.
 * - Concurrent callers for an in-flight key are rejected immediately.
 *
 * Replaces ad-hoc "add key to set before work succeeds" deduplication that permanently silenced a
 * camera's ApertureProbe after a single transient exception.
 */
internal class ProbeAttemptTracker(
    private val maxAttemptsPerKey: Int = 3,
) {
    init {
        require(maxAttemptsPerKey >= 1) { "maxAttemptsPerKey must be >= 1" }
    }

    private val lock = Any()
    private val attempts = HashMap<String, Int>()
    private val inFlight = HashSet<String>()
    private val completed = HashSet<String>()

    fun tryBegin(key: String): Boolean = synchronized(lock) {
        if (key in completed || key in inFlight) return false
        val used = attempts[key] ?: 0
        if (used >= maxAttemptsPerKey) return false
        attempts[key] = used + 1
        inFlight.add(key)
        true
    }

    fun markCompleted(key: String) {
        synchronized(lock) {
            inFlight.remove(key)
            completed.add(key)
        }
    }

    fun markFailed(key: String) {
        synchronized(lock) {
            inFlight.remove(key)
        }
    }

    fun completedKeysSnapshot(): Set<String> = synchronized(lock) { completed.toSet() }
}
