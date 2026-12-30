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
import android.view.inputmethod.InputMethodManager
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat

/**
 * Tela principal do app:
 * - Escolhe a impressora Bluetooth (das já pareadas, com as que são impressora primeiro)
 * - Digita o "slug" do restaurante (ex: boteco-do-ze)
 * - Liga/desliga o serviço de impressão automática
 * - Mostra o que falta para imprimir (Bluetooth, permissão, impressora pareada, avisos)
 * - Pede para liberar a bateria, para o Android não fechar o app
 */
class MainActivity : AppCompatActivity() {

    private lateinit var spinnerImpressora: Spinner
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

    private var aparelhos = listOf<Aparelho>()
    // Os que já estavam pareados quando a lista foi lida (null = ainda não leu): mostra qual é novo.
    private var pareadosAntes: Set<String>? = null
    // A linha da lista que o app escolheu. Se vier outra, foi a pessoa que trocou.
    private var linhaDoApp = 0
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

        // Letra grande: vale na hora, até com a impressão ligada.
        val checkLetraGrande = findViewById<CheckBox>(R.id.checkLetraGrande)
        checkLetraGrande.isChecked = prefs.getBoolean(Config.PREF_LETRA_GRANDE, true)
        ComandaBuilder.letraGrande = checkLetraGrande.isChecked
        checkLetraGrande.setOnCheckedChangeListener { _, marcado ->
            ComandaBuilder.letraGrande = marcado
            getSharedPreferences(Config.PREF_NOME, Context.MODE_PRIVATE).edit()
                .putBoolean(Config.PREF_LETRA_GRANDE, marcado).apply()
        }

        // Acentos: vale na hora. Desligado por padrão (térmica chinesa troca "Açaí" por "Aa").
        val checkAcentos = findViewById<CheckBox>(R.id.checkAcentos)
        checkAcentos.isChecked = prefs.getBoolean(Config.PREF_ACENTOS, false)
        ComandaBuilder.acentos = checkAcentos.isChecked
        checkAcentos.setOnCheckedChangeListener { _, marcado ->
            ComandaBuilder.acentos = marcado
            getSharedPreferences(Config.PREF_NOME, Context.MODE_PRIVATE).edit()
                .putBoolean(Config.PREF_ACENTOS, marcado).apply()
        }

        botaoLigar.setOnClickListener { alternarServico() }

        botaoTeste.setOnClickListener {
            VigiaServico.imprimirTeste(this)
            mostrarSituacao()
        }

        findViewById<Button>(R.id.botaoParear).setOnClickListener {
            abrir(Settings.ACTION_BLUETOOTH_SETTINGS)
            avisar("Ligue a impressora e toque no nome dela. Se pedir senha, é 0000 ou 1234.")
        }

