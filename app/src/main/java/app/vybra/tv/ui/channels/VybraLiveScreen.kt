/*
 * Vybra TV home — filas temáticas estilo "TV en vivo" (pedido de Mathias,
 * 2026-12-13, según video de referencia). Reemplaza la guía como pantalla
 * principal; la guía sigue existiendo en el código pero ya no es el home.
 *
 * Rendimiento: una sola lectura del catálogo, agrupación temática en memoria
 * (Dispatchers.Default vía remember), LazyColumn de filas + LazyRow de
 * tarjetas (solo se compone lo visible), logos con la caché Coil global
 * (memoria 25% + disco 256 MB) y tamaño fijo de tarjeta para que el layout
 * nunca salte mientras cargan las imágenes.
 */
package app.vybra.tv.ui.channels

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.vybra.tv.R
import app.vybra.tv.core.ServiceLocator
import app.vybra.tv.data.model.Channel
import app.vybra.tv.data.model.StreamKind
import app.vybra.tv.data.model.shownName
import app.vybra.tv.player.PlaybackQueue
import app.vybra.tv.ui.isCompactWidth
import coil.compose.SubcomposeAsyncImage
import coil.request.ImageRequest
import java.text.Normalizer
import kotlinx.coroutines.launch

private val VybraCyan = Color(0xFF22D3EE)
private val VybraViolet = Color(0xFF7047FF)
private val CardBg = Color(0xFF101A3A)
private val CardBgFocused = Color(0xFF16255C)

private data class VybraRow(val title: String, val channels: List<Channel>)

private fun normalizar(texto: String): String =
    Normalizer.normalize(texto.lowercase(), Normalizer.Form.NFD)
        .replace(Regex("\\p{Mn}+"), "")

private fun Channel.nombreNorm(): String = normalizar(shownName)

private fun Channel.contiene(vararg claves: String): Boolean {
    val n = nombreNorm()
    return claves.any { it in n }
}

private val CLAVES_DEPORTES = arrayOf(
    "espn", "tnt sports", "tyc", "fox sports", "dsports", "directv sports",
    "bein", "sports", "deportes", "deportv", "gol tv", "futbol", "liga",
    "champions", "nba", "ufc", "wwe", "motogp", "tenis", "golf", "boxeo",
    "afa play", "liga profesional", "premier league", "laliga", "serie a",
    "bundesliga", "f1", "formula 1",
)

private fun esDeportes(c: Channel): Boolean = c.contiene(*CLAVES_DEPORTES)

/**
 * Agrupa el catálogo en las filas temáticas del video de referencia, en su
 * orden, y después el resto de países en el orden de la lista. Un canal
 * puede aparecer en su fila temática y también en la de su país, igual que
 * en la app del video. Las filas sin canales reales no se muestran
 * (EVENTOS DEL DÍA / AFA PLAY solo si hay canales que encajen de verdad).
 */
/** Orden deportivo: premium primero, después el resto por popularidad. */
private fun rangoDeportes(c: Channel): Int {
    val n = c.nombreNorm()
    return when {
        "espn premium" in n -> 0
        "tnt sports premium" in n -> 1
        "tyc" in n -> 2
        "dsports" in n || "directv sports" in n -> 3
        "fox sports" in n -> 4
        "tnt sports" in n -> 5
        "espn" in n -> 6
        "bein" in n -> 7
        "gol tv" in n || "tigo sports" in n || "win sports" in n ||
            "win+ futbol" in n || "claro sports" in n -> 8
        else -> 9
    }
}

/**
 * Noticias argentinas más populares (las que existan en la lista), para
 * encabezar la fila ARGENTINA. -1 = no es de las populares.
 */
private fun rangoNoticiasAr(c: Channel): Int {
    val n = c.nombreNorm().trim()
    return when {
        n == "tn" || n.startsWith("tn ") || "todo noticias" in n -> 0
        "c5n" in n -> 1
        "a24" in n || "america 24" in n -> 2
        "ln+" in n || "la nacion" in n -> 3
        "cronica" in n -> 4
        "canal 26" in n -> 5
        "net tv" in n -> 6
        "ip noticias" in n || n.startsWith("ip ") -> 7
        else -> -1
    }
}

