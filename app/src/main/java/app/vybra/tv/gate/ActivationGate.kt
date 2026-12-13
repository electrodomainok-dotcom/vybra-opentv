package app.vybra.tv.gate

// ============================================================
// VYBRA TV (base Vybra TV) — Puerta de activación por código.
// Mismo sistema que el resto del pack VYBRA: Supabase, RPC
// validar_codigo_app con p_app = 'iptv', código de 8 dígitos
// del panel de Mathias. La revalidación cada 60 s vive en
// MainActivity: si el código vence o se da de baja desde el
// panel, se vuelve a esta pantalla. La lista de canales sale
// de tvplay_config (misma URL que la app anterior), así que
// actualizar la lista no requiere recompilar.
// ============================================================

import android.content.Context
import android.provider.Settings
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import app.vybra.tv.R
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

private val VybraBackground = Color(0xFF0A0618)
private val VybraViolet = Color(0xFF9D2CFF)
private val VybraCyan = Color(0xFF22D3EE)
private val VybraTextMuted = Color(0xFFB9AED6)
private val VybraError = Color(0xFFFFB3B3)

private const val SUPABASE_URL = "https://kvthbonhaamxmfqmeemi.supabase.co"
private const val SUPABASE_ANON_KEY = "eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.eyJpc3MiOiJzdXBhYmFzZSIsInJlZiI6Imt2dGhib25oYWFteG1mcW1lZW1pIiwicm9sZSI6ImFub24iLCJpYXQiOjE3OTY2MTQ3MzIsImV4cCI6MjExMjE5MDczMn0.KG6LqYx2YyLzoscX0pWrCy4I9Roi2UpaLVE_jmBF2PE"
private const val APP_ID = "iptv"

const val PREFS_ACTIVACION = "activacion"
const val KEY_CODIGO = "codigo_guardado"
private const val KEY_DEVICE_FALLBACK = "device_fallback"
const val REVALIDAR_CADA_MS = 60_000L

const val PLAYLIST_URL_POR_DEFECTO =
    "https://raw.githubusercontent.com/electrodomainok-dotcom/vybra-tvplay/refs/heads/tvplay/listas/lista-combinada.m3u"

/**
 * Identidad del dispositivo ante el panel: el ANDROID_ID crudo, sin mezclar
 * paquete ni nombre de app.
 *
 * Desde Android 8 el ANDROID_ID es único por combinación de clave de firma +
 * usuario + dispositivo — NO depende del applicationId. Como Vybra TV sigue
 * firmada con la clave estable VYBRA, cambiar el paquete a com.vybra.tv NO
 * cambia este id: el panel reconoce el mismo dispositivo y no consume un
 * cupo nuevo de los 4 por app. Por eso acá no hay que "mejorar" el id con
 * hashes propios: cualquier derivación nueva sí registraría otro dispositivo.
 *
 * Solo si el equipo devuelve ANDROID_ID vacío/nulo o el valor roto conocido
 * de algunos Android viejos se genera un UUID guardado en preferencias; ese
 * caso hoy compartiría el id "sin-id" entre todos los clientes.
 */
fun deviceId(context: Context): String {
    val androidId = Settings.Secure.getString(
        context.contentResolver,
        Settings.Secure.ANDROID_ID,
    )?.trim()
    if (!androidId.isNullOrEmpty() && androidId != "9774d56d682e549c") return androidId
    val prefs = context.getSharedPreferences(PREFS_ACTIVACION, Context.MODE_PRIVATE)
    prefs.getString(KEY_DEVICE_FALLBACK, null)?.let { return it }
    val generado = "vybra-" + java.util.UUID.randomUUID().toString()
    prefs.edit().putString(KEY_DEVICE_FALLBACK, generado).apply()
    return generado
}


/** Nombre legible del equipo para el panel: marca, modelo y Android. */
fun deviceNombre(): String {
    val marca = android.os.Build.MANUFACTURER?.trim().orEmpty()
    val modelo = android.os.Build.MODEL?.trim().orEmpty()
    val base = when {
        modelo.isEmpty() -> marca
        marca.isEmpty() || modelo.startsWith(marca, ignoreCase = true) -> modelo
        else -> "$marca $modelo"
    }.replaceFirstChar { it.uppercase() }
    val android = android.os.Build.VERSION.RELEASE?.trim().orEmpty()
    return if (android.isEmpty()) base else "$base · Android $android"
}

fun codigoGuardado(context: Context): String? =
    context.getSharedPreferences(PREFS_ACTIVACION, Context.MODE_PRIVATE)
        .getString(KEY_CODIGO, null)?.ifBlank { null }

fun guardarCodigo(context: Context, codigo: String?) {
    val edit = context.getSharedPreferences(PREFS_ACTIVACION, Context.MODE_PRIVATE).edit()
    if (codigo == null) edit.remove(KEY_CODIGO) else edit.putString(KEY_CODIGO, codigo)
    edit.apply()
}

