package com.eayd.arkive.doc.android

import android.content.Context
import android.content.res.AssetManager
import android.graphics.Typeface
import com.eayd.arkive.doc.font.FontBook
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/** Gömülü fontlar (assets/fonts): ölçüler için [FontBook]'a, çizim için [Typeface] olarak verilir. */
object AndroidFonts {
    private val typefaces = ConcurrentHashMap<String, Typeface>()

    @Volatile
    private var assets: AssetManager? = null

    /** İlk çağrıda font kitabını kurar; sonraki çağrılar bir şey yapmaz. */
    fun ensure(context: Context) {
        if (assets != null) return
        synchronized(this) {
            if (assets != null) return
            val manager = context.applicationContext.assets
            FontBook.current = FontBook { id ->
                try {
                    manager.open("fonts/$id.ttf").use { it.readBytes() }
                } catch (e: IOException) {
                    null
                }
            }
            assets = manager
        }
    }

    /** [id] yüzünün Typeface'i; bulunamazsa sistemin yazı tipi. */
    fun typeface(id: String): Typeface {
        typefaces[id]?.let { return it }
        val manager = assets ?: return Typeface.DEFAULT
        val face = try {
            Typeface.createFromAsset(manager, "fonts/$id.ttf")
        } catch (e: RuntimeException) {
            val bold = id.contains("Bold")
            val italic = id.contains("Italic")
            val family = when {
                id.startsWith("LiberationSerif") || id.startsWith("Caladea") -> Typeface.SERIF
                id.startsWith("LiberationMono") -> Typeface.MONOSPACE
                else -> Typeface.SANS_SERIF
            }
            Typeface.create(family, (if (bold) Typeface.BOLD else 0) or (if (italic) Typeface.ITALIC else 0))
        }
        typefaces[id] = face
        return face
    }
}