private fun construirFilas(
    channels: List<Channel>,
    categoryName: Map<String, String>,
): List<VybraRow> {
    // Sin deduplicar: si un canal está repetido (HD/SD u otra señal),
    // quedan todas sus variantes, ordenadas como en la lista.
    val unicos = channels.sortedBy { it.sortIndex }

    fun grupo(c: Channel): String = c.categoryId?.let { categoryName[it] } ?: ""
    fun deGrupo(nombre: String): List<Channel> = unicos.filter { grupo(it) == nombre }

    val deportesArgentina = unicos
        .filter { grupo(it) == "Argentina" && esDeportes(it) }
        .sortedWith(compareBy({ rangoDeportes(it) }, { it.sortIndex }))
    val idsDeportesAr = deportesArgentina.map { it.id }.toSet()

    // ARGENTINA: primero las noticias más populares, después el resto.
    val argentina = deGrupo("Argentina").sortedWith(
        compareBy(
            { c: Channel -> rangoNoticiasAr(c).takeIf { it >= 0 } ?: 99 },
            { it.sortIndex },
        )
    )

    val filas = mutableListOf<VybraRow>()
    fun agregar(titulo: String, lista: List<Channel>) {
        if (lista.isNotEmpty()) filas += VybraRow(titulo, lista)
    }

    agregar("FAVORITOS", unicos.filter { it.favourite })
    agregar(
        "EVENTOS DEL DÍA",
        unicos.filter { it.contiene("evento", "eventos", "ppv") },
    )
    agregar("DEPORTES ARGENTINA", deportesArgentina)
    agregar("AFA PLAY", unicos.filter { it.contiene("afa play") })
    agregar(
        "DEPORTES INTERNACIONALES",
        unicos.filter { esDeportes(it) && it.id !in idsDeportesAr }
            .sortedWith(compareBy({ rangoDeportes(it) }, { it.sortIndex })),
    )
    agregar("ARGENTINA", argentina)
    agregar("CANALES DEL INTERIOR", deGrupo("Argentina Regional"))
    agregar("URUGUAY", deGrupo("Uruguay"))
    agregar("PARAGUAY", deGrupo("Paraguay"))
    agregar(
        "HBO Y UNIVERSAL",
        unicos.filter {
            it.contiene("hbo", "cinemax", "studio universal", "warner") ||
                it.nombreNorm().startsWith("space")
        },
    )
    agregar(
        "CINE Y SERIES",
        unicos.filter {
            it.contiene(
                "cine", "cinema", "movie", "axn", "sony", "paramount", "amc",
                "star channel", "warner", "series", "film & arts", "fx",
            )
        },
    )
    agregar(
        "CULTURALES",
        unicos.filter {
            it.contiene(
                "encuentro", "cultura", "cultural", "history", "nat geo",
                "national geographic", "animal planet", "film & arts", "arte",
                "discovery theater", "discovery world", "discovery science",
                "construir", "educ",
            )
        },
    )
    agregar(
        "INFANTILES",
        unicos.filter {
            it.contiene(
                "kids", "infantil", "cartoon", "disney", "nick", "boomerang",
                "baby", "toon", "pakapaka",
            )
        },
    )

    // Resto de países/géneros en el orden en que vienen en la lista.
    val yaMostrados = setOf("Argentina", "Argentina Regional", "Uruguay", "Paraguay")
    val ordenGrupos = LinkedHashSet<String>()
    unicos.forEach { c -> grupo(c).takeIf { it.isNotBlank() }?.let { ordenGrupos += it } }
    ordenGrupos.filter { it !in yaMostrados }.forEach { nombre ->
        agregar(nombre.uppercase(), deGrupo(nombre))
    }
    return filas
}

