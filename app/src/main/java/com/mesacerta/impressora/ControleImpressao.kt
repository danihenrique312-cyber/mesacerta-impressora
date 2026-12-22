package com.mesacerta.impressora

/**
 * Regras da impressão automática: quando tentar de novo, quando desistir e o que já
 * foi resolvido. Não usa nada do Android, então dá pra testar isolado.
 *
 * - Pedido novo tenta na hora.
 * - Impressora fora (desligada, sem bateria, longe, Bluetooth desligado): um pedido por vez fica
 *   testando, e os outros esperam. Quando um sai, os que esperavam saem em seguida, na ordem.
 * - Só desiste depois de 3 horas. Antes eram 6 tentativas (9 minutos), e o pedido não saía nem
 *   quando a impressora voltava.
 * - Celular com duas impressoras: cada uma tem o seu controle. Os pedidos da que está fora podem sair
 *   na outra (ver Despacho), e aí quem descobre que ela voltou é um teste de conexão, sem papel.
 *
 * A consulta (que decide o que imprimir) e a impressão (que roda em outra thread)
 * usam este objeto ao mesmo tempo, por isso todos os métodos são sincronizados.
 */
class ControleImpressao(private val relogio: () -> Long = { System.currentTimeMillis() }) {

    companion object {
        /** Por quanto tempo insiste num pedido. É a mesma janela de quando o app volta a ligar. */
        const val PRAZO_MS = 3 * 60 * 60_000L

        /** Espera (em ms) depois da 1ª, 2ª, 3ª... falha. Da última em diante, repete. */
        private val ESPERAS_MS = longArrayOf(15_000L, 30_000L, 60_000L, 120_000L)

        /** Quantos pedidos desistidos mandar de volta ao servidor (ele aceita até 100). */
        const val MAX_IGNORADOS = 100

        // Limite de memória para as listas que só crescem (pedidos já resolvidos ou desistidos).
        private const val MAX_LEMBRADOS = 1000

        private fun esperaDepoisDe(falhas: Int): Long = ESPERAS_MS[(falhas - 1).coerceIn(0, ESPERAS_MS.size - 1)]
    }

    /** O que fazer depois de uma falha: tentar de novo, ou desistir. */
    sealed class DepoisDaFalha {
        /** Tenta de novo. Esta foi a `tentativa`-ésima falha do pedido; a próxima é daqui a `esperaMs`. */
        class Tentar(val tentativa: Int, val esperaMs: Long) : DepoisDaFalha()

        /** Desiste: passou do prazo sem conseguir. */
        class Desistir(val tentativas: Int) : DepoisDaFalha()
    }

    private class Estado {
        var falhas = 0
        var primeiraFalhaEm = 0L
        var proximaEm = 0L
        // A última falha foi da impressora: espera ela voltar.
        var esperaImpressora = false
        var naFila = false
        var impresso = false
        var avisouSemConfirmar = false
    }

    private val estados = LinkedHashMap<String, Estado>()
    private val desistidos = LinkedHashSet<String>()
    private val concluidos = LinkedHashSet<String>()

    // Falhas seguidas da impressora (de qualquer pedido), desde quando, e quando testar de novo.
    private var falhasDaImpressora = 0
    private var foraDesde: Long? = null
    private var proximoTesteEm = 0L
    // As falhas que contam para a espera: abriram o app, recomeça do zero (devem estar ligando a impressora).
    private var falhasNaEspera = 0
    // Teste de conexão, sem pedido (só com duas impressoras). Se ela respondeu, o próximo pedido vai
    // para ela, mas só um papel que saiu prova que voltou: sem papel, muitas aceitam a conexão.
    private var testandoConexao = false
    private var emExperiencia = false

    /**
     * Da fila do servidor (do pedido mais antigo para o mais novo), quais mandar para a impressora
     * agora. Já saem marcados, para não entrar duas vezes ao mesmo tempo: quem recebe tem que
     * chamar `liberar` no fim de cada um.
     */
    @Synchronized
    fun escolher(fila: List<String>): List<String> {
        esquecerForaDaFila(fila.toHashSet())
        val agora = relogio()
        val daVez = if (agora >= proximoTesteEm) proximoATestar(fila) else null
        return fila.filter { id ->
            if (id in desistidos || id in concluidos) return@filter false
            val estado = estados.getOrPut(id) { Estado() } // pedido novo: proximaEm 0, tenta na hora
            val pode = when {
                estado.naFila -> false
                estado.esperaImpressora -> id == daVez
                else -> agora >= estado.proximaEm
            }
            if (pode) estado.naFila = true
            pode
        }
    }

    /**
     * Com esta impressora fora, quais pedidos dela mandar para a outra agora: os que esperavam e os
     * novos. Também já saem marcados: quem recebe tem que chamar `liberar` no fim de cada um.
     */
    @Synchronized
    fun escolherParaOutra(fila: List<String>): List<String> {
        esquecerForaDaFila(fila.toHashSet())
        val agora = relogio()
        return fila.filter { id ->
            if (id in desistidos || id in concluidos) return@filter false
            val estado = estados.getOrPut(id) { Estado() }
            val pode = !estado.naFila && (estado.esperaImpressora || agora >= estado.proximaEm)
            if (pode) estado.naFila = true
            pode
        }
    }

