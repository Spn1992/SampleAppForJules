package com.mysmsapp.privatesms.feature.backup

import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode
import com.mysmsapp.privatesms.feature.backup.drive.DriveRemoteArchive
import com.mysmsapp.privatesms.feature.backup.ui.formatDriveArchiveMetadata
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

class FormatDriveArchiveMetadataTest {
    private val utc: ZoneId = ZoneId.of("UTC")
    private val newYork: ZoneId = ZoneId.of("America/New_York")
    private val kolkata: ZoneId = ZoneId.of("Asia/Kolkata")

    @Test
    fun `single digit hours remain zero padded in archive metadata`() {
        val morningArchive =
            DriveRemoteArchive(
                fileId = "file-1",
                name = "backup-1.psmsbak",
                sizeBytes = 2L * 1024L * 1024L,
                createdTimeEpochMs = Instant.parse("2026-03-05T07:09:00Z").toEpochMilli(),
                scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
            )
        val afternoonArchive =
            DriveRemoteArchive(
                fileId = "file-2",
                name = "backup-2.psmsbak",
                sizeBytes = 50L * 1024L,
                createdTimeEpochMs = Instant.parse("2026-03-05T16:05:00Z").toEpochMilli(),
                scopeMode = DriveSyncScopeMode.DRIVE_APPDATA_HIDDEN,
            )

        assertEquals(
            "Mar 5, 07:09 AM · 2.0 MB · Visible folder",
            formatDriveArchiveMetadata(morningArchive, zoneId = utc, locale = Locale.US),
        )
        assertEquals(
            "Mar 5, 04:05 PM · 50.0 KB · Hidden app storage",
            formatDriveArchiveMetadata(afternoonArchive, zoneId = utc, locale = Locale.US),
        )
    }

    @Test
    fun `zero and negative timestamps format deterministically in fixed time zone`() {
        val epochArchive =
            DriveRemoteArchive(
                fileId = "file-epoch",
                name = "epoch.psmsbak",
                sizeBytes = 1024L,
                createdTimeEpochMs = 0L,
                scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
            )
        val negativeArchive =
            DriveRemoteArchive(
                fileId = "file-neg",
                name = "neg.psmsbak",
                sizeBytes = 1024L,
                createdTimeEpochMs = -3_600_000L,
                scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
            )

        assertEquals(
            "Jan 1, 12:00 AM · 1.0 KB · Visible folder",
            formatDriveArchiveMetadata(epochArchive, zoneId = utc, locale = Locale.US),
        )
        assertEquals(
            "Dec 31, 11:00 PM · 1.0 KB · Visible folder",
            formatDriveArchiveMetadata(negativeArchive, zoneId = utc, locale = Locale.US),
        )
    }

    @Test
    fun `cross day and year rollover respect explicit time zone`() {
        val rolloverInstant = Instant.parse("2026-01-01T02:05:00Z").toEpochMilli()
        val archive =
            DriveRemoteArchive(
                fileId = "file-rollover",
                name = "rollover.psmsbak",
                sizeBytes = null,
                createdTimeEpochMs = rolloverInstant,
                scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
            )

        assertEquals(
            "Jan 1, 02:05 AM · Visible folder",
            formatDriveArchiveMetadata(archive, zoneId = utc, locale = Locale.US),
        )
        assertEquals(
            "Dec 31, 09:05 PM · Visible folder",
            formatDriveArchiveMetadata(archive, zoneId = newYork, locale = Locale.US),
        )
        assertEquals(
            "Jan 1, 07:35 AM · Visible folder",
            formatDriveArchiveMetadata(archive, zoneId = kolkata, locale = Locale.US),
        )
    }

    @Test
    fun `null created timestamp omits date segment while keeping size and scope`() {
        val archive =
            DriveRemoteArchive(
                fileId = "file-no-time",
                name = "no-time.psmsbak",
                sizeBytes = 512L * 1024L,
                createdTimeEpochMs = null,
                scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
            )

        assertEquals(
            "0.5 MB · Visible folder",
            formatDriveArchiveMetadata(archive, zoneId = utc, locale = Locale.US),
        )
    }

    @Test
    fun `null size omits size segment while keeping timestamp and scope`() {
        val archive =
            DriveRemoteArchive(
                fileId = "file-no-size",
                name = "no-size.psmsbak",
                sizeBytes = null,
                createdTimeEpochMs = Instant.parse("2026-11-09T05:00:00Z").toEpochMilli(),
                scopeMode = DriveSyncScopeMode.DRIVE_APPDATA_HIDDEN,
            )

        assertEquals(
            "Nov 9, 05:00 AM · Hidden app storage",
            formatDriveArchiveMetadata(archive, zoneId = utc, locale = Locale.US),
        )
    }

    @Test
    fun `null timestamp and null size render only scope label`() {
        val visibleArchive =
            DriveRemoteArchive(
                fileId = "file-visible",
                name = "minimal-visible.psmsbak",
                sizeBytes = null,
                createdTimeEpochMs = null,
                scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
            )
        val hiddenArchive =
            DriveRemoteArchive(
                fileId = "file-hidden",
                name = "minimal-hidden.psmsbak",
                sizeBytes = null,
                createdTimeEpochMs = null,
                scopeMode = DriveSyncScopeMode.DRIVE_APPDATA_HIDDEN,
            )

        assertEquals("Visible folder", formatDriveArchiveMetadata(visibleArchive, zoneId = utc, locale = Locale.US))
        assertEquals("Hidden app storage", formatDriveArchiveMetadata(hiddenArchive, zoneId = utc, locale = Locale.US))
    }
}
