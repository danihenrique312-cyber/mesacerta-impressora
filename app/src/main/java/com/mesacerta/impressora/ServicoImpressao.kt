package com.mesacerta.impressora

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothAdapter
import android.content.Context
import android.content.Intent
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import org.json.JSONObject

/**
 * O coração do app: fica rodando SEMPRE em segundo plano.
 * - Escuta pedidos novos no banco (mesmo com a tela apagada) e imprime sozinho.
 *   Se a impressora falhar, avisa com som e continua tentando por 3 horas (as regras estão
 *   no ControleImpressao). Se desistir, o pedido continua "sem impressão" no painel.
 * - Escuta solicitações de impressão manual vindas do site (imprimir comanda
 *   completa, ou reimprimir um pedido específico que não saiu)
 * - Manda ao servidor o que aconteceu (imprimiu, falhou, perdeu a conexão...), para o
 *   painel de saúde mostrar o histórico de cada estabelecimento
 * - Cuida de uma impressora ou de duas, a da cozinha e a do bar (quem decide onde cada pedido sai é
 *   o Despacho)
 * - Mantém uma notificação fixa (exigência do Android para serviços que rodam sempre)
 * - Se cair, quem religa é o VigiaServico
 */
class ServicoImpressao : Service() {

    companion object {
        private const val TAG = "MesaCertaServico"
        private const val MINUTO_MS = 60_000L
        private const val HORA_MS = 60L * MINUTO_MS
        // Eventos guardados sem internet: no máximo essa quantidade (os mais antigos saem primeiro).
        private const val MAX_EVENTOS_PENDENTES = 300
        // Eventos enviados por volta da consulta (para não travar a fila de pedidos).
        private const val EVENTOS_POR_VOLTA = 20
        // A cada quantas consultas (de 3 em 3 s) confere se o Android não rebaixou o serviço.
        private const val VOLTAS_POR_CONFERENCIA = 10
        // Pedido mais antigo que isso não entra na fila, mesmo com o app ligado há dias.
        private const val JANELA_MAXIMA_MS = 12L * HORA_MS
        // Uma impressão normal leva segundos, e uma tentativa com a impressora fora, até 1 min e
        // meio. Passou disso, ela parou no meio (sem papel, tampa aberta) e prende a fila.
        private const val IMPRESSAO_PRESA_MS = 3L * MINUTO_MS
        /** Por que o serviço foi ligado (vai no evento "app_iniciou", para o painel de saúde). */
        const val EXTRA_MOTIVO = "motivo"
        /** O app foi aberto com a impressão ligada: testa a impressora já, sem esperar a hora. */
        const val ACAO_TESTAR = "com.mesacerta.impressora.TESTAR"
        /** Botão "Imprimir um teste" da tela do app. */
        const val ACAO_PAPEL_DE_TESTE = "com.mesacerta.impressora.PAPEL_DE_TESTE"

        @Volatile var rodando = false
            private set
        /** Quando a consulta deu a última volta (relógio do aparelho ligado). O vigia confere. */
        @Volatile var ultimaVoltaEm = 0L
            private set
        var ultimoStatus = "Iniciando..."
            private set
        @Volatile private var atual: ServicoImpressao? = null

        /**
         * Ligado, e com o Android deixando trabalhar. Fora do primeiro plano o serviço continua
         * "ligado", mas o Android congela o app depois de uns segundos, e nada mais sai.
         */
        fun funcionando(): Boolean = rodando && atual?.foraDoPrimeiroPlano() == false

        // Daqui para baixo vale para o app inteiro, e não só para esta vez que o serviço ligou. Quando
        // a impressora falha, é comum desligarem e ligarem a impressão: um pedido que ainda estava
        // saindo não pode entrar de novo na fila, senão sai duas vezes.

        // As impressoras: a da cozinha, que todo celular tem, e a do bar, se ligarem na tela. Cada uma sabe
        // o que já foi tentado, quando tentar de novo e o que foi desistido (ver ControleImpressao).
        // Conta o tempo pelo relógio que não muda quando alguém acerta a hora do celular.
        private val cozinha = Posto(null, "Cozinha", ComandaBuilder.letraDaCozinha) { SystemClock.elapsedRealtime() }
        private val bar = Posto(Posto.SETOR_BAR, "Bar", ComandaBuilder.letraDoBar) { SystemClock.elapsedRealtime() }
        private val despacho = Despacho(cozinha, bar)
        // Solicitações manuais já processadas (não repete a mesma).
        private val solicitacoesVistas = java.util.Collections.synchronizedSet(mutableSetOf<String>())
        // Eventos que o servidor ainda não confirmou. Quem envia é a thread de consulta.
        private val eventos = java.util.concurrent.ConcurrentLinkedQueue<EventoPendente>()
        // O que está sendo impresso agora (null = nada).
        @Volatile private var emUso: Uso? = null

        private const val LINK_DO_BAR = "O link colado é o do QR do bar, e a cozinha não imprime. Cole o do QR da cozinha."
        private const val TENTATIVAS_DO_LINK = 10

        init {
            // Imprime um de cada vez (Bluetooth não aceita duas impressões ao mesmo tempo).
            Thread({
                while (true) {
                    val daVez = despacho.esteira.esperarProxima()
                    try {
                        daVez.fazer()
                    } catch (e: Exception) {
                        Log.e(TAG, "Erro inesperado na impressão", e) // não pode parar a fila
                    } finally {
                        emUso = null
                    }
                }
            }, "impressao").start()
        }
    }

