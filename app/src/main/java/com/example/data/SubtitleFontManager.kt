package com.example.data

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Typeface
import android.net.Uri
import android.provider.OpenableColumns
import android.util.LruCache
import androidx.preference.PreferenceManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID

data class ImportedFontRecord(
    val id: String,
    val displayName: String,
    val familyName: String,
    val fileName: String,
    val filePath: String,
    val fileSizeBytes: Long,
    val formatLabel: String, // "TTF" or "OTF"
    val addedAtMs: Long = System.currentTimeMillis()
)

sealed class FontImportResult {
    data class Success(val record: ImportedFontRecord) : FontImportResult()
    data class Failure(val reason: String) : FontImportResult()
}

/**
 * Manages user-imported TTF/OTF subtitle fonts inside app-managed private storage.
 * Android Typeface + Canvas rasterizes glyphs directly into <= 4-color DVD SPU PNGs,
 * enabling true custom font rendering without needing FreeType inside spumux.
 */
object SubtitleFontManager {

    private const val PREF_IMPORTED_FONTS = "subtitle_imported_fonts_v1"
    private const val MAX_FONT_BYTES = 25L * 1024L * 1024L // 25 MB safety cap
    private const val FONTS_DIR_NAME = "subtitle_fonts"

    private val typefaceCache = LruCache<String, Typeface>(12)

    fun fontsDir(context: Context): File =
        File(context.filesDir, FONTS_DIR_NAME).apply { mkdirs() }

    private fun prefs(context: Context): SharedPreferences =
        PreferenceManager.getDefaultSharedPreferences(context)

    fun isSupportedExtension(fileName: String): Boolean {
        val lower = fileName.lowercase(Locale.US)
        return lower.endsWith(".ttf") || lower.endsWith(".otf")
    }

    /**
     * Validates SFNT / OpenType / TrueType magic bytes without loading the whole file.
     * Returns "TTF", "OTF", or null if invalid.
     */
    fun detectFontFormatFromHeader(header: ByteArray): String? {
        if (header.size < 4) return null
        val b0 = header[0].toInt() and 0xFF
        val b1 = header[1].toInt() and 0xFF
        val b2 = header[2].toInt() and 0xFF
        val b3 = header[3].toInt() and 0xFF
        return when {
            // TrueType 1.0 (0x00010000) or Apple 'true'
            (b0 == 0x00 && b1 == 0x01 && b2 == 0x00 && b3 == 0x00) -> "TTF"
            (b0 == 't'.code && b1 == 'r'.code && b2 == 'u'.code && b3 == 'e'.code) -> "TTF"
            // OpenType CFF 'OTTO'
            (b0 == 'O'.code && b1 == 'T'.code && b2 == 'T'.code && b3 == 'O'.code) -> "OTF"
            // TrueType Collection 'ttcf'
            (b0 == 't'.code && b1 == 't'.code && b2 == 'c'.code && b3 == 'f'.code) -> "TTF"
            else -> null
        }
    }

    fun validateFontFile(file: File): Pair<Boolean, String> {
        if (!file.exists() || !file.isFile) return false to "Font file does not exist."
        val size = file.length()
        if (size < 12L) return false to "Font file is too small or empty."
        if (size > MAX_FONT_BYTES) return false to "Font file exceeds the 25 MB limit."
        val header = ByteArray(4)
        val read = runCatching {
            file.inputStream().use { it.read(header) }
        }.getOrDefault(0)
        if (read < 4) return false to "Unable to read font file header."
        val fmt = detectFontFormatFromHeader(header)
            ?: return false to "Unsupported or corrupted font file. Select a valid .ttf or .otf file."
        val tf = runCatching { Typeface.createFromFile(file) }.getOrNull()
        if (tf == null) {
            return false to "Android could not load this $fmt font file."
        }
        return true to fmt
    }

    /**
     * Parses the SFNT `name` table to extract a friendly font family name when available.
     */
    fun extractFontFamilyName(file: File): String? {
        return runCatching {
            val bytes = if (file.length() <= 4L * 1024L * 1024L) {
                file.readBytes()
            } else {
                // Only inspect the first 512 KB for very large CJK fonts
                file.inputStream().use { input ->
                    val cap = ByteArray(512 * 1024)
                    val n = input.read(cap)
                    if (n > 0) cap.copyOf(n) else return null
                }
            }
            parseSfntFamilyName(bytes)
        }.getOrNull()?.takeIf { it.isNotBlank() }
    }

