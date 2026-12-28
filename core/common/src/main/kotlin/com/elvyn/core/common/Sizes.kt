package com.elvyn.core.common

import java.util.Locale

private const val MB = 1_000_000L
private const val GB = 1_000_000_000L

/** A size as Android's own settings show it: "2.7 GB", "379 MB". */
fun sizeText(bytes: Long): String = when {
    bytes >= GB -> String.format(Locale.getDefault(), "%.1f GB", bytes / GB.toDouble())
    bytes >= MB -> "${bytes / MB} MB"
    else -> "${(bytes + 999) / 1000} KB"
}

/** How far a transfer is. Whole megabytes, because tenths of a gigabyte would seem to stand still. */
fun progressText(done: Long, total: Long): String = "${done / MB} of ${total / MB} MB"
