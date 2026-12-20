package app.vybra.tv

import app.vybra.tv.data.parser.M3uParser
import app.vybra.tv.player.SignalQualityPolicy
import app.vybra.tv.player.VybraFailover
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * VYBRA: señales suplentes (`vybra-backup`). La principal de estos tests es
 * inválida a propósito y la suplente es una URL pública real de la lista
 * actual (TyC Sports vía Amagi): el orden de prueba tiene que ser
 * principal → suplente, sin acción del cliente, y agotadas las señales el
 * canal se declara caído.
 */
class VybraFailoverTest {

    private val suplenteValida =
        "https://amg26268-amg26268c14-freelivesports-emea-10267.playouts.now.amagi.tv/" +
            "ts-us-e2-n2/playlist/amg26268-sportsstudio-tycsports-freelivesportsemea/playlist.m3u8"

    @Test
    fun `principal invalida pasa sola a la suplente valida de la lista`() {
        val failover = VybraFailover(
            primaryUrl = "https://principal-invalida.example/canal.m3u8",
            backupUrls = listOf(suplenteValida),
        )

        assertThat(failover.currentUrl).isEqualTo("https://principal-invalida.example/canal.m3u8")
        assertThat(failover.isOnBackup).isFalse()
        assertThat(failover.hasNext).isTrue()

        // La principal falla al abrir (o se corta): se prueba la suplente.
        assertThat(failover.advance()).isEqualTo(suplenteValida)
        assertThat(failover.currentUrl).isEqualTo(suplenteValida)
        assertThat(failover.isOnBackup).isTrue()

        // Sin más suplentes, el canal se declara caído.
        assertThat(failover.hasNext).isFalse()
        assertThat(failover.advance()).isNull()
    }

    @Test
    fun `las suplentes se prueban en orden y el reintento vuelve a la principal`() {
        val failover = VybraFailover(
            primaryUrl = "https://principal.example/a.m3u8",
            backupUrls = listOf("https://suplente1.example/a.m3u8", "https://suplente2.example/a.m3u8"),
        )

        assertThat(failover.advance()).isEqualTo("https://suplente1.example/a.m3u8")
        assertThat(failover.advance()).isEqualTo("https://suplente2.example/a.m3u8")
        assertThat(failover.advance()).isNull()

        failover.reset()
        assertThat(failover.currentUrl).isEqualTo("https://principal.example/a.m3u8")
        assertThat(failover.isOnBackup).isFalse()
    }

    @Test
    fun `sin suplentes no hay avance y los duplicados se descartan`() {
        val sinSuplentes = VybraFailover("https://principal.example/a.m3u8", emptyList())
        assertThat(sinSuplentes.hasNext).isFalse()
        assertThat(sinSuplentes.advance()).isNull()

        val conDuplicados = VybraFailover(
            "https://principal.example/a.m3u8",
            listOf("https://principal.example/a.m3u8", " ", "https://suplente.example/a.m3u8"),
        )
        assertThat(conDuplicados.candidates).containsExactly(
            "https://principal.example/a.m3u8",
            "https://suplente.example/a.m3u8",
        ).inOrder()
    }

    @Test
    fun `el parser lee vybra-backup y lo guarda en el canal`() {
        val playlist = """
            #EXTM3U
            #EXTINF:-1 tvg-id="TyCSports.ar" group-title="Argentina" vybra-backup="$suplenteValida|https://suplente2.example/tyc.m3u8",TyC Sports
            https://principal-invalida.example/tyc.m3u8
            #EXTINF:-1 tvg-id="sin-suplente" group-title="Argentina",Canal Normal
            https://principal.example/normal.m3u8
        """.trimIndent()

        val channels = M3uParser.parse(playlist, sourceId = 1).channels

        assertThat(channels).hasSize(2)
        assertThat(channels[0].streamUrl).isEqualTo("https://principal-invalida.example/tyc.m3u8")
        assertThat(channels[0].backupList).containsExactly(
            suplenteValida,
            "https://suplente2.example/tyc.m3u8",
        ).inOrder()
        assertThat(channels[1].backupList).isEmpty()
        assertThat(channels[1].backupUrls).isNull()
    }

    @Test
    fun `el parser tambien acepta vybra-backup numerado`() {
        val playlist = """
            #EXTM3U
            #EXTINF:-1 group-title="Argentina" vybra-backup-1="https://suplente1.example/a.m3u8" vybra-backup-2="https://suplente2.example/a.m3u8",Canal
            https://principal.example/a.m3u8
        """.trimIndent()

        val channel = M3uParser.parse(playlist, sourceId = 1).channels.single()

        assertThat(channel.backupList).containsExactly(
            "https://suplente1.example/a.m3u8",
            "https://suplente2.example/a.m3u8",
        ).inOrder()
    }

    @Test
    fun `la cadena prueba principal y todas las suplentes en orden`() {
        val failover = VybraFailover(
            primaryUrl = "https://principal.example/a.m3u8",
            backupUrls = listOf(
                "https://suplente1.example/a.m3u8",
                "https://suplente2.example/a.m3u8",
                "https://suplente3.example/a.m3u8",
            ),
        )
        assertThat(failover.candidates).containsExactly(
            "https://principal.example/a.m3u8",
            "https://suplente1.example/a.m3u8",
            "https://suplente2.example/a.m3u8",
            "https://suplente3.example/a.m3u8",
        ).inOrder()
        assertThat(failover.advance()).isEqualTo("https://suplente1.example/a.m3u8")
        assertThat(failover.advance()).isEqualTo("https://suplente2.example/a.m3u8")
        assertThat(failover.advance()).isEqualTo("https://suplente3.example/a.m3u8")
        assertThat(failover.advance()).isNull()
    }

    @Test
    fun `sin audio usable salta a la suplente si queda alguna`() {
        // Video sin audio + suplente disponible -> avanzar.
        assertThat(SignalQualityPolicy.shouldAdvance(
            isLive = true, hasNextBackup = true,
            hasUsableVideo = true, hasUsableAudio = false,
            audioDisabledByUser = false,
        )).isTrue()
        // Audio sin video (pantalla negra) + suplente -> avanzar.
        assertThat(SignalQualityPolicy.shouldAdvance(
            isLive = true, hasNextBackup = true,
            hasUsableVideo = false, hasUsableAudio = true,
            audioDisabledByUser = false,
        )).isTrue()
        // Con imagen y sonido -> quedarse.
        assertThat(SignalQualityPolicy.shouldAdvance(
            isLive = true, hasNextBackup = true,
            hasUsableVideo = true, hasUsableAudio = true,
            audioDisabledByUser = false,
        )).isFalse()
        // Última señal de la cadena: no hay a dónde saltar.
        assertThat(SignalQualityPolicy.shouldAdvance(
            isLive = true, hasNextBackup = false,
            hasUsableVideo = true, hasUsableAudio = false,
            audioDisabledByUser = false,
        )).isFalse()
        // El cliente apagó el audio a propósito -> no tocar.
        assertThat(SignalQualityPolicy.shouldAdvance(
            isLive = true, hasNextBackup = true,
            hasUsableVideo = true, hasUsableAudio = false,
            audioDisabledByUser = true,
        )).isFalse()
    }
}
