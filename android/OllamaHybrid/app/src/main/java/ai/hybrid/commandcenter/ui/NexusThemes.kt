package ai.hybrid.commandcenter.ui

import ai.hybrid.commandcenter.R
import android.content.Context
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/** Colours of one look. Slots keep their meaning in every theme: primary leads, secondary answers, tertiary accents. */
@Immutable
data class ThemePalette(
    val void: Color,
    val night: Color,
    val panel: Color,
    val panelHigh: Color,
    val primary: Color,
    val primarySoft: Color,
    val secondary: Color,
    val tertiary: Color,
    val highlight: Color,
    val text: Color,
    val textDim: Color,
    val textFaint: Color,
    val onNeon: Color,
    val wordmark: List<Color>
)

/**
 * The owner picks the world NEXUS lives in. Each theme is more than colours:
 * it changes the backdrop scene, the ring around the camera and the HUD captions.
 */
enum class NexusTheme(val id: String, val title: String, val glyph: String, val tagline: String, val palette: ThemePalette) {
    NEON_CITY(
        "neon", "Неон 2900", "NX", "Ночной мегаполис, полярное сияние и световые орбиты",
        ThemePalette(
            void = Color(0xFF05091C), night = Color(0xFF0D1432), panel = Color(0xFF101A3A), panelHigh = Color(0xFF1E2A50),
            primary = Color(0xFF65F3FF), primarySoft = Color(0xFFC9FAFF), secondary = Color(0xFFFF89D9),
            tertiary = Color(0xFFAA9BFF), highlight = Color(0xFFFFD382),
            text = Color(0xFFF4F9FF), textDim = Color(0xFFBFCEEE), textFaint = Color(0xFF94A8D0),
            onNeon = Color(0xFF07132C),
            wordmark = listOf(Color(0xFFFFFFFF), Color(0xFFA6FCFF), Color(0xFFAEADFF), Color(0xFFFFAAE3))
        )
    ),
    COSMOS(
        "cosmos", "Космос", "宇宙", "Орбита у газового гиганта, звёзды и туманности",
        ThemePalette(
            void = Color(0xFF01020A), night = Color(0xFF040817), panel = Color(0xFF080D22), panelHigh = Color(0xFF0E1533),
            primary = Color(0xFF6FD8FF), primarySoft = Color(0xFFC6EEFF), secondary = Color(0xFFFF7AD3),
            tertiary = Color(0xFF9D7CFF), highlight = Color(0xFFFFD36E),
            text = Color(0xFFEEF3FF), textDim = Color(0xFF9AA6CF), textFaint = Color(0xFF899BC8),
            onNeon = Color(0xFF031024),
            wordmark = listOf(Color(0xFFFFFFFF), Color(0xFF9FE8FF), Color(0xFFB9A2FF), Color(0xFFFF8AD8))
        )
    ),
    ORBIT(
        "orbit", "Дальний космос", "ORB", "Звёзды, янтарные кольца и свет далёкой планеты",
        ThemePalette(
            void = Color(0xFF080614), night = Color(0xFF100B24), panel = Color(0xFF1B1334), panelHigh = Color(0xFF291B46),
            primary = Color(0xFFFFCF84), primarySoft = Color(0xFFFFE7BB), secondary = Color(0xFFD49DFF),
            tertiary = Color(0xFF9378E5), highlight = Color(0xFF77E9E0),
            text = Color(0xFFF9EFFF), textDim = Color(0xFFD3BFE8), textFaint = Color(0xFFA38EBB),
            onNeon = Color(0xFF1A0E22),
            wordmark = listOf(Color(0xFFFFE7BB), Color(0xFFFFCF84), Color(0xFFD49DFF))
        )
    ),
    PEARL(
        "pearl", "Pearl", "PL", "Светлое стекло, индиго и перламутровое сияние",
        ThemePalette(
            void = Color(0xFFF1F6FF), night = Color(0xFFFDFDFF), panel = Color(0xFFF7FAFF), panelHigh = Color(0xFFDDE9FF),
            primary = Color(0xFF264EB8), primarySoft = Color(0xFF516FC2), secondary = Color(0xFF8D378A),
            tertiary = Color(0xFF5341AB), highlight = Color(0xFF94511F),
            text = Color(0xFF25242A), textDim = Color(0xFF55545B), textFaint = Color(0xFF77757D),
            onNeon = Color(0xFFFFFFFF),
            wordmark = listOf(Color(0xFF25242A), Color(0xFF264EB8), Color(0xFF94511F))
        )
    ),
    ANIME(
        "anime", "Аниме: закат", "アニメ", "Розовый закат над городом, панели манги и катакана",
        ThemePalette(
            void = Color(0xFF15091F), night = Color(0xFF231232), panel = Color(0xFF341B43), panelHigh = Color(0xFF472453),
            primary = Color(0xFFFF9BC4), primarySoft = Color(0xFFFFD6E8), secondary = Color(0xFFFFC58B),
            tertiary = Color(0xFFB8A0FF), highlight = Color(0xFFFFD59E),
            text = Color(0xFFFFF3FA), textDim = Color(0xFFE0BCD7), textFaint = Color(0xFFBE91B0),
            onNeon = Color(0xFF2C0C2A),
            wordmark = listOf(Color(0xFFFFE7F5), Color(0xFFFF9BC4), Color(0xFFFFC58B), Color(0xFFB8A0FF))
        )
    ),
    TIDE(
        "tide", "Глубина", "SEA", "Тёмная вода и свет подводных течений",
        ThemePalette(
            void = Color(0xFF051014), night = Color(0xFF081E24), panel = Color(0xFF112B32), panelHigh = Color(0xFF173B43),
            primary = Color(0xFF89F2CD), primarySoft = Color(0xFFC9FFEB), secondary = Color(0xFF6DDAF3),
            tertiary = Color(0xFF75B8FF), highlight = Color(0xFFF3DC9F),
            text = Color(0xFFEAFBF7), textDim = Color(0xFFACCCC6), textFaint = Color(0xFF80A7A2),
            onNeon = Color(0xFF091D20),
            wordmark = listOf(Color(0xFFC9FFEB), Color(0xFF89F2CD), Color(0xFF6DDAF3))
        )
    );

