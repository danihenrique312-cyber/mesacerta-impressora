package com.mesacerta.impressora

import android.util.Log
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Fala com o servidor do MesaCerta (rota /api/impressora). O app NÃO acessa mais o
 * banco direto: toda chamada leva o slug + o código secreto do restaurante, e o
 * servidor confere antes de devolver ou alterar qualquer coisa.
 */
class SupabaseApi {

    companion object {
        private const val TAG = "MesaCertaApi"
        private val JSON = "application/json".toMediaType()
    }

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    @Volatile private var slug: String = ""
    @Volatile private var chave: String = ""

    /** Define o restaurante e o código secreto usados em todas as chamadas. */
    fun configurar(slugDigitado: String, chaveDigitada: String) {
        slug = normalizarSlug(slugDigitado)
        chave = chaveDigitada.trim()
    }

    /** Resposta crua do servidor: código HTTP + corpo (ou erro de rede). */
    private class Resposta(val codigo: Int, val corpo: JSONObject?, val semRede: Boolean)

    private fun chamar(acao: String, extras: JSONObject = JSONObject(), rota: String = "impressora"): Resposta {
        val json = JSONObject(extras.toString()).apply {
            put("acao", acao)
            put("slug", slug)
            put("k", chave)
        }
        val request = Request.Builder()
            .url("${Config.API_BASE}/api/$rota")
            .post(json.toString().toRequestBody(JSON))
            .build()
        return try {
            client.newCall(request).execute().use { resp ->
                val texto = resp.body?.string() ?: ""
                val corpo = try { JSONObject(texto) } catch (e: Exception) { null }
                Resposta(resp.code, corpo, false)
            }
        } catch (e: java.io.IOException) {
            Log.w(TAG, "Sem rede em $acao", e)
            Resposta(-1, null, true)
        } catch (e: Exception) {
            Log.e(TAG, "Erro inesperado em $acao", e)
            Resposta(-2, null, false)
        }
    }

    /** Resultado da checagem de acesso: distingue "código errado" de "deu erro". */
    sealed class ResultadoAcesso {
        object Ok : ResultadoAcesso()
        object CodigoInvalido : ResultadoAcesso()
        data class ErroHttp(val codigo: Int) : ResultadoAcesso()
        object SemRede : ResultadoAcesso()
    }

    /** Fila de impressão: ids de pedidos novos + solicitações manuais pendentes. */
    class Fila(val pedidos: List<String>, val solicitacoes: List<JSONObject>)

    /**
     * Padroniza o slug digitado: minúsculas, sem acento, espaços/underscores viram hífen.
     * Ex: " Mega Burguer " -> "mega-burguer".
     */
    fun normalizarSlug(bruto: String): String {
        val semAcento = java.text.Normalizer.normalize(bruto.trim(), java.text.Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "")
        return semAcento.lowercase()
            .replace(Regex("[\\s_]+"), "-")
            .replace(Regex("[^a-z0-9-]"), "")
            .replace(Regex("-{2,}"), "-")
            .trim('-')
    }


    /**
     * Pergunta ao servidor o que há pra imprimir (também serve pra validar o código).
     * `ignorar`: pedidos que o app já desistiu de imprimir. O servidor não manda esses de novo.
     * `setor`: "bar" pede a fila do bar; null, a da cozinha. `semBar`: a fila da cozinha vem sem os
     * pedidos do bar mesmo que o servidor ache que ele está sem impressora: este celular cuida dele.
     */
    fun buscarFila(
        desdeIso: String,
        ignorar: List<String> = emptyList(),
        setor: String? = null,
        semBar: Boolean = false
    ): Pair<ResultadoAcesso, Fila?> {
        val extras = JSONObject().put("desde", desdeIso)
        if (setor != null) extras.put("setor", setor)
        if (semBar) extras.put("sem_bar", true)
        if (ignorar.isNotEmpty()) {
            val lista = JSONArray()
            ignorar.forEach { lista.put(it) }
            extras.put("ignorar", lista)
        }
        val r = chamar("fila", extras)
        if (r.semRede) return ResultadoAcesso.SemRede to null
        if (r.codigo == 401) return ResultadoAcesso.CodigoInvalido to null
        val corpo = r.corpo
        if (r.codigo != 200 || corpo == null) return ResultadoAcesso.ErroHttp(r.codigo) to null

        val ids = mutableListOf<String>()
        val arrP = corpo.optJSONArray("pedidos") ?: JSONArray()
        for (i in 0 until arrP.length()) ids.add(arrP.optString(i))
        val sols = mutableListOf<JSONObject>()
        val arrS = corpo.optJSONArray("solicitacoes") ?: JSONArray()
        for (i in 0 until arrS.length()) arrS.optJSONObject(i)?.let { sols.add(it) }
        return ResultadoAcesso.Ok to Fila(ids, sols)
    }

