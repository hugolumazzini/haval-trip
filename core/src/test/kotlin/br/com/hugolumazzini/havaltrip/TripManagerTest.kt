package br.com.hugolumazzini.havaltrip

import br.com.hugolumazzini.havaltrip.domain.IgnitionState
import br.com.hugolumazzini.havaltrip.domain.TelemetrySample
import br.com.hugolumazzini.havaltrip.domain.TripStatus
import br.com.hugolumazzini.havaltrip.engine.TripManager
import br.com.hugolumazzini.havaltrip.storage.InMemoryTripStorage
import br.com.hugolumazzini.havaltrip.storage.SnapshotPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Máquina de estados, ignição e independência entre os contadores. */
class TripManagerTest {

    private var agora = 0L
    private val storage = InMemoryTripStorage()
    private var centralLigouEm: Long? = null
    private fun manager(policy: SnapshotPolicy = SnapshotPolicy()) =
        TripManager(storage = storage, policy = policy, clock = { agora }, centralLigouEm = { centralLigouEm })

    private var odometro = 10_000.0

    /** Dirige [segundos] a [velocidade], alimentando o manager amostra a amostra. */
    private fun TripManager.dirigir(
        segundos: Int,
        velocidade: Double,
        injecao: Double = 6.0,
        ignicao: IgnitionState = IgnitionState.ON,
    ) {
        repeat(segundos) {
            agora += 1000
            odometro += velocidade / 3600.0
            processTelemetry(
                TelemetrySample(agora, velocidade, injecao, odometro, 40.0, ignicao)
            )
        }
    }

    // ------------------------------------------------------------- independência

    @Test
    fun `zerar a Trip A nao encosta na Trip B`() {
        val m = manager()
        m.handleIgnitionChange(IgnitionState.ON)
        m.startTrip("A", "Trip A")
        m.startTrip("B", "Trip B")
        m.dirigir(3600, 60.0)

        val bAntes = m.state.value.trip("B")!!.metrics
        m.resetTrip("A")
        val bDepois = m.state.value.trip("B")!!.metrics

        assertEquals(0.0, m.state.value.trip("A")!!.metrics.distanceKm, 1e-9)
        assertEquals(bAntes, bDepois)
        assertEquals(60.0, bDepois.distanceKm, 1e-6)
    }

    @Test
    fun `pausar a Trip A nao para a Trip B`() {
        val m = manager()
        m.handleIgnitionChange(IgnitionState.ON)
        m.startTrip("A")
        m.startTrip("B")
        m.dirigir(600, 60.0)
        m.pauseTrip("A")
        m.dirigir(600, 60.0)

        val a = m.state.value.trip("A")!!.metrics
        val b = m.state.value.trip("B")!!.metrics
        assertEquals(10.0, a.distanceKm, 1e-6)
        assertEquals(20.0, b.distanceKm, 1e-6)
        assertEquals(TripStatus.PAUSED, m.state.value.trip("A")!!.status)
    }

    @Test
    fun `zerar a Trip A no meio da viagem nao mexe nos litros da Trip B`() {
        val m = manager()
        m.handleIgnitionChange(IgnitionState.ON)
        m.startTrip("A", "Trip A")
        m.startTrip("B", "Trip B")
        m.dirigir(3600, 60.0, injecao = 6.0)
        m.resetTrip("A")
        m.dirigir(3600, 60.0, injecao = 6.0)

        assertEquals(6.0, m.state.value.trip("A")!!.metrics.fuelLitres, 1e-6)
        assertEquals(12.0, m.state.value.trip("B")!!.metrics.fuelLitres, 1e-6)
    }

    @Test
    fun `todos os contadores contam sem ninguem inicia-los`() {
        val m = manager()
        m.handleIgnitionChange(IgnitionState.ON)
        m.dirigir(600, 60.0)

        // Ninguém tocou em A, B, C nem D. Todas contaram a mesma viagem.
        listOf("AUTO", "A", "B", "C", "D").forEach { id ->
            val trip = m.state.value.trip(id)!!
            assertEquals("contador $id", TripStatus.ACTIVE, trip.status)
            assertEquals("contador $id", 10.0, trip.metrics.distanceKm, 1e-6)
        }
    }

    @Test
    fun `so a pausa do motorista para um contador`() {
        val m = manager()
        m.handleIgnitionChange(IgnitionState.ON)
        m.pauseTrip("C")
        m.dirigir(600, 60.0)

        assertEquals(0.0, m.state.value.trip("C")!!.metrics.distanceKm, 1e-9)
        assertEquals(10.0, m.state.value.trip("D")!!.metrics.distanceKm, 1e-6)
    }

