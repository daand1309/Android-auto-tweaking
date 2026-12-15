package com.daand.drivemusic.obd

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * What was last read from the car, as flows: the newest engine reading ([live]) and the doors and lamps ([body]).
 * Raw values - the 20 s / [Body.STALE_MS] freshness rules and the demo overlay stay in [ObdManager.live] / [ObdManager.body].
 */
object CarState {
    private val _live = MutableStateFlow<CarSnapshot?>(null)
    val live: StateFlow<CarSnapshot?> = _live.asStateFlow()
    private val _body = MutableStateFlow<Body?>(null)
    val body: StateFlow<Body?> = _body.asStateFlow()

    internal fun setLive(s: CarSnapshot?) { _live.value = s }
    internal fun setBody(b: Body?) { _body.value = b }
}