/** Devuelve: ok | no_existe | vencido | desactivado | otro_dispositivo | sin_conexion */
suspend fun validarCodigo(context: Context, codigo: String): String =
    withContext(Dispatchers.IO) {
        try {
            val url = URL("$SUPABASE_URL/rest/v1/rpc/validar_codigo_app")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 10_000
                readTimeout = 10_000
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("apikey", SUPABASE_ANON_KEY)
                setRequestProperty("Authorization", "Bearer $SUPABASE_ANON_KEY")
            }
            val body = JSONObject()
                .put("p_codigo", codigo)
                .put("p_device", deviceId(context))
                .put("p_app", APP_ID)
                .put("p_nombre", deviceNombre())
                .toString()
            conn.outputStream.use { it.write(body.toByteArray()) }
            if (conn.responseCode !in 200..299) return@withContext "sin_conexion"
            conn.inputStream.bufferedReader().readText().trim().trim('"')
        } catch (e: Throwable) {
            "sin_conexion"
        }
    }

/** Días y horas que le quedan al código (RPC estado_codigo_app); null si no se sabe. */
suspend fun obtenerDiasRestantes(codigo: String): Pair<Int, Int>? =
    withContext(Dispatchers.IO) {
        try {
            val url = URL("$SUPABASE_URL/rest/v1/rpc/estado_codigo_app")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 10_000
                readTimeout = 10_000
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("apikey", SUPABASE_ANON_KEY)
                setRequestProperty("Authorization", "Bearer $SUPABASE_ANON_KEY")
            }
            val body = JSONObject().put("p_codigo", codigo).toString()
            conn.outputStream.use { it.write(body.toByteArray()) }
            if (conn.responseCode !in 200..299) return@withContext null
            val json = JSONObject(conn.inputStream.bufferedReader().readText())
            if (!json.has("dias_restantes")) return@withContext null
            json.optInt("dias_restantes") to json.optInt("horas_restantes")
        } catch (e: Throwable) {
            null
        }
    }

/** URL de la playlist que manda el panel (tvplay_config.playlist_url). */
suspend fun obtenerPlaylistUrlRemota(): String =
    withContext(Dispatchers.IO) {
        try {
            val url = URL("$SUPABASE_URL/rest/v1/tvplay_config?clave=eq.playlist_url&select=valor")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 10_000
                readTimeout = 10_000
                setRequestProperty("apikey", SUPABASE_ANON_KEY)
                setRequestProperty("Authorization", "Bearer $SUPABASE_ANON_KEY")
            }
            if (conn.responseCode !in 200..299) return@withContext PLAYLIST_URL_POR_DEFECTO
            val filas = JSONArray(conn.inputStream.bufferedReader().readText())
            val valor = if (filas.length() > 0) filas.getJSONObject(0).optString("valor").trim() else ""
            if (valor.startsWith("http://") || valor.startsWith("https://")) valor
            else PLAYLIST_URL_POR_DEFECTO
        } catch (e: Throwable) {
            PLAYLIST_URL_POR_DEFECTO
        }
    }

fun esRechazo(resultado: String): Boolean =
    resultado == "vencido" || resultado == "desactivado" ||
        resultado == "otro_dispositivo" || resultado == "no_existe"

fun mensajePara(resultado: String): String = when (resultado) {
    "no_existe" -> "Ese código no existe. Revisá que esté bien escrito."
    "vencido" -> "Tu código venció. Comunicate con tu proveedor para renovarlo."
    "desactivado" -> "Este código está desactivado. Comunicate con tu proveedor."
    "otro_dispositivo" -> "Este código ya alcanzó el máximo de 4 dispositivos en esta app."
    else -> "No se pudo validar. Revisá tu conexión e intentá de nuevo."
}

/** Pantalla breve mientras se revalida el código guardado al abrir. */
@Composable
fun VerificandoCodigoScreen() {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(VybraBackground, Color(0xFF2E0A52), VybraBackground)
                )
            )
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Image(
            painter = painterResource(R.drawable.vybra_logo),
            contentDescription = "VYBRA",
            contentScale = ContentScale.Fit,
            modifier = Modifier.width(150.dp).height(112.dp)
        )
        Text(
            "VYBRA",
            color = Color.White,
            fontSize = 44.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 4.sp
        )
        Text(
            "TV",
            color = Color(0xFFB79CFF),
            fontSize = 15.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 6.sp,
            modifier = Modifier.padding(top = 4.dp)
        )
        CircularProgressIndicator(
            color = VybraViolet,
            modifier = Modifier.padding(top = 28.dp)
        )
        Text(
            "Verificando tu código…",
            color = VybraTextMuted,
            fontSize = 15.sp,
            modifier = Modifier.padding(top = 14.dp)
        )
    }
}

