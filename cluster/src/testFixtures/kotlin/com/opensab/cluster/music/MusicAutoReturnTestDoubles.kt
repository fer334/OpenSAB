package com.opensab.cluster.music

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.time.Duration

/** Music auto-return off: the music page stays mounted until the rider leaves it, as before the setting. */
val musicAutoReturnOff: StateFlow<Duration?> = MutableStateFlow(null)