    val isLight: Boolean get() = this == PEARL

    companion object {
        val pickerOrder = listOf(COSMOS, ORBIT, ANIME, TIDE, NEON_CITY, PEARL)
        fun byId(id: String?): NexusTheme = entries.firstOrNull { it.id == id } ?: NEON_CITY
    }
}

/** The current theme as snapshot state: every screen that reads a [Cyber] colour follows a switch at once. */
object ThemeState {
    private const val PREFS = "nexus_profile"
    private const val KEY = "theme"

    private const val RING = "camera_ring"

    var theme: NexusTheme by mutableStateOf(NexusTheme.NEON_CITY)

    /** The live ring around the front camera; on by default, the owner can turn it off. */
    var cameraRing: Boolean by mutableStateOf(false)
        private set

    val palette: ThemePalette get() = theme.palette

    fun load(context: Context) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        theme = NexusTheme.byId(prefs.getString(KEY, null))
        cameraRing = prefs.getBoolean(RING, false)
    }

    fun saveCameraRing(context: Context, enabled: Boolean) {
        cameraRing = enabled
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(RING, enabled).apply()
    }

    fun save(context: Context, value: NexusTheme) {
        theme = value
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, value.id).apply()
    }
}

/** Japanese captions (katakana, kanji) in a bundled Noto Sans JP subset, so they never render as boxes. */
val JpFamily = FontFamily(Font(R.font.nexus_jp_bold, FontWeight.Bold))

val JpLabel = TextStyle(fontFamily = JpFamily, fontWeight = FontWeight.Bold, fontSize = 10.sp, letterSpacing = 1.sp)

fun String.hasCjk(): Boolean = any { ch ->
    val c = ch.code
    c in 0x3040..0x30FF || c in 0x4E00..0x9FFF || c in 0xFF61..0xFF9F
}

/** HUD captions per theme: katakana under the dock tabs in the anime world. */
object ThemeCaptions {
    fun tab(label: String): String? = if (ThemeState.theme != NexusTheme.ANIME) null else when (label.lowercase()) {
        "чат" -> "チャット"
        "совет" -> "評議会"
        "модули" -> "モジュール"
        "настройки" -> "設定"
        else -> null
    }

    /** NEX state words for the camera ring and the hologram plate in the anime world. */
    fun state(state: NexState, speaking: Boolean = false): String = if (speaking) "発話" else when (state) {
        NexState.STANDBY -> "待機"
        NexState.LISTENING -> "聴取"
        NexState.THINKING -> "思考"
        NexState.SUCCESS -> "成功"
        NexState.ATTENTION -> "注意"
        NexState.ERROR -> "異常"
        NexState.OFFLINE -> "未接続"
        NexState.SETUP -> "起動"
    }
}


/**
 * Wraps runs of Japanese characters in the bundled JP font so mixed HUD
 * captions like «審議中 · 8» render crisply next to the mono Latin/Cyrillic.
 */
fun cjkAware(text: String): androidx.compose.ui.text.AnnotatedString {
    if (!text.hasCjk()) return androidx.compose.ui.text.AnnotatedString(text)
    return androidx.compose.ui.text.buildAnnotatedString {
        var i = 0
        while (i < text.length) {
            val cjk = text.substring(i, i + 1).hasCjk()
            var j = i + 1
            while (j < text.length && text.substring(j, j + 1).hasCjk() == cjk) j++
            if (cjk) {
                pushStyle(androidx.compose.ui.text.SpanStyle(fontFamily = JpFamily, fontWeight = FontWeight.Bold))
                append(text.substring(i, j))
                pop()
            } else append(text.substring(i, j))
            i = j
        }
    }
}
