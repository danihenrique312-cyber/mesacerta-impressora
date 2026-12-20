package com.mesacerta.impressora

import android.bluetooth.BluetoothAdapter
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Só para teste: no lugar da impressora Bluetooth, conversa com a "impressora" do
 * servidor_falso.py (o celular virtual não tem como parear uma de verdade). O GitHub põe este
 * arquivo no lugar do ImpressoraBluetooth.kt só na hora de montar o app de teste.
 */
class ImpressoraBluetooth(
    @Suppress("unused") private val contexto: android.content.Context,
    @Suppress("unused") private val enderecoMac: String
) {
    @Volatile private var conexao: Socket? = null

    fun imprimir(dados: ByteArray): ResultadoImpressao {
        if (BluetoothAdapter.getDefaultAdapter()?.isEnabled == false) {
            return ResultadoImpressao.Erro("Bluetooth está desligado")
        }
        return try {
            Socket().also { conexao = it }.use { s ->
                s.connect(InetSocketAddress("10.0.2.2", 9100), 5000)
                for (pos in dados.indices step 256) {
                    val n = minOf(256, dados.size - pos)
                    s.getOutputStream().write(byteArrayOf((n shr 8).toByte(), n.toByte()) + dados.copyOfRange(pos, pos + n))
                    s.getOutputStream().flush()
                    if (s.getInputStream().read() < 0) throw IOException("a impressora desligou no meio")
                }
            }
            ResultadoImpressao.Sucesso
        } catch (e: IOException) {
            Thread.sleep(2000) // a de verdade tenta de vários jeitos antes de desistir
            ResultadoImpressao.Erro("Não consegui conectar à impressora. Confira se ela está ligada e com bateria. Clássico: ${e.message}")
        } finally {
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
