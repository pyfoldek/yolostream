package org.pyfold.yolostream

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/** The colour a picture is remembered by. */
object Tint {
    private val known = ConcurrentHashMap<String, Int>()

    fun known(url: String?): Int? = url?.let(known::get)

    suspend fun of(context: Context, url: String): Int? = known[url] ?: withContext(Dispatchers.Default) {
        val r = SingletonImageLoader.get(context).execute(ImageRequest.Builder(context).data(url).size(96).allowHardware(false).build())
        (r as? SuccessResult)?.image?.toBitmap()?.let(::read)?.also { known[url] = it }
    }

    /** The strongest hue; null for a picture that has none. */
    fun read(b: Bitmap): Int? {
        val weight = FloatArray(24)
        val hsv = FloatArray(3)
        var n = 0
        for (y in 0 until b.height step maxOf(1, b.height / 40)) for (x in 0 until b.width step maxOf(1, b.width / 40)) {
            android.graphics.Color.colorToHSV(b.getPixel(x, y), hsv)
            weight[(hsv[0] / 15).toInt().coerceIn(0, 23)] += hsv[1] * hsv[2]
            n++
        }
        val best = weight.indices.maxBy { weight[it] + 0.5f * (weight[(it + 1) % 24] + weight[(it + 23) % 24]) }
        if (n == 0 || weight.sum() / n < 0.04f) return null
        return android.graphics.Color.HSVToColor(floatArrayOf(best * 15f + 7.5f, 0.62f, 0.72f))
    }
}

/** The look with the colour of the film in it. */
@Composable
fun tinted(look: Look, url: String?): Look {
    if (!look.tint || url == null) return look
    val context = LocalContext.current
    val seed by produceState(Tint.known(url), url) { value = Tint.of(context, url) }
    return seed?.let { look.copy(seed = it, wallpaper = false) } ?: look
}