    /** Pedido que saiu da fila do servidor (cancelado, reimpresso pelo painel): não há mais o que fazer. */
    private fun esquecerForaDaFila(fila: Set<String>) {
        val sairam = estados.filter { (id, estado) -> !estado.naFila && id !in fila }
        for ((id, estado) in sairam) if (estado.impresso) concluir(id) else estados.remove(id)
    }

    /** Dos que esperam a impressora, o que menos tentou. Se algum já está tentando, nenhum. */
    private fun proximoATestar(fila: List<String>): String? {
        val esperando = estados.filterValues { it.esperaImpressora }
        if (esperando.values.any { it.naFila }) return null
        return fila.filter { it in esperando }.minByOrNull { esperando.getValue(it).falhas }
    }

    /** A rodada de impressão deste pedido terminou (com ou sem sucesso). */
    @Synchronized
    fun liberar(id: String) {
        estados[id]?.naFila = false
    }

    /** O pedido já saiu na impressora; falta só o servidor confirmar. */
    @Synchronized
    fun jaImpresso(id: String): Boolean = estados[id]?.impresso == true

    /** Não há mais nada a fazer com este pedido (saiu e o servidor sabe, ou não existe mais). */
    @Synchronized
    fun jaConcluido(id: String): Boolean = id in concluidos

    /** Acabou de sair na impressora. */
    @Synchronized
    fun marcarImpresso(id: String) {
        val estado = estados.getOrPut(id) { Estado() }
        estado.impresso = true
        impressoraVoltou()
    }

    /** Saiu na outra impressora. Esta continua sem responder: não muda nada para os outros pedidos. */
    @Synchronized
    fun marcarImpressoNaOutra(id: String) {
        val estado = estados.getOrPut(id) { Estado() }
        estado.impresso = true
        estado.esperaImpressora = false
    }

    /** A impressora está funcionando: todos os pedidos que esperavam por ela podem sair. */
    @Synchronized
    fun impressoraVoltou() {
        falhasDaImpressora = 0
        falhasNaEspera = 0
        foraDesde = null
        emExperiencia = false
        proximoTesteEm = 0L
        for (estado in estados.values) {
            if (!estado.esperaImpressora) continue
            estado.esperaImpressora = false
            estado.proximaEm = 0L
        }
    }

    /**
     * Testa a impressora já, sem esperar a hora, e volta a testar de perto: abriram o app, e quem abriu
     * porque parou de imprimir vai ligar a impressora em seguida. `doZero`: as falhas de antes não
     * contam mais (acabaram de ligar o Bluetooth ou a impressão).
     */
    @Synchronized
    fun testarJa(doZero: Boolean = false) {
        proximoTesteEm = 0L
        falhasNaEspera = 0
        if (!doZero) return
        falhasDaImpressora = 0
        foraDesde = null
        emExperiencia = false
    }

    /** A impressora não respondeu, com ou sem pedido. Devolve quanto esperar para testar de novo. */
    @Synchronized
    fun impressoraFalhou(): Long {
        val agora = relogio()
        if (foraDesde == null) foraDesde = agora
        emExperiencia = false
        falhasDaImpressora++
        val espera = esperaDepoisDe(++falhasNaEspera)
        proximoTesteEm = agora + espera
        return espera
    }

    /** Pelo que se sabe, um pedido mandado agora sai: a última tentativa deu certo, ou ela voltou a responder. */
    @Synchronized
    fun pareceBoa(): Boolean = falhasDaImpressora == 0 || emExperiencia

    /** Faz mais de `ms` que a impressora não responde? */
    @Synchronized
    fun foraHaMaisDe(ms: Long): Boolean {
        val desde = foraDesde ?: return false
        return !emExperiencia && relogio() - desde >= ms
    }

    /**
     * É hora de ver se a impressora voltou, só conectando? Vale quando nenhum pedido espera por ela
     * (estão saindo na outra) e então ninguém mais testaria. Quem recebe true tem que chamar
     * `terminouTeste` no fim.
     */
    @Synchronized
    fun deveTestarConexao(): Boolean {
        val hora = !pareceBoa() && !testandoConexao && relogio() >= proximoTesteEm
        if (!hora || estados.values.any { it.esperaImpressora }) return false
        testandoConexao = true
        return true
    }

    /** Terminou o teste de conexão. */
    @Synchronized
    fun terminouTeste(respondeu: Boolean) {
        testandoConexao = false
        if (respondeu) emExperiencia = falhasDaImpressora > 0 else impressoraFalhou()
    }

    /** Quantos pedidos estão sem sair por causa da impressora. */
    @Synchronized
    fun esperandoImpressora(): Int = estados.values.count { it.esperaImpressora }

