package app.vybra.tv.player

/** VYBRA v42: cuándo una señal viva está tildada/inestable y hay que pasar a la suplente. */
internal object StallPolicy {
    const val STALL_MILLIS = 8_000L
    const val REBUFFER_WINDOW_MILLIS = 60_000L
    const val REBUFFER_FAILOVER_COUNT = 3
    const val MAX_STALL_RECOVERIES = 3

    fun isStalled(bufferingMillis: Long, frozenMillis: Long): Boolean =
        bufferingMillis >= STALL_MILLIS || frozenMillis >= STALL_MILLIS

    /** Registra un rebuffer y devuelve true si ya son demasiados en la ventana. */
    fun recordRebuffer(timestamps: MutableList<Long>, nowMillis: Long): Boolean {
        timestamps.removeAll { nowMillis - it > REBUFFER_WINDOW_MILLIS }
        timestamps.add(nowMillis)
        return timestamps.size >= REBUFFER_FAILOVER_COUNT
    }
}
