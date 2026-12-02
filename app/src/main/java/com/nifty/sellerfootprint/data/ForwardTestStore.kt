package com.nifty.sellerfootprint.data

import java.io.File
import java.time.LocalDate

/**
 * Stores zone predictions so they can be scored once the next session is available.
 *
 * Rules that make the record honest:
 * - First write wins. Re-running an analysis for the same date and expiry never replaces the
 *   saved prediction, so the bands cannot be quietly re-fitted after the outcome is known.
 * - Every prediction records the date it was saved ([Prediction.recordedOn]) and the rules
 *   version that produced it.
 * - A prediction is PROSPECTIVE only if it was saved before the session it predicts. Anything
 *   saved later, or saved before this field existed, is kept but counted as backfilled.
 *
 * Stored in filesDir, so deleting temporary NSE files never removes it.
 */
class ForwardTestStore(private val appFilesDir: File) {

    data class Band(val role: String, val lower: Double, val upper: Double, val validated: Boolean)

    data class Prediction(
        val tradeDate: LocalDate,
        val expiry: LocalDate,
        val spot: Double,
        val bands: List<Band>,
        /** Trading-calendar date on which the prediction was first saved. Null for legacy records. */
        val recordedOn: LocalDate? = null,
        val rulesVersion: String = LEGACY_VERSION,
        /** Actual range of the next session, attached once it is known. Factual, written once. */
        val outcome: Range? = null
    )

    data class Range(val date: LocalDate, val high: Double, val low: Double)

    private val storeFile: File
        get() = File(appFilesDir, "forward_predictions_v2.tsv")

    private val legacyFile: File
        get() = File(appFilesDir, "forward_predictions_v1.tsv")

    fun load(): List<Prediction> {
        val current = readFile(storeFile)
        val currentKeys = current.map { it.tradeDate to it.expiry }.toSet()
        val legacy = readFile(legacyFile).filter { (it.tradeDate to it.expiry) !in currentKeys }
        return (current + legacy).sortedByDescending { it.tradeDate }
    }

    /**
     * Attaches the actual next-session range to a stored prediction, so the forward record keeps
     * growing after the 22-session window has moved on. The first recorded range is kept.
     */
    fun attachOutcome(tradeDate: LocalDate, expiry: LocalDate, range: Range): Boolean {
        val all = load()
        val target = all.firstOrNull { it.tradeDate == tradeDate && it.expiry == expiry } ?: return false
        if (target.outcome != null) return false
        val updated = all.map {
            if (it === target) it.copy(outcome = range) else it
        }
        return writeAll(updated)
    }

    /**
     * Saves [prediction] the first time its date and expiry are analysed. Returns true if it
     * was newly saved, false if a prediction already existed (which is never replaced).
     */
    fun saveFirst(prediction: Prediction): Boolean {
        val existing = load()
        if (existing.any { it.tradeDate == prediction.tradeDate && it.expiry == prediction.expiry }) {
            return false
        }
        return writeAll((existing + prediction))
    }

    private fun writeAll(records: List<Prediction>): Boolean {
        val all = records.sortedByDescending { it.tradeDate }.take(MAX_RECORDS)
        return try {
            if (!appFilesDir.exists()) appFilesDir.mkdirs()
            storeFile.writeText(all.joinToString("\n") { encode(it) }, Charsets.UTF_8)
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun readFile(file: File): List<Prediction> {
        if (!file.isFile) return emptyList()
        return try {
            file.readLines(Charsets.UTF_8).filter { it.isNotBlank() }.mapNotNull { parseLine(it) }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun encode(p: Prediction): String {
        val bands = p.bands.joinToString(";") {
            "${it.role}|${it.lower}|${it.upper}|${if (it.validated) "1" else "0"}"
        }
        return listOf(
            p.tradeDate.toString(),
            p.expiry.toString(),
            p.spot.toString(),
            bands,
            p.recordedOn?.toString() ?: "",
            p.rulesVersion,
            p.outcome?.date?.toString() ?: "",
            p.outcome?.high?.toString() ?: "",
            p.outcome?.low?.toString() ?: ""
        ).joinToString("\t")
    }

    private fun parseLine(line: String): Prediction? {
        val parts = line.split("\t")
        if (parts.size < 4) return null
        val date = runCatching { LocalDate.parse(parts[0]) }.getOrNull() ?: return null
        val expiry = runCatching { LocalDate.parse(parts[1]) }.getOrNull() ?: return null
        val spot = parts[2].toDoubleOrNull() ?: return null
        val bands = parts[3].split(";").filter { it.isNotBlank() }.mapNotNull { band ->
            val fields = band.split("|")
            if (fields.size != 4) return@mapNotNull null
            val lower = fields[1].toDoubleOrNull() ?: return@mapNotNull null
            val upper = fields[2].toDoubleOrNull() ?: return@mapNotNull null
            Band(fields[0], lower, upper, fields[3] == "1")
        }
        val recordedOn = parts.getOrNull(4)?.takeIf { it.isNotBlank() }
            ?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        val version = parts.getOrNull(5)?.takeIf { it.isNotBlank() } ?: LEGACY_VERSION
        val outcomeDate = parts.getOrNull(6)?.takeIf { it.isNotBlank() }
            ?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        val outcomeHigh = parts.getOrNull(7)?.toDoubleOrNull()
        val outcomeLow = parts.getOrNull(8)?.toDoubleOrNull()
        val outcome = if (outcomeDate != null && outcomeHigh != null && outcomeLow != null) {
            Range(outcomeDate, outcomeHigh, outcomeLow)
        } else {
            null
        }
        return Prediction(date, expiry, spot, bands, recordedOn, version, outcome)
    }

    companion object {
        const val LEGACY_VERSION = "legacy"
        private const val MAX_RECORDS = 240
    }
}