    @Test
    fun `uma Trip nova pode nascer sem tocar nas que ja existem`() {
        val m = manager()
        m.handleIgnitionChange(IgnitionState.ON)
        m.startTrip("A")
        m.dirigir(600, 60.0)
        m.startTrip("E", "Trip E")
        m.dirigir(600, 60.0)

        assertEquals(20.0, m.state.value.trip("A")!!.metrics.distanceKm, 1e-6)
        assertEquals(10.0, m.state.value.trip("E")!!.metrics.distanceKm, 1e-6)
        // As cinco de fábrica (a automática mais A–D) continuam lá, mais a E.
        assertEquals(6, m.state.value.trips.size)
    }

    // ------------------------------------------------------------- ignição

    @Test
    fun `ON para OFF para ON devolve a Trip ativa a contagem`() {
        val m = manager()
        m.handleIgnitionChange(IgnitionState.ON)
        m.startTrip("A")
        m.dirigir(600, 60.0)

        m.handleIgnitionChange(IgnitionState.OFF)
        assertEquals(TripStatus.STANDBY, m.state.value.trip("A")!!.status)

        m.handleIgnitionChange(IgnitionState.ON)
        assertEquals(TripStatus.ACTIVE, m.state.value.trip("A")!!.status)

        m.dirigir(600, 60.0)
        assertEquals(20.0, m.state.value.trip("A")!!.metrics.distanceKm, 1e-6)
    }

    @Test
    fun `Trip pausada continua pausada depois de desligar e ligar`() {
        val m = manager()
        m.handleIgnitionChange(IgnitionState.ON)
        m.startTrip("A")
        m.dirigir(600, 60.0)
        m.pauseTrip("A")

        m.handleIgnitionChange(IgnitionState.OFF)
        assertEquals(TripStatus.PAUSED, m.state.value.trip("A")!!.status)
        m.handleIgnitionChange(IgnitionState.ON)
        assertEquals(TripStatus.PAUSED, m.state.value.trip("A")!!.status)

        m.dirigir(600, 60.0)
        assertEquals(10.0, m.state.value.trip("A")!!.metrics.distanceKm, 1e-6)
    }

    @Test
    fun `carro desligado nao acumula tempo parado`() {
        val m = manager()
        m.handleIgnitionChange(IgnitionState.ON)
        m.startTrip("A")
        m.dirigir(300, 0.0)
        val paradoLigado = m.state.value.trip("A")!!.metrics.idleTimeS

        m.handleIgnitionChange(IgnitionState.OFF)
        m.dirigir(3600, 0.0, injecao = 0.0, ignicao = IgnitionState.OFF)

        assertEquals(paradoLigado, m.state.value.trip("A")!!.metrics.idleTimeS, 1e-9)
        assertEquals(300.0, paradoLigado, 1e-9)
    }

    @Test
    fun `as horas com o carro desligado nao viram tempo de viagem`() {
        val m = manager()
        m.handleIgnitionChange(IgnitionState.ON)
        m.startTrip("A")
        m.dirigir(600, 60.0)
        m.handleIgnitionChange(IgnitionState.OFF)

        agora += 8 * 3600 * 1000  // carro na garagem a noite toda
        m.handleIgnitionChange(IgnitionState.ON)
        m.dirigir(600, 60.0)

        assertEquals(1200.0, m.state.value.trip("A")!!.metrics.totalTimeS, 1e-6)
    }

    @Test
    fun `amostra com ignicao diferente vira mudanca de estado sozinha`() {
        val m = manager()
        m.handleIgnitionChange(IgnitionState.ON)
        m.startTrip("A")
        m.dirigir(60, 60.0)
        // A central nem sempre recebe o evento: a amostra é a única pista.
        m.dirigir(60, 0.0, injecao = 0.0, ignicao = IgnitionState.OFF)
        assertEquals(TripStatus.STANDBY, m.state.value.trip("A")!!.status)
        assertEquals(IgnitionState.OFF, m.state.value.live.ignition)
    }

    @Test
    fun `Trip iniciada com o carro desligado espera em standby`() {
        val m = manager()
        m.startTrip("A")
        assertEquals(TripStatus.STANDBY, m.state.value.trip("A")!!.status)
        m.handleIgnitionChange(IgnitionState.ON)
        assertEquals(TripStatus.ACTIVE, m.state.value.trip("A")!!.status)
    }

