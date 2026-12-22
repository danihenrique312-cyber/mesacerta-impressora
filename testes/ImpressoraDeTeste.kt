package com.mesacerta.impressora

import android.bluetooth.BluetoothAdapter
import android.os.SystemClock
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Só para teste: no lugar da impressora Bluetooth, conversa com a "impressora" do
 * servidor_falso.py (o celular virtual não tem como parear uma de verdade). O GitHub põe este
 * arquivo no lugar do ImpressoraBluetooth.kt só na hora de montar o app de teste.
 *
 * A do bar é a de endereço terminado em BB. Desligada, ela demora 40 s para desistir, como a de
 * verdade: é assim que se vê se ela segura a da cozinha.
 */
class ImpressoraBluetooth(
    @Suppress("unused") private val contexto: android.content.Context,
    enderecoMac: String,
    @Suppress("unused") private val dividida: Boolean = false
) {
    private val doBar = enderecoMac.endsWith("BB")
    @Volatile private var conexao: Socket? = null
    @Volatile private var conectandoDesde = 0L
    @Volatile private var ultimoEnvioEm = 0L
    @Volatile private var perdeuAVez = false
    @Volatile private var conectou = false

    fun conectandoHa(): Long = conectandoDesde.let { if (it == 0L) 0L else SystemClock.elapsedRealtime() - it }
    fun envioParadoHa(): Long = ultimoEnvioEm.let { if (it == 0L) 0L else SystemClock.elapsedRealtime() - it }
    fun conectaRapido(): Boolean = conectou
    fun testarConexao(): ResultadoImpressao = imprimir(ByteArray(0))
    fun darPassagem() { if (conectandoDesde != 0L) perdeuAVez = true }

    fun imprimir(dados: ByteArray): ResultadoImpressao {
        if (BluetoothAdapter.getDefaultAdapter()?.isEnabled == false) {
            return ResultadoImpressao.Erro("Bluetooth está desligado")
        }
        perdeuAVez = false
        conectandoDesde = SystemClock.elapsedRealtime()
        return try {
            Socket().also { conexao = it }.use { s ->
                s.connect(InetSocketAddress("10.0.2.2", if (doBar) 9101 else 9100), 5000)
                conectou = true
                conectandoDesde = 0L
                ultimoEnvioEm = SystemClock.elapsedRealtime()
                for (pos in dados.indices step 256) {
                    val n = minOf(256, dados.size - pos)
                    s.getOutputStream().write(byteArrayOf((n shr 8).toByte(), n.toByte()) + dados.copyOfRange(pos, pos + n))
                    s.getOutputStream().flush()
                    if (s.getInputStream().read() < 0) throw IOException("a impressora desligou no meio")
                    ultimoEnvioEm = SystemClock.elapsedRealtime()
                }
            }
            ResultadoImpressao.Sucesso
        } catch (e: IOException) {
            // a de verdade tenta de vários jeitos antes de desistir
            val ate = SystemClock.elapsedRealtime() + if (doBar && conectandoDesde != 0L) 40_000L else 2_000L
            while (SystemClock.elapsedRealtime() < ate && !perdeuAVez) Thread.sleep(100)
            val porque = if (perdeuAVez) "perdeu a vez" else e.message
            ResultadoImpressao.Erro("Não consegui conectar à impressora. Confira se ela está ligada e com bateria. Clássico: $porque")
        } finally {
            conectandoDesde = 0L
            ultimoEnvioEm = 0L
            conexao = null
        }
    }

    fun interromper() {
        conexao?.close()
    }
}

sealed class ResultadoImpressao {
    object Sucesso : ResultadoImpressao()
    data class Erro(val mensagem: String) : ResultadoImpressao()
}
