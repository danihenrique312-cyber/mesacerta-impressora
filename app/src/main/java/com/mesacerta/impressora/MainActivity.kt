package com.mesacerta.impressora

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.net.Uri
import android.view.View
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat

/**
 * Tela principal do app:
 * - Escolhe a impressora Bluetooth (das já pareadas) e, se o celular cuidar das duas, a do bar
 * - Digita o "slug" do restaurante (ex: boteco-do-ze)
 * - Liga/desliga o serviço de impressão automática
 * - Mostra o que falta para imprimir (Bluetooth, permissão, impressora pareada, avisos)
 * - Pede para liberar a bateria, para o Android não fechar o app
 */
class MainActivity : AppCompatActivity() {

    private lateinit var spinnerImpressora: Spinner
    private lateinit var checkDuas: CheckBox
    private lateinit var spinnerBar: Spinner
    private lateinit var campoSlug: EditText
    private lateinit var campoChave: EditText
    private lateinit var botaoLigar: Button
    private lateinit var botaoTeste: Button
    private lateinit var textoStatus: TextView
    private lateinit var textoAvisoBateria: TextView
    private lateinit var botaoBateria: Button
    private lateinit var blocoPendencia: View
    private lateinit var textoPendencia: TextView
    private lateinit var botaoPendencia: Button

    private companion object {
        const val ESCOLHA = "Escolha a impressora"
    }

    private var dispositivosPareados = listOf<Pair<String, String>>() // nome to mac
    private val handler = Handler(Looper.getMainLooper())

    private val permissoesLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { carregarImpressoras() }

    private val ligarBluetoothLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { carregarImpressoras() }
    // Já pediu para ligar o Bluetooth desde que o app veio para a tela (não insiste se recusarem).
    private var pediuBluetooth = false

    @SuppressLint("MissingPermission")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        spinnerImpressora = findViewById(R.id.spinnerImpressora)
        checkDuas = findViewById(R.id.checkDuas)
        spinnerBar = findViewById(R.id.spinnerBar)
        campoSlug = findViewById(R.id.campoSlug)
        campoChave = findViewById(R.id.campoChave)
        botaoLigar = findViewById(R.id.botaoLigar)
        botaoTeste = findViewById(R.id.botaoTeste)
        textoStatus = findViewById(R.id.textoStatus)
        textoAvisoBateria = findViewById(R.id.textoAvisoBateria)
        botaoBateria = findViewById(R.id.botaoBateria)
        blocoPendencia = findViewById(R.id.blocoPendencia)
        textoPendencia = findViewById(R.id.textoPendencia)
        botaoPendencia = findViewById(R.id.botaoPendencia)
        findViewById<TextView>(R.id.textoVersao).text =
            "Versão ${packageManager.getPackageInfo(packageName, 0).versionName}"

        val prefs = getSharedPreferences(Config.PREF_NOME, Context.MODE_PRIVATE)
        campoSlug.setText(prefs.getString(Config.PREF_RESTAURANTE_SLUG, ""))
        campoChave.setText(prefs.getString(Config.PREF_CHAVE_EQUIPE, ""))

        // Letra grande e acentos valem na hora, até com a impressão ligada. Acentos: desligado por padrão
        // (térmica chinesa troca "Açaí" por "Aa").
        ligarCaixa(R.id.checkLetraGrande, Config.PREF_LETRA_GRANDE, true) { ComandaBuilder.letraDaCozinha.grande = it }
        ligarCaixa(R.id.checkAcentos, Config.PREF_ACENTOS, false) { ComandaBuilder.letraDaCozinha.acentos = it }
        ligarCaixa(R.id.checkLetraGrandeBar, Config.PREF_BAR_LETRA_GRANDE, true) { ComandaBuilder.letraDoBar.grande = it }
        ligarCaixa(R.id.checkAcentosBar, Config.PREF_BAR_ACENTOS, false) { ComandaBuilder.letraDoBar.acentos = it }

        // Duas impressoras: como a escolha da impressora, só vale quando ligarem a impressão.
        checkDuas.isChecked = prefs.getBoolean(Config.PREF_DUAS, false)
        mostrarBar()
        checkDuas.setOnCheckedChangeListener { _, _ ->
            mostrarBar()
            carregarImpressoras()
            if (ServicoImpressao.rodando) avisar("Para valer, desligue e ligue a impressão")
        }

        botaoLigar.setOnClickListener { alternarServico() }

        botaoTeste.setOnClickListener { VigiaServico.imprimirTeste(this) }

        botaoBateria.setOnClickListener { abrirConfigBateria() }