    /**
     * Uma impressora com um pedido, desde quando. Guarda a conexão que está em uso: se desligarem e
     * ligarem a impressão no meio, o posto já tem outra, e a que travou é esta.
     */
    private class Uso(val posto: Posto, val impressora: ImpressoraBluetooth, val desde: Long)

    /** Evento que ainda não foi confirmado pelo servidor. */
    private class EventoPendente(
        val tipo: String,
        val pedidoId: String?,
        val detalhe: String,
        val ocorreuEm: Long,
        val setor: String?
    )

    @Volatile private var threadFila: Thread? = null
    private val api = SupabaseApi()
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    // As impressoras em uso neste celular: a da cozinha, ou a da cozinha e a do bar.
    @Volatile private var postos: List<Posto> = listOf(cozinha)
    private var bluetoothEstavaDesligado = false
    // Duas impressoras precisam do link do QR da cozinha: o do bar só mostra os pedidos do bar.
    private var linkConferido = false
    private var tentativasDoLink = 0
    @Volatile private var linkDoBar = false

    // Estado da consulta ao servidor (só a thread de consulta mexe aqui).
    private var ultimoOk = false
    private var falhasSeguidas = 0
    private var semContato = false
    private var ultimoContatoGravado = 0L
    private var primeiraFalhaEm = 0L
    // A equipe já foi avisada de que o celular limitou a bateria do app.
    @Volatile private var avisouLimite = false

    override fun onCreate() {
        super.onCreate()
        criarCanalNotificacao()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val jaRodava = rodando
        try {
            iniciarPrimeiroPlano(if (jaRodava) ultimoStatus else "Ativo — aguardando pedidos")
        } catch (e: Exception) {
            // Do Android 12 em diante, ele pode proibir o serviço de voltar em segundo plano. Aí a
            // equipe precisa saber, e o app não pode travar.
            Log.e(TAG, "O Android não deixou o serviço voltar", e)
            VigiaServico.avisarParado(this)
            stopSelf()
            return START_NOT_STICKY
        }
        rodando = true
        atual = this
        ultimaVoltaEm = SystemClock.elapsedRealtime()
        VigiaServico.tirarAviso(this)
        VigiaServico.agendar(this)
        if (jaRodava && threadFila?.isAlive == true) {
            when (intent?.action) {
                ACAO_TESTAR -> { postos.forEach { it.controle.testarJa() }; return START_STICKY }
                ACAO_PAPEL_DE_TESTE -> { imprimirTeste(); return START_STICKY }
            }
        }
        if (!jaRodava) {
            VigiaServico.tirarAvisosDasImpressoras(this) // avisos de antes de reiniciar
            for (posto in listOf(cozinha, bar)) {
                posto.problemaAvisado = null
                posto.pedidosAvisados = 0
                posto.controle.testarJa(doZero = true)
            }
        }
        segurarAparelhoAcordado()
        // Sem intent: foi o próprio Android que recriou o serviço depois de matar.
        iniciarEscuta(intent?.getStringExtra(EXTRA_MOTIVO) ?: "religado pelo Android")
        // START_STICKY: se o Android matar o serviço, ele tenta recriar sozinho
        return START_STICKY
    }

