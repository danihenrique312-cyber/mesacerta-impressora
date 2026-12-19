package com.mesacerta.impressora

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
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
import androidx.core.content.ContextCompat

/**
 * Tela principal do app:
 * - Escolhe a impressora Bluetooth (das já pareadas)
 * - Digita o "slug" do restaurante (ex: boteco-do-ze)
 * - Liga/desliga o serviço de impressão automática
 * - Pede para liberar a bateria, para o Android não fechar o app
 */
class MainActivity : AppCompatActivity() {

    private lateinit var spinnerImpressora: Spinner
    private lateinit var campoSlug: EditText
    private lateinit var campoChave: EditText
    private lateinit var botaoLigar: Button
    private lateinit var textoStatus: TextView
    private lateinit var textoAvisoBateria: TextView
    private lateinit var botaoBateria: Button

    private var dispositivosPareados = listOf<Pair<String, String>>() // nome to mac
    private val handler = Handler(Looper.getMainLooper())

    private val permissoesLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { carregarImpressoras() }

    @SuppressLint("MissingPermission")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        spinnerImpressora = findViewById(R.id.spinnerImpressora)
        campoSlug = findViewById(R.id.campoSlug)
        campoChave = findViewById(R.id.campoChave)
        botaoLigar = findViewById(R.id.botaoLigar)
        textoStatus = findViewById(R.id.textoStatus)
        textoAvisoBateria = findViewById(R.id.textoAvisoBateria)
        botaoBateria = findViewById(R.id.botaoBateria)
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

        botaoBateria.setOnClickListener { abrirConfigBateria() }

        pedirPermissoes()
        atualizarBotao()
        iniciarAtualizacaoStatus()
    }

    override fun onResume() {
        super.onResume()
        mostrarBateria()
        // A impressão devia estar ligada e caiu: abrir o app já liga de novo.
        val ligada = getSharedPreferences(Config.PREF_NOME, Context.MODE_PRIVATE)
            .getBoolean(Config.PREF_SERVICO_ATIVO, false)
        if (ligada && (!ServicoImpressao.rodando || VigiaServico.usoRestrito(this))) {
            VigiaServico.ligar(this, "o app foi aberto")
            handler.postDelayed({ atualizarBotao() }, 500)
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
        } else {
            carregarImpressoras()
        }
    }

    @SuppressLint("MissingPermission")
    private fun carregarImpressoras() {
        val adapter = BluetoothAdapter.getDefaultAdapter()
        if (adapter == null) {
            Toast.makeText(this, "Este aparelho não tem Bluetooth", Toast.LENGTH_LONG).show()
            return
        }
        if (!adapter.isEnabled) {
            Toast.makeText(this, "Ligue o Bluetooth e reabra o app", Toast.LENGTH_LONG).show()
            return
        }

        dispositivosPareados = adapter.bondedDevices.map { it.name to it.address }
        val nomes = dispositivosPareados.map { it.first }

        if (nomes.isEmpty()) {
            Toast.makeText(
                this,
                "Nenhuma impressora pareada. Pareie primeiro nas configurações do Bluetooth.",
                Toast.LENGTH_LONG
            ).show()
        }

        val spinnerAdapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, nomes)
        spinnerAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        spinnerImpressora.adapter = spinnerAdapter

        // Restaura a impressora salva
        val prefs = getSharedPreferences(Config.PREF_NOME, Context.MODE_PRIVATE)
        val macSalvo = prefs.getString(Config.PREF_IMPRESSORA_MAC, "")
        val idx = dispositivosPareados.indexOfFirst { it.second == macSalvo }
        if (idx >= 0) spinnerImpressora.setSelection(idx)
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

        // Salva a configuração
        getSharedPreferences(Config.PREF_NOME, Context.MODE_PRIVATE).edit().apply {
            putString(Config.PREF_IMPRESSORA_MAC, mac)
            putString(Config.PREF_IMPRESSORA_NOME, nome)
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

    private fun atualizarBotao() {
        if (ServicoImpressao.rodando) {
            botaoLigar.text = "DESLIGAR IMPRESSÃO"
            botaoLigar.setBackgroundColor(0xFFB03030.toInt())
        } else {
            botaoLigar.text = "LIGAR IMPRESSÃO"
            botaoLigar.setBackgroundColor(0xFF1F3B2C.toInt())
        }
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
