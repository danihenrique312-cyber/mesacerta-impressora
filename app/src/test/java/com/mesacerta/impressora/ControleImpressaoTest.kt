package com.mesacerta.impressora

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class ControleImpressaoTest {

    private val segundo = 1000L
    private val minuto = 60 * segundo
    private var agora = 0L
    private val controle = ControleImpressao { agora }

    /** Uma tentativa inteira, como o serviço faz: entra na fila, tenta e libera. */
    private fun tentar(id: String, saiu: Boolean) {
        if (saiu) {
            controle.marcarImpresso(id)
            controle.concluir(id)
        } else {
            controle.registrarFalha(id, daImpressora = true)
        }
        controle.liberar(id)
    }

    @Test
    fun pedidoNovoTentaNaHoraEUmaVezSo() {
        assertEquals(listOf("a", "b"), controle.escolher(listOf("a", "b")))
        agora += 3 * segundo
        assertEquals(emptyList<String>(), controle.escolher(listOf("a", "b")))
        tentar("a", saiu = true)
        assertEquals(emptyList<String>(), controle.escolher(listOf("a", "b"))) // a fila ainda mostra o "a"
        assertTrue(controle.jaConcluido("a"))
    }

    @Test
    fun impressoraForaPorMuitoTempoNaoPerdeOPedido() {
        // A regra antiga desistia depois de 9 minutos e o pedido não saía nunca mais.
        var tentativas = 0
        while (agora < 2 * 60 * minuto) {
            for (id in controle.escolher(listOf("a"))) { tentativas++; tentar(id, saiu = false) }
            agora += 3 * segundo
        }
        assertTrue("testa no máximo de 2 em 2 min (foram $tentativas)", tentativas in 55..65)
        agora += 2 * minuto
        assertEquals(listOf("a"), controle.escolher(listOf("a")))
        tentar("a", saiu = true)
        assertEquals(0, controle.esperandoImpressora())
    }

    @Test
    fun umSoTestaEDepoisSaemTodosNaOrdem() {
        val fila = listOf("a", "b", "c")
        for (id in controle.escolher(fila)) tentar(id, saiu = false)
        assertEquals(3, controle.esperandoImpressora())
        assertEquals(emptyList<String>(), controle.escolher(fila))
        agora += 2 * minuto
        val daVez = controle.escolher(fila)
        assertEquals(1, daVez.size)
        assertEquals("enquanto um testa, os outros esperam", emptyList<String>(), controle.escolher(fila))
        tentar(daVez[0], saiu = true)
        assertEquals(fila - daVez[0], controle.escolher(fila))
    }

    @Test
    fun todosTemAVezDeTestar() {
        // Se um pedido em si fizesse a impressora falhar, ele não pode prender os outros.
        val fila = listOf("ruim", "bom")
        for (id in controle.escolher(fila)) tentar(id, saiu = false)
        val testaram = mutableSetOf<String>()
        repeat(4) {
            agora += 2 * minuto
            for (id in controle.escolher(fila)) { testaram += id; tentar(id, saiu = false) }
        }
        assertEquals(fila.toSet(), testaram)
    }

    @Test
    fun pedidoCanceladoNaoPrendeOsOutros() {
        for (id in controle.escolher(listOf("a", "b"))) tentar(id, saiu = false)
        agora += 2 * minuto
        assertEquals(listOf("a"), controle.escolher(listOf("a", "b")))
        tentar("a", saiu = false)
        agora += 2 * minuto
        tentar(controle.escolher(listOf("a", "b")).single(), saiu = false) // era a vez do "b"
        agora += 2 * minuto
        assertEquals("cancelaram o \"a\"", listOf("b"), controle.escolher(listOf("b")))
    }

    @Test
    fun desisteDepoisDoPrazo() {
        controle.escolher(listOf("a"))
        tentar("a", saiu = false)
        agora += ControleImpressao.PRAZO_MS
        controle.escolher(listOf("a"))
        val fim = controle.registrarFalha("a", daImpressora = true)
        controle.liberar("a")
        assertTrue(fim is ControleImpressao.DepoisDaFalha.Desistir)
        assertEquals(listOf("a"), controle.ignorados())
        agora += 10 * minuto
        assertEquals(emptyList<String>(), controle.escolher(listOf("a")))
        assertEquals(0, controle.esperandoImpressora())
    }

    @Test
    fun faltaDeInternetNaoSeguraOsOutros() {
        controle.escolher(listOf("a"))
        controle.registrarFalha("a", daImpressora = false)
        controle.liberar("a")
        assertEquals(0, controle.esperandoImpressora())
        assertEquals(0, controle.falhasSeguidas())
        assertEquals(listOf("b"), controle.escolher(listOf("a", "b")))
        agora += 15 * segundo
        assertEquals(listOf("a"), controle.escolher(listOf("a", "b")))
    }

    @Test
    fun abrirOAppTestaNaHora() {
        controle.escolher(listOf("a"))
        tentar("a", saiu = false)
        assertEquals(emptyList<String>(), controle.escolher(listOf("a")))
        controle.testarJa()
        assertEquals(listOf("a"), controle.escolher(listOf("a")))
    }

    @Test
    fun abriramOAppAntesDeLigarAImpressora() {
        // Viram o aviso, abriram o app (ele testa e falha) e só então ligaram a impressora: sem isto, o
        // próximo teste era só 2 minutos depois.
        repeat(5) {
            for (id in controle.escolher(listOf("a"))) tentar(id, saiu = false)
            agora += 2 * minuto
        }
        controle.testarJa()
        controle.escolher(listOf("a"))
        tentar("a", saiu = false)
        assertEquals("o aviso continua", 6, controle.falhasSeguidas())
        agora += 15 * segundo
        assertEquals(listOf("a"), controle.escolher(listOf("a")))
        tentar("a", saiu = false)
        agora += 30 * segundo
        assertEquals(listOf("a"), controle.escolher(listOf("a")))
    }

    @Test
    fun saiuNoPapelSemConfirmarNaoSaiDeNovo() {
        controle.escolher(listOf("a"))
        controle.marcarImpresso("a")
        assertTrue(controle.adiarConfirmacao("a"))
        controle.liberar("a")
        assertEquals(emptyList<String>(), controle.escolher(listOf("a")))
        agora += 30 * segundo
        assertEquals(listOf("a"), controle.escolher(listOf("a")))
        assertTrue("só falta confirmar", controle.jaImpresso("a"))
        assertFalse("avisa uma vez só", controle.adiarConfirmacao("a"))

        // O app reiniciou antes de confirmar
        val depois = ControleImpressao { agora }
        depois.lembrarImpressos(controle.semConfirmar())
        assertEquals(listOf("a"), depois.escolher(listOf("a")))
        assertTrue(depois.jaImpresso("a"))
        depois.liberar("a")
        depois.escolher(emptyList()) // o servidor já sabia: nada a fazer
        assertEquals(emptySet<String>(), depois.semConfirmar())
        assertTrue(depois.jaConcluido("a"))
    }

    @Test
    fun leAsDatasDoServidor() {
        val esperado = 1797719660000L // 19/12/2026 19:34:20 em Brasília
        for (texto in listOf(
            "2026-12-19T22:34:20.123456+00:00", "2026-12-19T22:34:20+00:00", "2026-12-19T22:34:20Z",
            "2026-12-19T22:34:20.1Z", "2026-12-19T19:34:20-03:00", "2026-12-19 22:34:20", "2026-12-19 22:34:20.5+0000"
        )) assertEquals(texto, esperado, lerIsoUtc(texto))
        for (texto in listOf("", "null", "19/12/2026", "2026-12-19", "2026-12-19T22:34")) assertNull(texto, lerIsoUtc(texto))
        assertEquals(esperado, lerIsoUtc(formatarIsoUtc(esperado)))
    }

    // ---- Noites inteiras sorteadas

    /** O que aconteceu com os pedidos numa noite. */
    class Noite(val pedidos: Int, val perdidos: Int, val repetidos: Int, val demora: Long, val tentativasAToa: Int)

    /**
     * Seis horas de restaurante, segundo a segundo: pedidos chegando, a impressora e a internet
     * caindo e voltando, o app sendo reiniciado e pedidos cancelados no painel.
     */
    private fun simular(semente: Int): Noite {
        val sorte = Random(semente)
        class Pedido(val id: String, val em: Long, var cancelado: Boolean = false, var impresso: Boolean = false, var papeis: Int = 0, var saiuEm: Long = -1)
        fun quedas(): List<LongRange> {
            val lista = mutableListOf<LongRange>()
            var t = sorte.nextLong(0, 90 * minuto)
            while (t < 5 * 60 * minuto) {
                val fim = t + sorte.nextLong(5 * segundo, 50 * minuto)
                lista += t..fim
                t = fim + sorte.nextLong(1 * minuto, 120 * minuto)
            }
            return lista
        }
        val impressoraFora = quedas()
        val internetFora = if (sorte.nextBoolean()) quedas() else emptyList()
        val bluetoothDesligado = sorte.nextInt(4) == 0
        fun ligada(t: Long) = impressoraFora.none { t in it }
        fun internet(t: Long) = internetFora.none { t in it }
        val total = sorte.nextInt(1, 40)
        val pedidos = List(total) { Pedido("p$it", sorte.nextLong(0, 5 * 60 * minuto)) }.sortedBy { it.em }
        val reinicios = List(sorte.nextInt(0, 4)) { sorte.nextLong(0, 5 * 60 * minuto) / 1000 }.toSet()

        agora = 0
        var app = ControleImpressao { agora }
        var guardados = emptySet<String>()
        var inicio = -2 * minuto
        val esteira = ArrayDeque<Pedido>()
        var terminaEm = -1L
        var atual: Pedido? = null
        var aToa = 0
        while (agora < 6 * 60 * minuto) {
            if (agora / 1000 in reinicios) { // o app reiniciou: perde a memória, menos o que guardou
                app = ControleImpressao { agora }
                app.lembrarImpressos(guardados)
                esteira.clear(); atual = null
                inicio = maxOf(-2 * minuto, agora - ControleImpressao.PRAZO_MS)
            }
            if (sorte.nextInt(4000) == 0) pedidos.filter { it.em <= agora && !it.impresso }.randomOrNull(sorte)?.cancelado = true

            // A impressão, um de cada vez
            val p = atual
            if (p != null && agora >= terminaEm) {
                when {
                    app.jaConcluido(p.id) -> {}
                    app.jaImpresso(p.id) || ligada(agora) -> {
                        if (!internet(agora) && !app.jaImpresso(p.id)) app.registrarFalha(p.id, daImpressora = false)
                        else {
                            if (!app.jaImpresso(p.id)) { p.papeis++; p.saiuEm = agora; app.marcarImpresso(p.id) }
                            if (internet(agora)) { p.impresso = true; app.concluir(p.id) } else app.adiarConfirmacao(p.id)
                            guardados = app.semConfirmar()
                        }
                    }
                    else -> { aToa++; app.registrarFalha(p.id, daImpressora = true) }
                }
                app.liberar(p.id)
                atual = null
            }
            if (atual == null && esteira.isNotEmpty()) {
                atual = esteira.removeFirst()
                terminaEm = agora + when {
                    app.jaImpresso(atual.id) -> 1 * segundo
                    ligada(agora) -> 6 * segundo
                    bluetoothDesligado -> 1 * segundo
                    else -> sorte.nextLong(40 * segundo, 75 * segundo)
                }
            }
            // A consulta, de 3 em 3 segundos
            if (agora % (3 * segundo) == 0L && internet(agora)) {
                val fila = pedidos.filter { it.em <= agora && it.em >= inicio && !it.impresso && !it.cancelado && it.id !in app.ignorados() }
                for (id in app.escolher(fila.map { it.id })) esteira.addLast(pedidos.first { it.id == id })
            }
            agora += segundo
        }
        // Quanto cada pedido esperou com a impressora e a internet funcionando
        var demora = 0L
        for (p in pedidos) if (p.saiuEm >= 0) {
            var t = p.saiuEm
            while (t > p.em && ligada(t) && internet(t)) t -= segundo
            demora = maxOf(demora, p.saiuEm - t)
        }
        return Noite(total, pedidos.count { it.papeis == 0 && !it.cancelado }, pedidos.count { it.papeis > 1 }, demora, aToa)
    }

    @Test
    fun noitesSorteadasNaoPerdemNemRepetemPedido() {
        var pedidos = 0; var perdidos = 0; var repetidos = 0; var demora = 0L; var aToa = 0
        val noites = (System.getProperty("noites") ?: "400").toInt()
        for (semente in 1..noites) {
            val n = simular(semente)
            assertEquals("pedido perdido na noite $semente", 0, n.perdidos)
            assertEquals("pedido repetido na noite $semente", 0, n.repetidos)
            assertTrue("noite $semente: ${n.tentativasAToa} tentativas com a impressora fora", n.tentativasAToa < 6 * 30 + 3 * n.pedidos)
            pedidos += n.pedidos; perdidos += n.perdidos; repetidos += n.repetidos; aToa += n.tentativasAToa
            demora = maxOf(demora, n.demora)
        }
        println("$noites noites, $pedidos pedidos: $perdidos perdidos, $repetidos repetidos, maior espera com tudo funcionando ${demora / 1000}s, $aToa tentativas com a impressora fora")
        assertTrue("com tudo funcionando, o pedido sai em até 8 minutos (foi ${demora / 1000}s)", demora < 8 * minuto)
    }
}
