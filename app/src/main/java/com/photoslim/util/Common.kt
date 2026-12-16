package com.photoslim.util

import java.util.Calendar

/** Log tag used across the app. */
const val TAG = "PhotoSlim"

/** Midnight today in local time (epoch ms), for "converted today" counts. */
fun startOfToday(): Long = Calendar.getInstance().apply {
    set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
}.timeInMillis