    private fun iniciarEscuta(motivo: String) {
        val prefs = getSharedPreferences(Config.PREF_NOME, Context.MODE_PRIVATE)
        val slug = prefs.getString(Config.PREF_RESTAURANTE_SLUG, "") ?: ""
        val macImpressora = prefs.getString(Config.PREF_IMPRESSORA_MAC, "") ?: ""
        val macDoBar = if (prefs.getBoolean(Config.PREF_DUAS, false)) prefs.getString(Config.PREF_BAR_MAC, "") ?: "" else ""
        cozinha.letra.grande = prefs.getBoolean(Config.PREF_LETRA_GRANDE, true)
        cozinha.letra.acentos = prefs.getBoolean(Config.PREF_ACENTOS, false)
        bar.letra.grande = prefs.getBoolean(Config.PREF_BAR_LETRA_GRANDE, true)
        bar.letra.acentos = prefs.getBoolean(Config.PREF_BAR_ACENTOS, false)

        if (slug.isBlank() || macImpressora.isBlank()) {
            atualizarStatus("Configuração incompleta — abra o app")
            return
        }

        val duas = macDoBar.isNotBlank()
        cozinha.impressora = ImpressoraBluetooth(applicationContext, macImpressora, dividida = duas)
        bar.impressora = if (duas) ImpressoraBluetooth(applicationContext, macDoBar, dividida = true) else null
        despacho.duas = duas
        postos = if (duas) listOf(cozinha, bar) else listOf(cozinha)
        linkConferido = false
        tentativasDoLink = 0
        linkDoBar = false

        val chave = prefs.getString(Config.PREF_CHAVE_EQUIPE, "") ?: ""
        if (chave.isBlank()) {
            atualizarStatus("Falta o código do restaurante — abra o app e preencha")
            return
        }
        api.configurar(slug, chave)

        // De onde olhar os pedidos: as últimas 3 h. Antes era desde o último contato com o servidor,
        // e quem reiniciava o app para a impressora voltar perdia os pedidos que estavam esperando.
        // Na primeira vez, só os últimos 2 min, para não despejar histórico.
        val agora = System.currentTimeMillis()
        val primeiraVez = prefs.getLong(Config.PREF_ULTIMO_CONTATO_MS, 0L) <= 0L
        val inicio = agora - if (primeiraVez) 2 * MINUTO_MS else ControleImpressao.PRAZO_MS
        val impressos = prefs.getStringSet(Config.PREF_SEM_CONFIRMAR, null) ?: emptySet()
        postos.forEach { it.controle.lembrarImpressos(impressos) }

        threadFila?.interrupt()
        val detalhe = descreverInicio(motivo)
        Log.i(TAG, detalhe)
        val consulta = Thread {
            registrarEvento("app_iniciou", null, detalhe)
            var voltas = 0
            // Só uma consulta por vez: se o serviço for ligado de novo, a anterior para aqui.
            while (rodando && threadFila === Thread.currentThread()) {
                try {
                    consultarFilas(inicio, voltas++)
                    conferirImpressoras()
                    enviarEventosPendentes()
                    if (voltas % VOLTAS_POR_CONFERENCIA == 0) conferirPrimeiroPlano()
                } catch (e: Exception) {
                    // Um erro inesperado aqui derrubava o app inteiro. Agora só perde esta volta.
                    Log.e(TAG, "Erro inesperado na consulta", e)
                }
                ultimaVoltaEm = SystemClock.elapsedRealtime()
                try { Thread.sleep(3000) } catch (e: InterruptedException) { break }
            }
        }
        // Guarda antes de começar: a consulta confere se ela é a da vez.
        threadFila = consulta
        consulta.start()
    }

    /**
     * Com a bateria em "Restrito", o Android tira o serviço do primeiro plano sem avisar, e daqui a
     * pouco congela o app. Tenta voltar; se não deixar, avisa a equipe.
     */
    private fun conferirPrimeiroPlano() {
        if (!foraDoPrimeiroPlano() && !avisouLimite) return
        try {
            iniciarPrimeiroPlano(ultimoStatus)
        } catch (e: Exception) {
            Log.w(TAG, "O Android não deixou voltar ao primeiro plano", e)
        }
        avisouLimite = foraDoPrimeiroPlano()
        if (avisouLimite) VigiaServico.avisarParado(this) else VigiaServico.tirarAviso(this)
    }

