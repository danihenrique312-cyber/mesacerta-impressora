package com.mesacerta.impressora

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.os.SystemClock
import android.util.Log
import java.io.OutputStream
import java.util.UUID

/**
 * Cuida da conexão com a impressora térmica via Bluetooth (SPP - Serial Port Profile).
 * Impressoras diferentes (Bematech, Goldensky, e outras genéricas chinesas) às vezes
 * só aceitam uma forma específica de conectar — por isso tentamos várias, em sequência,
 * até uma dar certo. Se todas falharem, a mensagem final conta o que aconteceu em
 * cada tentativa, pra dar pra diagnosticar de longe.
 *
 * `dividida`: o celular tem outra impressora esperando a vez, e esta não pode demorar. Aí começa pelo
 * jeito que costuma dar certo nela. Com uma impressora só, a ordem é sempre a mesma.
 */
class ImpressoraBluetooth(
    private val contexto: android.content.Context,
    private val enderecoMac: String,
    private val dividida: Boolean = false
) {

    companion object {
        private const val TAG = "MesaCertaImpressora"
        // UUID padrão do perfil serial (SPP) — usado por quase todas as térmicas
        private val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
        private const val BLE = "BLE"
    }

    // Outra thread pode fechar os dois (ver interromper).
    @Volatile private var socket: BluetoothSocket? = null
    @Volatile private var saida: OutputStream? = null

    // Desde quando está conectando, e quando foi o último pedaço do papel (0 = não está). Com duas
    // impressoras, o serviço confere para uma não segurar a outra.
    @Volatile private var conectandoDesde = 0L
    @Volatile private var ultimoEnvioEm = 0L
    @Volatile private var perdeuAVez = false
    private val trava = Any()

    // O jeito de conectar que costuma dar certo (só quando `dividida`). Começar por ele poupa os que
    // nunca funcionam nesta impressora, que podem levar vários segundos cada um.
    private val prefs = contexto.getSharedPreferences(Config.PREF_NOME, Context.MODE_PRIVATE)
    @Volatile private var jeitoCerto: String? =
        if (dividida) prefs.getString(Config.PREF_JEITO + enderecoMac, null) else null
    private var ultimoJeito: String? = null
    // Nenhum jeito deu certo: a próxima tentativa usa a ordem de sempre, e a outra volta a esta. Assim,
    // se a ordem fizer diferença para alguma impressora, uma das duas funciona.
    private var ordemDeSempre = false

    fun conectandoHa(): Long = quantoFaz(conectandoDesde)

    /** Há quanto tempo o envio não anda. Impressora lenta não conta: cada pedaço que vai recomeça a conta. */
    fun envioParadoHa(): Long = quantoFaz(ultimoEnvioEm)

    /** Já se sabe como conectar nela: se está ligada, conecta em poucos segundos. */
    fun conectaRapido(): Boolean = jeitoCerto != null

    private fun quantoFaz(desde: Long): Long = if (desde == 0L) 0L else SystemClock.elapsedRealtime() - desde

    @SuppressLint("MissingPermission")
    fun imprimir(dados: ByteArray): ResultadoImpressao = imprimirVarias(listOf(dados))

    /** Só conecta e desconecta, para saber se a impressora voltou. Não sai papel. */
    fun testarConexao(): ResultadoImpressao = imprimirVarias(emptyList())

    /**
     * A outra impressora precisa do Bluetooth e esta não responde: para de tentar. Se já conectou, não
     * faz nada, para não cortar um papel que está saindo.
     */
    fun darPassagem() {
        synchronized(trava) {
            if (conectandoDesde == 0L) return
            perdeuAVez = true
        }
        fechar()
    }

    /**
     * Imprime várias "vias" (comandas separadas) numa única conexão com a impressora —
     * usado pra sair a via da cozinha e a via do caixa uma atrás da outra.
     */
    @SuppressLint("MissingPermission")
    fun imprimirVarias(listaDados: List<ByteArray>): ResultadoImpressao {
        val adapter = BluetoothAdapter.getDefaultAdapter()
            ?: return ResultadoImpressao.Erro("Bluetooth não disponível neste aparelho")

        if (!adapter.isEnabled) {
            return ResultadoImpressao.Erro("Bluetooth está desligado")
        }

        val dispositivo: BluetoothDevice = try {
            adapter.getRemoteDevice(enderecoMac)
        } catch (e: IllegalArgumentException) {
            return ResultadoImpressao.Erro("Endereço da impressora inválido")
        }

        return try {
            perdeuAVez = false
            conectandoDesde = SystemClock.elapsedRealtime()
            abrirConexao(adapter, dispositivo)
            synchronized(trava) {
                conferirAVez()
                conectandoDesde = 0L
                ultimoEnvioEm = SystemClock.elapsedRealtime()
            }
            val fluxo = saida ?: throw Exception("Conectou, mas não abriu o canal de envio")
            for ((indice, dados) in listaDados.withIndex()) {
                enviarEmPedacos(fluxo, dados)
                // Pausa longa entre as vias, pra impressora terminar de cortar o
                // papel sem perder dados da próxima via (não pausa após a última).
                if (indice < listaDados.size - 1) {
                    Thread.sleep(30000)
                }
            }
            // IMPORTANTE: o flush só entrega os dados ao Bluetooth do celular, não à
            // impressora. Se fechar a conexão logo em seguida, o que ainda está em
            // trânsito se perde e nada sai no papel. Por isso esperamos esvaziar.
            val total = listaDados.sumOf { it.size }
            Thread.sleep(1500L + total / 4L)
            ResultadoImpressao.Sucesso
        } catch (e: Exception) {
            Log.e(TAG, "Falha ao imprimir", e)
            ResultadoImpressao.Erro(e.message ?: "Erro desconhecido ao imprimir")
        } finally {
            conectandoDesde = 0L
            ultimoEnvioEm = 0L
            fechar()
        }
    }

    /** Bluetooth clássico e, se não der, BLE. Começa pelo BLE se foi ele que deu certo da última vez. */
    private fun abrirConexao(adapter: BluetoothAdapter, dispositivo: BluetoothDevice) {
        val primeiro = if (ordemDeSempre) null else jeitoCerto
        ordemDeSempre = false
        val erros = linkedMapOf<String, String?>()
        for (tipo in if (primeiro == BLE) listOf(BLE, "Clássico") else listOf("Clássico", BLE)) {
            try {
                if (tipo == BLE) {
                    saida = BleSaida.abrir(contexto, dispositivo) { perdeuAVez }
                    Log.i(TAG, "Conectou usando BLE")
                    lembrarJeito(BLE)
                } else {
                    conectar(adapter, dispositivo, primeiro)
                }
                return
            } catch (e: Exception) {
                conferirAVez()
                Log.w(TAG, "$tipo falhou", e)
                erros[tipo] = e.message
            }
        }
        ordemDeSempre = primeiro != null
        throw Exception(
            "Não consegui conectar à impressora. Confira se ela está ligada e com bateria. " +
                "Clássico: ${erros["Clássico"]} || BLE: ${erros[BLE]}"
        )
    }

    private fun conferirAVez() {
        if (perdeuAVez) throw Exception("Não consegui conectar à impressora: ela não respondeu, e a outra estava esperando a vez")
    }

    /**
     * Lembra o jeito que deu certo duas vezes seguidas: uma vez só pode ser acaso. O BLE é a reserva, e
     * não toma o lugar do clássico numa impressora que já conectou por ele.
     */
    private fun lembrarJeito(jeito: String) {
        val repetiu = jeito == ultimoJeito
        ultimoJeito = jeito
        if (!dividida || !repetiu || jeito == jeitoCerto || (jeito == BLE && jeitoCerto != null)) return
        jeitoCerto = jeito
        prefs.edit().putString(Config.PREF_JEITO + enderecoMac, jeito).apply()
    }

    /**
     * Envia em blocos pequenos com uma pausa entre eles. Impressoras térmicas têm um
     * buffer minúsculo; despejar a comanda inteira de uma vez estoura o buffer e
     * parte do texto (ou tudo) é descartado.
     */
    private fun enviarEmPedacos(fluxo: OutputStream, dados: ByteArray) {
        val tamanho = 256
        var pos = 0
        while (pos < dados.size) {
            val fim = minOf(pos + tamanho, dados.size)
            fluxo.write(dados, pos, fim - pos)
            fluxo.flush()
            ultimoEnvioEm = SystemClock.elapsedRealtime()
            pos = fim
            Thread.sleep(60)
        }
    }

    /**
     * Tenta conectar de várias formas diferentes, na ordem. Impressoras diferentes
     * respondem melhor a métodos diferentes — por isso não paramos na primeira falha.
     * `primeiro`: por qual começar (o que deu certo da última vez), ou null para a ordem de sempre.
     */
    @SuppressLint("MissingPermission")
    private fun conectar(adapter: BluetoothAdapter, dispositivo: BluetoothDevice, primeiro: String?) {
        // Cancelar a busca por outros aparelhos antes de conectar é essencial —
        // se o Android ainda estiver "escutando" o Bluetooth em busca de outros
        // dispositivos, a conexão pode falhar ou travar sem motivo aparente.
        try {
            adapter.cancelDiscovery()
        } catch (e: Exception) {
            Log.w(TAG, "Não consegui cancelar a busca Bluetooth (seguindo mesmo assim)", e)
        }

        val erros = mutableListOf<String>()

        val tentativas: List<Pair<String, () -> BluetoothSocket>> = listOf(
            "conexão segura padrão" to {
                dispositivo.createRfcommSocketToServiceRecord(SPP_UUID)
            },
            "conexão insegura padrão" to {
                dispositivo.createInsecureRfcommSocketToServiceRecord(SPP_UUID)
            },
            "canal reflexivo 1" to {
                criarSocketPorCanal(dispositivo, 1)
            },
            "canal reflexivo 2" to {
                criarSocketPorCanal(dispositivo, 2)
            },
            "canal reflexivo 3" to {
                criarSocketPorCanal(dispositivo, 3)
            }
        )

        for ((nomeTentativa, criarSocket) in tentativas.sortedBy { it.first != primeiro }) {
            conferirAVez()
            try {
                val novoSocket = criarSocket()
                socket = novoSocket
                conferirAVez() // perdeu a vez antes de o serviço ter o que fechar
                novoSocket.connect()
                // Deu certo — usa esse socket e para de tentar
                saida = novoSocket.outputStream
                Log.i(TAG, "Conectou usando: $nomeTentativa")
                lembrarJeito(nomeTentativa)
                return
            } catch (e: Exception) {
                fechar() // o Android pede para fechar a conexão que não deu certo
                val motivo = e.message ?: e.javaClass.simpleName
                Log.w(TAG, "Tentativa \"$nomeTentativa\" falhou: $motivo", e)
                erros.add("$nomeTentativa: $motivo")
                // Pequena pausa entre tentativas — dá tempo do rádio Bluetooth "descansar"
                try {
                    Thread.sleep(400)
                } catch (ignorado: InterruptedException) { /* ignora */ }
            }
        }

        // Todas as tentativas falharam — a mensagem final mostra TODAS as causas,
        // pra dar pra diagnosticar de longe.
        throw Exception(
            "Não consegui conectar à impressora depois de ${tentativas.size} tentativas. " +
                "Confira se ela está ligada, pareada e com bateria. Detalhes: " +
                erros.joinToString(" | ")
        )
    }

    /**
     * Cria um socket RFCOMM apontando direto pra um canal específico, via reflexão —
     * usado como alternativa quando o método padrão (por UUID) não funciona, o que é
     * comum em impressoras térmicas genéricas/baratas.
     */
    private fun criarSocketPorCanal(dispositivo: BluetoothDevice, canal: Int): BluetoothSocket {
        val metodo = dispositivo.javaClass.getMethod(
            "createRfcommSocket", Int::class.javaPrimitiveType
        )
        return metodo.invoke(dispositivo, canal) as BluetoothSocket
    }

    /**
     * Solta uma impressão que parou no meio (sem papel, tampa aberta): com a conexão fechada, o
     * envio que estava esperando termina com erro. Pode ser chamado de outra thread.
     */
    fun interromper() = fechar()

    private fun fechar() {
        for (conexao in listOf<java.io.Closeable?>(saida, socket)) {
            try { conexao?.close() } catch (e: Exception) { Log.w(TAG, "Erro ao fechar conexão", e) }
        }
        saida = null
        socket = null
    }
}

sealed class ResultadoImpressao {
    object Sucesso : ResultadoImpressao()
    data class Erro(val mensagem: String) : ResultadoImpressao()
}
