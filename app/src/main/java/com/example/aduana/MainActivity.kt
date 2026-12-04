package com.example.aduana


import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import android.accounts.Account
import android.app.Activity
import androidx.activity.result.IntentSenderRequest
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.content.Context
import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.example.aduana.ui.theme.AduanaTheme
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import android.media.MediaPlayer
import android.util.Size
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.compose.foundation.Image
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.layout.ContentScale
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.text.input.KeyboardType
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import java.io.ByteArrayOutputStream
import com.google.android.gms.tasks.Tasks
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.io.IOException
import java.util.UUID

private const val PLANTA = "Groupe Plastivaloire · Planta Puebla"
private const val DESARROLLADOR = "Luis Enrique Santiago Pérez"
private const val CORREO = "robotina.movil@gmail.com"
private val DESTINATARIOS = listOf("luis.santiago@plastivaloire.com","juan.marin@plastivaloire.com","mario.pomposo@plastivaloire.com","barbara.flores@plastivaloire.com","omar.rincon@plastivaloire.com")
private const val PERMISO = "https://www.googleapis.com/auth/gmail.send"
private val bloqueoEnvio = Any()

private fun solicitudGmail() = AuthorizationRequest.builder()
    .setAccount(Account(CORREO, "com.google"))
    .setRequestedScopes(listOf(Scope(PERMISO)))
    .build()

private const val EMBARQUES = "Etiqueta de Embarques"
private const val PRODUCTIVA = "Etiqueta Productiva"

private fun nombreEtiqueta(lectura: String): String? = when (camposEtiqueta(lectura).size) {
    4 -> EMBARQUES
    6 -> PRODUCTIVA
    else -> null
}

private fun comparar(primera: String, segunda: String): String {
    val a = camposEtiqueta(primera)
    val b = camposEtiqueta(segunda)
    return when {
        a == b -> "Leíste dos veces la misma etiqueta"
        setOf(a.size, b.size) != setOf(4, 6) -> "Se requiere una $EMBARQUES y una $PRODUCTIVA"
        a.any { it.isBlank() } || b.any { it.isBlank() } -> "Etiqueta con campos vacíos"
        a[2] != b[2] -> "Número de parte diferente"
        a[3].toIntOrNull()?.let { it > 0 } != true || b[3].toIntOrNull()?.let { it > 0 } != true -> "Cantidad inválida"
        a[3].toInt() != b[3].toInt() -> "Cantidad diferente"
        else -> "CORRECTO"
    }
}

private fun camposEtiqueta(lectura: String) = lectura.trim().split(',').map { it.trim() }

// Sólo las verificaciones correctas reservan las dos etiquetas del contenedor.
private fun compararEnAlbaran(primera: String, segunda: String, historial: JSONArray): String {
    val candidatas = listOf(primera, segunda)
    val claves = candidatas.map(::camposEtiqueta)
    for (i in 0 until historial.length()) {
        val anterior = historial.getJSONObject(i)
        if (anterior.getString("resultado") != "CORRECTO") continue
        val usadas = listOf(
            camposEtiqueta(anterior.getString("lectura_1")),
            camposEtiqueta(anterior.getString("lectura_2"))
        )
        val repetida = claves.indexOfFirst { it in usadas }
        if (repetida >= 0) {
            val tipo = nombreEtiqueta(candidatas[repetida]) ?: "Etiqueta"
            val contenedor = anterior.getInt("contenedor")
            return "$tipo ya registrada en el contenedor $contenedor de este albarán."
        }
    }
    return comparar(primera, segunda)
}

private fun detalleCampos(primera: String, segunda: String): List<String> {
    val a = camposEtiqueta(primera)
    val b = camposEtiqueta(segunda)
    val parValido = setOf(a.size, b.size) == setOf(4, 6)
    val x = if (parValido && a.size == 6) b else a
    val z = if (parValido && a.size == 6) a else b
    val izq = if (parValido) EMBARQUES else "Lectura 1"
    val der = if (parValido) PRODUCTIVA else "Lectura 2"
    return listOf(2 to "Número de parte (SAP)", 3 to "Cantidad").map { (i, nombre) ->
        val uno = x.getOrNull(i).orEmpty()
        val dos = z.getOrNull(i).orEmpty()
        val n = uno.toIntOrNull()
        val m = dos.toIntOrNull()
        val coinciden = if (i == 3) n == m else uno == dos
        val estado = when {
            !parValido || uno.isEmpty() || dos.isEmpty() -> "No evaluable"
            i == 3 && (n == null || m == null || n <= 0 || m <= 0) -> "Cantidad inválida"
            coinciden -> "Coincide"
            else -> "No coincide"
        }
        "$nombre  |  $izq: ${uno.ifEmpty { "Sin dato" }}  |  $der: ${dos.ifEmpty { "Sin dato" }}  |  $estado"
    }
}

// El encabezado ocupa como máximo 106 x 44 puntos. Dos píxeles por punto
// conservan detalle al imprimir y evitan incrustar un PNG de grandes dimensiones.
private fun logoParaReporte(context: Context): android.graphics.drawable.Drawable {
    val recurso = requireNotNull(ContextCompat.getDrawable(context, R.drawable.logo_empresa)).mutate()
    if (recurso !is android.graphics.drawable.BitmapDrawable) return recurso
    val original = recurso.bitmap
    val escala = minOf(1f, 212f / original.width, 88f / original.height)
    if (escala == 1f) return recurso
    val ancho = kotlin.math.round(original.width * escala).toInt().coerceAtLeast(1)
    val alto = kotlin.math.round(original.height * escala).toInt().coerceAtLeast(1)
    val compacto = android.graphics.Bitmap.createBitmap(ancho, alto, android.graphics.Bitmap.Config.ARGB_8888)
    compacto.eraseColor(android.graphics.Color.WHITE)
    compacto.setHasAlpha(false)
    recurso.setBounds(0, 0, ancho, alto)
    recurso.setFilterBitmap(true)
    recurso.draw(android.graphics.Canvas(compacto))
    return android.graphics.drawable.BitmapDrawable(context.resources, compacto)
}