    /** Quantas vezes seguidas a impressora não respondeu. Uma falha sozinha costuma ser passageira. */
    @Synchronized
    fun falhasSeguidas(): Int = falhasDaImpressora

    /** Saíram no papel, mas o servidor ainda não sabe. O app guarda no celular, para o caso de reiniciar. */
    @Synchronized
    fun semConfirmar(): Set<String> = estados.filterValues { it.impresso }.keys.toSet()

    /** O app reiniciou: estes já tinham saído no papel. Falta só o servidor confirmar. */
    @Synchronized
    fun lembrarImpressos(ids: Collection<String>) {
        for (id in ids) estados.getOrPut(id) { Estado() }.impresso = true
    }

    /**
     * O servidor confirmou que saiu. Não precisa mais de nada. Fica lembrado para nunca
     * ser impresso de novo, mesmo que a fila mostre o pedido por mais um instante.
     */
    @Synchronized
    fun concluir(id: String) {
        estados.remove(id)
        concluidos.add(id)
        while (concluidos.size > MAX_LEMBRADOS) concluidos.remove(concluidos.first())
    }

    /**
     * Não deu para confirmar no servidor. O pedido já saiu, então só repete a confirmação
     * daqui a pouco, sem imprimir de novo. Devolve true só na primeira vez (para avisar uma vez).
     */
    @Synchronized
    fun adiarConfirmacao(id: String, esperaMs: Long = 30_000L): Boolean {
        val estado = estados.getOrPut(id) { Estado() }
        estado.impresso = true
        estado.esperaImpressora = false
        estado.proximaEm = relogio() + esperaMs
        val primeiraVez = !estado.avisouSemConfirmar
        estado.avisouSemConfirmar = true
        return primeiraVez
    }

    /**
     * Uma tentativa falhou. Diz quando tentar de novo, ou se desiste. `daImpressora`: ela não
     * respondeu (e aí os outros também esperam); false: foi outra coisa, como falta de internet.
     */
    @Synchronized
    fun registrarFalha(id: String, daImpressora: Boolean): DepoisDaFalha {
        val estado = contarFalha(id, daImpressora)
        val espera = if (daImpressora) impressoraFalhou() else esperaDepoisDe(estado.falhas)
        if (!daImpressora) estado.proximaEm = relogio() + espera
        return tentarOuDesistir(id, estado, espera)
    }

    /** Tentou sair na outra impressora e lá também não deu: volta a esperar. A falha é da outra, não desta. */
    @Synchronized
    fun registrarFalhaNaOutra(id: String): DepoisDaFalha =
        tentarOuDesistir(id, contarFalha(id, esperaImpressora = true), maxOf(0L, proximoTesteEm - relogio()))

    private fun contarFalha(id: String, esperaImpressora: Boolean): Estado {
        val estado = estados.getOrPut(id) { Estado() }
        if (estado.falhas == 0) estado.primeiraFalhaEm = relogio()
        estado.falhas++
        estado.esperaImpressora = esperaImpressora
        return estado
    }

    private fun tentarOuDesistir(id: String, estado: Estado, espera: Long): DepoisDaFalha {
        if (relogio() - estado.primeiraFalhaEm >= PRAZO_MS) {
            estados.remove(id)
            desistidos.add(id)
            while (desistidos.size > MAX_LEMBRADOS) desistidos.remove(desistidos.first())
            return DepoisDaFalha.Desistir(estado.falhas)
        }
        return DepoisDaFalha.Tentar(estado.falhas, espera)
    }

    /** Pedidos desistidos (o servidor deixa de mandar esses, para não ocuparem a fila). */
    @Synchronized
    fun ignorados(): List<String> = desistidos.toList().takeLast(MAX_IGNORADOS)
}

/**
 * Data e hora em UTC, no formato que o servidor entende. Não usa java.time,
 * para funcionar também em aparelhos com Android mais antigo.
 */
fun formatarIsoUtc(ms: Long): String {
    val formato = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", java.util.Locale.US)
    formato.timeZone = java.util.TimeZone.getTimeZone("UTC")
    return formato.format(java.util.Date(ms))
}

private val DATA_ISO = Regex("""^(\d{4}-\d{2}-\d{2})[T ](\d{2}:\d{2}:\d{2})(?:\.\d+)?(?:Z|([+-]\d{2}):?(\d{2}))?$""")

/**
 * Lê a data que vem do servidor ("2026-12-19T22:34:20.123456+00:00") e devolve em ms, ou null se
 * não der. Também sem java.time: ele não existe antes do Android 8 e, até o 11, não aceita "+00:00".
 */
fun lerIsoUtc(texto: String): Long? {
    val (dia, hora, fusoHoras, fusoMinutos) = DATA_ISO.find(texto.trim())?.destructured ?: return null
    val fuso = if (fusoHoras.isEmpty()) "+0000" else fusoHoras + fusoMinutos
    return try {
        java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssZ", java.util.Locale.US).parse("${dia}T$hora$fuso")?.time
    } catch (e: java.text.ParseException) {
        null
    }
}
