package com.eayd.arkive.utils

import com.eayd.arkive.i18n.Txt

/** Dosyanın türüne göre kaba sınıfı. Simge, tür adı, ön izleme ve filtre aynı sınıflandırmayı kullanır. */
enum class FileKind { Image, Video, Audio, Pdf, Text, Word, Excel, Presentation, Document, Archive, Other }

private val archiveMarkers = listOf("zip", "rar", "7z", "tar", "gzip", "compressed")

/** Word dışındaki belgeler: RTF, OpenDocument metin ve çizim, EPUB ve web arşivi (MHT). */
private val documentMimeTypes = setOf(
    "application/rtf", "text/rtf", "application/x-rtf", "text/richtext",
    "application/vnd.oasis.opendocument.text", "application/vnd.oasis.opendocument.text-template",
    "application/vnd.oasis.opendocument.graphics", "application/vnd.oasis.opendocument.graphics-template",
    "application/epub+zip", "multipart/related", "application/x-mimearchive",
)

private val documentExtensions = setOf("rtf", "odt", "ott", "odg", "otg", "epub", "mht", "mhtml")

fun fileKind(mimeType: String?): FileKind {
    val mime = mimeType?.lowercase().orEmpty()
    return when {
        mime.startsWith("image/") -> FileKind.Image
        mime.startsWith("video/") -> FileKind.Video
        mime.startsWith("audio/") -> FileKind.Audio
        mime == "application/pdf" -> FileKind.Pdf
        mime in documentMimeTypes -> FileKind.Document
        mime.startsWith("text/") -> FileKind.Text
        "word" in mime -> FileKind.Word
        "excel" in mime || "spreadsheet" in mime -> FileKind.Excel
        "powerpoint" in mime || "presentation" in mime -> FileKind.Presentation
        mime == "application/rtf" || "opendocument" in mime -> FileKind.Document
        archiveMarkers.any { it in mime } -> FileKind.Archive
        else -> FileKind.Other
    }
}

/** Dosya türünün okunur adı, ör. "Word belgesi (DOCX)". */
fun fileTypeLabel(mimeType: String?, fileName: String): String {
    val kind = when (fileKind(mimeType)) {
        FileKind.Image -> Txt.files.kindImage
        FileKind.Video -> Txt.files.kindVideo
        FileKind.Audio -> Txt.files.kindAudio
        FileKind.Pdf -> return "PDF"
        FileKind.Text -> Txt.files.kindText
        FileKind.Word -> Txt.files.kindWord
        FileKind.Excel -> Txt.files.kindExcel
        FileKind.Presentation -> Txt.files.kindPresentation
        FileKind.Document -> Txt.files.kindDocument
        FileKind.Archive -> Txt.files.kindArchive
        FileKind.Other -> Txt.files.kindFile
    }
    val extension = fileName.substringAfterLast('.', "").uppercase()
    return if (extension.isNotEmpty() && extension.length <= 5) "$kind ($extension)" else kind
}

private val wordMimeTypes = setOf(
    "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
    "application/vnd.openxmlformats-officedocument.wordprocessingml.template",
    "application/msword",
    "application/vnd.ms-word",
    "application/vnd.ms-word.document.macroenabled.12",
    "application/vnd.ms-word.template.macroenabled.12",
)

private val wordExtensions = setOf("docx", "docm", "dotx", "dotm", "doc", "dot")

private val excelMimeTypes = setOf(
    "application/vnd.ms-excel",
    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
    "application/vnd.openxmlformats-officedocument.spreadsheetml.template",
    "application/vnd.ms-excel.sheet.macroenabled.12",
    "application/vnd.ms-excel.template.macroenabled.12",
    "application/vnd.ms-excel.sheet.binary.macroenabled.12",
    "application/vnd.oasis.opendocument.spreadsheet",
    "application/vnd.oasis.opendocument.spreadsheet-template",
)

private val excelExtensions = setOf("xlsx", "xlsm", "xltx", "xltm", "xlsb", "xls", "xlt", "xlw", "ods", "ots")

private val powerPointMimeTypes = setOf(
    "application/vnd.ms-powerpoint",
    "application/vnd.openxmlformats-officedocument.presentationml.presentation",
    "application/vnd.openxmlformats-officedocument.presentationml.slideshow",
    "application/vnd.openxmlformats-officedocument.presentationml.template",
    "application/vnd.ms-powerpoint.presentation.macroenabled.12",
    "application/vnd.ms-powerpoint.slideshow.macroenabled.12",
    "application/vnd.ms-powerpoint.template.macroenabled.12",
    "application/vnd.oasis.opendocument.presentation",
    "application/vnd.oasis.opendocument.presentation-template",
)

private val powerPointExtensions = setOf("pptx", "pptm", "ppsx", "ppsm", "potx", "potm", "ppt", "pps", "pot", "odp", "otp")