private fun reportePdf(logo: android.graphics.drawable.Drawable, albaran: String, total: Int, registros: JSONArray, previos: Int, interno: Boolean): ByteArray {
    val tinta = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    val azul = 0xFF173753.toInt()
    val gris = 0xFF465968.toInt()
    val fondo = 0xFFF1F5F8.toInt()
    val pdf = PdfDocument()
    val salida = ByteArrayOutputStream()
    var pagina: PdfDocument.Page? = null
    var numeroPagina = 0
    var y = 0f

    fun estilo(tamano: Float, color: Int, negrita: Boolean = false) {
        tinta.color = color
        tinta.typeface = if (negrita) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        tinta.textSize = tamano
    }

    fun texto(valor: String, x: Float, base: Float, tamano: Float, color: Int, negrita: Boolean = false) {
        estilo(tamano, color, negrita)
        requireNotNull(pagina).canvas.drawText(valor, x, base, tinta)
    }

    fun bloque(x: Float, arriba: Float, derecha: Float, abajo: Float, color: Int) {
        tinta.color = color
        requireNotNull(pagina).canvas.drawRoundRect(RectF(x, arriba, derecha, abajo), 5f, 5f, tinta)
    }

    fun nuevaPagina() {
        pagina?.let(pdf::finishPage)
        pagina = null
        numeroPagina++
        val info = PdfDocument.PageInfo.Builder(595, 842, numeroPagina).create()
        val hoja = pdf.startPage(info)
        pagina = hoja
        val w = logo.intrinsicWidth.coerceAtLeast(1)
        val h = logo.intrinsicHeight.coerceAtLeast(1)
        val escala = minOf(106f / w, 44f / h)
        val alto = (h * escala).toInt().coerceAtLeast(1)
        val arriba = 23 + (44 - alto) / 2
        logo.setBounds(36, arriba, 36 + (w * escala).toInt().coerceAtLeast(1), arriba + alto)
        logo.draw(hoja.canvas)
        bloque(150f, 19f, 559f, 72f, fondo)
        texto("ROBOTINA MÓVIL", 162f, 38f, 10f, gris, true)
        texto(if (interno) "Reporte interno de verificación" else "Reporte de Escaneos", 162f, 62f, 21f, azul, true)
        tinta.color = azul
        hoja.canvas.drawRect(36f, 79f, 559f, 81f, tinta)
        val folio = "Albarán " + albaran.replace(Regex("[\\r\\n\\t]"), " ")
        estilo(11f, azul, true)
        val n = tinta.breakText(folio, true, 523f, null)
        texto(folio.take(n), 36f, 103f, 11f, azul, true)
        y = 119f
        if (n < folio.length) {
            texto(folio.drop(n), 36f, 118f, 11f, azul, true)
            y += 15f
        }
        tinta.color = 0xFFCBD6DE.toInt()
        hoja.canvas.drawRect(36f, 799f, 559f, 800f, tinta)
        texto(PLANTA, 36f, 815f, 10f, azul, true)
        texto("Desarrollado por $DESARROLLADOR", 36f, 829f, 9f, gris)
        val pie = "Página $numeroPagina"
        estilo(9f, gris)
        texto(pie, 559f - tinta.measureText(pie), 819f, 9f, gris)
    }

    fun espacio(alto: Float) {
        if (y + alto > 784f) nuevaPagina()
    }

    fun renglones(valor: String): List<String> {
        estilo(10f, gris)
        val cadena = valor.replace(Regex("[\\r\\n\\t]+"), " ")
        val lineas = mutableListOf<String>()
        var inicio = 0
        while (inicio < cadena.length) {
            val n = tinta.breakText(cadena, inicio, cadena.length, true, 501f, null).coerceAtLeast(1)
            lineas.add(cadena.substring(inicio, inicio + n))
            inicio += n
        }
        return lineas
    }

    try {
        nuevaPagina()
        val errores = (0 until registros.length()).count { registros.getJSONObject(it).getString("resultado") == "ERROR" }
        val resumen = if (!interno) listOf("Contenedores verificados" to "$total de $total") else listOf("Contenedores verificados" to "$total de $total",
            "Intentos registrados" to registros.length().toString(), "Intentos con error" to errores.toString())
        for ((i, dato) in resumen.withIndex()) {
            val x = 36f + 177f * i
            val destacarError = i == 2 && errores > 0
            bloque(x, y, x + 169f, y + 52f, if (destacarError) 0xFFFBECEA.toInt() else fondo)
            texto(dato.first, x + 10f, y + 17f, 9f, gris)
            texto(dato.second, x + 10f, y + 40f, 19f, if (destacarError) 0xFF9D272D.toInt() else azul, true)
        }
        y += 72f
        if (previos > 0) {
            for (linea in renglones("$previos contenedores anteriores a la actualización carecen de lecturas locales.")) {
                texto(linea, 36f, y, 10f, gris)
                y += 15f
            }
            y += 10f
        }
        if (registros.length() == 0 && total == 0) {
            texto("Prueba de envío", 36f, y + 10f, 16f, azul, true)
            texto("Este documento comprueba la recepción del reporte en PDF.", 36f, y + 33f, 11f, gris)
        }
        for (i in 0 until registros.length()) {
            val r = registros.getJSONObject(i)
            val resultado = r.getString("resultado")
            if (!interno && resultado != "CORRECTO") continue
            val contenedor = r.getInt("contenedor")
            val acento = if (resultado == "CORRECTO") 0xFF176451.toInt() else 0xFF9D272D.toInt()
            val lineas = mutableListOf<String>()
            val primera = r.getString("lectura_1")
            val segunda = r.getString("lectura_2")
            for (campo in detalleCampos(primera, segunda)) lineas.addAll(renglones(campo))
            if (interno && r.getString("detalle") != resultado) {
                val motivo = r.getString("detalle").replace("una etiqueta corta y una larga", "una $EMBARQUES y una $PRODUCTIVA")
                lineas.addAll(renglones(motivo))
            }
            val lecturas = listOf(primera, segunda)
            for ((indice, lectura) in lecturas.withIndex()) {
                val tipo = nombreEtiqueta(lectura) ?: "Formato desconocido"
                val titulo = if (interno) "Lectura ${indice + 1} · $tipo" else tipo
                lineas.addAll(renglones(titulo))
                lineas.addAll(renglones(lectura))
            }
            espacio(minOf(52f + lineas.size * 15f, 640f))
            bloque(36f, y, 559f, y + 26f, fondo)
            texto("Contenedor $contenedor", 44f, y + 17f, 12f, azul, true)
            texto(r.getString("fecha"), 217f, y + 17f, 10f, gris)
            texto(resultado, 461f, y + 17f, 11f, acento, true)
            y += 41f
            for (linea in lineas) {
                if (y + 3f > 784f) {
                    nuevaPagina()
                    texto("Contenedor $contenedor · continuación", 36f, y + 12f, 11f, azul, true)
                    y += 32f
                }
                texto(linea, 44f, y, 10f, gris)
                y += 15f
            }
            y += 11f
        }
        pdf.finishPage(requireNotNull(pagina))
        pagina = null
        pdf.writeTo(salida)
    } finally {
        try { pagina?.let(pdf::finishPage) } finally { pdf.close() }
    }
    return salida.toByteArray()
}

