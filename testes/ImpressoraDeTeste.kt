package com.mesacerta.impressora

import android.bluetooth.BluetoothAdapter
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL

/**
 * Só para teste: no lugar da impressora Bluetooth, conversa com a "impressora" do
 * servidor_falso.py (o celular virtual não tem como parear uma de verdade). O GitHub põe este
 * arquivo no lugar do ImpressoraBluetooth.kt só na hora de montar o app de teste.
 */
class ImpressoraBluetooth(
    @Suppress("unused") private val contexto: android.content.Context,
    private val enderecoMac: String,
    private val aoTentar: (Int, Int) -> Unit = { _, _ -> }
) {
    @Volatile private var conexao: Socket? = null
    @Volatile private var desistiu = false

    fun desistir() { desistiu = true }

    /**
     * Impressora "muda": pareada, mas não responde (desligada, ou é o fone da pessoa). Cada jeito de
     * conectar leva uns 12 s, como no Bluetooth de verdade, e só para antes se o app desistir.
     */
    private fun esperarMuda(): ResultadoImpressao? {
        val muda = enderecoMac.startsWith("AA") || "\"muda\"" in URL("http://10.0.2.2:8099/c/modo").readText()
        if (!muda) return null
        for (jeito in 1..6) {
            aoTentar(jeito, 6)
            for (i in 1..120) {
                if (desistiu) return ResultadoImpressao.Desistiu
                Thread.sleep(100)
            }
        }
        return ResultadoImpressao.Erro("Não consegui conectar à impressora. Confira se ela está ligada e com bateria. Clássico: não respondeu (5x)")
    }

    fun imprimir(dados: ByteArray): ResultadoImpressao {
        if (BluetoothAdapter.getDefaultAdapter()?.isEnabled == false) {
            return ResultadoImpressao.Erro("Bluetooth está desligado")
        }
        esperarMuda()?.let { return it }
        if (desistiu) return ResultadoImpressao.Desistiu
        aoTentar(1, 6)
        return try {
            Socket().also { conexao = it }.use { s ->
                s.connect(InetSocketAddress("10.0.2.2", 9100), 5000)
                aoTentar(0, 6)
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
    object Desistiu : ResultadoImpressao()
    data class Erro(val mensagem: String) : ResultadoImpressao()
}