    private fun foraDoPrimeiroPlano(): Boolean =
        VigiaServico.usoRestrito(this) ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && foregroundServiceType == 0)

    /** Texto do evento "app_iniciou": ajuda a achar de longe por que o app de um cliente cai. */
    private fun descreverInicio(motivo: String): String {
        val versao = try {
            packageManager.getPackageInfo(packageName, 0).versionName
        } catch (e: Exception) { "?" }
        val bateria = when {
            VigiaServico.usoRestrito(this) -> "bateria RESTRITA"
            VigiaServico.bateriaLiberada(this) -> "bateria liberada"
            else -> "bateria SEM liberar"
        } + (if (bluetoothDesligado()) ", Bluetooth DESLIGADO" else "") + if (despacho.duas) ", 2 impressoras" else ""
        val queda = ultimaQueda()?.let { ". Antes: $it" } ?: ""
        return "Serviço iniciado: $motivo. Versão $versao, Android ${Build.VERSION.RELEASE}, " +
            "${Build.MANUFACTURER} ${Build.MODEL}, $bateria$queda"
    }

    /** Por que o app fechou da última vez, segundo o Android (11 ou mais novo). */
    private fun ultimaQueda(): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        return try {
            val am = getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val saida = am.getHistoricalProcessExitReasons(packageName, 0, 1).firstOrNull() ?: return null
            val causa = when (saida.reason) {
                ApplicationExitInfo.REASON_CRASH, ApplicationExitInfo.REASON_CRASH_NATIVE -> "o app deu erro"
                ApplicationExitInfo.REASON_ANR -> "o app parou de responder"
                ApplicationExitInfo.REASON_LOW_MEMORY -> "faltou memória"
                ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "economia de bateria"
                ApplicationExitInfo.REASON_USER_REQUESTED, ApplicationExitInfo.REASON_USER_STOPPED -> "fechado no celular"
                ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "permissão mudou"
                ApplicationExitInfo.REASON_SIGNALED, ApplicationExitInfo.REASON_OTHER -> "fechado pelo sistema"
                16 -> "app atualizado" // REASON_PACKAGE_UPDATED, só no Android 14 ou mais novo
                else -> "motivo ${saida.reason}"
            }
            val hora = java.text.SimpleDateFormat("dd/MM HH:mm", java.util.Locale.US).format(java.util.Date(saida.timestamp))
            val extra = saida.description?.take(60)?.let { " ($it)" } ?: ""
            "$causa em $hora$extra"
        } catch (e: Exception) { null }
    }

    /**
     * Uma volta da consulta. Com duas impressoras, olha uma fila por vez: assim o celular não faz o
     * dobro de perguntas ao servidor. Quando acha alguma coisa já olha a outra também, porque a mesa que
     * pede comida e bebida entra nas duas filas na mesma hora.
     */
    private fun consultarFilas(inicio: Long, volta: Int) {
        val lista = postos
        val achou = consultarFila(lista[volta % lista.size], inicio)
        if (achou && lista.size > 1) consultarFila(lista[(volta + 1) % lista.size], inicio)
    }

    /** Pergunta ao servidor o que há para imprimir num posto e agenda. Devolve true se havia alguma coisa. */
    private fun consultarFila(posto: Posto, inicio: Long): Boolean {
        val desde = formatarIsoUtc(maxOf(inicio, System.currentTimeMillis() - JANELA_MAXIMA_MS))
        val semBar = despacho.duas && posto === cozinha
        val (acesso, fila) = api.buscarFila(desde, posto.controle.ignorados(), posto.setor, semBar)
        when (acesso) {
            is SupabaseApi.ResultadoAcesso.Ok -> {
                if (semContato) {
                    val minutos = maxOf(1L, (System.currentTimeMillis() - primeiraFalhaEm) / MINUTO_MS)
                    registrarEvento("conexao_restaurada", null, "Ficou sem contato por $minutos min")
                    semContato = false
                }
                falhasSeguidas = 0
                registrarContato()
                if (!linkServe()) return false
                if (!ultimoOk) atualizarStatus("Conectado, aguardando pedidos")
                ultimoOk = true
                if (fila == null) return false
                val pedidos = despacho.escolher(posto, fila.pedidos)
                pedidos.forEach { agendarImpressao(posto, it) }
                val manuais = fila.solicitacoes.filter { solicitacoesVistas.add("s:" + it.optString("id")) }
                manuais.forEach { processarSolicitacao(posto, it) }
                return pedidos.isNotEmpty() || manuais.isNotEmpty()
            }
            is SupabaseApi.ResultadoAcesso.CodigoInvalido -> {
                atualizarStatus("Restaurante ou código incorreto. Confira o slug e o código no painel (QR da cozinha).")
                ultimoOk = false
            }
            is SupabaseApi.ResultadoAcesso.ErroHttp ->
                falhaDeContato("Servidor com problema (erro ${acesso.codigo})")
            is SupabaseApi.ResultadoAcesso.SemRede ->
                falhaDeContato("Sem internet")
        }
        return false
    }

    /**
     * Com duas impressoras, o link tem que ser o do QR da cozinha, que serve para as duas. Com o do bar,
     * a comida nunca chegaria aqui: avisa a equipe e fica só com a do bar, para nada sair na errada.
     * Devolve false se ainda não dá para imprimir (não sabe, ou acabou de mudar para uma só).
     */
    private fun linkServe(): Boolean {
        if (!despacho.duas || linkConferido) return true
        val daEquipe = api.linkDaEquipe()
        if (daEquipe == null && ++tentativasDoLink < TENTATIVAS_DO_LINK) return false // tenta na próxima volta
        linkConferido = true
        if (daEquipe != false) return true
        linkDoBar = true
        despacho.duas = false
        postos = listOf(bar)
        VigiaServico.avisarLinkDoBar(this)
        return false
    }

    /** A consulta ao servidor falhou. Depois de algumas seguidas, avisa o painel (uma vez só). */
    private fun falhaDeContato(motivo: String) {
        falhasSeguidas++
        if (falhasSeguidas == 1) primeiraFalhaEm = System.currentTimeMillis()
        ultimoOk = false
        atualizarStatus("$motivo. Tentando de novo...")
        if (!semContato && falhasSeguidas >= 3) {
            semContato = true
            // A hora do evento é a da primeira falha, não a de agora (o painel mostra quando caiu).
            registrarEvento("conexao_perdida", null, motivo, primeiraFalhaEm)
        }
    }

    /** Guarda a hora do último contato com o servidor (no máximo a cada 30 s). */
    private fun registrarContato() {
        val agora = System.currentTimeMillis()
        if (agora - ultimoContatoGravado < 30_000L) return
        ultimoContatoGravado = agora
        getSharedPreferences(Config.PREF_NOME, Context.MODE_PRIVATE)
            .edit()
            .putLong(Config.PREF_ULTIMO_CONTATO_MS, agora)
            .apply()
    }

    /** Olha se alguma impressora travou, não responde ou está segurando a outra, e avisa a equipe. */
    private fun conferirImpressoras() {
        val semBluetooth = bluetoothDesligado()
        if (bluetoothEstavaDesligado && !semBluetooth) postos.forEach { it.controle.testarJa(doZero = true) } // acabaram de ligar
        bluetoothEstavaDesligado = semBluetooth

        val uso = emUso
        var presa = false
        if (uso != null) {
            presa = SystemClock.elapsedRealtime() - uso.desde > IMPRESSAO_PRESA_MS ||
                (despacho.duas && uso.impressora.envioParadoHa() > Despacho.ENVIO_PRESO_MS)
            if (presa) {
                Log.w(TAG, "A impressão parou no meio, soltando a conexão")
                uso.impressora.interromper() // a tentativa termina com erro e entra na espera normal
            } else if (despacho.deveDarPassagem(uso.posto, uso.impressora.conectandoHa(), uso.impressora.conectaRapido())) {
                Log.w(TAG, "A impressora (${uso.posto.nome}) não responde: dando a vez para a outra")
                uso.impressora.darPassagem()
            }
        }
        if (despacho.duas && !semBluetooth) {
            postos.filter { it.controle.deveTestarConexao() }.forEach(::agendarTesteDeConexao)
        }
        for (posto in postos) avisarSeNaoImprime(posto, semBluetooth, presa && posto === uso?.posto)
    }

    /**
     * Os pedidos não estão saindo por causa da impressora? Avisa a equipe com som, e de novo a cada
     * pedido que se junta. Antes o app só escrevia na notificação silenciosa, e ninguém via.
     */
    private fun avisarSeNaoImprime(posto: Posto, semBluetooth: Boolean, presa: Boolean) {
        val qual = if (despacho.duas) posto else null
        // Bluetooth desligado para as duas: um aviso só, com os pedidos das duas.
        val avisaBluetooth = semBluetooth && posto === postos.first()
        val esperando = (if (avisaBluetooth) postos else listOf(posto)).sumOf { it.controle.esperandoImpressora() }
        val imprimindo = emUso?.posto === posto
        val problema = when {
            avisaBluetooth -> ProblemaImpressora.BLUETOOTH_DESLIGADO
            semBluetooth -> null
            presa -> ProblemaImpressora.PAROU_NO_MEIO
            posto === bar && despacho.barNaCozinha() -> ProblemaImpressora.BAR_NA_COZINHA
            // Uma falha sozinha costuma ser passageira: avisa da segunda em diante.
            esperando > 0 && posto.controle.falhasSeguidas() >= 2 -> ProblemaImpressora.NAO_RESPONDE
            // Parou no meio: o aviso fica até o pedido sair.
            posto.problemaAvisado == ProblemaImpressora.PAROU_NO_MEIO && (esperando > 0 || imprimindo) -> posto.problemaAvisado
            else -> null
        }
        val pedidos = if (problema == null || problema == ProblemaImpressora.BAR_NA_COZINHA) 0 else esperando
        if (problema == null) {
            if (posto.problemaAvisado != null) VigiaServico.tirarAvisoImpressora(this, qual)
        } else if (problema != posto.problemaAvisado || pedidos != posto.pedidosAvisados) {
            val tocar = problema != posto.problemaAvisado || pedidos > posto.pedidosAvisados
            VigiaServico.avisarImpressora(this, problema, pedidos, tocar, qual)
        }
        posto.problemaAvisado = problema
        posto.pedidosAvisados = pedidos
    }

    private fun bluetoothDesligado(): Boolean = try {
        BluetoothAdapter.getDefaultAdapter()?.isEnabled == false
    } catch (e: SecurityException) { false }

    /** Põe um pedido na fila de impressão (roda na thread de impressão, um de cada vez). */
    private fun agendarImpressao(dono: Posto, idPedido: String) =
        despacho.esteira.por(dono) { onde -> processarPedido(idPedido, dono, onde) }

    /**
     * Impressão AUTOMÁTICA de um pedido. Se der certo, marca como impresso. Se falhar,
     * `falhouImpressao` decide quando tentar de novo (a consulta agenda de novo nessa hora).
     * `onde`: a impressora em que vai sair, que não é a do `dono` quando a do bar não responde.
     */
    private fun processarPedido(idPedido: String, dono: Posto, onde: Posto) {
        val controle = dono.controle
        var rotulo: String? = null
        try {
            if (controle.jaConcluido(idPedido)) return // reimpresso pelo painel enquanto esperava a vez
            if (controle.jaImpresso(idPedido)) {
                // Já saiu na impressora numa tentativa anterior: só falta o servidor confirmar.
                confirmarImpressao(dono, idPedido, null)
                return
            }
            atualizarStatus("Imprimindo pedido...", onde)
            // Pequena espera pra garantir que os itens já foram salvos no banco
            Thread.sleep(1200)

            val pedido = api.buscarPedido(idPedido, onde.setor)
            if (pedido == null) {
                // Não existe mais (ou não é deste restaurante): não há o que imprimir.
                Log.w(TAG, "Pedido $idPedido não encontrado")
                controle.concluir(idPedido)
                return
            }
            val nomePedido = pedido.rotulo()
            rotulo = nomePedido

            val dados = ComandaBuilder.montarComanda(pedido, onde.letra)
            when (val resultado = usar(onde) { it.imprimir(dados) }) {
                is ResultadoImpressao.Sucesso -> {
                    Log.i(TAG, "Pedido ${pedido.id} impresso com sucesso")
                    saiuNoPapel(idPedido, dono, onde)
                    val desviado = if (onde === dono) "" else ", saiu na cozinha: a impressora do bar não responde"
                    registrarEvento("imprimiu", idPedido, nomePedido + desviado, setor = onde.setor)
                    atualizarStatus("Última impressão: $nomePedido ✓", onde)
                    confirmarImpressao(dono, idPedido, nomePedido)
                }
                is ResultadoImpressao.Erro -> {
                    Log.e(TAG, "Erro ao imprimir: ${resultado.mensagem}")
                    falhouImpressao(idPedido, dono, onde, rotulo, resultado.mensagem, daImpressora = true)
                }
                null -> falhouImpressao(idPedido, dono, onde, rotulo, "impressora não configurada", daImpressora = true)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Erro ao processar pedido", e)
            falhouImpressao(idPedido, dono, onde, rotulo, e.message?.take(120) ?: "erro inesperado", daImpressora = false)
        } finally {
            controle.liberar(idPedido)
        }
    }

    /** Usa a impressora, marcando qual e desde quando (a consulta confere se não parou no meio). */
    private fun usar(posto: Posto, acao: (ImpressoraBluetooth) -> ResultadoImpressao): ResultadoImpressao? {
        val impressora = posto.impressora ?: return null
        emUso = Uso(posto, impressora, SystemClock.elapsedRealtime())
        return acao(impressora)
    }

    /** O pedido saiu: guarda, e a impressora em que ele saiu está funcionando. */
    private fun saiuNoPapel(idPedido: String, dono: Posto, onde: Posto) {
        if (onde === dono) {
            dono.controle.marcarImpresso(idPedido)
        } else {
            dono.controle.marcarImpressoNaOutra(idPedido)
            onde.controle.impressoraVoltou()
        }
        guardarSemConfirmar()
    }

    /** A do bar não responde e os pedidos dela saem na cozinha: alguém tem que ver quando ela volta. */
    private fun agendarTesteDeConexao(posto: Posto) = despacho.esteira.por(posto, soNela = true) {
        var respondeu = false
        try {
            respondeu = usar(posto) { it.testarConexao() } is ResultadoImpressao.Sucesso
        } catch (e: Exception) {
            Log.w(TAG, "Erro no teste de conexão (${posto.nome})", e)
        } finally {
            posto.controle.terminouTeste(respondeu)
        }
        if (respondeu) atualizarStatus("A impressora voltou", posto)
    }

    /**
     * Papel de teste, um em cada impressora. Passa pela mesma fila dos pedidos, porque o Bluetooth só
     * aceita um de cada vez.
     */
    private fun imprimirTeste() {
        val duas = despacho.duas
        for (posto in postos) {
            atualizarStatus("Imprimindo o teste...", posto)
            despacho.esteira.por(posto, soNela = true) { imprimirTesteEm(posto, if (duas) posto.nome else null) }
        }
    }

    private fun imprimirTesteEm(posto: Posto, qual: String?) {
        try {
            val slug = getSharedPreferences(Config.PREF_NOME, Context.MODE_PRIVATE)
                .getString(Config.PREF_RESTAURANTE_SLUG, "") ?: ""
            when (val resultado = usar(posto) { it.imprimir(ComandaBuilder.montarTeste(slug, posto.letra, qual)) }) {
                is ResultadoImpressao.Sucesso -> {
                    posto.controle.impressoraVoltou()
                    atualizarStatus("Teste impresso ✓", posto)
                }
                is ResultadoImpressao.Erro ->
                    atualizarStatus("O teste não saiu: ${resultado.mensagem.substringBefore(" Clássico:")}", posto)
                null -> atualizarStatus("Escolha a impressora e ligue a impressão de novo", posto)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Erro no teste", e)
            atualizarStatus("O teste não saiu: ${e.message}", posto)
        }
    }

    /** Guarda no celular o que já saiu no papel e o servidor ainda não sabe: se o app reiniciar, não sai de novo. */
    private fun guardarSemConfirmar() {
        val impressos = cozinha.controle.semConfirmar() + bar.controle.semConfirmar()
        getSharedPreferences(Config.PREF_NOME, Context.MODE_PRIVATE)
            .edit().putStringSet(Config.PREF_SEM_CONFIRMAR, impressos).commit()
    }

    /** Uma tentativa de impressão falhou: registra, agenda a próxima ou desiste. */
    private fun falhouImpressao(
        idPedido: String, dono: Posto, onde: Posto, rotulo: String?, motivo: String, daImpressora: Boolean
    ) {
        val quem = rotulo ?: "Pedido"
        val decisao = if (daImpressora && onde !== dono) {
            onde.controle.impressoraFalhou()
            dono.controle.registrarFalhaNaOutra(idPedido)
        } else {
            dono.controle.registrarFalha(idPedido, daImpressora)
        }
        when (decisao) {
            is ControleImpressao.DepoisDaFalha.Tentar -> {
                val esperaSeg = decisao.esperaMs / 1000
                // Com a impressora fora por muito tempo, conta ao painel só de vez em quando.
                val seguidas = if (daImpressora) onde.controle.falhasSeguidas() else decisao.tentativa
                if (decisao.tentativa == 1 || seguidas <= 5 || seguidas % 4 == 0) {
                    registrarEvento(
                        "falhou",
                        idPedido,
                        "$quem: tentativa ${decisao.tentativa} falhou ($motivo). Nova tentativa em $esperaSeg s.",
                        setor = onde.setor
                    )
                }
                val esperando = dono.controle.esperandoImpressora()
                val quantos = if (esperando > 1) "$esperando pedidos esperando. " else ""
                atualizarStatus("${quantos}Não consegui imprimir (${motivo.substringBefore(" Clássico:")}). Tentando de novo.", onde)
            }
            is ControleImpressao.DepoisDaFalha.Desistir -> {
                registrarEvento(
                    "desistiu",
                    idPedido,
                    "$quem: desistiu depois de ${decisao.tentativas} tentativas ($motivo). Fica sem impressão até reimprimir pelo painel.",
                    setor = onde.setor
                )
                atualizarStatus("Pedido sem impressão: reimprima pelo painel.", onde)
            }
        }
    }

    /** Pede ao servidor para marcar o pedido como impresso. Se ele não confirmar, repete depois, sem imprimir de novo. */
    private fun confirmarImpressao(dono: Posto, idPedido: String, nomePedido: String?) {
        if (api.marcarPedidoImpresso(idPedido)) {
            dono.controle.concluir(idPedido)
            guardarSemConfirmar()
        } else if (dono.controle.adiarConfirmacao(idPedido)) {
            registrarEvento(
                "marcacao_falhou",
                idPedido,
                "${nomePedido ?: "Pedido"}: saiu na impressora, mas o servidor não confirmou. Vai tentar de novo.",
                setor = dono.setor
            )
        }
    }

    /**
     * Impressão MANUAL: dispara quando o garçom clica em "Imprimir comanda"
     * ou "Imprimir pedido" (reimpressão) no site.
     */
    private fun processarSolicitacao(dono: Posto, registro: JSONObject) {
        despacho.esteira.por(dono) { onde ->
            val solicitacaoId = registro.optString("id")
            try {
                val tipo = registro.optString("tipo")
                val pedidoId = if (tipo == "pedido") registro.optString("pedido_id") else null
                atualizarStatus("Imprimindo solicitação manual...", onde)

                val dados: ByteArray? = when (tipo) {
                    "pedido" -> api.buscarPedido(registro.optString("pedido_id"), onde.setor)?.let { ComandaBuilder.montarComanda(it, onde.letra) }
                    "comanda" -> {
                        val comandaId = registro.optString("comanda_id")
                        val comanda = api.buscarComandaCompleta(comandaId)
                        if (comanda != null) ComandaBuilder.montarResumoComanda(comanda, onde.letra) else null
                    }
                    else -> null
                }

                if (dados == null) {
                    Log.w(TAG, "Solicitação $solicitacaoId inválida ou não encontrada")
                    api.marcarSolicitacaoStatus(solicitacaoId, "erro")
                    atualizarStatus("Erro: solicitação não encontrada", onde)
                    return@por
                }

                when (val resultado = usar(onde) { it.imprimir(dados) }) {
                    is ResultadoImpressao.Sucesso -> {
                        Log.i(TAG, "Solicitação $solicitacaoId impressa com sucesso")
                        // Só marca como impresso depois de sair. Antes marcava primeiro: com a
                        // impressora fora, o pedido sumia da lista sem ter saído no papel.
                        if (pedidoId != null) {
                            saiuNoPapel(pedidoId, dono, onde)
                            confirmarImpressao(dono, pedidoId, null)
                        } else {
                            onde.controle.impressoraVoltou()
                        }
                        api.marcarSolicitacaoStatus(solicitacaoId, "impresso")
                        atualizarStatus("Impressão manual concluída ✓", onde)
                    }
                    is ResultadoImpressao.Erro -> {
                        Log.e(TAG, "Erro ao imprimir solicitação: ${resultado.mensagem}")
                        api.marcarSolicitacaoStatus(solicitacaoId, "erro")
                        atualizarStatus("Erro: ${resultado.mensagem}", onde)
                    }
                    null -> {
                        api.marcarSolicitacaoStatus(solicitacaoId, "erro")
                        atualizarStatus("Impressora não configurada", onde)
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Erro ao processar solicitação", e)
                api.marcarSolicitacaoStatus(solicitacaoId, "erro")
                atualizarStatus("Erro ao processar solicitação", onde)
            }
        }
    }

    /**
     * Guarda um evento para enviar ao servidor. Sem internet, ele espera e sai depois, com a hora em que
     * aconteceu. `setor`: de qual impressora ele fala (null: a da cozinha, ou o app inteiro).
     */
    private fun registrarEvento(
        tipo: String,
        pedidoId: String?,
        detalhe: String,
        ocorreuEm: Long = System.currentTimeMillis(),
        setor: String? = null
    ) {
        eventos.add(EventoPendente(tipo, pedidoId, detalhe.take(300), ocorreuEm, setor))
        while (eventos.size > MAX_EVENTOS_PENDENTES) eventos.poll()
    }

    /** Manda os eventos guardados, na ordem. Para no primeiro que falhar (tenta de novo na próxima volta). */
    private fun enviarEventosPendentes() {
        var enviados = 0
        while (enviados < EVENTOS_POR_VOLTA) {
            val evento = eventos.peek() ?: return
            if (!api.enviarEvento(evento.tipo, evento.pedidoId, evento.detalhe, evento.ocorreuEm, evento.setor)) return
            eventos.poll()
            enviados++
        }
    }

    /** Mostra o que está acontecendo, na tela e no aviso fixo. `posto`: de qual impressora; null: de todas. */
    private fun atualizarStatus(status: String, posto: Posto? = null) {
        val lista = postos
        for (p in lista) if (posto == null || p === posto) p.status = status
        ultimoStatus = when {
            lista.size > 1 && lista.any { it.status != lista[0].status } -> lista.joinToString("\n") { "${it.nome}: ${it.status}" }
            linkDoBar -> "$LINK_DO_BAR\n${lista[0].status}"
            else -> lista[0].status
        }
        if (!rodando) return // desligaram no meio de uma impressão: não deixa o aviso fixo para trás
        val notif = construirNotificacao(ultimoStatus)
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(Config.NOTIF_ID, notif)
    }

    /** Processador e Wi-Fi acordados com a tela apagada, enquanto a impressão estiver ligada. */
    private fun segurarAparelhoAcordado() {
        if (wakeLock == null) {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "MesaCerta::ImpressaoWakeLock")
                .apply { acquire() }
        }
        if (wifiLock == null) {
            try {
                val wifi = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
                @Suppress("DEPRECATION")
                wifiLock = wifi.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "MesaCerta::ImpressaoWifi")
                    .apply { acquire() }
            } catch (e: Exception) {
                Log.w(TAG, "Não consegui segurar o Wi-Fi acordado (seguindo mesmo assim)", e)
            }
        }
    }

    private fun criarCanalNotificacao() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val canal = NotificationChannel(
                Config.CANAL_ID,
                "Impressão de pedidos",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Mantém o sistema de impressão ativo"
                setShowBadge(false)
            }
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(canal)
        }
    }

    private fun iniciarPrimeiroPlano(status: String) {
        val notif = construirNotificacao(status)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                Config.NOTIF_ID,
                notif,
                android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            )
        } else {
            startForeground(Config.NOTIF_ID, notif)
        }
    }

    private fun construirNotificacao(status: String): Notification {
        val intent = Intent(this, MainActivity::class.java)
        val pending = PendingIntent.getActivity(
            this, 0, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, Config.CANAL_ID)
            .setContentTitle("MesaCerta Impressora")
            .setContentText(status.replace("\n", " | "))
            .setStyle(NotificationCompat.BigTextStyle().bigText(status))
            .setSmallIcon(android.R.drawable.ic_menu_edit)
            .setOngoing(true)
            .setContentIntent(pending)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    /** Alguém tirou o app da lista de recentes. Alguns celulares matam o serviço junto. */
    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        VigiaServico.agendar(this, logo = true)
    }

    override fun onDestroy() {
        super.onDestroy()
        rodando = false
        atual = null
        threadFila?.interrupt()
        try { wakeLock?.release() } catch (e: Exception) { /* ignora */ }
        try { wifiLock?.release() } catch (e: Exception) { /* ignora */ }
        // Não foi a equipe que desligou: o vigia religa daqui a pouco.
        val ligada = getSharedPreferences(Config.PREF_NOME, Context.MODE_PRIVATE)
            .getBoolean(Config.PREF_SERVICO_ATIVO, false)
        if (ligada) VigiaServico.agendar(this, logo = true) else VigiaServico.tirarAvisosDasImpressoras(this)
        Log.i(TAG, "Serviço encerrado")
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