    internal fun parseSfntFamilyName(bytes: ByteArray): String? {
        if (bytes.size < 12) return null
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
        val numTables = buf.getShort(4).toInt() and 0xFFFF
        var nameOffset = -1
        var nameLength = -1
        for (i in 0 until numTables) {
            val entry = 12 + i * 16
            if (entry + 16 > bytes.size) break
            val tag = String(bytes, entry, 4, Charsets.US_ASCII)
            if (tag == "name") {
                nameOffset = buf.getInt(entry + 8)
                nameLength = buf.getInt(entry + 12)
                break
            }
        }
        if (nameOffset < 0 || nameOffset + 6 > bytes.size) return null
        val count = buf.getShort(nameOffset + 2).toInt() and 0xFFFF
        val stringOffset = nameOffset + (buf.getShort(nameOffset + 4).toInt() and 0xFFFF)
        var fallback: String? = null
        for (i in 0 until count) {
            val rec = nameOffset + 6 + i * 12
            if (rec + 12 > bytes.size || (nameLength > 0 && rec + 12 > nameOffset + nameLength)) break
            val platformId = buf.getShort(rec).toInt() and 0xFFFF
            val nameId = buf.getShort(rec + 6).toInt() and 0xFFFF
            val length = buf.getShort(rec + 8).toInt() and 0xFFFF
            val offset = buf.getShort(rec + 10).toInt() and 0xFFFF
            if (nameId != 1 && nameId != 16) continue
            val start = stringOffset + offset
            if (start < 0 || start + length > bytes.size || length <= 0) continue
            val decoded = when (platformId) {
                3, 0 -> String(bytes, start, length, Charsets.UTF_16BE).trim()
                1 -> String(bytes, start, length, Charsets.ISO_8859_1).trim()
                else -> continue
            }
            if (decoded.isNotEmpty()) {
                if (nameId == 16 && platformId == 3) return decoded
                if (nameId == 1 && platformId == 3) return decoded
                if (fallback == null) fallback = decoded
            }
        }
        return fallback
    }

    suspend fun importFontFromUri(context: Context, uri: Uri): FontImportResult = withContext(Dispatchers.IO) {
        val rawName = queryDisplayName(context, uri) ?: uri.lastPathSegment?.substringAfterLast('/') ?: "custom_font.ttf"
        if (!isSupportedExtension(rawName)) {
            return@withContext FontImportResult.Failure("Only .ttf and .otf font files are supported (selected: $rawName).")
        }
        val cleanBase = rawName.replace(Regex("[^a-zA-Z0-9._-]"), "_").ifBlank { "font.ttf" }
        val tempFile = File(context.cacheDir, "font_import_${UUID.randomUUID()}.tmp")
        try {
            val stream = context.contentResolver.openInputStream(uri)
                ?: return@withContext FontImportResult.Failure("Unable to open selected font file.")
            var totalBytes = 0L
            stream.use { input ->
                FileOutputStream(tempFile).use { out ->
                    val buf = ByteArray(16 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        totalBytes += n
                        if (totalBytes > MAX_FONT_BYTES) {
                            return@withContext FontImportResult.Failure("Font file exceeds 25 MB limit.")
                        }
                        out.write(buf, 0, n)
                    }
                    out.flush()
                }
            }

            val (valid, fmtOrErr) = validateFontFile(tempFile)
            if (!valid) {
                return@withContext FontImportResult.Failure(fmtOrErr)
            }

            val hashPrefix = shortSha256(tempFile).take(8)
            val destFile = File(fontsDir(context), "${hashPrefix}_$cleanBase")
            if (!destFile.exists() || destFile.length() != tempFile.length()) {
                tempFile.copyTo(destFile, overwrite = true)
            }

            val family = extractFontFamilyName(destFile)
                ?: rawName.substringBeforeLast('.').replace('_', ' ').replace('-', ' ').trim()
                    .ifBlank { "Custom Font" }
            val record = ImportedFontRecord(
                id = hashPrefix,
                displayName = family,
                familyName = family,
                fileName = rawName,
                filePath = destFile.absolutePath,
                fileSizeBytes = destFile.length(),
                formatLabel = fmtOrErr
            )
            saveRecord(context, record)
            typefaceCache.evictAll()
            loadTypeface(destFile.absolutePath)
            FontImportResult.Success(record)
        } catch (t: Throwable) {
            FontImportResult.Failure("Font import failed: ${t.message ?: t.javaClass.simpleName}")
        } finally {
            runCatching { if (tempFile.exists()) tempFile.delete() }
        }
    }

