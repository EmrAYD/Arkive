package com.eayd.arkive.data

import androidx.core.content.FileProvider

/**
 * Telefondaki dosyaları başka uygulamalara geçici okuma izniyle veren sağlayıcı. AndroidManifest.xml'de
 * "${applicationId}.files" yetkisiyle tanımlanır; paylaşılabilen klasörler res/xml/arkive_files.xml'dedir.
 */
class ArkiveFileProvider : FileProvider()