        spinnerImpressora.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(lista: AdapterView<*>?, linha: View?, posicao: Int, id: Long) {
                if (posicao == linhaDoApp) return
                linhaDoApp = posicao
                trocarImpressora()
                mostrarPendencia(BluetoothAdapter.getDefaultAdapter())
            }
            override fun onNothingSelected(lista: AdapterView<*>?) = Unit
        }

        botaoBateria.setOnClickListener { abrirConfigBateria() }

        pedirPermissoes()
        atualizarBotao()
        iniciarAtualizacaoStatus()
    }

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
            val pareados = ListaImpressoras.ordenar(adapter.bondedDevices.map {
                Aparelho(it.name ?: it.address, it.address, TipoAparelho.daClasse(it.bluetoothClass?.majorDeviceClass))
            })
            if (pareados != aparelhos || pareadosAntes == null) {
                val atual = escolhida()?.mac ?: getSharedPreferences(Config.PREF_NOME, Context.MODE_PRIVATE)
                    .getString(Config.PREF_IMPRESSORA_MAC, "")
                // Acabaram de parear uma: já deixa escolhida. Com a impressão ligada, não troca sozinho.
                val antes = if (ServicoImpressao.rodando) null else pareadosAntes
                val aEscolher = ListaImpressoras.escolher(pareados, atual, antes)
                aparelhos = pareados
                pareadosAntes = pareados.map { it.mac }.toSet()
                val linhas = listOf(ESCOLHA) + ListaImpressoras.rotulos(pareados)
                val lista = ArrayAdapter(this, android.R.layout.simple_spinner_item, linhas)
                lista.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
                spinnerImpressora.adapter = lista
                linhaDoApp = if (aEscolher == null) 0 else pareados.indexOf(aEscolher) + 1
                spinnerImpressora.setSelection(linhaDoApp)
            }
        }
        mostrarPendencia(adapter)
    }

    /** A escolhida na lista, ou null. A primeira linha é "Escolha a impressora". */
    private fun escolhida(): Aparelho? = aparelhos.getOrNull(spinnerImpressora.selectedItemPosition - 1)

    /**
     * Trocaram a impressora na lista com a impressão ligada: vale na hora. Antes o app seguia na
     * antiga até desligar e ligar, e parecia que a nova também não funcionava.
     */
    private fun trocarImpressora() {
        val nova = escolhida() ?: return
        val prefs = getSharedPreferences(Config.PREF_NOME, Context.MODE_PRIVATE)
        if (!ServicoImpressao.rodando || nova.mac == prefs.getString(Config.PREF_IMPRESSORA_MAC, "")) return
        guardarImpressora(nova)
        VigiaServico.ligar(this, "trocaram a impressora")
        avisar("Impressora trocada: ${nova.nome}")
    }

    private fun guardarImpressora(aparelho: Aparelho) =
        getSharedPreferences(Config.PREF_NOME, Context.MODE_PRIVATE).edit()
            .putString(Config.PREF_IMPRESSORA_MAC, aparelho.mac)
            .putString(Config.PREF_IMPRESSORA_NOME, aparelho.nome)
            .apply()

    /**
     * Sobe a tela até os botões e fecha o teclado. A situação fica logo embaixo deles, e em tela pequena
     * só aparecia rolando: a pessoa tocava em "Imprimir um teste" e parecia que nada tinha acontecido.
     */
    private fun mostrarSituacao() {
        (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
            .hideSoftInputFromWindow(botaoLigar.windowToken, 0)
        // Espera o botão de teste aparecer (ver atualizarBotao).
        handler.postDelayed({
            val margem = (12 * resources.displayMetrics.density).toInt()
            findViewById<ScrollView>(R.id.rolagem).smoothScrollTo(0, botaoLigar.top - margem)
        }, 700)
    }

    private fun avisar(texto: String) = Toast.makeText(this, texto, Toast.LENGTH_LONG).show()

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
            aparelhos.none { it.tipo.podeSerImpressora } -> Triple(
                "Nenhuma impressora pareada neste celular. Ligue a impressora e pareie nas configurações de " +
                    "Bluetooth. Se pedir senha, é 0000 ou 1234.",
                "Abrir o Bluetooth"
            ) { abrir(Settings.ACTION_BLUETOOTH_SETTINGS) }
            escolhida()?.tipo?.podeSerImpressora == false -> Triple(
                "\"${escolhida()?.nome}\" é ${escolhida()?.tipo?.nota}, não impressora. Escolha a impressora na lista abaixo.",
                null
            ) {}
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
        val impressora = escolhida()
        if (impressora == null) {
            avisar(if (aparelhos.isEmpty()) "Pareie a impressora no Bluetooth do celular primeiro" else "$ESCOLHA na lista")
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
            putString(Config.PREF_IMPRESSORA_MAC, impressora.mac)
            putString(Config.PREF_IMPRESSORA_NOME, impressora.nome)
            putString(Config.PREF_RESTAURANTE_SLUG, slug)
            putString(Config.PREF_CHAVE_EQUIPE, chave)
            putBoolean(Config.PREF_SERVICO_ATIVO, true)
            apply()
        }

        VigiaServico.ligar(this, "ligado no botão")

        Toast.makeText(this, "Sistema de impressão ligado!", Toast.LENGTH_SHORT).show()
        handler.postDelayed({ atualizarBotao() }, 500)
        mostrarSituacao()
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
                    "● ${ServicoImpressao.ultimoStatus}"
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
