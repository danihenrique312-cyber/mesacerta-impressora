package com.mesacerta.impressora

import android.app.ActivityManager
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat

/**
 * Cuida para a impressão não parar calada.
 *
 * O Android fecha apps em segundo plano para economizar bateria, e o pedido ficava sem sair
 * até alguém perceber e abrir o app. Enquanto a impressão estiver ligada, o Android acorda
 * este vigia a cada 10 minutos: se o serviço caiu ou travou, ele religa sozinho. Se o Android
 * não deixar religar (acontece quando a bateria não foi liberada), aparece um aviso com som
 * no celular, e tocar nele liga de novo.
 */
object VigiaServico {

    const val ACAO_CONFERIR = "com.mesacerta.impressora.CONFERIR"

    private const val TAG = "MesaCertaVigia"
    // O Android não deixa acordar mais que uma vez a cada 9 min com o celular parado.
    private const val INTERVALO_MS = 10 * 60_000L
    private const val LOGO_MS = 5_000L
    // O serviço pergunta pela fila a cada 3 s. Sem dar sinal por esse tempo, está travado.
    private const val TRAVADO_MS = 5 * 60_000L
    private const val CANAL_PARADO = "mesacerta_parado"
    private const val NOTIF_PARADO_ID = 1002

    /** O Android está proibido de fechar o app para economizar bateria? */
    fun bateriaLiberada(context: Context): Boolean =
        ignoraEconomia(context) && !usoRestrito(context)

    fun ignoraEconomia(context: Context): Boolean =
        (context.getSystemService(Context.POWER_SERVICE) as PowerManager)
            .isIgnoringBatteryOptimizations(context.packageName)

    /**
     * Bateria em "Restrito" (ou app "em suspensão"): o Android encerra o serviço assim que o app
     * sai da tela, e não deixa religar.
     */
    fun usoRestrito(context: Context): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
            (context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).isBackgroundRestricted

    /** Marca a próxima conferência. `logo`: daqui a pouco, quando o serviço acabou de cair. */
    fun agendar(context: Context, logo: Boolean = false) {
        val alarmes = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val quando = SystemClock.elapsedRealtime() + if (logo) LOGO_MS else INTERVALO_MS
        alarmes.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, quando, pendente(context))
    }

    /** A equipe desligou a impressão: não há mais o que vigiar. */
    fun cancelar(context: Context) {
        (context.getSystemService(Context.ALARM_SERVICE) as AlarmManager).cancel(pendente(context))
        tirarAviso(context)
    }

    /** Religa o serviço se ele devia estar ligado e não está (ou travou). */
    fun conferir(context: Context, motivo: String) {
        val prefs = context.getSharedPreferences(Config.PREF_NOME, Context.MODE_PRIVATE)
        if (!prefs.getBoolean(Config.PREF_SERVICO_ATIVO, false)) return
        agendar(context)

        val semSinalHa = SystemClock.elapsedRealtime() - ServicoImpressao.ultimaVoltaEm
        val travado = ServicoImpressao.rodando && semSinalHa > TRAVADO_MS
        if (ServicoImpressao.rodando && !travado) return

        Log.w(TAG, "Serviço ${if (travado) "travado" else "parado"}, religando ($motivo)")
        ligar(context, if (travado) "$motivo, estava travado" else motivo)
    }

    /** Liga o serviço. Se o Android não deixar, avisa a equipe. */
    fun ligar(context: Context, motivo: String) {
        val servico = Intent(context, ServicoImpressao::class.java)
            .putExtra(ServicoImpressao.EXTRA_MOTIVO, motivo)
        try {
            ContextCompat.startForegroundService(context, servico)
        } catch (e: Exception) {
            // Android 12 ou mais novo, com a bateria sem liberar: não pode ligar em segundo plano.
            Log.e(TAG, "O Android não deixou religar", e)
            avisarParado(context)
        }
    }

    /** Aviso com som: a impressão parou (ou vai parar) e só volta com um toque. */
    fun avisarParado(context: Context) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val canal = NotificationChannel(CANAL_PARADO, "Impressão parou", NotificationManager.IMPORTANCE_HIGH)
            canal.description = "Avisa quando o celular para de imprimir os pedidos"
            nm.createNotificationChannel(canal)
        }
        val abrir = PendingIntent.getActivity(
            context, 1, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val texto = if (usoRestrito(context)) {
            "O celular limitou a bateria do app e os pedidos param de sair. Toque aqui, depois em " +
                "Liberar bateria, e escolha Sem restrições."
        } else {
            "Os pedidos não estão saindo. Toque aqui para ligar de novo."
        }
        nm.notify(
            NOTIF_PARADO_ID,
            NotificationCompat.Builder(context, CANAL_PARADO)
                .setContentTitle("A impressão parou")
                .setContentText(texto)
                .setStyle(NotificationCompat.BigTextStyle().bigText(texto))
                .setSmallIcon(android.R.drawable.stat_notify_error)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_ERROR)
                .setAutoCancel(true)
                .setOnlyAlertOnce(true) // toca uma vez; não fica apitando de madrugada
                .setContentIntent(abrir)
                .build()
        )
    }

    fun tirarAviso(context: Context) {
        (context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(NOTIF_PARADO_ID)
    }

    private fun pendente(context: Context): PendingIntent = PendingIntent.getBroadcast(
        context, 0, Intent(context, ReiniciarReceiver::class.java).setAction(ACAO_CONFERIR),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )
}
