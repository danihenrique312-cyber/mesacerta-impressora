package com.mesacerta.impressora

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Recebe os avisos do Android que pedem para conferir a impressão: o celular reiniciou, o app
 * foi atualizado, ou chegou a hora da conferência do vigia. Se a impressão estava ligada e o
 * serviço não está de pé, religa.
 */
class ReiniciarReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        when (intent?.action) {
            Intent.ACTION_BOOT_COMPLETED -> VigiaServico.conferir(context, "o celular reiniciou")
            Intent.ACTION_MY_PACKAGE_REPLACED -> VigiaServico.conferir(context, "o app foi atualizado")
            VigiaServico.ACAO_CONFERIR -> VigiaServico.conferir(context, "religado pelo vigia")
        }
    }
}