@Composable
fun VybraLiveScreen(
    isTelevision: Boolean,
    hasSources: Boolean,
    isSyncing: Boolean,
    onPlayChannel: (Channel) -> Unit,
    onAddSource: () -> Unit,
    onRefresh: () -> Unit,
) {
    val context = LocalContext.current
    val graph = remember { ServiceLocator.get(context) }
    val channels by graph.catalogRepository.observeChannels()
        .collectAsState(initial = emptyList())
    val categories by graph.catalogRepository.observeCategories(StreamKind.LIVE)
        .collectAsState(initial = emptyList())
    val compact = isCompactWidth()
    val scope = rememberCoroutineScope()

    val filas = remember(channels, categories) {
        if (channels.isEmpty()) {
            emptyList()
        } else {
            construirFilas(channels, categories.associate { it.id to it.name })
        }
    }

    val fondo = Brush.verticalGradient(
        colors = listOf(Color(0xFF050B1E), Color(0xFF0A1230), Color(0xFF160B33)),
    )

    Column(Modifier.fillMaxSize().background(fondo)) {
        // Encabezado: logo + TV en vivo + subtítulo (el badge de días lo
        // dibuja MainActivity arriba a la derecha, solo en esta pantalla).
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Image(
                painter = painterResource(R.drawable.vybra_logo),
                contentDescription = "VYBRA TV",
                modifier = Modifier
                    .width(if (compact) 45.dp else 58.dp)
                    .height(if (compact) 34.dp else 44.dp),
            )
            Spacer(Modifier.width(14.dp))
            Column {
                Text(
                    "TV en vivo",
                    color = Color.White,
                    fontSize = if (compact) 22.sp else 30.sp,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    "Elegí un canal para reproducir",
                    color = Color(0xFFB9C4E8),
                    fontSize = if (compact) 13.sp else 16.sp,
                )
            }
        }

        when {
            filas.isEmpty() && (isSyncing || channels.isEmpty() && hasSources) -> {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator(color = VybraCyan)
                        Spacer(Modifier.height(16.dp))
                        Text(
                            "Cargando canales…",
                            color = Color(0xFFB9C4E8),
                            style = MaterialTheme.typography.bodyLarge,
                        )
                    }
                }
            }
            filas.isEmpty() -> {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            "Todavía no hay canales cargados",
                            color = Color.White,
                            style = MaterialTheme.typography.titleLarge,
                        )
                        Spacer(Modifier.height(16.dp))
                        Button(onClick = if (hasSources) onRefresh else onAddSource) {
                            Text(if (hasSources) "Reintentar" else "Configurar")
                        }
                    }
                }
            }
            else -> {
                val primeraTarjeta = remember { FocusRequester() }
                LaunchedEffect(filas.firstOrNull()?.title) {
                    if (isTelevision) runCatching { primeraTarjeta.requestFocus() }
                }
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(if (compact) 14.dp else 20.dp),
                ) {
                    items(filas, key = { it.title }) { fila ->
                        Column {
                            Row(
                                Modifier.fillMaxWidth().padding(horizontal = 20.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    fila.title,
                                    color = Color.White,
                                    fontSize = if (compact) 16.sp else 20.sp,
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = 1.sp,
                                )
                                Spacer(Modifier.width(12.dp))
                                Text(
                                    "${fila.channels.size} canales",
                                    color = Color(0xFF8FA3D9),
                                    fontSize = if (compact) 12.sp else 14.sp,
                                )
                            }
                            Spacer(Modifier.height(10.dp))
                            LazyRow(
                                contentPadding = PaddingValues(horizontal = 20.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                items(fila.channels, key = { "${fila.title}-${it.id}" }) { channel ->
                                    val esPrimera = fila == filas.first() &&
                                        channel == fila.channels.first()
                                    TarjetaCanal(
                                        channel = channel,
                                        compact = compact,
                                        modifier = if (esPrimera) {
                                            Modifier.focusRequester(primeraTarjeta)
                                        } else {
                                            Modifier
                                        },
                                        onClick = {
                                            // Cola para Canal −/+ dentro del reproductor.
                                            PlaybackQueue.items = filas
                                                .flatMap { it.channels }
                                                .distinctBy { it.id }
                                                .map {
                                                    PlaybackQueue.Item(
                                                        it.id, it.shownName, it.logoUrl, it.number,
                                                        it.streamUrl,
                                                    )
                                                }
                                            onPlayChannel(channel)
                                        },
                                        onLongClick = {
                                            scope.launch {
                                                graph.catalogRepository.setChannelFavourite(
                                                    channel.id, !channel.favourite,
                                                )
                                            }
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TarjetaCanal(
    channel: Channel,
    compact: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val escala by animateFloatAsState(
        targetValue = if (focused) 1.06f else 1f,
        label = "escalaTarjeta",
    )
    val forma = RoundedCornerShape(16.dp)
    Column(
        modifier = modifier
            .width(if (compact) 128.dp else 168.dp)
            .height(if (compact) 104.dp else 124.dp)
            .graphicsLayer { scaleX = escala; scaleY = escala }
            .clip(forma)
            .background(if (focused) CardBgFocused else CardBg.copy(alpha = 0.85f))
            .border(
                width = if (focused) 3.dp else 1.dp,
                color = if (focused) VybraCyan else VybraViolet.copy(alpha = 0.35f),
                shape = forma,
            )
            .onFocusChanged { focused = it.isFocused }
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = 10.dp, vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        val context = LocalContext.current
        // Nunca un hueco vacío: sin logo, cargando o con la URL caída se
        // muestra el placeholder VYBRA con las iniciales del canal.
        val altoLogo = if (compact) 44.dp else 56.dp
        if (!channel.logoUrl.isNullOrBlank()) {
            // VYBRA: un logo que falló no queda pegado en iniciales. Coil no
            // cachea los errores como definitivos, pero tampoco reintenta solo:
            // acá se reintenta hasta 2 veces con espera mientras la tarjeta
            // está en pantalla, y al volver a entrar a la fila se intenta de
            // nuevo (el estado se reinicia con la composición).
            var intento by remember(channel.id, channel.logoUrl) { mutableStateOf(0) }
            val scopeLogo = rememberCoroutineScope()
            androidx.compose.runtime.key(channel.id, intento) {
                SubcomposeAsyncImage(
                    model = ImageRequest.Builder(context)
                        .data(channel.logoUrl)
                        // Nítido en TV: la tarjeta mide 168dp y en una TV xhdpi
                        // eso son ~336px; pedir 360x180 evita el logo borroso
                        // sin cargar el PNG de 960px entero en memoria.
                        .size(360, 180)
                        .crossfade(false)
                        .build(),
                    contentDescription = channel.shownName,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.height(altoLogo).fillMaxWidth(),
                    loading = { PlaceholderLogo(channel.shownName, compact) },
                    error = { PlaceholderLogo(channel.shownName, compact) },
                    onError = {
                        if (intento < 2) {
                            scopeLogo.launch {
                                kotlinx.coroutines.delay(if (intento == 0) 3_000 else 8_000)
                                intento++
                            }
                        }
                    },
                )
            }
        } else {
            PlaceholderLogo(channel.shownName, compact)
        }
        Spacer(Modifier.height(8.dp))
        Text(
            channel.shownName,
            color = Color.White,
            fontSize = if (compact) 12.sp else 14.sp,
            fontWeight = if (focused) FontWeight.Bold else FontWeight.Medium,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (channel.favourite) {
            Text("★", color = VybraCyan, fontSize = 12.sp)
        }
    }
}

/** Iniciales del canal para el placeholder: "ESPN Premium HD" -> "EP", "Telefe" -> "TE". */
private fun inicialesCanal(nombre: String): String {
    val limpio = nombre
        .replace(Regex("\\([^)]*\\)"), " ")
        .replace(Regex("(?i)\\b(HD|SD|FHD|UHD|4K|1080p|720p|576p|480p|240p)\\b"), " ")
        .trim()
    val palabras = limpio.split(Regex("\\s+")).filter { it.isNotBlank() }
    return when {
        palabras.isEmpty() -> "TV"
        palabras.size == 1 -> palabras[0].take(2).uppercase()
        else -> (palabras[0].take(1) + palabras[1].take(1)).uppercase()
    }
}

/** Placeholder estilo VYBRA para canales sin logo o con logo caído. */
@Composable
private fun PlaceholderLogo(nombre: String, compact: Boolean) {
    Box(
        modifier = Modifier
            .height(if (compact) 44.dp else 56.dp)
            .width(if (compact) 64.dp else 80.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(
                Brush.linearGradient(
                    listOf(Color(0xFF3B1470), VybraViolet, Color(0xFF155E75)),
                ),
            )
            .border(1.dp, VybraCyan.copy(alpha = 0.55f), RoundedCornerShape(12.dp)),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            inicialesCanal(nombre),
            color = Color.White,
            fontSize = if (compact) 20.sp else 24.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 1.sp,
        )
    }
}
