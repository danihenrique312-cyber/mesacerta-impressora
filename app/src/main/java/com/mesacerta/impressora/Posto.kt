package com.mesacerta.impressora

/**
 * Uma impressora deste celular e a fila de pedidos dela. Quase todo celular cuida de uma só, a da
 * cozinha. Quem liga "duas impressoras" na tela do app tem também a do bar: cada uma com os seus
 * pedidos, as suas tentativas e a sua letra.
 */
class Posto(
    /** Como o servidor chama a fila: null é a da cozinha (e do caixa). */
    val setor: String?,
    /** Como aparece para a equipe quando são duas. */
    val nome: String,
    val letra: ComandaBuilder.Letra,
    relogio: () -> Long
) {
    companion object {
        const val SETOR_BAR = "bar"
    }

    val controle = ControleImpressao(relogio)

    @Volatile var impressora: ImpressoraBluetooth? = null
    @Volatile var status = ""

    // O que a equipe já foi avisada sobre esta impressora (só a thread de consulta mexe aqui).
    var problemaAvisado: ProblemaImpressora? = null
    var pedidosAvisados = 0
}

/**
 * Decide em qual impressora cada pedido sai. Não usa nada do Android, então dá pra testar isolado.
 *
 * - Cada pedido sai na impressora do posto dele.
 * - A do bar não responde há 2 minutos: os pedidos do bar saem na cozinha (com "BAR" no título), até
 *   ela voltar. É o que o servidor já fazia quando o celular do bar ficava sem sinal.
 * - O contrário não acontece: pedido da cozinha espera a impressora da cozinha.
 * - Uma impressora que não responde não segura a outra (ver Esteira e `deveDarPassagem`).
 */
class Despacho(private val cozinha: Posto, private val bar: Posto) {

    companion object {
        /** A partir da primeira falha. Somando a tentativa que falhou, dá uns 3 minutos do pedido. */
        const val BAR_NA_COZINHA_MS = 2 * 60_000L

        /** Quanto uma impressora pode ficar tentando conectar com pedido para a outra esperando. */
        const val PASSAGEM_MS = 10_000L

        /** O mesmo, para impressora que nunca conectou: achar o jeito dela pode levar mais de meio minuto. */
        const val PASSAGEM_PRIMEIRA_VEZ_MS = 60_000L

        /** O papel vai aos pedaços, e cada um leva segundos. Sem andar por esse tempo, parou no meio. */
        const val ENVIO_PRESO_MS = 45_000L

        private const val FUNCIONA = 0
        private const val COZINHA_SEM_RESPONDER = 1
        private const val BAR_SEM_RESPONDER = 2
    }

    /** Este celular cuida das duas impressoras. */
    @Volatile var duas = false

    val esteira = Esteira(::destino, ::vez)

    /**
     * Quem passa na frente: a impressora que funciona. Se nenhuma responde, a da cozinha, porque o
     * pedido do bar ainda tem a cozinha de reserva e o da cozinha não tem outra.
     */
    private fun vez(impressora: Posto): Int = if (impressora.controle.pareceBoa()) FUNCIONA else semResponder(impressora)

    private fun semResponder(impressora: Posto): Int = if (impressora === cozinha) COZINHA_SEM_RESPONDER else BAR_SEM_RESPONDER

    /** Os pedidos do bar estão saindo na cozinha? */
    fun barNaCozinha(): Boolean =
        duas && bar.controle.foraHaMaisDe(BAR_NA_COZINHA_MS) && cozinha.controle.pareceBoa()

    /** Em qual impressora sai, agora, um pedido deste posto. */
    fun destino(dono: Posto): Posto = if (dono === bar && barNaCozinha()) cozinha else dono

    /** Da fila que o servidor mandou, os pedidos para pôr na esteira agora. */
    fun escolher(dono: Posto, fila: List<String>): List<String> =
        if (destino(dono) === dono) dono.controle.escolher(fila) else dono.controle.escolherParaOutra(fila)

    /**
     * A impressora em uso está há `conectandoHa` ms tentando conectar e tem pedido para a outra, que
     * passa na frente? Então ela perde a vez, e tenta de novo daqui a pouco.
     */
    fun deveDarPassagem(emUso: Posto, conectandoHa: Long, jaConectou: Boolean): Boolean {
        if (!duas) return false
        val limite = if (jaConectou || !emUso.controle.pareceBoa()) PASSAGEM_MS else PASSAGEM_PRIMEIRA_VEZ_MS
        return conectandoHa >= limite && esteira.temMaisUrgente(emUso, semResponder(emUso))
    }
}

/**
 * O que vai para as impressoras, uma coisa de cada vez: o Bluetooth não aceita duas impressões ao
 * mesmo tempo. Sai na ordem em que chegou, só que quem vai para uma impressora que está funcionando
 * passa na frente de quem vai tentar uma que não responde (`vez`: o menor número primeiro).
 */
class Esteira(private val destino: (Posto) -> Posto, private val vez: (Posto) -> Int) {

    private class Tarefa(val dono: Posto, val soNela: Boolean, val acao: (Posto) -> Unit)

    /** Uma tarefa que chegou a vez, com a impressora que ela vai usar. */
    class DaVez(val impressora: Posto, private val acao: (Posto) -> Unit) {
        fun fazer() = acao(impressora)
    }

    private val tarefas = java.util.LinkedList<Tarefa>()
    private val trava = java.util.concurrent.locks.ReentrantLock()
    private val chegou = trava.newCondition()

    /**
     * Põe na fila. A ação recebe a impressora em que vai sair, decidida só na hora: enquanto esperava,
     * a do bar pode ter parado de responder. `soNela`: tem que ser na dele (papel de teste).
     */
    fun por(dono: Posto, soNela: Boolean = false, acao: (Posto) -> Unit) {
        trava.lock()
        try {
            tarefas.addLast(Tarefa(dono, soNela, acao))
            chegou.signal()
        } finally {
            trava.unlock()
        }
    }

    /** Tira a próxima, ou null se não há nada. */
    fun proxima(): DaVez? {
        trava.lock()
        try {
            val daVez = tarefas.minByOrNull { vez(impressoraDe(it)) } ?: return null // no empate, a que chegou antes
            tarefas.remove(daVez)
            return DaVez(impressoraDe(daVez), daVez.acao)
        } finally {
            trava.unlock()
        }
    }

    /** Tira a próxima, esperando chegar se não há nada. */
    fun esperarProxima(): DaVez {
        trava.lock()
        try {
            while (true) {
                proxima()?.let { return it }
                chegou.await()
            }
        } finally {
            trava.unlock()
        }
    }

    /** Tem alguma coisa esperando para outra impressora, e que passa na frente desta? */
    fun temMaisUrgente(esta: Posto, vezDesta: Int): Boolean {
        trava.lock()
        try {
            return tarefas.any { tarefa -> impressoraDe(tarefa).let { it !== esta && vez(it) < vezDesta } }
        } finally {
            trava.unlock()
        }
    }

    private fun impressoraDe(tarefa: Tarefa): Posto = if (tarefa.soNela) tarefa.dono else destino(tarefa.dono)
}
