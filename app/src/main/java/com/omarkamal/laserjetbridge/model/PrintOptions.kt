package com.omarkamal.laserjetbridge.model

import org.json.JSONObject

enum class PaperSize(
    val label: String,
    val pclCode: Int,
    val widthInches: Double,
    val heightInches: Double
) {
    A4("A4 (210 × 297 mm)", 26, 8.27, 11.69),
    LETTER("Letter (8.5 × 11 in)", 2, 8.5, 11.0),
    LEGAL("Legal (8.5 × 14 in)", 3, 8.5, 14.0),
    A5("A5 (148 × 210 mm)", 25, 5.83, 8.27)
}

enum class Orientation(val label: String) {
    PORTRAIT("عمودي (Portrait)"),
    LANDSCAPE("أفقي (Landscape)")
}

enum class FitMode(val label: String) {
    FIT_PAGE("ملاءمة الصفحة"),
    ACTUAL_SIZE("الحجم الأصلي")
}

enum class ContrastMode(val label: String, val thresholdOffset: Int) {
    LIGHT("فاتح (توفير حبر)", 30),
    NORMAL("عادي (متوازن)", 0),
    DARK("داكن (أوضح للنصوص)", -35)
}

data class PrintOptions(
    val paperSize: PaperSize = PaperSize.A4,
    val orientation: Orientation = Orientation.PORTRAIT,
    val dpi: Int = 300,
    val copies: Int = 1,
    val pageRange: String = "",
    val fitMode: FitMode = FitMode.FIT_PAGE,
    val contrast: ContrastMode = ContrastMode.NORMAL,
    val dithering: Boolean = true
) {
    fun toJson(): String {
        return JSONObject().apply {
            put("paperSize", paperSize.name)
            put("orientation", orientation.name)
            put("dpi", dpi)
            put("copies", copies.coerceIn(1, 99))
            put("pageRange", pageRange.trim())
            put("fitMode", fitMode.name)
            put("contrast", contrast.name)
            put("dithering", dithering)
        }.toString()
    }

    companion object {
        fun fromJson(raw: String?): PrintOptions {
            if (raw.isNullOrBlank()) return PrintOptions()
            return try {
                val obj = JSONObject(raw)
                PrintOptions(
                    paperSize = PaperSize.values().firstOrNull { it.name == obj.optString("paperSize") } ?: PaperSize.A4,
                    orientation = Orientation.values().firstOrNull { it.name == obj.optString("orientation") } ?: Orientation.PORTRAIT,
                    dpi = if (obj.optInt("dpi", 300) == 600) 600 else 300,
                    copies = obj.optInt("copies", 1).coerceIn(1, 99),
                    pageRange = obj.optString("pageRange", ""),
                    fitMode = FitMode.values().firstOrNull { it.name == obj.optString("fitMode") } ?: FitMode.FIT_PAGE,
                    contrast = ContrastMode.values().firstOrNull { it.name == obj.optString("contrast") } ?: ContrastMode.NORMAL,
                    dithering = obj.optBoolean("dithering", true)
                )
            } catch (_: Exception) {
                PrintOptions()
            }
        }
    }
}
