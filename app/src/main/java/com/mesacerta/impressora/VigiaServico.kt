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
 * este vigia a cada 10 minutos: se o serviço caiu, travou ou foi congelado, ele religa sozinho.
 * Se o Android não deixar religar (acontece quando a bateria não foi liberada), aparece um aviso
 * com som no celular, e tocar nele liga de novo.
 */
/** Por que os pedidos não saem, com o app funcionando. */
enum class ProblemaImpressora { BLUETOOTH_DESLIGADO, NAO_RESPONDE, PAROU_NO_MEIO, BAR_NA_COZINHA }

object VigiaServico {

    const val ACAO_CONFERIR = "com.mesacerta.impressora.CONFERIR"

    private const val TAG = "MesaCertaVigia"
    // O Android não deixa acordar mais que uma vez a cada 9 min com o celular parado.
    private const val INTERVALO_MS = 10 * 60_000L
    private const val LOGO_MS = 5_000L
    // Com a bateria em Restrito não adianta insistir, mas tem que voltar logo depois que liberarem.
    private const val RESTRITO_MS = 60_000L
    // O serviço pergunta pela fila a cada 3 s. Sem dar sinal por esse tempo, está travado.
    private const val TRAVADO_MS = 5 * 60_000L
    private const val CANAL_PARADO = "mesacerta_parado"
    private const val NOTIF_PARADO_ID = 1002
    private const val NOTIF_IMPRESSORA_ID = 1003
    private const val NOTIF_IMPRESSORA_BAR_ID = 1004
    private const val NOTIF_LINK_ID = 1005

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
        val daquiA = when {
            usoRestrito(context) -> RESTRITO_MS
            logo -> LOGO_MS
            else -> INTERVALO_MS
        }
        val quando = SystemClock.elapsedRealtime() + daquiA
        alarmes.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, quando, pendente(context))
    }

    /** A equipe desligou a impressão: não há mais o que vigiar. */
    fun cancelar(context: Context) {
        (context.getSystemService(Context.ALARM_SERVICE) as AlarmManager).cancel(pendente(context))
        tirarAviso(context)
        tirarAvisosDasImpressoras(context)
    }

    /** O app foi aberto com a impressão ligada: testa a impressora já, se houver pedido esperando. */
    fun testarImpressora(context: Context) = pedir(context, ServicoImpressao.ACAO_TESTAR)

    /** Botão "Imprimir um teste" da tela do app. */
    fun imprimirTeste(context: Context) = pedir(context, ServicoImpressao.ACAO_PAPEL_DE_TESTE)

    private fun pedir(context: Context, acao: String) {
        val servico = Intent(context, ServicoImpressao::class.java)
            .setAction(acao)
            .putExtra(ServicoImpressao.EXTRA_MOTIVO, "o app foi aberto")
        try {
            ContextCompat.startForegroundService(context, servico)
        } catch (e: Exception) {
            Log.w(TAG, "Não deu para falar com o serviço ($acao)", e)
        }
    }

    /** Religa o serviço se ele devia estar ligado e não está (ou travou). */
    fun conferir(context: Context, motivo: String) {
        val prefs = context.getSharedPreferences(Config.PREF_NOME, Context.MODE_PRIVATE)
        if (!prefs.getBoolean(Config.PREF_SERVICO_ATIVO, false)) return
        agendar(context)
        if (usoRestrito(context)) { // o Android não deixa religar; a próxima conferência é em 1 minuto
            avisarParado(context)
            return
        }

        val semSinalHa = SystemClock.elapsedRealtime() - ServicoImpressao.ultimaVoltaEm
        val travado = ServicoImpressao.rodando && semSinalHa > TRAVADO_MS
        if (ServicoImpressao.funcionando() && !travado) return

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
        val texto = if (usoRestrito(context)) {
            "O celular limitou a bateria do app e os pedidos param de sair. Toque aqui, depois em " +
                "Liberar bateria, e escolha Sem restrições."
        } else {
            "Os pedidos não estão saindo. Toque aqui para ligar de novo."
        }
        // Toca uma vez só; não fica apitando de madrugada.
        avisar(context, NOTIF_PARADO_ID, "A impressão parou", texto, tocarDeNovo = false)
    }

    /**
     * O app está ligado, mas a impressora (ou o Bluetooth) não deixa os pedidos saírem. `qual`: com duas
     * impressoras, a que está com problema; com uma só, null.
     */
    fun avisarImpressora(context: Context, problema: ProblemaImpressora, pedidos: Int, tocar: Boolean, qual: Posto? = null) {
        val semImprimir = if (pedidos == 1) "1 pedido sem imprimir" else "$pedidos pedidos sem imprimir"
        val aImpressora = when {
            qual == null -> "A impressora"
            qual.setor == Posto.SETOR_BAR -> "A impressora do bar"
            else -> "A impressora da cozinha"
        }
        val confira = "Confira se ela está ligada, com bateria e perto do celular."
        val (titulo, texto) = when (problema) {
            ProblemaImpressora.BLUETOOTH_DESLIGADO ->
                (if (pedidos > 0) semImprimir else "Ligue o Bluetooth") to
                    "O Bluetooth do celular está desligado, e sem ele os pedidos não saem na impressora. Toque aqui para ligar."
            ProblemaImpressora.PAROU_NO_MEIO ->
                "$aImpressora parou no meio" to
                    "Confira o papel e a tampa. O pedido vai sair de novo, do começo."
            ProblemaImpressora.NAO_RESPONDE ->
                (if (qual == null) semImprimir else "${qual.nome}: $semImprimir") to
                    "$aImpressora não responde. $confira " +
                    "Quando ela voltar, sai tudo sozinho. Toque aqui para tentar agora."
            ProblemaImpressora.BAR_NA_COZINHA ->
                "Pedidos do bar saindo na cozinha" to
                    "A impressora do bar não responde. $confira " +
                    "Quando ela voltar, os pedidos do bar voltam a sair nela."
        }
        avisar(context, idDoAviso(qual), titulo, texto, tocarDeNovo = tocar)
    }

    /** Colaram o link do QR do bar num celular com duas impressoras: a cozinha não imprime. */
    fun avisarLinkDoBar(context: Context) = avisar(
        context, NOTIF_LINK_ID, "A cozinha não vai imprimir",
        "O link colado no app é o do QR do bar. Cole o do QR da cozinha, que serve para as duas impressoras.",
        tocarDeNovo = false
    )

    private fun idDoAviso(qual: Posto?): Int =
        if (qual?.setor == Posto.SETOR_BAR) NOTIF_IMPRESSORA_BAR_ID else NOTIF_IMPRESSORA_ID

    private fun avisar(context: Context, id: Int, titulo: String, texto: String, tocarDeNovo: Boolean) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val canal = NotificationChannel(CANAL_PARADO, "Impressão parou", NotificationManager.IMPORTANCE_HIGH)
            canal.description = "Avisa quando os pedidos param de sair na impressora"
            nm.createNotificationChannel(canal)
        }
        val abrir = PendingIntent.getActivity(
            context, 1, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        nm.notify(
            id,
            NotificationCompat.Builder(context, CANAL_PARADO)
                .setContentTitle(titulo)
                .setContentText(texto)
                .setStyle(NotificationCompat.BigTextStyle().bigText(texto))
                .setSmallIcon(android.R.drawable.stat_notify_error)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_ERROR)
                .setAutoCancel(true)
                .setOnlyAlertOnce(!tocarDeNovo)
                .setContentIntent(abrir)
                .build()
        )
    }

    fun tirarAviso(context: Context) = tirar(context, NOTIF_PARADO_ID)

    fun tirarAvisoImpressora(context: Context, qual: Posto? = null) = tirar(context, idDoAviso(qual))

    fun tirarAvisosDasImpressoras(context: Context) =
        listOf(NOTIF_IMPRESSORA_ID, NOTIF_IMPRESSORA_BAR_ID, NOTIF_LINK_ID).forEach { tirar(context, it) }

    private fun tirar(context: Context, id: Int) {
        (context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(id)
    }

    private fun pendente(context: Context): PendingIntent = PendingIntent.getBroadcast(
        context, 0, Intent(context, ReiniciarReceiver::class.java).setAction(ACAO_CONFERIR),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )
}
