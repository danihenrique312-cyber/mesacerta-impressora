package com.mesacerta.impressora

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import android.util.Log
import java.io.OutputStream
import java.util.UUID

/**
 * Cuida da conexão com a impressora térmica via Bluetooth (SPP - Serial Port Profile).
 * Impressoras diferentes (Bematech, Goldensky, e outras genéricas chinesas) às vezes
 * só aceitam uma forma específica de conectar — por isso tentamos várias, em sequência,
 * até uma dar certo. Se todas falharem, a mensagem final conta o que aconteceu em
 * cada tentativa, pra dar pra diagnosticar de longe.
 */
class ImpressoraBluetooth(
    private val contexto: android.content.Context,
    private val enderecoMac: String,
    /** Começou mais um jeito de conectar (qual, de quantos), ou conectou (0): é o que a tela mostra. */
    private val aoTentar: (Int, Int) -> Unit = { _, _ -> }
) {

    companion object {
        private const val TAG = "MesaCertaImpressora"
        // UUID padrão do perfil serial (SPP) — usado por quase todas as térmicas
        private val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
        // Os 5 do Bluetooth clássico (ver conectar) e o BLE.
        private const val JEITOS = 6
    }

    // Outra thread pode fechar os dois (ver interromper).
    @Volatile private var socket: BluetoothSocket? = null
    @Volatile private var saida: OutputStream? = null
    // Ainda está conectando? Enquanto nada foi para o papel, dá para desistir sem cortar uma comanda.
    @Volatile private var conectando = false
    @Volatile private var desistiu = false
    private val trava = Any()

    /**
     * Desligaram a impressão ou escolheram outra impressora: esta para de tentar conectar e não tenta
     * mais. Sem isso, a próxima esperava até 1 minuto e meio pela tentativa velha. Se o papel já
     * começou a sair, deixa terminar.
     */
    fun desistir() {
        synchronized(trava) {
            desistiu = true
            if (!conectando) return
        }
        fechar()
    }

    private fun conferirSeDesistiu() {
        if (desistiu) throw java.io.IOException("parou de tentar")
    }

    @SuppressLint("MissingPermission")
    fun imprimir(dados: ByteArray): ResultadoImpressao = imprimirVarias(listOf(dados))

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
            conectando = true
            try {
                conectar(adapter, dispositivo)
            } catch (erroClassico: Exception) {
                conferirSeDesistiu()
                Log.w(TAG, "Bluetooth clássico falhou, tentando BLE", erroClassico)
                aoTentar(JEITOS, JEITOS)
                try {
                    saida = BleSaida.abrir(contexto, dispositivo) { desistiu }
                    Log.i(TAG, "Conectou usando BLE")
                } catch (erroBle: Exception) {
                    throw Exception(
                        "Não consegui conectar à impressora. Confira se ela está ligada e com bateria. " +
                            "Clássico: ${erroClassico.message} || BLE: ${erroBle.message}"
                    )
                }
            }
            synchronized(trava) {
                conferirSeDesistiu()
                conectando = false
            }
            aoTentar(0, JEITOS)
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
            if (conectando && desistiu) {
                Log.i(TAG, "Parou de tentar: desligaram a impressão ou trocaram a impressora")
                ResultadoImpressao.Desistiu
            } else {
                Log.e(TAG, "Falha ao imprimir", e)
                ResultadoImpressao.Erro(e.message ?: "Erro desconhecido ao imprimir")
            }
        } finally {
            conectando = false
            fechar()
        }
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
            pos = fim
            Thread.sleep(60)
        }
    }

    /**
     * Tenta conectar de várias formas diferentes, na ordem. Impressoras diferentes
     * respondem melhor a métodos diferentes — por isso não paramos na primeira falha.
     */
    @SuppressLint("MissingPermission")
    private fun conectar(adapter: BluetoothAdapter, dispositivo: BluetoothDevice) {
        // Cancelar a busca por outros aparelhos antes de conectar é essencial —
        // se o Android ainda estiver "escutando" o Bluetooth em busca de outros
        // dispositivos, a conexão pode falhar ou travar sem motivo aparente.
        try {
            adapter.cancelDiscovery()
        } catch (e: Exception) {
            Log.w(TAG, "Não consegui cancelar a busca Bluetooth (seguindo mesmo assim)", e)
        }

        // Cada motivo, com os jeitos que deram nele: costuma ser o mesmo em todos, e assim cabe no painel.
        val erros = linkedMapOf<String, MutableList<String>>()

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

        for ((indice, tentativa) in tentativas.withIndex()) {
            val (nomeTentativa, criarSocket) = tentativa
            conferirSeDesistiu()
            aoTentar(indice + 1, JEITOS)
            try {
                val novoSocket = criarSocket()
                socket = novoSocket
                conferirSeDesistiu() // desistiu antes de haver o que fechar
                novoSocket.connect()
                // Deu certo — usa esse socket e para de tentar
                saida = novoSocket.outputStream
                Log.i(TAG, "Conectou usando: $nomeTentativa")
                return
            } catch (e: Exception) {
                fechar() // o Android pede para fechar a conexão que não deu certo
                val motivo = e.message ?: e.javaClass.simpleName
                Log.w(TAG, "Tentativa \"$nomeTentativa\" falhou: $motivo", e)
                erros.getOrPut(motivo) { mutableListOf() }.add(nomeTentativa)
                // Pequena pausa entre tentativas — dá tempo do rádio Bluetooth "descansar"
                try {
                    Thread.sleep(400)
                } catch (ignorado: InterruptedException) { /* ignora */ }
            }
        }

        // Todas as tentativas falharam — a mensagem final mostra TODAS as causas,
        // pra dar pra diagnosticar de longe.
        throw Exception(
            erros.entries.joinToString(" | ") { (motivo, jeitos) ->
                if (jeitos.size == tentativas.size) "$motivo (${jeitos.size}x)" else "${jeitos.joinToString(", ")}: $motivo"
            }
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
    /** Mandaram parar antes de conectar. Nada saiu, e não é defeito da impressora. */
    object Desistiu : ResultadoImpressao()
    data class Erro(val mensagem: String) : ResultadoImpressao()
}