    /**
     * Dados de um pedido para imprimir. Devolve null se o pedido não existe mais.
     * Lança IOException se não deu para falar com o servidor: aí o app tenta de novo depois,
     * em vez de tratar como "pedido apagado" e largar o pedido.
     * `setor`: da impressora em que vai sair. Pedido do bar que sai na cozinha vem com "(BAR)" na mesa.
     */
    @Throws(java.io.IOException::class)
    fun buscarPedido(idPedido: String, setor: String? = null): Pedido? {
        val r = chamar("pedido", JSONObject().put("id", idPedido).apply { if (setor != null) put("setor", setor) })
        val corpo = r.corpo
        if (r.semRede || r.codigo != 200 || corpo == null) {
            val motivo = if (r.semRede) "sem internet" else "erro ${r.codigo}"
            throw java.io.IOException("servidor não respondeu direito ($motivo)")
        }
        val dados = corpo.optJSONObject("dados") ?: return null
        return parsePedido(dados)
    }

    fun buscarComandaCompleta(comandaId: String): ComandaCompleta? {
        val r = chamar("comanda", JSONObject().put("id", comandaId))
        val dados = r.corpo?.optJSONObject("dados") ?: return null
        return parseComanda(dados)
    }

    /**
     * Marca um pedido como impresso (para não aparecer mais como "pendente de impressão").
     * Devolve false se o servidor não confirmou.
     */
    fun marcarPedidoImpresso(pedidoId: String): Boolean {
        val r = chamar("marcar_pedido", JSONObject().put("id", pedidoId))
        if (r.codigo != 200) Log.e(TAG, "Falha ao marcar pedido impresso (${r.codigo})")
        return r.codigo == 200
    }

    /**
     * O código colado é o da equipe (QR da cozinha), que serve para as duas impressoras? O do QR do bar
     * só mostra os pedidos do bar. null: não deu para saber agora.
     */
    fun linkDaEquipe(): Boolean? = when (chamar("garcom_listar", rota = "equipe").codigo) {
        200 -> true
        401 -> false
        else -> null
    }

    /**
     * Manda um evento da impressora ao servidor (aparece no painel de saúde). Devolve false se não foi
     * aceito. `setor`: de qual impressora ele fala.
     */
    fun enviarEvento(tipo: String, pedidoId: String?, detalhe: String, ocorreuEm: Long, setor: String? = null): Boolean {
        val extras = JSONObject()
            .put("tipo", tipo)
            .put("detalhe", detalhe)
            .put("ocorreu_em", formatarIsoUtc(ocorreuEm))
        if (pedidoId != null) extras.put("pedido_id", pedidoId)
        if (setor != null) extras.put("setor", setor)
        return chamar("evento", extras).codigo == 200
    }

    /** Marca uma solicitação de impressão manual como processada (impresso ou erro). */
    fun marcarSolicitacaoStatus(solicitacaoId: String, status: String) {
        val r = chamar(
            "marcar_solicitacao",
            JSONObject().put("id", solicitacaoId).put("status", status)
        )
        if (r.codigo != 200) Log.e(TAG, "Falha ao marcar solicitação (${r.codigo})")
    }

    private fun parsePedido(obj: JSONObject): Pedido {
        // Extrai o número da mesa (vem aninhado: comandas -> mesas -> numero)
        val comandas = obj.optJSONObject("comandas")
        val mesa = comandas?.optJSONObject("mesas")
        val mesaNumero = mesa?.optString("numero") ?: "?"
        val restauranteIdDoPedido = textoOuVazio(mesa?.optString("restaurante_id"))
        val restauranteObj = mesa?.optJSONObject("restaurantes")
        val imprimirDuasVias = restauranteObj?.optBoolean("imprimir_duas_vias", true) ?: true
        val nomeCliente = textoOuVazio(comandas?.optString("nome_cliente"))
        val telefoneCliente = textoOuVazio(comandas?.optString("telefone_cliente"))

        return Pedido(
            id = obj.optString("id"),
            mesaNumero = mesaNumero,
            criadoEm = obj.optString("criado_em"),
            nomeCliente = nomeCliente,
            telefoneCliente = telefoneCliente,
            imprimirDuasVias = imprimirDuasVias,
            restauranteId = restauranteIdDoPedido,
            itens = parseItens(obj.optJSONArray("itens_pedido")),
            entrega = parseEntrega(comandas),
            setor = textoOuVazio(obj.optString("setor")).ifEmpty { null }
        )
    }