    // ------------------------------------------------- Trip automática

    @Test
    fun `cinco minutos de chave fora zeram a Trip automatica`() {
        val m = manager()
        m.handleIgnitionChange(IgnitionState.ON)
        m.dirigir(600, 60.0)
        assertEquals(10.0, m.state.value.trip("AUTO")!!.metrics.distanceKm, 1e-6)

        m.handleIgnitionChange(IgnitionState.OFF)
        agora += 5 * 60 * 1000
        m.handleIgnitionChange(IgnitionState.ON)

        val auto = m.state.value.trip("AUTO")!!
        assertEquals(0.0, auto.metrics.distanceKm, 1e-9)
        assertEquals(0.0, auto.metrics.totalTimeS, 1e-9)
        // Continua contando: a viagem nova começa sozinha, sem apertar nada.
        assertEquals(TripStatus.ACTIVE, auto.status)
        m.dirigir(600, 60.0)
        assertEquals(10.0, m.state.value.trip("AUTO")!!.metrics.distanceKm, 1e-6)
    }

    @Test
    fun `app morto junto com o carro ainda zera a Trip automatica ao voltar`() {
        val m = manager()
        m.handleIgnitionChange(IgnitionState.ON)
        m.dirigir(600, 60.0)
        m.flush()
        assertEquals(10.0, m.state.value.trip("AUTO")!!.metrics.distanceKm, 1e-6)

        // A central corta a energia sem avisar: ninguém chama handleIgnitionChange.
        agora += 8 * 60 * 60 * 1000
        val depois = manager()
        depois.dirigir(1, 0.0)

        val auto = depois.state.value.trip("AUTO")!!
        assertEquals(0.0, auto.metrics.distanceKm, 1e-9)
        assertEquals(1, depois.state.value.history.count { it.tripId == "AUTO" })
    }

    @Test
    fun `app fechado no meio da viagem nao zera a Trip automatica`() {
        val m = manager()
        m.handleIgnitionChange(IgnitionState.ON)
        m.dirigir(600, 60.0)
        m.flush()

        // Dez minutos fora do ar, mas o carro andou: era outro app na tela.
        agora += 10 * 60 * 1000
        odometro += 12.0
        val depois = manager()
        depois.dirigir(1, 60.0)

        // Os 10 km de antes seguem lá — a viagem continua de onde parou.
        assertTrue(depois.state.value.trip("AUTO")!!.metrics.distanceKm >= 10.0)
    }

    @Test
    fun `parada curta no posto nao zera a Trip automatica`() {
        val m = manager()
        m.handleIgnitionChange(IgnitionState.ON)
        m.dirigir(600, 60.0)

        m.handleIgnitionChange(IgnitionState.OFF)
        agora += 4 * 60 * 1000 + 59_000  // um segundo abaixo do limite
        m.handleIgnitionChange(IgnitionState.ON)
        m.dirigir(600, 60.0)

        assertEquals(20.0, m.state.value.trip("AUTO")!!.metrics.distanceKm, 1e-6)
    }

    @Test
    fun `a zeragem automatica arquiva a viagem em vez de apaga-la`() {
        val m = manager()
        m.handleIgnitionChange(IgnitionState.ON)
        m.dirigir(600, 60.0)
        m.handleIgnitionChange(IgnitionState.OFF)
        agora += 30 * 60 * 1000
        m.handleIgnitionChange(IgnitionState.ON)

        assertEquals(1, m.state.value.history.size)
        val registro = m.state.value.history.first()
        assertEquals("AUTO", registro.tripId)
        assertEquals(10.0, registro.metrics.distanceKm, 1e-6)
        assertTrue("arquivada sozinha, não pelo motorista", registro.automatic)
    }

    @Test
    fun `viagem sem distancia nao entope o historico`() {
        val m = manager()
        m.handleIgnitionChange(IgnitionState.ON)
        // Ligou, não saiu do lugar, desligou: não é viagem nenhuma.
        m.dirigir(20, 0.0)
        m.handleIgnitionChange(IgnitionState.OFF)
        agora += 30 * 60 * 1000
        m.handleIgnitionChange(IgnitionState.ON)

        assertTrue(m.state.value.history.isEmpty())
    }

