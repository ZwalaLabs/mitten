package com.askmitten.app

import android.content.Context

// Nobody is a client in a release build until the people pages hold the real list, so no call is picked up.
object ClientList {
    fun all(ctx: Context): List<Pair<String, String>> = emptyList()
}