    /**
     * Lê os dados do pedido de casa (delivery/retirada) que vêm junto da comanda.
     * Pedido de mesa não tem esses dados e devolve null.
     */
    private fun parseEntrega(comanda: JSONObject?): Entrega? {
        if (comanda == null) return null
        val tipo = textoOuVazio(comanda.optString("tipo"))
        if (tipo != "entrega" && tipo != "retirada") return null
        val endereco = comanda.optJSONObject("endereco")
        val taxa = comanda.optDouble("taxa_entrega", 0.0)
        val troco = if (comanda.isNull("troco_para")) null else comanda.optDouble("troco_para")
        return Entrega(
            tipo = tipo,
            numero = if (comanda.isNull("numero_pedido")) null else comanda.optInt("numero_pedido"),
            rua = textoOuVazio(endereco?.optString("rua")),
            numeroCasa = textoOuVazio(endereco?.optString("numero")),
            bairro = textoOuVazio(endereco?.optString("bairro")),
            complemento = textoOuVazio(endereco?.optString("complemento")),
            referencia = textoOuVazio(endereco?.optString("referencia")),
            taxaEntrega = if (taxa.isNaN()) 0.0 else taxa,
            formaPagamento = textoOuVazio(comanda.optString("forma_pagamento")),
            trocoPara = if (troco == null || troco.isNaN()) null else troco,
            observacao = textoOuVazio(comanda.optString("observacao"))
        )
    }

    private fun parseItens(itensArray: JSONArray?): List<ItemPedido> {
        val array = itensArray ?: JSONArray()
        val itens = mutableListOf<ItemPedido>()
        for (i in 0 until array.length()) {
            val it = array.getJSONObject(i)
            val cardapio = it.optJSONObject("itens_cardapio")
            val nome = cardapio?.optString("nome") ?: "Item"
            val preco = cardapio?.optDouble("preco") ?: 0.0
            val qtd = it.optInt("quantidade", 1)

            val variacoes = mutableMapOf<String, String>()
            val varObj = it.optJSONObject("variacoes_escolhidas")
            if (varObj != null) {
                val chaves = varObj.keys()
                while (chaves.hasNext()) {
                    val chave = chaves.next()
                    variacoes[chave] = varObj.optString(chave)
                }
            }

            itens.add(ItemPedido(qtd, nome, preco, variacoes, textoOuVazio(it.optString("observacao"))))
        }
        return itens
    }

    private fun textoOuVazio(valor: String?): String {
        return if (valor == null || valor == "null") "" else valor
    }

    private fun parseComanda(obj: JSONObject): ComandaCompleta {
        val mesa = obj.optJSONObject("mesas")
        val mesaNumero = mesa?.optString("numero") ?: "?"
        val restauranteIdDaComanda = textoOuVazio(mesa?.optString("restaurante_id"))
        val restauranteObj = mesa?.optJSONObject("restaurantes")
        val imprimirDuasVias = restauranteObj?.optBoolean("imprimir_duas_vias", true) ?: true
        val nomeCliente = textoOuVazio(obj.optString("nome_cliente"))
        val telefoneCliente = textoOuVazio(obj.optString("telefone_cliente"))

        val pedidosArray = obj.optJSONArray("pedidos") ?: JSONArray()
        val pedidos = mutableListOf<Pedido>()
        for (i in 0 until pedidosArray.length()) {
            val p = pedidosArray.getJSONObject(i)
            val status = p.optString("status")
            if (status == "cancelado") continue // não entra no resumo impresso

            pedidos.add(
                Pedido(
                    id = p.optString("id"),
                    mesaNumero = mesaNumero,
                    criadoEm = p.optString("criado_em"),
                    nomeCliente = nomeCliente,
                    telefoneCliente = telefoneCliente,
                    imprimirDuasVias = imprimirDuasVias,
                    restauranteId = restauranteIdDaComanda,
                    itens = parseItens(p.optJSONArray("itens_pedido"))
                )
            )
        }
        // Ordena do mais antigo pro mais novo
        pedidos.sortBy { it.criadoEm }

        return ComandaCompleta(
            id = obj.optString("id"),
            mesaNumero = mesaNumero,
            nomeCliente = nomeCliente,
            telefoneCliente = telefoneCliente,
            imprimirDuasVias = imprimirDuasVias,
            pedidos = pedidos,
            entrega = parseEntrega(obj)
        )
    }
}
