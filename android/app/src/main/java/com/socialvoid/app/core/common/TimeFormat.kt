package com.socialvoid.app.core.common

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

object TimeFormat {
    fun parse(iso: String?): Instant? = try { if (iso.isNullOrBlank()) null else Instant.parse(iso) } catch (_: Exception) { null }

    /** "now", "5m", "3h", "2d", or a short date. */
    fun relative(iso: String?, now: Instant = Instant.now()): String {
        val t = parse(iso) ?: return ""
        val d = Duration.between(t, now)
        return when {
            d.seconds < 45 -> "now"
            d.toMinutes() < 60 -> "${d.toMinutes()}m"
            d.toHours() < 24 -> "${d.toHours()}h"
            d.toDays() < 7 -> "${d.toDays()}d"
            else -> DateTimeFormatter.ofPattern("d MMM", Locale.getDefault()).withZone(ZoneId.systemDefault()).format(t)
        }
    }

    fun clock(iso: String?): String {
        val t = parse(iso) ?: return ""
        return DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withZone(ZoneId.systemDefault()).format(t)
    }

    fun dayHeader(iso: String?): String {
        val t = parse(iso) ?: return ""
        val date = t.atZone(ZoneId.systemDefault()).toLocalDate()
        val today = LocalDate.now()
        return when (date) {
            today -> "Today"
            today.minusDays(1) -> "Yesterday"
            else -> DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).format(date)
        }
    }

    fun full(iso: String?): String {
        val t = parse(iso) ?: return ""
        return DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT).withZone(ZoneId.systemDefault()).format(t)
    }

    fun monthYear(iso: String?): String {
        val t = parse(iso) ?: return ""
        return DateTimeFormatter.ofPattern("MMMM yyyy").withZone(ZoneId.systemDefault()).format(t)
    }

    fun lastSeen(iso: String?): String {
        parse(iso) ?: return "Offline"
        val rel = relative(iso)
        return when {
            rel == "now" -> "Active just now"
            rel.last() in "mhd" && rel.dropLast(1).all { it.isDigit() } -> "Active $rel ago"
            else -> "Last seen $rel"
        }
    }

    fun compactCount(n: Int): String = when {
        n < 1_000 -> n.toString()
        n < 10_000 -> String.format(Locale.US, "%.1fK", n / 1000.0).replace(".0K", "K")
        n < 1_000_000 -> "${n / 1000}K"
        else -> String.format(Locale.US, "%.1fM", n / 1_000_000.0).replace(".0M", "M")
    }
}
