package com.eayd.arkive.ai

import com.eayd.arkive.i18n.Txt

/** Telefonda açılan belgenin metni ve ölçüleri. */
class ReadDocument(val text: String, val stats: DocumentStats)

/** Dosya telefonda açılamadı (bozuk ya da desteklenmiyor). Ağ hatası değildir. */
class UnreadableDocumentException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** Dosya parolalı. [wrong] verilen parolanın yanlış olduğunu söyler. */
class PasswordException(val wrong: Boolean) : Exception(if (wrong) Txt.docs.wrongPassword else Txt.docs.passwordProtected)