    fun listImportedFonts(context: Context): List<ImportedFontRecord> {
        val raw = prefs(context).getString(PREF_IMPORTED_FONTS, "[]") ?: "[]"
        val arr = runCatching { JSONArray(raw) }.getOrElse { JSONArray() }
        val result = mutableListOf<ImportedFontRecord>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val path = o.optString("filePath")
            if (path.isBlank() || !File(path).exists()) continue
            result.add(
                ImportedFontRecord(
                    id = o.optString("id"),
                    displayName = o.optString("displayName", o.optString("familyName", "Custom Font")),
                    familyName = o.optString("familyName", "Custom Font"),
                    fileName = o.optString("fileName"),
                    filePath = path,
                    fileSizeBytes = o.optLong("fileSizeBytes", File(path).length()),
                    formatLabel = o.optString("formatLabel", if (path.lowercase(Locale.US).endsWith(".otf")) "OTF" else "TTF"),
                    addedAtMs = o.optLong("addedAtMs", 0L)
                )
            )
        }
        return result.sortedByDescending { it.addedAtMs }
    }

    private fun saveRecord(context: Context, record: ImportedFontRecord) {
        val updated = listImportedFonts(context).filterNot { it.id == record.id || it.filePath == record.filePath }.toMutableList()
        updated.add(0, record)
        persistList(context, updated)
    }

    fun removeImportedFont(context: Context, fontId: String): Boolean {
        val current = listImportedFonts(context)
        val target = current.firstOrNull { it.id == fontId } ?: return false
        runCatching { File(target.filePath).delete() }
        typefaceCache.remove(target.filePath)
        persistList(context, current.filterNot { it.id == fontId })
        return true
    }

    private fun persistList(context: Context, list: List<ImportedFontRecord>) {
        val arr = JSONArray()
        list.forEach { rec ->
            arr.put(JSONObject().apply {
                put("id", rec.id)
                put("displayName", rec.displayName)
                put("familyName", rec.familyName)
                put("fileName", rec.fileName)
                put("filePath", rec.filePath)
                put("fileSizeBytes", rec.fileSizeBytes)
                put("formatLabel", rec.formatLabel)
                put("addedAtMs", rec.addedAtMs)
            })
        }
        prefs(context).edit().putString(PREF_IMPORTED_FONTS, arr.toString()).apply()
    }

    fun loadTypeface(customFontPath: String?, bold: Boolean = false, italic: Boolean = false): Typeface {
        val tfStyle = when {
            bold && italic -> Typeface.BOLD_ITALIC
            bold -> Typeface.BOLD
            italic -> Typeface.ITALIC
            else -> Typeface.NORMAL
        }
        if (customFontPath.isNullOrBlank()) {
            return Typeface.create(Typeface.SANS_SERIF, tfStyle)
        }
        val cacheKey = "$customFontPath#$tfStyle"
        typefaceCache.get(cacheKey)?.let { return it }
        val baseKey = "$customFontPath#base"
        val base = typefaceCache.get(baseKey) ?: run {
            val f = File(customFontPath)
            if (!f.exists() || !f.canRead()) {
                return Typeface.create(Typeface.SANS_SERIF, tfStyle)
            }
            val loaded = runCatching { Typeface.createFromFile(f) }.getOrNull()
                ?: return Typeface.create(Typeface.SANS_SERIF, tfStyle)
            typefaceCache.put(baseKey, loaded)
            loaded
        }
        val styled = if (tfStyle == Typeface.NORMAL) base else Typeface.create(base, tfStyle)
        typefaceCache.put(cacheKey, styled)
        return styled
    }

    fun findFontPathById(context: Context, fontId: String): String? {
        if (fontId.isBlank()) return null
        return listImportedFonts(context).firstOrNull { it.id == fontId }?.filePath
    }

    private fun queryDisplayName(context: Context, uri: Uri): String? {
        if (uri.scheme == "file") return uri.lastPathSegment
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull()
    }

    private fun shortSha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(16 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                digest.update(buf, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