private fun mensajeGmail(context: Context, numero: String, destinatarios: List<String>, total: Int, registros: JSONArray, previos: Int): ByteArray {
    require(destinatarios.isNotEmpty() && destinatarios.all(::destinoValido)) { "Revisa los destinatarios." }
    val limite = "robotina-" + UUID.randomUUID()
    val b64 = android.util.Base64.NO_WRAP
    fun codificar(s: String) = android.util.Base64.encodeToString(s.toByteArray(Charsets.UTF_8), b64)
    val nombre = numero.replace(Regex("[^A-Za-z0-9_-]"), "_")
    val partes = mutableListOf(
        "From: $CORREO",
        "To: ${destinatarios.joinToString(", ")}",
        "Subject: =?UTF-8?B?${codificar("Reporte de Escaneos Albarán $numero")}?=",
        "MIME-Version: 1.0",
        "Content-Type: multipart/mixed; boundary=\"$limite\"",
        "",
        "--$limite",
        "Content-Type: text/plain; charset=UTF-8",
        "Content-Transfer-Encoding: base64",
        "",
        codificar(
            """
        Buen día,

        Se adjuntan los reportes de verificación de etiquetas
        correspondientes al albarán: $numero.

        DOCUMENTOS ADJUNTOS

        1. REPORTE CLIENTE
           Reporte_Cliente_$nombre.pdf
           Documento autorizado para compartir con el cliente.

        2. REPORTE INTERNO
           Contiene el historial completo de las verificaciones,
           incluyendo las incidencias detectadas durante el proceso.
           Exclusivamente para uso interno.

        Saludos cordiales.

        ROBOTINA MÓVIL
        Sistema de Verificación y Trazabilidad de Etiquetas
        PLASTIVALOIRE - PUEBLA
        Desarrollado por: Luis Enrique Santiago Pérez

        Este correo ha sido generado automáticamente.
        Favor de no responder a este mensaje.
        """.trimIndent()
        )
    )
    val logo = logoParaReporte(context)
    for (interno in listOf(false, true)) {
        val tipo = if (interno) "Interno" else "Cliente"
        val pdf = reportePdf(logo, numero, total, registros, previos, interno)
        android.util.Log.i("RobotinaPDF", "$tipo: ${pdf.size} bytes")
        partes.addAll(listOf("--$limite", "Content-Type: application/pdf",
            "Content-Disposition: attachment; filename=\"Reporte_${tipo}_$nombre.pdf\"",
            "Content-Transfer-Encoding: base64", "",
            android.util.Base64.encodeToString(pdf, android.util.Base64.CRLF).trimEnd()))
    }
    partes.add("--$limite--")
    partes.add("")
    val mime = partes.joinToString("\r\n")
    return mime.toByteArray(Charsets.US_ASCII)
}

private fun destinoValido(valor: String) =
    valor.none { it.isWhitespace() || it.isISOControl() } && android.util.Patterns.EMAIL_ADDRESS.matcher(valor).matches()

// Sólo un envío por sesión. Se registra el intento antes de transmitir el mensaje.
private class GmailTemporal(mensaje: String) : IOException(mensaje)

