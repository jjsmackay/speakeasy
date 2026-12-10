package io.github.jjsmackay.speakeasy

/** One MediaStore change notification as the observer received it. */
data class ChangeEvent(val time: String, val uri: String, val flags: String)

/** Keeps the newest [capacity] events, newest first. Not thread-safe. */
class ChangeEventLog(private val capacity: Int = 50) {
    private val events = ArrayDeque<ChangeEvent>()

    /** Adds [event] and returns a snapshot, newest first. */
    fun add(event: ChangeEvent): List<ChangeEvent> {
        events.addFirst(event)
        while (events.size > capacity) events.removeLast()
        return events.toList()
    }
}

// Values of ContentResolver.NOTIFY_INSERT, NOTIFY_UPDATE and NOTIFY_DELETE, kept here so the
// description is plain Kotlin and testable without the Android runtime.
private const val NOTIFY_INSERT = 1 shl 2
private const val NOTIFY_UPDATE = 1 shl 3
private const val NOTIFY_DELETE = 1 shl 4

/** Describes ContentObserver flags as `insert`, `update`, `delete`, or `none (0x..)`. */
fun describeChangeFlags(flags: Int): String {
    val names = buildList {
        if (flags and NOTIFY_INSERT != 0) add("insert")
        if (flags and NOTIFY_UPDATE != 0) add("update")
        if (flags and NOTIFY_DELETE != 0) add("delete")
    }
    val label = names.joinToString("+").ifEmpty { "none" }
    val unknownBits = flags and (NOTIFY_INSERT or NOTIFY_UPDATE or NOTIFY_DELETE).inv()
    return if (names.isEmpty() || unknownBits != 0) "$label (0x${flags.toString(16)})" else label
}
