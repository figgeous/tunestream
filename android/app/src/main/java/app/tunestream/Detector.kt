package app.tunestream

import org.json.JSONArray

/** Thin owner of the Rust detector; one instance per recording session. */
class Detector(indexJson: String, windowS: Float = 20f, hopS: Float = 2f, confirm: Int = 3, minScore: Float = 0.15f) : AutoCloseable {
    private var handle = nativeCreate(indexJson, windowS, hopS, confirm, minScore)

    init {
        check(handle != 0L) { "detector failed to initialise (bad tune index?)" }
    }

    val version: String get() = nativeVersion(handle)

    /** Feed 48 kHz mono PCM; returns zero or more hops as parsed JSON. */
    fun push(pcm: FloatArray): List<Hop> {
        val arr = JSONArray(nativePush(handle, pcm))
        return (0 until arr.length()).map { Hop.fromJson(arr.getJSONObject(it)) }
    }

    fun aliases(tuneId: String): List<String> {
        val arr = JSONArray(nativeAliases(handle, tuneId))
        return (0 until arr.length()).map { arr.getString(it) }
    }

    override fun close() {
        if (handle != 0L) nativeDestroy(handle)
        handle = 0L
    }

    companion object {
        init { System.loadLibrary("tunestream_core") }

        @JvmStatic private external fun nativeCreate(indexJson: String, windowS: Float, hopS: Float, confirm: Int, minScore: Float): Long
        @JvmStatic private external fun nativePush(handle: Long, pcm: FloatArray): String
        @JvmStatic private external fun nativeAliases(handle: Long, tuneId: String): String
        @JvmStatic private external fun nativeVersion(handle: Long): String
        @JvmStatic private external fun nativeDestroy(handle: Long)
    }
}
