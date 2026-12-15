package br.com.hugolumazzini.havaltrip.painel

import android.content.Context
import android.view.Display
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import br.com.hugolumazzini.havaltrip.domain.JanelasDoSistema
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * A barra inferior do AutoPanel na tela principal.
 *
 * Ela é uma sobreposição de outro app: não entra nos recuos do sistema, então
 * o Android não afasta nada dela. Sem Shizuku, nada muda.
 *
 * Se ela está levantada vem da propriedade que o próprio AutoPanel publica
 * ([PROPRIEDADE], v1.23.0): a janela dele nunca sai da tela — recolhida, ela
 * só desce 20 dp e esvazia —, então pela janela não dá para saber. A janela
 * serve para a altura, que muda com o ajuste de posição da barra dele.
 */
object BarraDoAutoPanel {

    private const val PACOTE = "dev.leonardovin.havalbottombar"
    private const val PROPRIEDADE = "debug.havalbar.visible"
    const val INTERVALO_MS = 2_000L

    /** Último valor registrado no histórico, para só registrar mudanças. */
    @Volatile private var ultimaRegistrada = -1

    /** Px do rodapé da tela principal tapados pela barra; 0 com ela recolhida ou sem Shizuku. */
    fun medir(context: Context): Int {
        if (ShizukuShell.situacao() != ShizukuShell.Situacao.PRONTO) return 0
        val levantada = ShizukuShell.rodar("getprop $PROPRIEDADE")?.trim() == "1"
        val saida = if (levantada) {
            ShizukuShell.rodar("dumpsys window windows | grep -E '${JanelasDoSistema.FILTRO}'")
        } else {
            null
        }
        val px = saida?.let {
            JanelasDoSistema.alturaNoRodape(
                JanelasDoSistema.listar(it), Display.DEFAULT_DISPLAY, PACOTE,
                context.resources.displayMetrics.heightPixels / 3,
            )
        } ?: 0
        if (px != ultimaRegistrada) {
            ultimaRegistrada = px
            registrar(context, levantada, px, saida)
        }
        return px
    }

    // A linha de atributos de cada janela dele entra no histórico porque o
    // formato do dumpsys muda entre versões do Android, e é por ela que se
    // confere a leitura no carro.
    private fun registrar(context: Context, levantada: Boolean, px: Int, saida: String?) {
        val atributos = saida?.lines().orEmpty()
            .fold(mutableListOf<String>() to false) { (linhas, dele), linha ->
                val agora = if ("Window #" in linha) PACOTE in linha else dele
                if (agora && "mAttrs=" in linha) linhas += linha.trim()
                linhas to agora
            }.first
        HistoricoDaDespedida.iniciar(context.applicationContext)
        HistoricoDaDespedida.info(
            "📏 Barra do AutoPanel ${if (levantada) "levantada" else "recolhida"}: tapando $px px do rodapé" +
                if (atributos.isEmpty()) "" else ". Janelas dele: " + atributos.joinToString(" ¦ ").take(700),
        )
    }
}

/** O recuo de baixo para a tela não ficar embaixo da barra do AutoPanel, conferido enquanto ela está na frente. */
@Composable
fun recuoDaBarraDoAutoPanel(): Dp {
    val contexto = LocalContext.current
    val ciclo = LocalLifecycleOwner.current
    var px by remember { mutableIntStateOf(0) }
    LaunchedEffect(ciclo) {
        ciclo.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                px = withContext(Dispatchers.IO) { BarraDoAutoPanel.medir(contexto) }
                delay(BarraDoAutoPanel.INTERVALO_MS)
            }
        }
    }
    val alvo = with(LocalDensity.current) { px.toDp() }
    val recuo by animateDpAsState(alvo, label = "recuoDaBarra")
    return recuo
}
