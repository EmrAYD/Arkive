package com.eayd.arkive.doc

import com.eayd.arkive.i18n.Txt

/** Belge parolalı. [wrong] verilen parolanın yanlış olduğunu söyler. */
class DocPasswordException(val wrong: Boolean) : Exception(if (wrong) Txt.docs.wrongPassword else Txt.docs.passwordProtected)
