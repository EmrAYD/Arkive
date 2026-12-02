package com.eayd.arkive.doc.xml

/** XHTML belgelerinde sık geçen HTML karakter adları. */
internal object HtmlEntities {
    private val TABLE: Map<String, Int> = buildMap {
        put("nbsp", 0xA0); put("iexcl", 0xA1); put("cent", 0xA2); put("pound", 0xA3); put("curren", 0xA4)
        put("yen", 0xA5); put("brvbar", 0xA6); put("sect", 0xA7); put("uml", 0xA8); put("copy", 0xA9)
        put("ordf", 0xAA); put("laquo", 0xAB); put("not", 0xAC); put("shy", 0xAD); put("reg", 0xAE)
        put("macr", 0xAF); put("deg", 0xB0); put("plusmn", 0xB1); put("sup2", 0xB2); put("sup3", 0xB3)
        put("acute", 0xB4); put("micro", 0xB5); put("para", 0xB6); put("middot", 0xB7); put("cedil", 0xB8)
        put("sup1", 0xB9); put("ordm", 0xBA); put("raquo", 0xBB); put("frac14", 0xBC); put("frac12", 0xBD)
        put("frac34", 0xBE); put("iquest", 0xBF); put("times", 0xD7); put("divide", 0xF7); put("szlig", 0xDF)
        val letters = listOf(
            "Agrave" to 0xC0, "Aacute" to 0xC1, "Acirc" to 0xC2, "Atilde" to 0xC3, "Auml" to 0xC4, "Aring" to 0xC5,
            "AElig" to 0xC6, "Ccedil" to 0xC7, "Egrave" to 0xC8, "Eacute" to 0xC9, "Ecirc" to 0xCA, "Euml" to 0xCB,
            "Igrave" to 0xCC, "Iacute" to 0xCD, "Icirc" to 0xCE, "Iuml" to 0xCF, "ETH" to 0xD0, "Ntilde" to 0xD1,
            "Ograve" to 0xD2, "Oacute" to 0xD3, "Ocirc" to 0xD4, "Otilde" to 0xD5, "Ouml" to 0xD6, "Oslash" to 0xD8,
            "Ugrave" to 0xD9, "Uacute" to 0xDA, "Ucirc" to 0xDB, "Uuml" to 0xDC, "Yacute" to 0xDD, "THORN" to 0xDE,
        )
        for ((n, c) in letters) {
            put(n, c)
            put(n.replaceFirstChar { it.lowercase() }.let { if (n == "AElig") "aelig" else if (n == "ETH") "eth" else if (n == "THORN") "thorn" else it }, c + 0x20)
        }
        put("yuml", 0xFF); put("OElig", 0x152); put("oelig", 0x153); put("Scaron", 0x160); put("scaron", 0x161)
        put("Yuml", 0x178); put("fnof", 0x192); put("circ", 0x2C6); put("tilde", 0x2DC)
        put("ensp", 0x2002); put("emsp", 0x2003); put("thinsp", 0x2009); put("zwnj", 0x200C); put("zwj", 0x200D)
        put("lrm", 0x200E); put("rlm", 0x200F); put("ndash", 0x2013); put("mdash", 0x2014); put("lsquo", 0x2018)
        put("rsquo", 0x2019); put("sbquo", 0x201A); put("ldquo", 0x201C); put("rdquo", 0x201D); put("bdquo", 0x201E)
        put("dagger", 0x2020); put("Dagger", 0x2021); put("bull", 0x2022); put("hellip", 0x2026); put("permil", 0x2030)
        put("prime", 0x2032); put("Prime", 0x2033); put("lsaquo", 0x2039); put("rsaquo", 0x203A); put("oline", 0x203E)
        put("euro", 0x20AC); put("trade", 0x2122); put("larr", 0x2190); put("uarr", 0x2191); put("rarr", 0x2192)
        put("darr", 0x2193); put("harr", 0x2194); put("lArr", 0x21D0); put("rArr", 0x21D2); put("hArr", 0x21D4)
        put("minus", 0x2212); put("le", 0x2264); put("ge", 0x2265); put("ne", 0x2260); put("asymp", 0x2248)
        put("infin", 0x221E); put("sum", 0x2211); put("prod", 0x220F); put("radic", 0x221A); put("loz", 0x25CA)
        put("spades", 0x2660); put("clubs", 0x2663); put("hearts", 0x2665); put("diams", 0x2666)
        val greek = "Alpha Beta Gamma Delta Epsilon Zeta Eta Theta Iota Kappa Lambda Mu Nu Xi Omicron Pi Rho".split(' ')
        greek.forEachIndexed { i, n -> put(n, 0x391 + i); put(n.lowercase(), 0x3B1 + i) }
        val greek2 = "Sigma Tau Upsilon Phi Chi Psi Omega".split(' ')
        greek2.forEachIndexed { i, n -> put(n, 0x3A3 + i); put(n.lowercase(), 0x3C3 + i) }
        put("sigmaf", 0x3C2)
    }

    fun lookup(name: String): String? = TABLE[name]?.let { String(Character.toChars(it)) }
}