    @Test
    fun `a zeragem automatica nao encosta nas Trips manuais`() {
        val m = manager()
        m.handleIgnitionChange(IgnitionState.ON)
        m.startTrip("A")
        m.dirigir(600, 60.0)

        m.handleIgnitionChange(IgnitionState.OFF)
        agora += 60 * 60 * 1000
        m.handleIgnitionChange(IgnitionState.ON)

        assertEquals(10.0, m.state.value.trip("A")!!.metrics.distanceKm, 1e-6)
        assertEquals(0.0, m.state.value.trip("AUTO")!!.metrics.distanceKm, 1e-9)
    }

    @Test
    fun `arquivar a Trip automatica na mao ja comeca a viagem seguinte`() {
        val m = manager()
        m.handleIgnitionChange(IgnitionState.ON)
        m.dirigir(600, 60.0)
        assertNotNull(m.saveToHistory("AUTO"))

        assertEquals(TripStatus.ACTIVE, m.state.value.trip("AUTO")!!.status)
        m.dirigir(600, 60.0)
        assertEquals(10.0, m.state.value.trip("AUTO")!!.metrics.distanceKm, 1e-6)
    }

    // ------------------------------------------------------------- histórico

    @Test
    fun `renomear uma viagem nao mexe no nome do contador`() {
        val m = manager()
        m.handleIgnitionChange(IgnitionState.ON)
        m.dirigir(600, 60.0)
        val registro = m.saveToHistory("A")!!

        assertTrue(m.renameRecord(registro.recordId, "  Praia de janeiro  "))
        assertEquals("Praia de janeiro", m.state.value.history.first().label)
        // O contador continua sendo a Trip A; foi a viagem que ganhou nome.
        assertEquals("Trip A", m.state.value.trip("A")!!.label)
    }

    @Test
    fun `nome em branco nao apaga o nome da viagem`() {
        val m = manager()
        m.handleIgnitionChange(IgnitionState.ON)
        m.dirigir(600, 60.0)
        val registro = m.saveToHistory("A")!!

        assertTrue(!m.renameRecord(registro.recordId, "   "))
        assertEquals("Trip A", m.state.value.history.first().label)
    }

    @Test
    fun `excluir tira a viagem do historico e deixa as outras`() {
        val m = manager()
        m.handleIgnitionChange(IgnitionState.ON)
        m.dirigir(600, 60.0)
        val primeira = m.saveToHistory("A")!!
        m.dirigir(600, 60.0)
        val segunda = m.saveToHistory("A")!!

        assertTrue(m.deleteRecord(primeira.recordId))
        assertEquals(listOf(segunda.recordId), m.state.value.history.map { it.recordId })
        // Apagar de novo não quebra nem apaga outra coisa.
        assertTrue(!m.deleteRecord(primeira.recordId))
        assertEquals(1, m.state.value.history.size)
    }

    @Test
    fun `arquivar guarda a viagem e ja recomeca a contagem`() {
        val m = manager()
        m.handleIgnitionChange(IgnitionState.ON)
        m.dirigir(3600, 60.0)

        val registro = m.saveToHistory("A")
        assertNotNull(registro)
        assertEquals(60.0, registro!!.metrics.distanceKm, 1e-6)
        assertEquals(0.0, m.state.value.trip("A")!!.metrics.distanceKm, 1e-9)
        // Não para: a próxima viagem já está sendo contada.
        assertEquals(TripStatus.ACTIVE, m.state.value.trip("A")!!.status)
        m.dirigir(600, 60.0)
        assertEquals(10.0, m.state.value.trip("A")!!.metrics.distanceKm, 1e-6)
        assertEquals(1, m.state.value.history.size)
    }

    @Test
    fun `arquivar um contador pausado nao o tira da pausa`() {
        val m = manager()
        m.handleIgnitionChange(IgnitionState.ON)
        m.dirigir(600, 60.0)
        m.pauseTrip("A")
        assertNotNull(m.saveToHistory("A"))

        assertEquals(TripStatus.PAUSED, m.state.value.trip("A")!!.status)
        m.dirigir(600, 60.0)
        assertEquals(0.0, m.state.value.trip("A")!!.metrics.distanceKm, 1e-9)
    }

    @Test
    fun `o historico e uma copia congelada`() {
        val m = manager()
        m.handleIgnitionChange(IgnitionState.ON)
        m.startTrip("A")
        m.dirigir(600, 60.0)
        val registro = m.saveToHistory("A")!!

        m.startTrip("A")
        m.dirigir(600, 90.0)

        assertEquals(10.0, m.state.value.history.first().metrics.distanceKm, 1e-6)
        assertEquals(10.0, registro.metrics.distanceKm, 1e-6)
    }