private fun enviarSesion(context: Context, prefs: android.content.SharedPreferences, token: String): String = synchronized(bloqueoEnvio) {
    prefs.getString("gmailId", null)?.let { return@synchronized "Enviado por Gmail." }
    if (prefs.getBoolean("enTransito", false)) return@synchronized "Envío sin confirmar. Revisa Enviados en Gmail antes de reintentar."
    val numero = prefs.getString("albaran", "").orEmpty()
    val registros = JSONArray(prefs.getString("historial", "[]"))
    val correctos = (0 until registros.length()).count { registros.getJSONObject(it).getString("resultado") == "CORRECTO" }
    val total = prefs.getInt("total", 0)
    val datos = mensajeGmail(context, numero, DESTINATARIOS, total, registros, total - correctos)
    val id = transmitirGmail(token, datos, antesDeEnviar = {
        check(prefs.edit().putString("receptor", DESTINATARIOS.joinToString(", ")).putBoolean("enTransito", true).commit()) { "No se pudo guardar el estado del envío." }
    }, alRechazar = { prefs.edit().remove("enTransito").commit() })
    check(prefs.edit().putString("gmailId", id).remove("enTransito").commit()) { "No se pudo registrar la confirmación." }
    "Enviado por Gmail a ${DESTINATARIOS.joinToString(", ")}."
}

private fun transmitirGmail(
    token: String, datos: ByteArray,
    antesDeEnviar: () -> Unit = {}, alRechazar: () -> Unit = {}
): String {
    val http = URL("https://gmail.googleapis.com/upload/gmail/v1/users/me/messages/send?uploadType=media").openConnection() as HttpURLConnection
    try {
        http.requestMethod = "POST"
        http.instanceFollowRedirects = false
        http.connectTimeout = 12000
        http.readTimeout = 30000
        http.doOutput = true
        http.setFixedLengthStreamingMode(datos.size)
        http.setRequestProperty("Authorization", "Bearer $token")
        http.setRequestProperty("Content-Type", "message/rfc822")
        http.connect()
        antesDeEnviar()
        http.outputStream.use { it.write(datos) }
        val codigo = http.responseCode
        if (codigo !in 200..299) {
            val error = http.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (codigo in 400..499) alRechazar()
            val detalle = runCatching { JSONObject(error).getJSONObject("error").getString("message") }.getOrDefault("")
            if (codigo == 429) throw GmailTemporal("Gmail pide esperar. $detalle")
            throw IOException("Gmail respondió $codigo. $detalle")
        }
        val id = JSONObject(http.inputStream.bufferedReader().use { it.readText() }).getString("id")
        check(id.isNotBlank()) { "Gmail no devolvió una confirmación." }
        return id
    } finally {
        http.disconnect()
    }
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        setContent {
            AduanaTheme {
                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    SesionAlbaran()
                }
            }
        }
    }
}

@Composable
private fun PruebaDeCorreo(autorizado: Boolean, pedirPermiso: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var abierto by rememberSaveable { mutableStateOf(false) }
    var correo by rememberSaveable { mutableStateOf("") }
    var mensaje by rememberSaveable { mutableStateOf("") }
    var enviando by remember { mutableStateOf(false) }
    TextButton(onClick = { abierto = true }) { Text("Enviar correo de prueba") }
    if (!abierto) return
    val destino = correo.trim()
    AlertDialog(
        onDismissRequest = { if (!enviando) abierto = false },
        title = { Text("Enviar correo de prueba") },
        text = {
            Column {
                OutlinedTextField(value = correo, onValueChange = { correo = it; mensaje = "" },
                    enabled = !enviando, singleLine = true, label = { Text("Destinatario de prueba") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email))
                if (!autorizado) Text("Cierra esta ventana y pulsa Autorizar correo.")
                if (mensaje.isNotBlank()) Text(mensaje)
            }
        },
        confirmButton = {
            Button(enabled = autorizado && !enviando && destinoValido(destino), onClick = {
                if (enviando) return@Button
                enviando = true
                mensaje = "Enviando prueba..."
                scope.launch {
                    try {
                        val cliente = Identity.getAuthorizationClient(context)
                        val resultado = withContext(Dispatchers.IO) { Tasks.await(cliente.authorize(solicitudGmail())) }
                        val token = resultado.accessToken
                        if (resultado.hasResolution() || token.isNullOrBlank()) {
                            pedirPermiso()
                            mensaje = "Falta autorizar la cuenta."
                        } else {
                            withContext(Dispatchers.IO) {
                                val ejemplos = JSONArray()
                                val corta = "DEMO,001,SAP-DEMO,40"
                                for (larga in listOf("DEMO,002,OTRO-DEMO,20,001,DEMO", "DEMO,003,SAP-DEMO,40,001,DEMO")) {
                                    val detalle = comparar(corta, larga)
                                    ejemplos.put(JSONObject().put("contenedor", 1).put("fecha", "Datos de prueba")
                                        .put("lectura_1", corta).put("lectura_2", larga).put("detalle", detalle)
                                        .put("resultado", if (detalle == "CORRECTO") detalle else "ERROR"))
                                }
                                transmitirGmail(token, mensajeGmail(context, "PRUEBA", listOf(destino), 1, ejemplos, 0))
                            }
                            mensaje = "Gmail aceptó el correo de prueba para $destino."
                        }
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) { mensaje = "Prueba sin confirmar: ${e.cause?.localizedMessage ?: e.localizedMessage}" }
                    finally { enviando = false }
                }
            }) { Text("Enviar prueba") }
        },
        dismissButton = { TextButton(enabled = !enviando, onClick = { abierto = false }) { Text("Cerrar") } }
    )
}

