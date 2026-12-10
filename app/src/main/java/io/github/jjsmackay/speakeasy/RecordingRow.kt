package io.github.jjsmackay.speakeasy

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

const val UNKNOWN = "unknown"

private val LOCAL_SECONDS: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")

/** One MediaStore.Audio row under Recordings/, ready to display. */
data class RecordingRow(
    val id: Long,
    val displayName: String,
    val sizeBytes: Long,
    val mimeType: String,
    val dateAdded: String,
    val dateModified: String,
    val relativePath: String,
    val pending: Boolean,
    val ownerPackage: String,
)

/** Formats an instant as local time to the second, such as `2026-12-10 14:03:27`. */
fun formatLocalTime(instant: Instant, zone: ZoneId = ZoneId.systemDefault()): String =
    LOCAL_SECONDS.withZone(zone).format(instant)

/** Maps raw cursor values to display fields. MediaStore dates are seconds since the epoch. */
fun recordingRowOf(
    id: Long,
    displayName: String?,
    sizeBytes: Long,
    mimeType: String?,
    dateAddedSeconds: Long,
    dateModifiedSeconds: Long,
    relativePath: String?,
    isPending: Int,
    ownerPackage: String?,
    zone: ZoneId = ZoneId.systemDefault(),
): RecordingRow = RecordingRow(
    id = id,
    displayName = displayName ?: UNKNOWN,
    sizeBytes = sizeBytes,
    mimeType = mimeType ?: UNKNOWN,
    dateAdded = formatLocalTime(Instant.ofEpochSecond(dateAddedSeconds), zone),
    dateModified = formatLocalTime(Instant.ofEpochSecond(dateModifiedSeconds), zone),
    relativePath = relativePath ?: UNKNOWN,
    pending = isPending != 0,
    ownerPackage = ownerPackage ?: UNKNOWN,
)