    @Test
    fun `arquivar Trip vazia nao suja o historico`() {
        val m = manager()
        assertNull(m.saveToHistory("A"))
        assertNull(m.saveToHistory("nao-existe"))
        assertTrue(m.state.value.history.isEmpty())
    }

    // ------------------------------------------------------------- ajustes

    @Test
    fun `reduzir os contadores esconde os ultimos e congela o que eles mediram`() {
        val m = manager()
        m.handleIgnitionChange(IgnitionState.ON)
        m.dirigir(600, 60.0)
        val dAntes = m.state.value.trip("D")!!.metrics.distanceKm
        assertEquals(10.0, dAntes, 1e-6)

        m.definirContadoresManuais(2)
        // Some da lista: sobram a automática mais A e B.
        assertEquals(3, m.state.value.trips.size)
        assertNull(m.state.value.trip("D"))

        // Escondido não conta: dirigir mais não pode mexer no que ele já tinha.
        m.dirigir(600, 60.0)
        m.definirContadoresManuais(4)
        assertEquals(dAntes, m.state.value.trip("D")!!.metrics.distanceKm, 1e-9)
        // E o que ficou à mostra andou os dois trechos.
        assertEquals(20.0, m.state.value.trip("A")!!.metrics.distanceKm, 1e-6)
    }

    @Test
    fun `esconder o contador em foco passa o foco para um visivel`() {
        val m = manager()
        m.selectTrip("D")
        m.definirContadoresManuais(1)
        assertNotNull(m.state.value.selectedTripId)
        assertNotNull(m.state.value.trip(m.state.value.selectedTripId!!))
    }

    @Test
    fun `a zeragem automatica da Viagem atual e configuravel`() {
        val m = manager()
        m.definirZeragemAutomatica(30.0)
        m.handleIgnitionChange(IgnitionState.ON)
        m.dirigir(600, 60.0)
        assertEquals(10.0, m.state.value.trip(TripManager.ID_AUTOMATICA)!!.metrics.distanceKm, 1e-6)

        m.handleIgnitionChange(IgnitionState.OFF)
        agora += 31_000
        m.handleIgnitionChange(IgnitionState.ON)
        assertEquals(0.0, m.state.value.trip(TripManager.ID_AUTOMATICA)!!.metrics.distanceKm, 1e-9)
    }

    @Test
    fun `reiniciar a central no meio da viagem nao zera a Viagem atual`() {
        val m = manager()
        m.handleIgnitionChange(IgnitionState.ON)
        m.dirigir(600, 60.0)
        assertEquals(10.0, m.state.value.trip(TripManager.ID_AUTOMATICA)!!.metrics.distanceKm, 1e-6)
        m.flush()

        // A central reinicia: o app morre com a ignição ainda ligada e volta
        // um minuto e meio depois, com o carro parado no mesmo lugar.
        agora += 90_000
        val depois = manager()
        depois.dirigir(10, 60.0)

        assertTrue(depois.state.value.trip(TripManager.ID_AUTOMATICA)!!.metrics.distanceKm > 10.0)
        assertTrue(depois.state.value.history.isEmpty())
    }

    @Test
    fun `carro dormindo com o app morto ainda zera a Viagem atual`() {
        val m = manager()
        m.handleIgnitionChange(IgnitionState.ON)
        m.dirigir(600, 60.0)
        m.flush()

        // A energia caiu junto com a chave: nenhuma ignição desligada foi vista,
        // e o carro só voltou horas depois, parado no mesmo hodômetro.
        agora += 6 * 60 * 60 * 1000L
        val depois = manager()
        depois.dirigir(10, 60.0)

        assertTrue(depois.state.value.trip(TripManager.ID_AUTOMATICA)!!.metrics.distanceKm < 1.0)
        assertEquals(1, depois.state.value.history.size)
    }

    @Test
    fun `chave fora na volta respeita a zeragem curta escolhida pelo motorista`() {
        val m = manager()
        // O motorista pediu para a Viagem atual fechar um minuto depois da
        // chave sair. O piso que protege o reinício da central não pode passar
        // por cima dessa escolha.
        m.definirZeragemAutomatica(60.0)
        m.handleIgnitionChange(IgnitionState.ON)
        m.dirigir(600, 60.0)
        m.flush()

        // A energia caiu junto com a chave, sem o app ver a ignição desligar.
        // Ao voltar, noventa segundos depois, o carro está com a chave fora.
        agora += 90_000
        val depois = manager()
        depois.dirigir(40, 0.0, ignicao = IgnitionState.OFF)

        assertEquals(0.0, depois.state.value.trip(TripManager.ID_AUTOMATICA)!!.metrics.distanceKm, 1e-9)
        assertEquals(1, depois.state.value.history.size)
    }