@Composable
private fun SesionAlbaran() {
    val context = LocalContext.current
    val cliente = remember(context) { Identity.getAuthorizationClient(context) }
    var listo by remember { mutableStateOf(false) }
    var ocupado by remember { mutableStateOf(false) }
    var estado by rememberSaveable { mutableStateOf("Comprobando permiso de Gmail...") }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { respuesta ->
        ocupado = false
        if (respuesta.resultCode == Activity.RESULT_OK) {
            try {
                val r = cliente.getAuthorizationResultFromIntent(respuesta.data)
                listo = !r.accessToken.isNullOrBlank()
                estado = if (listo) "Correo autorizado: $CORREO" else "Google no concedió permiso de envío."
            } catch (e: Exception) {
                estado = "Error al autorizar: ${e.localizedMessage}"
            }
        } else estado = "Autorización cancelada. Pulsa Autorizar correo para intentarlo de nuevo."
    }
    LaunchedEffect(Unit) {
        if (ocupado) return@LaunchedEffect
        try {
            val r = withContext(Dispatchers.IO) { Tasks.await(cliente.authorize(solicitudGmail())) }
            listo = !r.hasResolution() && !r.accessToken.isNullOrBlank()
            estado = if (listo) "Correo autorizado: $CORREO" else "Falta autorizar $CORREO"
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { listo = false; estado = "No se pudo comprobar Gmail: ${e.cause?.localizedMessage ?: e.localizedMessage}" }
    }
    CapturaLocal(listo, pedirPermiso = {
        listo = false
        estado = "Gmail requiere autorización. Pulsa Autorizar correo."
    }) {
        var abierto by rememberSaveable { mutableStateOf(false) }
        TextButton(onClick = { abierto = !abierto }) {
            Text(if (abierto) "Ocultar configuración de correo" else "Configuración de correo")
        }
        if (abierto || !listo) Text(estado)
        if (!listo) {
            OutlinedButton(enabled = !ocupado, onClick = {
                ocupado = true
                estado = "Abriendo autorización..."
                cliente.authorize(solicitudGmail()).addOnSuccessListener { r ->
                    val resolucion = r.pendingIntent
                    if (resolucion == null) {
                        ocupado = false
                        listo = !r.accessToken.isNullOrBlank()
                        estado = if (listo) "Correo autorizado: $CORREO" else "Permiso no concedido."
                    } else try {
                        launcher.launch(IntentSenderRequest.Builder(resolucion).build())
                    } catch (e: Exception) { ocupado = false; estado = "Error: ${e.localizedMessage}" }
                }.addOnFailureListener { e ->
                    ocupado = false
                    estado = "Error de Gmail: ${e.localizedMessage}. Verifica que $CORREO esté en el teléfono."
                }
            }) { Text("Autorizar correo") }
        }
        if (abierto) {
            Text("Reportes para " + DESTINATARIOS.joinToString(", "))
            PruebaDeCorreo(listo) { listo = false; estado = "Pulsa Autorizar correo y vuelve a probar." }
        }
    }
}

@Composable
private fun CapturaLocal(autorizado: Boolean, pedirPermiso: () -> Unit, panelCorreo: @Composable () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("captura_robotina", 0) }
    val cerrado = prefs.getBoolean("cerrado", false)
    var numero by rememberSaveable { mutableStateOf(if (cerrado) "" else prefs.getString("albaran", "").orEmpty()) }
    var cantidad by rememberSaveable { mutableStateOf("") }
    var total by remember { mutableIntStateOf(if (cerrado) 0 else prefs.getInt("total", 0)) }
    var completados by remember { mutableIntStateOf(if (cerrado) 0 else prefs.getInt("completados", 0)) }
    var pendiente by remember { mutableStateOf(prefs.getString("pendiente", null)) }
    var aviso by remember { mutableStateOf("") }
    var reintento by remember { mutableIntStateOf(0) }
    var puedeReintentar by remember { mutableStateOf(false) }
    var enviado by remember { mutableStateOf(!cerrado && prefs.contains("gmailId")) }
    if (enviado) {
        var fallo by remember { mutableStateOf(false) }
        var intentoCierre by remember { mutableIntStateOf(0) }
        LaunchedEffect(intentoCierre) {
            delay(3500)
            if (prefs.edit().putBoolean("cerrado", true).commit()) {
                total = 0
                completados = 0
                numero = ""
                cantidad = ""
                aviso = ""
                enviado = false
            } else fallo = true
        }
        Box(Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp), contentAlignment = Alignment.Center) {
            if (fallo) {
                Button(onClick = { fallo = false; intentoCierre++ }) { Text("Reintentar cierre del albarán") }
            } else {
                Text("Se ha enviado el reporte", style = MaterialTheme.typography.headlineMedium,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            }
        }
        return
    }
    val envio = pendiente

    if (envio != null) {
        LaunchedEffect(envio, reintento) {
            puedeReintentar = false
            aviso = "Guardando comparación..."
            try {
                val r = JSONObject(envio)
                val historial = JSONArray(prefs.getString("historial", "[]"))
                val detalle = compararEnAlbaran(r.getString("lectura_1"), r.getString("lectura_2"), historial)
                val correcto = detalle == "CORRECTO"
                r.put("detalle", detalle)
                r.put("resultado", if (correcto) "CORRECTO" else "ERROR")
                r.put("fecha", java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US).format(java.util.Date()))
                aviso = if (correcto) "VERIFICACIÓN CORRECTA" else "ERROR: $detalle"
                reproducirSonido(context, if (correcto) R.raw.correcto else R.raw.error)
                if (!correcto || completados + 1 < total) delay(if (correcto) 700L else 2000L)
                val siguiente = if (correcto) completados + 1 else completados
                historial.put(r)
                check(prefs.edit().putString("historial", historial.toString()).remove("pendiente")
                    .putInt("completados", siguiente).commit()) { "No se pudo guardar la lectura local." }
                completados = siguiente
                pendiente = null
                aviso = ""
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                aviso = "Guardado pendiente de confirmar. ${e.localizedMessage.orEmpty()}"
                puedeReintentar = true
            }
        }
        Column(Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp), verticalArrangement = Arrangement.Center) {
            Text("Albarán $numero · Contenedor ${completados + 1} de $total")
            Text(aviso, modifier = Modifier.padding(vertical = 16.dp))
            if (puedeReintentar) Button(onClick = { puedeReintentar = false; reintento++ }) {
                Text("Reintentar guardado")
            }
        }
        return
    }
    if (total > 0 && completados < total) {
        QRValidator(prefs.getString("albaran", numero).orEmpty(), completados + 1, total) { primera, segunda ->
            val solicitud = JSONObject().apply {
                put("intento", UUID.randomUUID().toString())
                put("albaran", prefs.getString("albaran", numero))
                put("contenedor", completados + 1)
                put("total", total)
                put("lectura_1", primera)
                put("lectura_2", segunda)
            }.toString()
            val guardado = prefs.edit().putString("pendiente", solicitud).commit()
            if (guardado) pendiente = solicitud
            guardado
        }
        return
    }

    Scaffold { padding ->
        Column(
            modifier = Modifier.fillMaxSize().padding(padding)
                .verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text(if (total > 0) "Reporte del albarán $numero" else "Nuevo albarán", style = MaterialTheme.typography.headlineMedium)
            if (aviso.isNotEmpty()) Text(aviso)
            if (total > 0) {
                Text("$completados de $total contenedores verificados")
                var ciclo by remember { mutableIntStateOf(0) }
                var mensaje by remember { mutableStateOf("Reporte pendiente de envío") }
                var enviando by remember { mutableStateOf(false) }
                var esperaRed by remember { mutableIntStateOf(0) }
                var dudoso by remember { mutableStateOf(prefs.getBoolean("enTransito", false)) }
                if (!autorizado) panelCorreo()
                LaunchedEffect(numero, ciclo, autorizado) {
                    if (!autorizado || enviado || dudoso) return@LaunchedEffect
                    esperaRed = 0
                    enviando = true
                    mensaje = "Enviando reporte..."
                    try {
                        val cliente = Identity.getAuthorizationClient(context)
                        val r = withContext(Dispatchers.IO) { Tasks.await(cliente.authorize(solicitudGmail())) }
                        val token = r.accessToken
                        if (r.hasResolution() || token.isNullOrBlank()) {
                            pedirPermiso()
                            mensaje = "Reporte guardado. Autoriza el correo para enviarlo."
                        } else {
                            mensaje = withContext(Dispatchers.IO) { enviarSesion(context, prefs, token) }
                            enviado = prefs.contains("gmailId")
                        }
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) {
                        mensaje = "Reporte guardado. ${e.cause?.localizedMessage ?: e.localizedMessage}"
                        if (!prefs.getBoolean("enTransito", false) && (e is GmailTemporal ||
                                    e is java.net.UnknownHostException || e is java.net.SocketTimeoutException ||
                                    e is java.net.ConnectException || e is java.net.NoRouteToHostException)) {
                            esperaRed = 60
                            mensaje += " Se reintentará en un minuto."
                        }
                    } finally {
                        dudoso = prefs.getBoolean("enTransito", false)
                        enviando = false
                    }
                }
                LaunchedEffect(esperaRed, ciclo) {
                    if (esperaRed > 0 && !enviado) {
                        delay(esperaRed * 1000L)
                        ciclo++
                    }
                }
                if (enviando) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Text(mensaje)
                if (!enviado && !enviando) {
                    if (dudoso) {
                        Text("Sin confirmación. Revisa Enviados de $CORREO para evitar un duplicado.")
                        TextButton(onClick = {
                            if (prefs.edit().putString("gmailId", "confirmado-manualmente").remove("enTransito").commit()) {
                                enviado = true
                                dudoso = false
                            }
                        }) { Text("Ya verifiqué que se envió") }
                    }
                    if (autorizado) OutlinedButton(onClick = {
                        if (!dudoso || prefs.edit().remove("enTransito").commit()) {
                            dudoso = false
                            ciclo++
                        }
                    }) { Text(if (dudoso) "Verifiqué que falta: reintentar" else "Reintentar envío") }
                }

            } else {
                OutlinedTextField(
                    value = numero, onValueChange = { numero = it },
                    label = { Text("Número de albarán") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = cantidad,
                    onValueChange = { if (it.all { c -> c in '0'..'9' }) cantidad = it },
                    label = { Text("Cantidad de contenedores") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth()
                )
                val previstos = cantidad.toIntOrNull() ?: 0
                Button(
                    enabled = autorizado && numero.isNotBlank() && numero.trim().length <= 50 && previstos > 0,
                    onClick = {
                        numero = numero.trim()
                        if (prefs.edit().clear().putString("receptor", DESTINATARIOS.joinToString(", ")).putString("albaran", numero).putInt("total", previstos)
                                .putInt("completados", 0).commit()) {
                            total = previstos
                            aviso = ""
                        } else aviso = "No se pudo iniciar la sesión en el teléfono."
                    },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Comenzar escaneo") }
                panelCorreo()
            }
            PieDePagina()
        }
    }
}

@Composable
private fun QRValidator(albaran: String, actual: Int, total: Int, alComparar: (String, String) -> Boolean) {


    val context = LocalContext.current


    var etiqueta1 by rememberSaveable { mutableStateOf("") }
    var etiqueta2 by rememberSaveable { mutableStateOf("") }

    var resultado by rememberSaveable {
        mutableStateOf("ESPERANDO ETIQUETAS")
    }

    var detalle by rememberSaveable {
        mutableStateOf("Escanea las dos etiquetas para comenzar.")
    }

    var mostrarCamara by rememberSaveable { mutableStateOf(false) }
    var etiquetaSeleccionada by rememberSaveable { mutableIntStateOf(1) }

    var permisoCamara by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.CAMERA
            ) == PackageManager.PERMISSION_GRANTED
        )
    }

    // FUNCIÓN PARA REPRODUCIR SONIDOS


    // PERMISO DE CÁMARA
    val permisoLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { concedido ->

        permisoCamara = concedido

        if (concedido) {
            mostrarCamara = true
        } else {
            resultado = "ERROR"
            detalle = "Es necesario permitir el acceso a la cámara."

            reproducirSonido(context, R.raw.error)
        }
    }

    val siguiente = if (etiqueta1.isBlank()) 1 else 2
    val leida = remember(etiqueta1) { nombreEtiqueta(etiqueta1) }
    val pendiente = when (leida) {
        EMBARQUES -> PRODUCTIVA
        PRODUCTIVA -> EMBARQUES
        else -> null
    }
    val instruccion = when {
        siguiente == 1 -> "Apunta al código de Embarques o al de la Etiqueta Productiva. Puedes iniciar con cualquiera."
        pendiente != null -> "Ahora apunta al código de la $pendiente del mismo contenedor."
        else -> "Formato desconocido. Puedes repetir la lectura o escanear la otra etiqueta."
    }

    // PANTALLA DE ESCANEO
    if (mostrarCamara) {

        QRScanner(
            titulo = pendiente ?: "Identificar etiqueta",
            indicacion = instruccion,
            onQrCodeDetected = { codigo ->

                if (etiquetaSeleccionada == 1) {
                    etiqueta1 = codigo
                } else {
                    etiqueta2 = codigo
                }

                mostrarCamara = false

                if (etiqueta1.isNotBlank() && etiqueta2.isNotBlank()) {

                    if (!alComparar(etiqueta1, etiqueta2)) {
                        resultado = "ERROR"
                        detalle = "No se pudo conservar el intento en el teléfono. Repite la lectura."
                    }

                } else {

                    resultado = "ESPERANDO ETIQUETAS"

                    detalle = if (etiqueta1.isBlank()) {
                        "Falta escanear la primera etiqueta."
                    } else {
                        "Falta escanear la segunda etiqueta."
                    }
                }
            },
            onClose = {
                mostrarCamara = false
            }
        )

    } else {

        Scaffold { padding ->
            Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text("Albarán $albaran", style = MaterialTheme.typography.titleMedium)
                Text("Contenedor $actual de $total", style = MaterialTheme.typography.headlineMedium)
                LinearProgressIndicator(progress = (actual - 1).toFloat() / total, modifier = Modifier.fillMaxWidth())
                Text("Etiquetas del contenedor", style = MaterialTheme.typography.titleLarge)
                for (tipo in listOf(EMBARQUES, PRODUCTIVA)) {
                    val registrada = leida == tipo
                    val siguienteTipo = pendiente == tipo
                    val colores = MaterialTheme.colorScheme
                    Card(modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(
                        containerColor = when {
                            registrada -> colores.secondaryContainer
                            siguienteTipo -> colores.primaryContainer
                            else -> colores.surfaceVariant
                        })) {
                        Column(Modifier.padding(horizontal = 18.dp, vertical = 14.dp)) {
                            Text(tipo, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                            Text(when {
                                registrada -> "Leída"
                                siguienteTipo -> "Falta leer esta etiqueta"
                                else -> "Pendiente"
                            }, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
                Text(instruccion, style = MaterialTheme.typography.bodyMedium)
                if (resultado == "ERROR") Text(detalle, color = MaterialTheme.colorScheme.error)
                Button(onClick = {
                    etiquetaSeleccionada = siguiente
                    if (permisoCamara) mostrarCamara = true
                    else permisoLauncher.launch(Manifest.permission.CAMERA)
                }, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
                    Text(if (pendiente == null) "Abrir cámara" else "Leer $pendiente", fontWeight = FontWeight.Bold)
                }
                if (etiqueta1.isNotEmpty() || etiqueta2.isNotEmpty()) {
                    TextButton(onClick = {
                        etiqueta1 = ""
                        etiqueta2 = ""
                        resultado = "ESPERANDO ETIQUETAS"
                    }) { Text("Descartar lectura y volver a escanear") }
                }
            }
        }
    }
}

@Composable
fun PieDePagina() {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceVariant
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Image(
                painter = painterResource(R.drawable.logo_empresa),
                contentDescription = null,
                modifier = Modifier.size(48.dp),
                contentScale = ContentScale.Fit
            )
            Spacer(Modifier.width(12.dp))
            Column {
                Text(PLANTA, style = MaterialTheme.typography.titleSmall)
                Text("Desarrollado por $DESARROLLADOR", style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

// --------------------------------------------------
// ESCÁNER QR Y DATA MATRIX
// --------------------------------------------------

fun reproducirSonido(
    context: android.content.Context,
    recurso: Int
) {
    val reproductor = MediaPlayer.create(context, recurso)

    reproductor?.setOnCompletionListener {
        it.release()
    }

    reproductor?.start()
}

@Composable
fun QRScanner(
    titulo: String = "Escanear etiqueta",
    indicacion: String = "Centra el código frente a la cámara.",
    onQrCodeDetected: (String) -> Unit,
    onClose: () -> Unit
) {

    val context = LocalContext.current
    val activity = context as? LifecycleOwner

    val options = remember {
        BarcodeScannerOptions.Builder()
            .setBarcodeFormats(
                Barcode.FORMAT_QR_CODE,
                Barcode.FORMAT_DATA_MATRIX
            )
            .build()
    }

    val scanner = remember {
        BarcodeScanning.getClient(options)
    }

    val executor = remember {
        Executors.newSingleThreadExecutor()
    }

    val detectado = remember {
        AtomicBoolean(false)
    }

    var estado by remember {
        mutableStateOf("Iniciando cámara...")
    }

    val proveedor = remember { ProcessCameraProvider.getInstance(context) }
    DisposableEffect(Unit) {

        onDispose {
            detectado.set(true)
            if (proveedor.isDone && !proveedor.isCancelled) runCatching { proveedor.get().unbindAll() }
            executor.shutdown()
            scanner.close()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .padding(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {

        Text(
            titulo,
            fontSize = 22.sp,
            fontWeight = FontWeight.Bold
        )

        Spacer(modifier = Modifier.height(10.dp))

        Text(indicacion)

        Spacer(modifier = Modifier.height(10.dp))

        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(
                containerColor = Color(0xFFE8F1FA)
            )
        ) {

            Text(
                text = estado,
                modifier = Modifier.padding(12.dp),
                color = Color.DarkGray
            )
        }

        Spacer(modifier = Modifier.height(10.dp))

        AndroidView(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),

            factory = { ctx ->

                val previewView = PreviewView(ctx)

                val cameraProviderFuture = proveedor

                cameraProviderFuture.addListener({
                    if (detectado.get()) return@addListener

                    try {

                        val cameraProvider =
                            cameraProviderFuture.get()

                        val preview = Preview.Builder()
                            .build()
                            .also {
                                it.surfaceProvider =
                                    previewView.surfaceProvider
                            }

                        val resolutionSelector = ResolutionSelector.Builder()
                            .setResolutionStrategy(
                                ResolutionStrategy(
                                    Size(1280, 720),
                                    ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER
                                )
                            )
                            .build()

                        val imageAnalysis =
                            ImageAnalysis.Builder()
                                .setResolutionSelector(resolutionSelector)
                                .setBackpressureStrategy(
                                    ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST
                                )
                                .build()

                        imageAnalysis.setAnalyzer(executor) { imageProxy ->

                            val mediaImage = imageProxy.image

                            if (mediaImage == null || detectado.get()) {

                                imageProxy.close()

                            } else {

                                val image = InputImage.fromMediaImage(
                                    mediaImage,
                                    imageProxy.imageInfo.rotationDegrees
                                )

                                scanner.process(image)

                                    .addOnSuccessListener { barcodes ->

                                        if (barcodes.isEmpty()) {

                                            ContextCompat.getMainExecutor(ctx).execute {
                                                estado = "BUSCANDO QR O DATA MATRIX..."
                                            }

                                        } else {

                                            val codigoDetectado =
                                                barcodes.firstOrNull {
                                                    it.format == Barcode.FORMAT_QR_CODE ||
                                                            it.format == Barcode.FORMAT_DATA_MATRIX
                                                }

                                            if (codigoDetectado != null) {

                                                val valor =
                                                    codigoDetectado.rawValue
                                                        ?: codigoDetectado.displayValue

                                                if (
                                                    valor != null &&
                                                    detectado.compareAndSet(false, true)
                                                ) {

                                                    val tipo = when (
                                                        codigoDetectado.format
                                                    ) {

                                                        Barcode.FORMAT_QR_CODE ->
                                                            "QR CODE"

                                                        Barcode.FORMAT_DATA_MATRIX ->
                                                            "DATA MATRIX"

                                                        else -> "OTRO"
                                                    }

                                                    ContextCompat.getMainExecutor(ctx).execute {

                                                        estado = "DETECTADO: $tipo"

                                                        onQrCodeDetected(valor)
                                                    }
                                                }

                                            } else {

                                                ContextCompat.getMainExecutor(ctx).execute {
                                                    estado =
                                                        "Código detectado, pero no es QR ni DATA MATRIX."
                                                }
                                            }
                                        }
                                    }

                                    .addOnFailureListener { error ->

                                        ContextCompat.getMainExecutor(ctx)
                                            .execute {

                                                estado =
                                                    "Error de lectura: ${error.localizedMessage}"
                                            }
                                    }

                                    .addOnCompleteListener {
                                        imageProxy.close()
                                    }
                            }
                        }

                        if (activity != null) {

                            cameraProvider.unbindAll()

                            cameraProvider.bindToLifecycle(
                                activity,
                                CameraSelector.DEFAULT_BACK_CAMERA,
                                preview,
                                imageAnalysis
                            )

                            ContextCompat.getMainExecutor(ctx).execute {
                                estado =
                                    "CÁMARA ACTIVA - BUSCANDO QR O DATA MATRIX..."
                            }

                        } else {

                            estado = "No se encontró la actividad de cámara."
                        }

                    } catch (e: Exception) {

                        estado = "Error al iniciar cámara: ${e.message}"
                    }

                }, ContextCompat.getMainExecutor(ctx))

                previewView
            }
        )

        Spacer(modifier = Modifier.height(12.dp))

        OutlinedButton(
            onClick = onClose,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("CANCELAR")
        }
    }
}
