package com.mesacerta.impressora

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class DuasImpressorasTest {

    private val segundo = 1000L
    private val minuto = 60 * segundo
    private var agora = 0L

    private val cozinha = Posto(null, "Cozinha", ComandaBuilder.Letra()) { agora }
    private val bar = Posto(Posto.SETOR_BAR, "Bar", ComandaBuilder.Letra()) { agora }
    private val despacho = Despacho(cozinha, bar).apply { duas = true }

    /** Uma tentativa na impressora em que o pedido sairia agora, como o serviço faz. */
    private fun tentar(dono: Posto, id: String, saiu: Boolean): Posto {
        val onde = despacho.destino(dono)
        if (saiu) {
            if (onde === dono) dono.controle.marcarImpresso(id)
            else { dono.controle.marcarImpressoNaOutra(id); onde.controle.impressoraVoltou() }
            dono.controle.concluir(id)
        } else if (onde === dono) {
            dono.controle.registrarFalha(id, daImpressora = true)
        } else {
            onde.controle.impressoraFalhou()
            dono.controle.registrarFalhaNaOutra(id)
        }
        dono.controle.liberar(id)
        return onde
    }

    private fun barForaDoAr() {
        for (id in despacho.escolher(bar, listOf("chopp"))) tentar(bar, id, saiu = false)
        agora += Despacho.BAR_NA_COZINHA_MS
    }

    @Test
    fun cadaUmNaSuaImpressora() {
        assertEquals(listOf("chopp"), despacho.escolher(bar, listOf("chopp")))
        assertSame(bar, tentar(bar, "chopp", saiu = true))
        assertEquals(listOf("bife"), despacho.escolher(cozinha, listOf("bife")))
        assertSame(cozinha, tentar(cozinha, "bife", saiu = true))
    }

    @Test
    fun barSemResponderSaiNaCozinha() {
        for (id in despacho.escolher(bar, listOf("chopp"))) tentar(bar, id, saiu = false)
        agora += Despacho.BAR_NA_COZINHA_MS - segundo
        assertSame("ainda espera a do bar", bar, despacho.destino(bar))
        agora += segundo
        assertSame(cozinha, despacho.destino(bar))
        // O que esperava e o que chegou agora saem os dois, sem passar pela impressora do bar.
        assertEquals(listOf("chopp", "suco"), despacho.escolher(bar, listOf("chopp", "suco")))
        assertSame(cozinha, tentar(bar, "chopp", saiu = true))
        assertSame(cozinha, tentar(bar, "suco", saiu = true))
        assertEquals(0, bar.controle.esperandoImpressora())
        assertTrue("a do bar continua fora", despacho.barNaCozinha())
        assertEquals(emptyList<String>(), despacho.escolher(bar, listOf("chopp", "suco")))
    }

    @Test
    fun pedidoDaCozinhaNuncaSaiNoBar() {
        for (id in despacho.escolher(cozinha, listOf("bife"))) tentar(cozinha, id, saiu = false)
        agora += 60 * minuto
        assertSame(cozinha, despacho.destino(cozinha))
    }

    @Test
    fun asDuasForaOPedidoDoBarEspera() {
        barForaDoAr()
        for (id in despacho.escolher(cozinha, listOf("bife"))) tentar(cozinha, id, saiu = false)
        assertSame("a cozinha também não responde", bar, despacho.destino(bar))
        // A da cozinha caiu bem na hora em que ia sair o pedido do bar
        val outra = Despacho(cozinha, bar).apply { duas = true }
        cozinha.controle.impressoraVoltou(); cozinha.controle.concluir("bife")
        assertEquals(listOf("chopp"), outra.escolher(bar, listOf("chopp")))
        assertSame(cozinha, tentar(bar, "chopp", saiu = false))
        assertEquals("volta a esperar", 1, bar.controle.esperandoImpressora())
        assertFalse(cozinha.controle.pareceBoa())
        // Ninguém da cozinha espera por ela: quem descobre que voltou é o teste de conexão.
        assertFalse(cozinha.controle.deveTestarConexao())
        agora += 15 * segundo
        assertTrue(cozinha.controle.deveTestarConexao())
        assertFalse("um teste por vez", cozinha.controle.deveTestarConexao())
        cozinha.controle.terminouTeste(respondeu = true)
        assertEquals(listOf("chopp"), outra.escolher(bar, listOf("chopp")))
        assertSame(cozinha, tentar(bar, "chopp", saiu = true))
    }

    @Test
    fun aDoBarVoltouEOsPedidosVoltamParaEla() {
        barForaDoAr()
        assertFalse("tem pedido esperando: é ele quem testa", bar.controle.deveTestarConexao())
        for (id in despacho.escolher(bar, listOf("chopp"))) tentar(bar, id, saiu = true) // na cozinha
        assertTrue("ninguém mais testaria", bar.controle.deveTestarConexao())
        bar.controle.terminouTeste(respondeu = false)
        assertFalse("espera para testar de novo", bar.controle.deveTestarConexao())
        agora += 2 * minuto
        assertTrue(bar.controle.deveTestarConexao())
        bar.controle.terminouTeste(respondeu = true)
        assertSame(bar, despacho.destino(bar))
        for (id in despacho.escolher(bar, listOf("suco"))) assertSame(bar, tentar(bar, id, saiu = true))
        assertEquals(0, bar.controle.falhasSeguidas())
    }

    @Test
    fun aceitaAConexaoMasNaoImprime() {
        // Sem papel: conecta, só que o papel não sai. O pedido não pode esperar mais 2 minutos.
        barForaDoAr()
        for (id in despacho.escolher(bar, listOf("chopp"))) tentar(bar, id, saiu = true)
        assertTrue(bar.controle.deveTestarConexao())
        bar.controle.terminouTeste(respondeu = true)
        for (id in despacho.escolher(bar, listOf("suco"))) assertSame(bar, tentar(bar, id, saiu = false))
        assertEquals("na consulta seguinte já vai para a cozinha", listOf("suco"), despacho.escolher(bar, listOf("suco")))
        assertSame(cozinha, tentar(bar, "suco", saiu = true))
    }

    @Test
    fun ligaramOBluetoothComecaDoZero() {
        barForaDoAr()
        assertTrue(despacho.barNaCozinha())
        bar.controle.testarJa(doZero = true)
        assertSame(bar, despacho.destino(bar))
    }

    @Test
    fun umaImpressoraSoContinuaComoEra() {
        despacho.duas = false
        for (id in despacho.escolher(cozinha, listOf("a", "b"))) tentar(cozinha, id, saiu = false)
        agora += 30 * minuto
        assertSame(cozinha, despacho.destino(cozinha))
        assertFalse(despacho.barNaCozinha())
        assertFalse(despacho.deveDarPassagem(cozinha, 5 * minuto, conectaRapido = true))
        val feitas = mutableListOf<Int>()
        for (n in 1..3) despacho.esteira.por(cozinha) { feitas += n }
        while (true) (despacho.esteira.proxima() ?: break).fazer()
        assertEquals("na ordem em que chegou", listOf(1, 2, 3), feitas)
    }

    @Test
    fun quemFuncionaPassaNaFrente() {
        val feitas = mutableListOf<String>()
        fun por(dono: Posto, nome: String) = despacho.esteira.por(dono) { feitas += "$nome em ${it.nome}" }
        fun fazerTudo() { while (true) (despacho.esteira.proxima() ?: break).fazer() }
        por(bar, "chopp"); por(cozinha, "bife"); por(bar, "suco")
        fazerTudo()
        assertEquals("as duas boas: na ordem", listOf("chopp em Bar", "bife em Cozinha", "suco em Bar"), feitas)

        feitas.clear()
        bar.controle.impressoraFalhou()
        por(bar, "chopp"); por(bar, "suco"); por(cozinha, "bife"); por(cozinha, "arroz")
        fazerTudo()
        assertEquals("a do bar não responde", listOf("bife em Cozinha", "arroz em Cozinha", "chopp em Bar", "suco em Bar"), feitas)

        feitas.clear()
        por(bar, "chopp")
        despacho.esteira.por(bar, soNela = true) { feitas += "teste em ${it.nome}" }
        agora += Despacho.BAR_NA_COZINHA_MS // passou a sair na cozinha enquanto esperava a vez
        por(cozinha, "bife")
        fazerTudo()
        assertEquals("o papel de teste não muda de impressora", listOf("chopp em Cozinha", "bife em Cozinha", "teste em Bar"), feitas)
        assertNull(despacho.esteira.proxima())
    }

    @Test
    fun impressoraQueNaoRespondePerdeAVez() {
        assertFalse("ninguém espera", despacho.deveDarPassagem(bar, 5 * minuto, conectaRapido = true))
        despacho.esteira.por(bar) { }
        assertFalse("só tem pedido para ela mesma", despacho.deveDarPassagem(bar, 5 * minuto, conectaRapido = true))
        despacho.esteira.por(cozinha) { }
        assertFalse(despacho.deveDarPassagem(bar, 9 * segundo, conectaRapido = true))
        assertTrue(despacho.deveDarPassagem(bar, 10 * segundo, conectaRapido = true))
        assertFalse("nunca conectou: pode ser o jeito dela", despacho.deveDarPassagem(bar, 59 * segundo, conectaRapido = false))
        assertTrue(despacho.deveDarPassagem(bar, 60 * segundo, conectaRapido = false))
        bar.controle.impressoraFalhou()
        assertTrue("já falhou: não espera tanto", despacho.deveDarPassagem(bar, 10 * segundo, conectaRapido = false))
    }

    @Test
    fun nenhumaRespondeACozinhaVemAntes() {
        bar.controle.impressoraFalhou(); cozinha.controle.impressoraFalhou()
        val feitas = mutableListOf<String>()
        despacho.esteira.por(bar) { feitas += "bar" }
        despacho.esteira.por(cozinha) { feitas += "cozinha" }
        // O pedido do bar tem a cozinha de reserva; o da cozinha não tem outra.
        assertTrue(despacho.deveDarPassagem(bar, 10 * segundo, conectaRapido = true))
        assertFalse(despacho.deveDarPassagem(cozinha, 60 * segundo, conectaRapido = true))
        while (true) (despacho.esteira.proxima() ?: break).fazer()
        assertEquals(listOf("cozinha", "bar"), feitas)
        // Uma impressora nunca perde a vez para ela mesma.
        cozinha.controle.impressoraVoltou()
        despacho.esteira.por(cozinha) { }
        assertFalse(despacho.deveDarPassagem(cozinha, 5 * minuto, conectaRapido = false))
    }

    @Test
    fun aEsteiraEsperaChegar() {
        val feitas = java.util.Collections.synchronizedList(mutableListOf<Int>())
        val fim = java.util.concurrent.CountDownLatch(50)
        val imprime = Thread { while (fim.count > 0) despacho.esteira.esperarProxima().fazer() }
        imprime.isDaemon = true
        imprime.start()
        for (n in 1..50) { despacho.esteira.por(if (n % 2 == 0) bar else cozinha) { feitas += n; fim.countDown() }; if (n % 10 == 0) Thread.sleep(2) }
        assertTrue(fim.await(5, java.util.concurrent.TimeUnit.SECONDS))
        assertEquals((1..50).toList(), feitas)
    }

    // ---- O papel

    private fun texto(papel: ByteArray): List<String> = String(papel, Charsets.ISO_8859_1)
        .replace(Regex("\u001B@|\u001B[!aEt3M].|\u001D[!V].|\u001C\\.", RegexOption.DOT_MATCHES_ALL), "").lines().map { it.trim() }.filter { it.isNotEmpty() }

    @Test
    fun oPapelDoBar() {
        val itens = listOf(ItemPedido(2, "Chopp Pilsen", 9.0))
        val noBar = texto(ComandaBuilder.montarComanda(Pedido("1", "6", "", itens = itens, setor = "bar")))
        assertEquals("uma via só, mesmo com 2 vias ligadas", listOf("MESA 6", "BAR"), noBar.take(2))
        assertEquals(1, noBar.count { it.startsWith("MESA") })
        // Saindo na cozinha, o servidor manda "(BAR)" no número da mesa.
        val naCozinha = texto(ComandaBuilder.montarComanda(Pedido("1", "6 (BAR)", "", itens = itens, setor = "bar")))
        assertEquals(listOf("MESA 6 (BAR)", "PEDIDO DO BAR"), naCozinha.take(2))
        assertEquals("com a via do caixa", 2, naCozinha.count { it == "MESA 6 (BAR)" })
        val comida = texto(ComandaBuilder.montarComanda(Pedido("2", "6", "", itens = itens)))
        assertEquals(listOf("MESA 6", "VIA COZINHA"), comida.take(2))
        assertTrue(texto(ComandaBuilder.montarTeste("happy-hour", qual = "Bar")).take(2) == listOf("TESTE", "BAR"))
    }

    @Test
    fun cadaImpressoraComASuaLetra() {
        val pequena = ComandaBuilder.Letra().apply { grande = false }
        val acentuada = ComandaBuilder.Letra().apply { acentos = true }
        val pedido = Pedido("1", "6", "", itens = listOf(ItemPedido(1, "Açaí")))
        val a = ComandaBuilder.montarComanda(pedido, pequena)
        val b = ComandaBuilder.montarComanda(pedido, acentuada)
        assertTrue(texto(a).any { it.contains("Acai") })
        assertTrue("ç da tabela PC850", b.toList().contains(0x87.toByte()))
        assertFalse(a.toList().contains(0x87.toByte()))
    }

    // ---- Noites inteiras sorteadas, com duas impressoras

    private class Ped(val id: String, val doBar: Boolean, val em: Long) {
        var cancelado = false; var impresso = false; var papeis = 0; var saiuEm = -1L; var onde: Posto? = null; var barForaHa = 0L
    }

    /** O que a impressora está fazendo agora: um pedido ou um teste de conexão. */
    private class Trabalho(val ped: Ped?, val dono: Posto, val onde: Posto) {
        var conectandoDesde = -1L; var enviandoDesde = -1L; var terminaEm = -1L; var interrompida = false
    }

    private class Resultado(val pedidos: List<Ped>, val esperaCozinha: Long, val depoisDaVolta: Long, val esperaBar: Long, val foraDoLugar: Int)

    /**
     * Seis horas de bar cheio, segundo a segundo, com as regras de verdade e o rádio de mentira. As
     * impressoras caem e voltam (a do bar também fica sem papel: aceita a conexão e para no meio), a
     * internet oscila, o app reinicia e pedidos são cancelados.
     */
    private fun simular(semente: Int): Resultado {
        val sorte = Random(semente)
        fun quedas(primeira: Long, dura: Long): List<LongRange> {
            val lista = mutableListOf<LongRange>()
            var t = sorte.nextLong(0, primeira)
            while (t < 5 * 60 * minuto) {
                val fim = t + sorte.nextLong(5 * segundo, dura)
                lista += t..fim
                t = fim + sorte.nextLong(1 * minuto, 120 * minuto)
            }
            return lista
        }
        val barFora = quedas(60 * minuto, 90 * minuto)
        val semPapel = if (sorte.nextInt(3) == 0) quedas(120 * minuto, 30 * minuto) else emptyList()
        val cozinhaFora = if (sorte.nextInt(2) == 0) quedas(120 * minuto, 40 * minuto) else emptyList()
        val internetFora = if (sorte.nextInt(3) == 0) quedas(120 * minuto, 10 * minuto) else emptyList()
        fun internet(t: Long) = internetFora.none { t in it }
        fun ligada(p: Posto, t: Long) = (if (p.setor == null) cozinhaFora else barFora).none { t in it }
        fun presa(p: Posto, t: Long) = p.setor != null && semPapel.any { t in it }

        val pedidos = mutableListOf<Ped>()
        repeat(sorte.nextInt(5, 90)) { n ->
            val em = sorte.nextLong(0, 5 * 60 * minuto) / 1000 * 1000
            val tipo = sorte.nextInt(3) // só bebida, só comida, ou os dois
            if (tipo != 1) pedidos += Ped("b$n", true, em)
            if (tipo != 0) pedidos += Ped("c$n", false, em)
        }
        pedidos.sortBy { it.em }
        val reinicios = List(sorte.nextInt(0, 3)) { sorte.nextLong(0, 5 * 60 * minuto) / 1000 }.toSet()

        agora = 0
        lateinit var coz: Posto
        lateinit var bar: Posto
        lateinit var desp: Despacho
        var atual: Trabalho? = null
        var guardados = emptySet<String>()
        var inicio = -2 * minuto
        val conectou = mutableSetOf<String>()
        fun ligarApp() {
            coz = Posto(null, "Cozinha", ComandaBuilder.Letra()) { agora }
            bar = Posto(Posto.SETOR_BAR, "Bar", ComandaBuilder.Letra()) { agora }
            desp = Despacho(coz, bar).apply { duas = true }
            coz.controle.lembrarImpressos(guardados); bar.controle.lembrarImpressos(guardados)
            atual = null
        }
        fun consultar(p: Posto): Boolean {
            val fila = pedidos.filter { it.doBar == (p === bar) && it.em <= agora && it.em >= inicio && !it.impresso && !it.cancelado && it.id !in p.controle.ignorados() }
            val vao = desp.escolher(p, fila.map { it.id })
            for (id in vao) desp.esteira.por(p) { onde -> atual = Trabalho(pedidos.first { it.id == id }, p, onde) }
            return vao.isNotEmpty()
        }
        fun acabou(t: Trabalho, saiu: Boolean) {
            if (saiu) conectou += t.onde.nome
            val ped = t.ped
            if (ped == null) t.onde.controle.terminouTeste(saiu)
            else {
                val c = t.dono.controle
                if (saiu) {
                    ped.papeis++; ped.saiuEm = agora; ped.onde = t.onde
                    if (t.onde === t.dono) c.marcarImpresso(ped.id)
                    else { c.marcarImpressoNaOutra(ped.id); t.onde.controle.impressoraVoltou() }
                    if (internet(agora)) { ped.impresso = true; c.concluir(ped.id) } else c.adiarConfirmacao(ped.id)
                    guardados = coz.controle.semConfirmar() + bar.controle.semConfirmar()
                } else if (t.onde === t.dono) c.registrarFalha(ped.id, daImpressora = true)
                else { t.onde.controle.impressoraFalhou(); c.registrarFalhaNaOutra(ped.id) }
                c.liberar(ped.id)
            }
            atual = null
        }
        ligarApp()
        var volta = 0
        while (agora < 6 * 60 * minuto) {
            if (agora / 1000 in reinicios) { ligarApp(); inicio = maxOf(-2 * minuto, agora - ControleImpressao.PRAZO_MS) }
            if (sorte.nextInt(5000) == 0) pedidos.filter { it.em <= agora && !it.impresso }.randomOrNull(sorte)?.cancelado = true

            // A thread de impressão
            if (atual == null) desp.esteira.proxima()?.fazer()
            val t = atual
            if (t != null) {
                val c = t.dono.controle
                val id = t.ped?.id
                when {
                    id != null && t.conectandoDesde < 0 && c.jaConcluido(id) -> { c.liberar(id); atual = null }
                    id != null && t.conectandoDesde < 0 && c.jaImpresso(id) -> {
                        if (internet(agora)) { t.ped.impresso = true; c.concluir(id) } else c.adiarConfirmacao(id)
                        guardados = coz.controle.semConfirmar() + bar.controle.semConfirmar()
                        c.liberar(id); atual = null
                    }
                    id != null && t.conectandoDesde < 0 && !internet(agora) -> { c.registrarFalha(id, daImpressora = false); c.liberar(id); atual = null }
                    t.conectandoDesde < 0 -> {
                        t.conectandoDesde = agora
                        t.terminaEm = agora + if (ligada(t.onde, agora)) sorte.nextLong(3, 6) * segundo else sorte.nextLong(40, 90) * segundo
                    }
                    t.interrompida -> acabou(t, saiu = false)
                    t.enviandoDesde < 0 && agora >= t.terminaEm ->
                        if (!ligada(t.onde, agora)) acabou(t, saiu = false)
                        else if (t.ped == null) acabou(t, saiu = true)
                        else { t.enviandoDesde = agora; t.terminaEm = agora + 4 * segundo }
                    t.enviandoDesde >= 0 && presa(t.onde, agora) -> t.terminaEm = agora + 4 * segundo // não anda
                    t.enviandoDesde >= 0 && agora >= t.terminaEm -> acabou(t, saiu = ligada(t.onde, agora))
                }
            }
            // A thread de consulta, de 3 em 3 segundos: uma fila por vez, e as duas quando chega pedido
            if (agora % (3 * segundo) == 0L) {
                if (internet(agora)) {
                    val ordem = if (volta++ % 2 == 0) listOf(coz, bar) else listOf(bar, coz)
                    if (consultar(ordem[0])) consultar(ordem[1])
                }
                for (p in listOf(coz, bar)) if (p.controle.deveTestarConexao()) desp.esteira.por(p, soNela = true) { onde -> atual = Trabalho(null, p, onde) }
                atual?.let { a ->
                    if (a.enviandoDesde >= 0 && agora - a.enviandoDesde > Despacho.ENVIO_PRESO_MS) a.interrompida = true
                    else if (a.enviandoDesde < 0 && a.conectandoDesde >= 0 && desp.deveDarPassagem(a.onde, agora - a.conectandoDesde, a.onde.nome in conectou)) a.interrompida = true
                }
            }
            agora += segundo
        }

        // Quanto cada um esperou com a internet e a impressora da cozinha funcionando. O pedido da
        // cozinha não pode esperar por causa do bar, e o do bar tem a cozinha de reserva.
        fun espera(p: Ped): Long {
            var x = p.saiuEm
            while (x > p.em && internet(x) && ligada(coz, x)) x -= segundo
            return p.saiuEm - x
        }
        // Tudo certo com a cozinha desde 3 minutos antes do pedido: se esperou, foi por causa do bar.
        fun cozinhaBoa(p: Ped) = (p.em - 3 * minuto..p.saiuEm step segundo).all { internet(it) && ligada(coz, it) }
        val sairam = pedidos.filter { p -> p.saiuEm >= 0 && reinicios.none { it * 1000 in p.em..p.saiuEm } }
        val (daCozinhaBoa, daCozinhaQueVoltou) = sairam.filter { !it.doBar }.partition(::cozinhaBoa)
        return Resultado(
            pedidos,
            daCozinhaBoa.maxOfOrNull(::espera) ?: 0,
            daCozinhaQueVoltou.maxOfOrNull(::espera) ?: 0,
            sairam.filter { it.doBar }.maxOfOrNull(::espera) ?: 0,
            sairam.count { !it.doBar && it.onde?.setor != null }
        )
    }

    @Test
    fun noitesSorteadasComDuasImpressoras() {
        val noites = (System.getProperty("noites") ?: "400").toInt()
        var pedidos = 0; var naCozinha = 0; var doBar = 0; var piorCozinha = 0L; var piorVolta = 0L; var piorBar = 0L
        for (semente in 1..noites) {
            val r = simular(semente)
            assertEquals("noite $semente: pedido perdido", emptyList<String>(), r.pedidos.filter { it.papeis == 0 && !it.cancelado }.map { it.id })
            assertEquals("noite $semente: pedido repetido", emptyList<String>(), r.pedidos.filter { it.papeis > 1 }.map { it.id })
            assertEquals("noite $semente: comida saindo no bar", 0, r.foraDoLugar)
            pedidos += r.pedidos.size
            doBar += r.pedidos.count { it.doBar }
            naCozinha += r.pedidos.count { it.doBar && it.onde?.setor == null && it.papeis > 0 }
            piorCozinha = maxOf(piorCozinha, r.esperaCozinha)
            piorVolta = maxOf(piorVolta, r.depoisDaVolta)
            piorBar = maxOf(piorBar, r.esperaBar)
        }
        println("$noites noites com duas impressoras, $pedidos pedidos: 0 perdidos, 0 repetidos; $naCozinha de $doBar do bar saíram na cozinha; maior espera: comida ${piorCozinha / 1000}s (${piorVolta / 1000}s quando a da cozinha tinha acabado de voltar), bebida ${piorBar / 1000}s")
        assertTrue("o bar não pode segurar a cozinha (esperou ${piorCozinha / 1000}s)", piorCozinha < 2 * minuto)
        assertTrue("a da cozinha voltou e o pedido demorou ${piorVolta / 1000}s", piorVolta < 5 * minuto)
        assertTrue("sem a do bar, a bebida sai na cozinha (esperou ${piorBar / 1000}s)", piorBar < 8 * minuto)
    }
}