private val officeMimeByExtension = mapOf(
    "xlsx" to "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
    "xlsm" to "application/vnd.ms-excel.sheet.macroEnabled.12",
    "xltx" to "application/vnd.openxmlformats-officedocument.spreadsheetml.template",
    "xltm" to "application/vnd.ms-excel.template.macroEnabled.12",
    "xls" to "application/vnd.ms-excel",
    "xlt" to "application/vnd.ms-excel",
    "xlw" to "application/vnd.ms-excel",
    "xlsb" to "application/vnd.ms-excel.sheet.binary.macroEnabled.12",
    "ods" to "application/vnd.oasis.opendocument.spreadsheet",
    "ots" to "application/vnd.oasis.opendocument.spreadsheet-template",
    "pptx" to "application/vnd.openxmlformats-officedocument.presentationml.presentation",
    "pptm" to "application/vnd.ms-powerpoint.presentation.macroEnabled.12",
    "ppsx" to "application/vnd.openxmlformats-officedocument.presentationml.slideshow",
    "ppsm" to "application/vnd.ms-powerpoint.slideshow.macroEnabled.12",
    "potx" to "application/vnd.openxmlformats-officedocument.presentationml.template",
    "potm" to "application/vnd.ms-powerpoint.template.macroEnabled.12",
    "ppt" to "application/vnd.ms-powerpoint",
    "pps" to "application/vnd.ms-powerpoint",
    "pot" to "application/vnd.ms-powerpoint",
    "odp" to "application/vnd.oasis.opendocument.presentation",
    "otp" to "application/vnd.oasis.opendocument.presentation-template",
)

/**
 * Dosyayı başka uygulamada açarken bildirilecek tür. Excel ve PowerPoint'te uzantıdan (yüklemede tür çoğu zaman
 * "application/octet-stream" gelir), diğerlerinde kayıtlı türden.
 */
fun mimeTypeForOpening(mimeType: String?, fileName: String): String {
    val ext = fileName.substringAfterLast('.', "").lowercase()
    officeMimeByExtension[ext]?.let { return it }
    val mime = mimeType?.lowercase()?.takeIf { '/' in it && it != "application/octet-stream" }
    return mime ?: "application/octet-stream"
}

/** Başka uygulamaya verilecek kopyanın adı: klasör ayırıcıları ve denetim karakterleri atılır, boşsa "dosya". */
fun fileNameForSharing(name: String): String {
    val clean = name.replace(Regex("[\\\\/:*?\"<>|\\x00-\\x1f]"), "_").trim().trimStart('.')
    return clean.take(120).ifEmpty { "dosya" }
}

/** Uygulamanın içinde gösterilebilen türler. [Document]: RTF, OpenDocument metin ve çizim, EPUB ve MHT. */
enum class PreviewKind { Image, Pdf, Word, Document, Excel, PowerPoint, Text, Video, Audio, None }

private val textMimeTypes = setOf(
    "application/json", "application/xml", "application/javascript", "application/x-yaml",
    "application/yaml", "application/x-sh", "application/sql", "application/x-httpd-php",
)

/** Uygulamanın kendi çözdüğü resim türleri; tür bilgisi gelmese de uzantıdan tanınır. */
private val imageExtensions = setOf(
    "jpg", "jpeg", "jpe", "jfif", "png", "gif", "bmp", "dib", "webp", "heic", "heif", "avif", "tif", "tiff",
    "svg", "svgz", "emf", "wmf", "ico",
)

private val textExtensions = setOf(
    "txt", "md", "csv", "tsv", "json", "xml", "yaml", "yml", "log", "ini", "conf", "properties",
    "html", "htm", "css", "js", "ts", "kt", "kts", "java", "py", "c", "cpp", "h", "cs", "go", "rs",
    "sql", "sh", "bat", "gradle", "toml",
)

/**
 * Dosyanın hangi ön izlemeyle açılacağı. Tür bilinmiyorsa uzantıya bakılır. Excel ve PowerPoint'te uzantı türden önce
 * gelir: Excel türüyle gelen bir .csv düz metin olarak açılır.
 */
fun previewKind(mimeType: String?, fileName: String): PreviewKind {
    val mime = mimeType?.lowercase().orEmpty()
    val ext = fileName.substringAfterLast('.', "").lowercase()
    val kind = fileKind(mime)
    return when {
        kind == FileKind.Image || ext in imageExtensions -> PreviewKind.Image
        kind == FileKind.Pdf || ext == "pdf" -> PreviewKind.Pdf
        mime in wordMimeTypes || ext in wordExtensions -> PreviewKind.Word
        ext in documentExtensions || (ext !in textExtensions && mime in documentMimeTypes) -> PreviewKind.Document
        ext in excelExtensions -> PreviewKind.Excel
        ext in powerPointExtensions -> PreviewKind.PowerPoint
        ext !in textExtensions && mime in excelMimeTypes -> PreviewKind.Excel
        ext !in textExtensions && mime in powerPointMimeTypes -> PreviewKind.PowerPoint
        kind == FileKind.Video -> PreviewKind.Video
        kind == FileKind.Audio -> PreviewKind.Audio
        kind == FileKind.Text || mime in textMimeTypes || ext in textExtensions -> PreviewKind.Text
        else -> PreviewKind.None
    }
}
