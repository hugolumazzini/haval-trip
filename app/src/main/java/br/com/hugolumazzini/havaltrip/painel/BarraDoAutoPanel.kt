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
 * o Android não afasta nada dela. A única forma de saber se ela está na tela é
 * olhar a lista de janelas pelo Shizuku. Sem Shizuku, nada muda.
 */
object BarraDoAutoPanel {

    private const val PACOTE = "dev.leonardovin.havalbottombar"
    const val INTERVALO_MS = 2_000L

    /** Último valor registrado no histórico, para só registrar mudanças. */
    @Volatile private var ultimaRegistrada = -1

    /** Px do rodapé da tela principal tapados pela barra; 0 sem barra ou sem Shizuku. */
    fun medir(context: Context): Int {
        if (ShizukuShell.situacao() != ShizukuShell.Situacao.PRONTO) return 0
        val saida = ShizukuShell.rodar("dumpsys window windows | grep -E '${JanelasDoSistema.FILTRO}'") ?: return 0
        val alturaDaTela = context.resources.displayMetrics.heightPixels
        val px = JanelasDoSistema.alturaNoRodape(
            JanelasDoSistema.listar(saida), Display.DEFAULT_DISPLAY, PACOTE, alturaDaTela / 3,
        )
        if (px != ultimaRegistrada) {
            ultimaRegistrada = px
            registrar(context, px, saida)
        }
        return px
    }

    // As linhas cruas entram no histórico porque o formato do dumpsys muda entre
    // versões do Android, e é por elas que se confere a leitura no carro.
    private fun registrar(context: Context, px: Int, saida: String) {
        val cruas = saida.lines()
            .fold(mutableListOf<String>() to false) { (linhas, dentro), linha ->
                val cabecalho = "Window #" in linha
                val agora = if (cabecalho) PACOTE in linha else dentro
                if (agora) linhas += linha.trim()
                linhas to agora
            }.first
        HistoricoDaDespedida.iniciar(context.applicationContext)
        HistoricoDaDespedida.info(
            "📏 Barra do AutoPanel tapando $px px do rodapé. Janelas dele: " +
                cruas.joinToString(" ¦ ").ifEmpty { "nenhuma" }.take(900),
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
