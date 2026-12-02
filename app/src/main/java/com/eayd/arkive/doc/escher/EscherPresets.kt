package com.eayd.arkive.doc.escher

/** OfficeArt şekil türü numaraları (MSOSPT) → DrawingML hazır geometri adları. */
object EscherPresets {

    private val NAMES: Map<Int, String> = mapOf(
        1 to "rect", 2 to "roundRect", 3 to "ellipse", 4 to "diamond", 5 to "triangle", 6 to "rtTriangle",
        7 to "parallelogram", 8 to "trapezoid", 9 to "hexagon", 10 to "octagon", 11 to "plus", 12 to "star5",
        13 to "rightArrow", 14 to "rightArrow", 15 to "homePlate", 16 to "cube", 17 to "wedgeRoundRectCallout",
        18 to "star16", 19 to "arc", 20 to "line", 21 to "plaque", 22 to "can", 23 to "donut",
        32 to "straightConnector1", 33 to "bentConnector2", 34 to "bentConnector3", 35 to "bentConnector4",
        36 to "bentConnector5", 37 to "curvedConnector2", 38 to "curvedConnector3", 39 to "curvedConnector4",
        40 to "curvedConnector5", 41 to "callout1", 42 to "callout2", 43 to "callout3", 44 to "accentCallout1",
        45 to "accentCallout2", 46 to "accentCallout3", 47 to "borderCallout1", 48 to "borderCallout2",
        49 to "borderCallout3", 50 to "accentBorderCallout1", 51 to "accentBorderCallout2", 52 to "accentBorderCallout3",
        53 to "ribbon", 54 to "ribbon2", 55 to "chevron", 56 to "pentagon", 57 to "noSmoking", 58 to "star8",
        59 to "star16", 60 to "star32", 61 to "wedgeRectCallout", 62 to "wedgeRoundRectCallout", 63 to "wedgeEllipseCallout",
        64 to "wave", 65 to "foldedCorner", 66 to "leftArrow", 67 to "downArrow", 68 to "upArrow", 69 to "leftRightArrow",
        70 to "upDownArrow", 71 to "irregularSeal1", 72 to "irregularSeal2", 73 to "lightningBolt", 74 to "heart",
        75 to "rect", 76 to "quadArrow", 77 to "leftArrowCallout", 78 to "rightArrowCallout", 79 to "upArrowCallout",
        80 to "downArrowCallout", 81 to "leftRightArrowCallout", 82 to "upDownArrowCallout", 83 to "quadArrowCallout",
        84 to "bevel", 85 to "leftBracket", 86 to "rightBracket", 87 to "leftBrace", 88 to "rightBrace",
        89 to "leftUpArrow", 90 to "bentUpArrow", 91 to "bentArrow", 92 to "star24", 93 to "stripedRightArrow",
        94 to "notchedRightArrow", 95 to "blockArc", 96 to "smileyFace", 97 to "verticalScroll", 98 to "horizontalScroll",
        99 to "circularArrow", 101 to "uturnArrow", 102 to "curvedRightArrow", 103 to "curvedLeftArrow",
        104 to "curvedUpArrow", 105 to "curvedDownArrow", 106 to "cloudCallout", 107 to "ellipseRibbon",
        108 to "ellipseRibbon2", 109 to "flowChartProcess", 110 to "flowChartDecision", 111 to "flowChartInputOutput",
        112 to "flowChartPredefinedProcess", 113 to "flowChartInternalStorage", 114 to "flowChartDocument",
        115 to "flowChartMultidocument", 116 to "flowChartTerminator", 117 to "flowChartPreparation",
        118 to "flowChartManualInput", 119 to "flowChartManualOperation", 120 to "flowChartConnector",
        121 to "flowChartPunchedCard", 122 to "flowChartPunchedTape", 123 to "flowChartSummingJunction",
        124 to "flowChartOr", 125 to "flowChartCollate", 126 to "flowChartSort", 127 to "flowChartExtract",
        128 to "flowChartMerge", 129 to "flowChartOfflineStorage", 130 to "flowChartOnlineStorage",
        131 to "flowChartMagneticTape", 132 to "flowChartMagneticDisk", 133 to "flowChartMagneticDrum",
        134 to "flowChartDisplay", 135 to "flowChartDelay", 176 to "flowChartAlternateProcess",
        177 to "flowChartOffpageConnector", 178 to "callout1", 179 to "accentCallout1", 180 to "borderCallout1",
        181 to "accentBorderCallout1", 182 to "leftRightUpArrow", 183 to "sun", 184 to "moon", 185 to "bracketPair",
        186 to "bracePair", 187 to "star4", 188 to "doubleWave", 189 to "actionButtonBlank", 190 to "actionButtonHome",
        191 to "actionButtonHelp", 192 to "actionButtonInformation", 193 to "actionButtonForwardNext",
        194 to "actionButtonBackPrevious", 195 to "actionButtonEnd", 196 to "actionButtonBeginning",
        197 to "actionButtonReturn", 198 to "actionButtonDocument", 199 to "actionButtonSound", 200 to "actionButtonMovie",
        202 to "rect",
    )

    /** Şekil türünün geometri adı; bilinmiyorsa null (dikdörtgen çizilir). */
    fun name(type: Int): String? = NAMES[type]

    /** Ayar değerlerinin (21600 birimli) DrawingML karşılıkları; anlamı aynı olan şekiller için. */
    fun adjust(type: Int, p: EProps, w: Float, h: Float): Map<String, Float> {
        if (type == 19) {
            fun deg(pid: Int, def: Float): Float = ((p.fixed(pid) ?: def) % 360f + 360f) % 360f
            return mapOf("adj1" to deg(0x0147, 270f) * 60_000f, "adj2" to deg(0x0148, 0f) * 60_000f)
        }
        val v = p[0x0147] ?: return emptyMap()
        val lin = v * 100_000f / 21_600f
        return when (type) {
            2, 8, 9, 10, 11, 16, 21, 22, 23, 84 -> mapOf("adj" to lin)
            5 -> mapOf("adj" to lin)
            7 -> {
                val ss = minOf(w, h)
                if (ss <= 0f) emptyMap() else mapOf("adj" to v / 21_600f * w / ss * 100_000f)
            }
            65 -> mapOf("adj" to (21_600 - v) * 100_000f / 21_600f)
            else -> emptyMap()
        }
    }
}
