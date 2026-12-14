package com.hosein.gasvpn

import android.content.Context
import java.io.File

/** Small bounded, private log store for the Xray process output. */
object XrayLogStore {
    private const val MAX_LINES = 3000
    private fun file(context: Context) = File(context.filesDir, "xray-runtime.log")
    @Synchronized fun append(context: Context, line: String) {
        try {
            val f = file(context)
            f.appendText("${System.currentTimeMillis()}  $line\n")
            if (f.length() > 1024 * 1024) {
                val tail = f.readLines().takeLast(MAX_LINES)
                f.writeText(tail.joinToString("\n", postfix = "\n"))
            }
        } catch (_: Exception) { }
    }
    @Synchronized fun read(context: Context, maxLines: Int): String = try {
        file(context).takeIf { it.exists() }?.readLines()?.takeLast(maxLines)?.joinToString("\n").orEmpty()
    } catch (_: Exception) { "خواندن گزارش ناموفق بود" }
    @Synchronized fun clear(context: Context) { try { file(context).delete() } catch (_: Exception) { } }
}