    @Test
    fun `o READY que demora a chegar depois do reinicio nao zera a viagem`() {
        val m = manager()
        m.definirZeragemAutomatica(60.0)
        m.handleIgnitionChange(IgnitionState.ON)
        m.dirigir(600, 60.0)
        m.flush()

        // A central reiniciou com o carro ligado e parado num sinal. O Shisuku
        // sobe junto e demora a reemitir o driving_ready_state: nos primeiros
        // segundos o app lê "desligado" sem o carro ter desligado.
        agora += 90_000
        val depois = manager()
        depois.dirigir(10, 0.0, ignicao = IgnitionState.OFF)
        // O READY chega, e o carro volta a andar.
        depois.dirigir(60, 60.0)

        assertTrue(depois.state.value.trip(TripManager.ID_AUTOMATICA)!!.metrics.distanceKm > 10.0)
        assertTrue(depois.state.value.history.isEmpty())
    }

    // ------------------------------------------------------------- hodômetro

    @Test
    fun `o hodometro vitalicio e lido e nunca alterado pela Trip`() {
        val m = manager()
        m.handleIgnitionChange(IgnitionState.ON)
        val partida = odometro
        m.startTrip("A")
        m.dirigir(3600, 60.0)

        val trip = m.state.value.trip("A")!!
        // A partida é fixada na primeira amostra, que já vem com o carro
        // andando: a tolerância cobre esse primeiro segundo de deslocamento.
        assertEquals(partida, trip.odometerStartKm!!, 0.05)
        assertEquals(partida + 60.0, m.state.value.live.odometerTotalKm, 1e-3)
        // Zerar a Trip não mexe no hodômetro do carro.
        m.resetTrip("A")
        assertEquals(partida + 60.0, m.state.value.live.odometerTotalKm, 1e-3)
    }

    // ------------------------------------------------- partida atrasada

    /** Dirige, desliga direito e deixa o carro parado [horas]; devolve o app de volta, sem amostra ainda. */
    private fun noiteParado(horas: Int): TripManager {
        val m = manager()
        m.handleIgnitionChange(IgnitionState.ON)
        m.dirigir(600, 60.0)
        m.handleIgnitionChange(IgnitionState.OFF)
        agora += horas * 60L * 60 * 1000
        return manager()
    }

    @Test
    fun `a viagem comeca quando a central ligou, nao quando o app leu o carro`() {
        val depois = noiteParado(8)
        centralLigouEm = agora
        agora += 45_000 // Android subindo e Shizuku ficando pronto
        depois.dirigir(1, 0.0)

        val auto = depois.state.value.trip("AUTO")!!
        assertEquals(centralLigouEm, auto.startedAtMs)
        // Da central ligar até a amostra: 45 s + o 1 s do passo; como parado, sem mexer na média.
        assertEquals(46.0, auto.metrics.totalTimeS, 1e-6)
        assertEquals(46.0, auto.metrics.idleTimeS, 1e-6)
        assertEquals(1, depois.state.value.history.count { it.tripId == "AUTO" })
    }

    @Test
    fun `central que nao dormiu nao recupera tempo nenhum`() {
        val m = manager()
        m.handleIgnitionChange(IgnitionState.ON)
        m.dirigir(600, 60.0)
        // Central ligada desde antes de a chave sair: o app só reiniciou.
        centralLigouEm = agora - 60_000
        m.handleIgnitionChange(IgnitionState.OFF)
        agora += 10 * 60 * 1000
        val depois = manager()
        depois.dirigir(1, 0.0)

        assertEquals(1.0, depois.state.value.trip("AUTO")!!.metrics.totalTimeS, 1e-6)
    }

    @Test
    fun `app que ja lia o carro desligado viu a chave entrar e nao recupera`() {
        val depois = noiteParado(8)
        centralLigouEm = agora
        agora += 20_000
        // A porta acordou a central; o app lê o carro desligado por 2 min.
        depois.dirigir(120, 0.0, injecao = 0.0, ignicao = IgnitionState.OFF)
        depois.dirigir(1, 0.0)

        val auto = depois.state.value.trip("AUTO")!!
        assertEquals(1.0, auto.metrics.totalTimeS, 1e-6)
        assertEquals(agora, auto.startedAtMs)
    }
}
