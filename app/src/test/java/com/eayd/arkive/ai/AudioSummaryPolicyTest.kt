package com.eayd.arkive.ai

import com.eayd.arkive.data.PlanPolicy
import com.eayd.arkive.i18n.TrStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Ses dosyaları özetlenebilir ama yalnızca sunucuda. */
class AudioSummaryPolicyTest {

    @Test
    fun `ses dosyalari uzantidan ve turden taninir`() {
        for (name in listOf("ders.mp3", "Ses 001.M4A", "AUD-20261224-WA0003.opus", "kayit.ogg", "a.wav", "b.flac", "c.amr", "d.aac")) {
            assertEquals(name, SummarizableKind.Audio, AiPolicy.kindOf("application/octet-stream", name))
        }
        assertEquals(SummarizableKind.Audio, AiPolicy.kindOf("audio/mp4", "kayit"))
        assertEquals(SummarizableKind.Audio, AiPolicy.kindOf("application/ogg", "kayit"))
    }

    @Test
    fun `konusma icermeyen ses turleri ve videolar ozetlenmez`() {
        assertNull(AiPolicy.kindOf("audio/midi", "melodi"))
        assertNull(AiPolicy.kindOf("audio/x-mpegurl", "liste.m3u8"))
        assertNull(AiPolicy.kindOf("video/mp4", "film.mp4"))
        assertEquals(SummarizableKind.Text, AiPolicy.kindOf("audio/mpeg", "notlar.txt"))
    }

    @Test
    fun `ses kucuk olsa da telefonda ozetlenmez`() {
        val audio = SummarizableKind.Audio
        assertEquals(LocalRejection.ServerOnlyAudio, AiPolicy.localPrecheck(1_000, audio))
        assertEquals(LocalRejection.ServerOnlyAudio, AiPolicy.localPrecheck(AiPolicy.LOCAL_MAX_BYTES + 1, audio))
        assertEquals(SummaryRoute.Cloud, AiPolicy.route(AiMode.Hybrid, modelReady = true, sizeBytes = 1_000, kind = audio))
        assertEquals(SummaryRoute.Cloud, AiPolicy.route(AiMode.Cloud, modelReady = true, sizeBytes = 1_000, kind = audio))
        assertEquals(SummaryRoute.PhoneOnly, AiPolicy.route(AiMode.Local, modelReady = true, sizeBytes = 1_000, kind = audio))
        for (mode in AiMode.entries) assertFalse(mode.name, AiPolicy.wantsModel(mode, 1_000, audio))
    }

    @Test
    fun `belgelerin yolu degismez`() {
        val pdf = SummarizableKind.Pdf
        assertNull(AiPolicy.localPrecheck(1_000, pdf))
        assertEquals(SummaryRoute.PhoneThenCloud, AiPolicy.route(AiMode.Hybrid, modelReady = true, sizeBytes = 1_000, kind = pdf))
        assertTrue(AiPolicy.wantsModel(AiMode.Local, 1_000, pdf))
    }

    @Test
    fun `ucretsiz planda neden Plus gerektigi anlatilir`() {
        val message = PlanPolicy.needsCloudMessage("ders.m4a", LocalRejection.ServerOnlyAudio.message)
        assertTrue(message, TrStrings.ai.rejectAudio in message && "Plus" in message && "Ses kayıtları" in message)
    }
}