@Composable
fun ActivationGateScreen(errorExterno: String = "", onActivado: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var codigo by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    var validando by remember { mutableStateOf(false) }
    val focoCodigo = remember { FocusRequester() }

    LaunchedEffect(errorExterno) {
        if (errorExterno.isNotBlank()) error = errorExterno
    }
    LaunchedEffect(Unit) {
        runCatching { focoCodigo.requestFocus() }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(VybraBackground, Color(0xFF2E0A52), VybraBackground)
                )
            )
            .padding(28.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Column(
            modifier = Modifier.widthIn(max = 520.dp).fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Image(
                painter = painterResource(R.drawable.vybra_logo),
                contentDescription = "VYBRA",
                contentScale = ContentScale.Fit,
                modifier = Modifier.width(150.dp).height(112.dp)
            )
            Text(
                "VYBRA",
                color = Color.White,
                fontSize = 44.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 4.sp,
                textAlign = TextAlign.Center
            )
            Text(
                "TV",
                color = Color(0xFFB79CFF),
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 6.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 4.dp)
            )
            Text(
                "Acceso VYBRA TV",
                color = Color.White,
                fontSize = 24.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 28.dp)
            )
            Text(
                "Tu televisión. Sin límites.",
                color = Color(0xFFB79CFF),
                fontSize = 15.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 6.dp)
            )
            Text(
                "Ingresá tu código de acceso de 8 dígitos para continuar.",
                color = Color(0xFFE6DCFF),
                fontSize = 16.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 22.dp, bottom = 24.dp)
            )
            OutlinedTextField(
                value = codigo,
                onValueChange = { nuevo ->
                    codigo = nuevo.filter { it.isDigit() }.take(8)
                    error = ""
                },
                label = { Text("Código de 8 dígitos") },
                singleLine = true,
                enabled = !validando,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                textStyle = TextStyle(
                    fontSize = 24.sp,
                    letterSpacing = 6.sp,
                    textAlign = TextAlign.Center
                ),
                shape = RoundedCornerShape(14.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = Color(0xFF7B1FE0),
                    unfocusedBorderColor = Color(0xFF7B1FE0),
                    focusedContainerColor = Color(0xFF241243),
                    unfocusedContainerColor = Color(0xFF241243),
                    cursorColor = Color(0xFFB79CFF),
                    focusedTextColor = Color.White,
                    unfocusedTextColor = Color.White,
                    focusedLabelColor = Color(0xFFB79CFF),
                    unfocusedLabelColor = Color(0xFF9687BE)
                ),
                modifier = Modifier.fillMaxWidth().focusRequester(focoCodigo)
            )
            if (error.isNotEmpty()) {
                Text(
                    text = error,
                    color = VybraError,
                    fontSize = 15.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 14.dp)
                )
            }
            Button(
                onClick = {
                    if (codigo.length != 8) {
                        error = "El código tiene 8 dígitos: completalo para ingresar."
                        return@Button
                    }
                    validando = true
                    error = ""
                    scope.launch {
                        val resultado = validarCodigo(context, codigo)
                        validando = false
                        if (resultado == "ok") {
                            onActivado(codigo)
                        } else {
                            error = mensajePara(resultado)
                        }
                    }
                },
                enabled = codigo.length == 8 && !validando,
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = Color(0xFF7B1FE0),
                    contentColor = Color.White
                ),
                modifier = Modifier.fillMaxWidth().padding(top = 20.dp).height(54.dp)
            ) {
                if (validando) {
                    CircularProgressIndicator(
                        color = Color.White,
                        modifier = Modifier.height(22.dp).padding(end = 10.dp)
                    )
                    Text("Validando…", fontSize = 17.sp, fontWeight = FontWeight.Bold)
                } else {
                    Text("INGRESAR", fontSize = 17.sp, fontWeight = FontWeight.Bold)
                }
            }
            Text(
                "Acceso seguro · VYBRA",
                color = Color(0xFF9687BE),
                fontSize = 13.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 18.dp)
            )
        }
    }
}

/** Cartelito con los días que le quedan al servicio, esquina superior derecha. */
@Composable
fun DiasRestantesChip(dias: Int, horas: Int?) {
    val texto = when {
        dias >= 1 -> "Días restantes: $dias"
        horas != null && horas >= 1 -> "Días restantes: 0 ($horas h)"
        else -> "Vence hoy"
    }
    Box(
        modifier = Modifier
            .background(Color(0xFF101A3A).copy(alpha = 0.92f), RoundedCornerShape(999.dp))
            .border(1.dp, VybraCyan.copy(alpha = 0.7f), RoundedCornerShape(999.dp))
            .padding(horizontal = 14.dp, vertical = 8.dp),
    ) {
        Text(
            text = "📅 $texto",
            color = Color.White,
            fontSize = 14.sp,
            fontWeight = FontWeight.Bold,
        )
    }
}