        pedirPermissoes()
        atualizarBotao()
        iniciarAtualizacaoStatus()
    }

    /** Caixa de marcar que guarda a escolha e vale na hora. */
    private fun ligarCaixa(id: Int, chave: String, padrao: Boolean, aoMudar: (Boolean) -> Unit) {
        val prefs = getSharedPreferences(Config.PREF_NOME, Context.MODE_PRIVATE)
        val caixa = findViewById<CheckBox>(id)
        caixa.isChecked = prefs.getBoolean(chave, padrao)
        aoMudar(caixa.isChecked)
        caixa.setOnCheckedChangeListener { _, marcada ->
            aoMudar(marcada)
            prefs.edit().putBoolean(chave, marcada).apply()
        }
    }

    private fun mostrarBar() {
        findViewById<View>(R.id.blocoBar).visibility = if (checkDuas.isChecked) View.VISIBLE else View.GONE
        findViewById<TextView>(R.id.rotuloImpressora).text =
            if (checkDuas.isChecked) "Impressora da cozinha (e do caixa):" else "Impressora Bluetooth:"
    }

    private fun avisar(texto: String) = Toast.makeText(this, texto, Toast.LENGTH_LONG).show()

    override fun onStart() {
        super.onStart()
        pediuBluetooth = false
    }

    override fun onResume() {
        super.onResume()
        mostrarBateria()
        carregarImpressoras()
        val ligada = getSharedPreferences(Config.PREF_NOME, Context.MODE_PRIVATE)
            .getBoolean(Config.PREF_SERVICO_ATIVO, false)
        if (!ligada) return
        if (!ServicoImpressao.rodando || VigiaServico.usoRestrito(this)) {
            // A impressão devia estar ligada e caiu: abrir o app já liga de novo.
            VigiaServico.ligar(this, "o app foi aberto")
            handler.postDelayed({ atualizarBotao() }, 500)
        } else {
            VigiaServico.testarImpressora(this)
        }
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    private fun pedirPermissoes() {
        val permissoes = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            permissoes.add(Manifest.permission.BLUETOOTH_CONNECT)
            permissoes.add(Manifest.permission.BLUETOOTH_SCAN)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            permissoes.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        val faltando = permissoes.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (faltando.isNotEmpty()) {
            permissoesLauncher.launch(faltando.toTypedArray())
        }
    }

    private fun semPermissaoBluetooth(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED

    /** Lista as impressoras pareadas. Roda toda vez que o app volta para a tela: podem ter pareado agora. */
    @SuppressLint("MissingPermission")
    private fun carregarImpressoras() {
        val adapter = BluetoothAdapter.getDefaultAdapter()
        // Sem a permissão, ler a lista derruba o app.
        val podeLer = adapter != null && !semPermissaoBluetooth()
        if (podeLer && !adapter!!.isEnabled && !pediuBluetooth) {
            pediuBluetooth = true
            pedirParaLigarBluetooth()
        }
        if (podeLer && adapter!!.isEnabled) {
            val prefs = getSharedPreferences(Config.PREF_NOME, Context.MODE_PRIVATE)
            val escolhida = dispositivosPareados.getOrNull(spinnerImpressora.selectedItemPosition)?.second
                ?: prefs.getString(Config.PREF_IMPRESSORA_MAC, "")
            val doBar = impressoraDoBar()?.second ?: prefs.getString(Config.PREF_BAR_MAC, "")
            val pareados = adapter.bondedDevices.map { (it.name ?: it.address) to it.address }
            if (pareados != dispositivosPareados) {
                dispositivosPareados = pareados
                val nomes = nomesNaLista(pareados)
                preencher(spinnerImpressora, nomes, pareados.indexOfFirst { it.second == escolhida })
                preencher(spinnerBar, listOf(ESCOLHA) + nomes, pareados.indexOfFirst { it.second == doBar } + 1)
            }
        }
        mostrarPendencia(adapter)
    }

    /** Duas impressoras iguais têm o mesmo nome: aí mostra o fim do endereço de cada uma, para não trocar. */
    private fun nomesNaLista(pareados: List<Pair<String, String>>): List<String> = pareados.map { (nome, mac) ->
        if (pareados.count { it.first == nome } > 1) "$nome (${mac.takeLast(5)})" else nome
    }

    private fun preencher(spinner: Spinner, nomes: List<String>, posicao: Int) {
        val lista = ArrayAdapter(this, android.R.layout.simple_spinner_item, nomes)
        lista.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        spinner.adapter = lista
        if (posicao >= 0) spinner.setSelection(posicao)
    }

    /** A escolhida para o bar (nome e endereço), ou null. A primeira linha da lista é "Escolha a impressora". */
    private fun impressoraDoBar(): Pair<String, String>? = dispositivosPareados.getOrNull(spinnerBar.selectedItemPosition - 1)

    /** Mostra no alto da tela o que falta para imprimir, com o botão que resolve. */
    private fun mostrarPendencia(adapter: BluetoothAdapter?) {
        val (texto, botao, resolver) = when {
            adapter == null -> Triple("Este aparelho não tem Bluetooth, então não dá para imprimir por ele.", null, {})
            semPermissaoBluetooth() -> Triple(
                "Falta permitir o Bluetooth (o Android chama de \"Dispositivos por perto\"). Sem isso o app não acha a impressora.",
                "Permitir"
            ) { abrir(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, doApp = true) }
            !adapter.isEnabled -> Triple("O Bluetooth está desligado. Sem ele os pedidos não saem na impressora.", "Ligar o Bluetooth") {
                pedirParaLigarBluetooth()
            }
            dispositivosPareados.isEmpty() -> Triple(
                "Nenhuma impressora pareada. Ligue a impressora e pareie nas configurações de Bluetooth do celular.",
                "Abrir o Bluetooth"
            ) { abrir(Settings.ACTION_BLUETOOTH_SETTINGS) }
            checkDuas.isChecked && dispositivosPareados.size < 2 -> Triple(
                "Só uma impressora pareada. Ligue a outra e pareie também, nas configurações de Bluetooth do celular.",
                "Abrir o Bluetooth"
            ) { abrir(Settings.ACTION_BLUETOOTH_SETTINGS) }
            !NotificationManagerCompat.from(this).areNotificationsEnabled() -> Triple(
                "As notificações do app estão desligadas. Sem elas, o celular não avisa quando um pedido não sai na impressora.",
                "Ligar as notificações"
            ) { abrir(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, doApp = true) }
            else -> Triple(null, null, {})
        }
        blocoPendencia.visibility = if (texto == null) View.GONE else View.VISIBLE
        textoPendencia.text = texto
        botaoPendencia.visibility = if (botao == null) View.GONE else View.VISIBLE
        botaoPendencia.text = botao
        botaoPendencia.setOnClickListener { resolver() }
    }

    private fun pedirParaLigarBluetooth() {
        try {
            ligarBluetoothLauncher.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
        } catch (e: Exception) {
            abrir(Settings.ACTION_BLUETOOTH_SETTINGS)
        }
    }

    private fun abrir(tela: String, doApp: Boolean = false) {
        try {
            startActivity(Intent(tela).apply { if (doApp) data = Uri.parse("package:$packageName") })
        } catch (e: Exception) {
            Toast.makeText(this, "Abra as configurações do celular", Toast.LENGTH_LONG).show()
        }
    }

    private fun alternarServico() {
        if (ServicoImpressao.rodando) {
            pararServico()
        } else {
            ligarServico()
        }
    }

    private fun ligarServico() {
        // Dá pra colar o link inteiro da cozinha (…/cozinha/slug?k=CODIGO): o app separa sozinho.
        val colado = Regex("/(?:cozinha|garcom)/([^/?#\\s]+)\\?k=([A-Za-z0-9]+)")
        val achouLink = colado.find(campoSlug.text.toString()) ?: colado.find(campoChave.text.toString())
        if (achouLink != null) {
            campoSlug.setText(achouLink.groupValues[1])
            campoChave.setText(achouLink.groupValues[2])
        }
        val slug = SupabaseApi().normalizarSlug(campoSlug.text.toString())
        campoSlug.setText(slug)
        val chave = campoChave.text.toString().trim()
        campoChave.setText(chave)
        if (chave.isBlank()) {
            Toast.makeText(this, "Cole o código do restaurante (QR da cozinha no painel)", Toast.LENGTH_LONG).show()
            return
        }
        if (slug.isBlank()) {
            Toast.makeText(this, "Digite o nome do restaurante (slug)", Toast.LENGTH_SHORT).show()
            return
        }
        if (dispositivosPareados.isEmpty()) {
            Toast.makeText(this, "Nenhuma impressora selecionada", Toast.LENGTH_SHORT).show()
            return
        }

        val pos = spinnerImpressora.selectedItemPosition
        if (pos < 0 || pos >= dispositivosPareados.size) return
        val (nome, mac) = dispositivosPareados[pos]
        val doBar = if (checkDuas.isChecked) impressoraDoBar() else null
        if (checkDuas.isChecked && doBar == null) {
            avisar("Escolha a impressora do bar")
            return
        }
        if (doBar?.second == mac) {
            avisar("A mesma impressora está na cozinha e no bar. Escolha outra para o bar.")
            return
        }

        // Salva a configuração
        val prefs = getSharedPreferences(Config.PREF_NOME, Context.MODE_PRIVATE)
        val mudouRestaurante = prefs.getString(Config.PREF_RESTAURANTE_SLUG, "") != slug
        prefs.edit().apply {
            if (mudouRestaurante) { // começa do zero, sem despejar o que o outro já tinha recebido
                remove(Config.PREF_ULTIMO_CONTATO_MS)
                remove(Config.PREF_SEM_CONFIRMAR)
            }
            putString(Config.PREF_IMPRESSORA_MAC, mac)
            putString(Config.PREF_IMPRESSORA_NOME, nome)
            putBoolean(Config.PREF_DUAS, doBar != null)
            if (doBar != null) putString(Config.PREF_BAR_MAC, doBar.second)
            putString(Config.PREF_RESTAURANTE_SLUG, slug)
            putString(Config.PREF_CHAVE_EQUIPE, chave)
            putBoolean(Config.PREF_SERVICO_ATIVO, true)
            apply()
        }

        VigiaServico.ligar(this, "ligado no botão")

        Toast.makeText(this, "Sistema de impressão ligado!", Toast.LENGTH_SHORT).show()
        handler.postDelayed({ atualizarBotao() }, 500)
        if (!VigiaServico.bateriaLiberada(this)) abrirConfigBateria()
    }

    private fun pararServico() {
        getSharedPreferences(Config.PREF_NOME, Context.MODE_PRIVATE).edit()
            .putBoolean(Config.PREF_SERVICO_ATIVO, false).apply()
        VigiaServico.cancelar(this)
        stopService(Intent(this, ServicoImpressao::class.java))
        Toast.makeText(this, "Sistema de impressão desligado", Toast.LENGTH_SHORT).show()
        handler.postDelayed({ atualizarBotao() }, 500)
    }

    // O tema pinta todo botão de verde por cima do "background": a cor tem que ir no "tint". Sem isso,
    // o botão de liberar a bateria ficava com o texto da mesma cor do fundo, invisível.
    private fun atualizarBotao() {
        if (ServicoImpressao.rodando) {
            botaoLigar.text = "DESLIGAR IMPRESSÃO"
            botaoLigar.backgroundTintList = ColorStateList.valueOf(0xFFB03030.toInt())
        } else {
            botaoLigar.text = "LIGAR IMPRESSÃO"
            botaoLigar.backgroundTintList = ColorStateList.valueOf(0xFF1F3B2C.toInt())
        }
        botaoTeste.visibility = if (ServicoImpressao.rodando) View.VISIBLE else View.GONE
    }

    private fun iniciarAtualizacaoStatus() {
        val runnable = object : Runnable {
            override fun run() {
                textoStatus.text = if (ServicoImpressao.rodando) {
                    ServicoImpressao.ultimoStatus.lines().joinToString("\n") { "● $it" } // uma linha por impressora
                } else {
                    "○ Desligado"
                }
                atualizarBotao()
                handler.postDelayed(this, 2000)
            }
        }
        handler.post(runnable)
    }

    /** Mostra se falta liberar a bateria. É o que mais faz o app parar de imprimir. */
    private fun mostrarBateria() {
        val liberada = VigiaServico.bateriaLiberada(this)
        textoAvisoBateria.text = when {
            liberada -> "✓ Bateria liberada. O Android não vai fechar o app."
            VigiaServico.usoRestrito(this) ->
                "⚠ A bateria do app está em Restrito, e o Android fecha o app quando ele sai da tela. " +
                    "Toque no botão, entre em Bateria e escolha Sem restrições."
            else ->
                "⚠ Falta liberar a bateria. Sem isso, o Android pode fechar o app e os pedidos param " +
                    "de sair. Toque no botão e escolha Permitir."
        }
        textoAvisoBateria.setTextColor(if (liberada) 0xFF1F3B2C.toInt() else 0xFFB03030.toInt())
        botaoBateria.visibility = if (liberada) View.GONE else View.VISIBLE
    }

    @SuppressLint("BatteryLife")
    private fun abrirConfigBateria() {
        // Precisa da permissão REQUEST_IGNORE_BATTERY_OPTIMIZATIONS no manifesto. Se o celular não
        // tiver essa tela, abre a lista de apps e, em último caso, a página do próprio app.
        val pacote = Uri.parse("package:$packageName")
        val paginaDoApp = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pacote)
        val telas = if (VigiaServico.ignoraEconomia(this)) {
            // Já liberado, mas alguém pôs a bateria em "Restrito": só muda na página do app.
            listOf(paginaDoApp)
        } else {
            listOf(
                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, pacote),
                Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
                paginaDoApp
            )
        }
        for (tela in telas) {
            try {
                startActivity(tela)
                return
            } catch (e: Exception) { /* este celular não tem essa tela: tenta a próxima */ }
        }
    }
}
