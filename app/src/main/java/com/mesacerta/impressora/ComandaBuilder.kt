package com.mesacerta.impressora

import java.io.ByteArrayOutputStream
import java.text.Normalizer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Monta a comanda completa no formato ESC/POS: via da cozinha + via do caixa,
 * numa tirinha CONTÍNUA (sem cortar no meio) — o corte só acontece no final,
 * depois das duas vias. Isso evita perder dados por causa do tempo do corte
 * mecânico da impressora.
 */
object ComandaBuilder {

    private const val ESC = 0x1B
    private const val GS = 0x1D
    private const val FS = 0x1C
    private const val LARGURA = 32 // caracteres por linha (Bematech fonte A, ESC/POS)

    // Código da tabela PC850 no comando ESC t (é o 2 em praticamente toda térmica ESC/POS).
    private const val TABELA_PC850 = 2

    /** Como a letra sai no papel. Cada impressora tem a sua: a do bar pode ser menor que a da cozinha. */
    class Letra {
        // Letra grande (papel de 80 mm): todo o texto sai com o dobro da largura e da altura,
        // e o título com o triplo. Vem ligada; dá pra desligar na tela do app (papel de 58 mm).
        @Volatile
        var grande: Boolean = true

        // Acentos no papel. Desligado (padrão): "Açaí" sai "Acai", que qualquer térmica imprime certo.
        // Ligado: manda os acentos na tabela PC850, só pra impressora que entende essa tabela.
        @Volatile
        var acentos: Boolean = false
    }

    val letraDaCozinha = Letra()
    val letraDoBar = Letra()

    // Colunas da letra normal (1x) no papel de 80 mm. Conta 42 e não 48 pra caber também
    // nas térmicas de 80 mm com área de impressão menor (512 pontos por linha).
    private const val COLUNAS_80MM = 42

    // Tamanhos de letra "do desenho" da comanda; a função tamanho() traduz pro modo atual.
    private const val NORMAL = 0
    private const val DETALHE = 1
    private const val TITULO = 2

    /** Bytes da impressão + quantas colunas cabem com o tamanho de letra em uso. */
    class Saida(letra: Letra) : ByteArrayOutputStream() {
        val grande = letra.grande
        val acentos = letra.acentos
        var colunas: Int = if (grande) COLUNAS_80MM / 2 else LARGURA
    }

    // Linhas em branco extras entre uma via e outra (~2cm a mais de espaço,
    // pra facilitar destacar as vias na mão).
    private const val LINHAS_ENTRE_VIAS = 6

    // Pedido que levou mais que isso para sair leva no papel a hora em que foi feito.
    private const val ATRASO_MS = 5 * 60_000L

    /**
     * Monta a comanda inteira (as duas vias) pronta pra mandar pra impressora
     * numa única chamada. Na impressora do bar sai uma via só: a do caixa fica com a
     * cozinha e com a conta (igual na impressão pelo computador).
     */
    fun montarComanda(pedido: Pedido, letra: Letra = letraDaCozinha): ByteArray {
        val out = Saida(letra)

        // Reset da impressora — só uma vez, no início de tudo
        iniciarImpressora(out)

        if (pedido.noBar) {
            escreverViaCozinha(out, pedido)
        } else if (pedido.imprimirDuasVias) {
            escreverViaCozinha(out, pedido)
            // Espaço extra entre as vias (sem cortar aqui)
            repeat(LINHAS_ENTRE_VIAS) {
                out.write('\n'.code)
            }
            escreverViaCaixa(out, pedido)
        } else if (pedido.entrega != null) {
            // 1 via só e pedido de casa: esse papel vai junto com o pedido pro
            // motoboy, então sai tudo nele (itens, valores, endereço e troco).
            escreverViaUnicaCasa(out, pedido)
        } else {
            escreverViaCozinha(out, pedido)
        }

        // Corte do papel só no final
        out.write("\n\n\n".toByteArray(Charsets.ISO_8859_1))
        out.write(byteArrayOf(GS.toByte(), 'V'.code.toByte(), 0x00))

        return out.toByteArray()
    }

    /**
     * Monta o RESUMO/EXTRATO completo de uma comanda: todos os pedidos feitos
     * naquela mesa, do primeiro ao último, com o total geral no final.
     * Usado quando o garçom pede pra "Imprimir comanda" (não é a impressão
     * automática de cada pedido, é o extrato acumulado inteiro).
     */
    fun montarResumoComanda(comanda: ComandaCompleta, letra: Letra = letraDaCozinha): ByteArray {
        val out = Saida(letra)
        iniciarImpressora(out)

        out.write(byteArrayOf(ESC.toByte(), 'a'.code.toByte(), 1))
        tamanho(out, TITULO)
        escreverLinha(out, comanda.entrega?.titulo() ?: "MESA ${comanda.mesaNumero}")
        tamanho(out, NORMAL)
        out.write(byteArrayOf(ESC.toByte(), 'E'.code.toByte(), 1))
        escreverLinha(out, "COMANDA COMPLETA")
        out.write(byteArrayOf(ESC.toByte(), 'E'.code.toByte(), 0))

        out.write(byteArrayOf(ESC.toByte(), 'a'.code.toByte(), 0))
        if (comanda.nomeCliente.isNotBlank()) {
            escreverLinha(out, "Cliente: ${comanda.nomeCliente}")
        }
        if (comanda.telefoneCliente.isNotBlank()) {
            escreverLinha(out, "Tel: ${comanda.telefoneCliente}")
        }
        escreverLinha(out, "-".repeat(out.colunas))

        var totalGeral = 0.0
        for (pedido in comanda.pedidos) {
            escreverLinha(out, "Pedido as ${horaDoPedido(pedido.criadoEm)}")
            totalGeral += escreverItensComPreco(out, pedido.itens, comDetalhes = true, destaque = false)
            escreverLinha(out, "")
        }

        escreverLinha(out, "-".repeat(out.colunas))
        val entrega = comanda.entrega
        if (entrega != null && entrega.taxaEntrega > 0 && comanda.pedidos.isNotEmpty()) {
            escreverLinha(out, montarLinhaComPrecoAlinhado(out, "Subtotal", formatarPreco(totalGeral)))
            escreverLinha(out, montarLinhaComPrecoAlinhado(out, "Taxa de entrega", formatarPreco(entrega.taxaEntrega)))
            totalGeral += entrega.taxaEntrega
        }
        out.write(byteArrayOf(ESC.toByte(), 'E'.code.toByte(), 1))
        escreverLinha(out, montarLinhaComPrecoAlinhado(out, "TOTAL GERAL", formatarPreco(totalGeral)))
        out.write(byteArrayOf(ESC.toByte(), 'E'.code.toByte(), 0))
        if (entrega != null) {
            escreverLinha(out, "-".repeat(out.colunas))
            escreverDadosEntrega(out, entrega, totalGeral)
        }
        escreverLinha(out, "-".repeat(out.colunas))
        escreverLinha(out, horarioAgora())

        out.write("\n\n\n".toByteArray(Charsets.ISO_8859_1))
        out.write(byteArrayOf(GS.toByte(), 'V'.code.toByte(), 0x00))

        return out.toByteArray()
    }

    /**
     * Papel de teste, pedido na tela do app: mostra se a impressora, o tamanho da letra e os acentos
     * estão certos. `qual`: com duas impressoras, diz qual é esta, para não ficarem trocadas.
     */
    fun montarTeste(restaurante: String, letra: Letra = letraDaCozinha, qual: String? = null): ByteArray {
        val out = Saida(letra)
        iniciarImpressora(out)
        out.write(byteArrayOf(ESC.toByte(), 'a'.code.toByte(), 1))
        tamanho(out, TITULO)
        escreverLinha(out, "TESTE")
        if (qual != null) escreverLinha(out, qual.uppercase())
        tamanho(out, NORMAL)
        escreverLinha(out, restaurante)
        escreverLinha(out, "-".repeat(out.colunas))
        escreverLinha(out, "Se este papel saiu inteiro, a impressora está pronta.")
        escreverLinha(out, "Açaí, pão, café")
        escreverLinha(out, "-".repeat(out.colunas))
        escreverLinha(out, horarioAgora())
        out.write("\n\n\n".toByteArray(Charsets.ISO_8859_1))
        out.write(byteArrayOf(GS.toByte(), 'V'.code.toByte(), 0x00))
        return out.toByteArray()
    }

    private fun horaDoPedido(criadoEmIso: String): String =
        lerIsoUtc(criadoEmIso)?.let { SimpleDateFormat("HH:mm", Locale.US).format(Date(it)) } ?: ""

    /**
     * Saiu atrasado (a impressora ou o celular ficaram parados)? O papel diz a hora em que o pedido
     * foi feito. A hora do rodapé é a da impressão, e sozinha faria parecer um pedido novo.
     */
    private fun escreverSeAtrasou(out: Saida, pedido: Pedido) {
        val feitoEm = lerIsoUtc(pedido.criadoEm) ?: return
        if (System.currentTimeMillis() - feitoEm < ATRASO_MS) return
        val dia = SimpleDateFormat("dd/MM", Locale.US)
        val quando = if (dia.format(Date(feitoEm)) == dia.format(Date())) "PEDIDO FEITO ÀS" else "FEITO ${dia.format(Date(feitoEm))} ÀS"
        out.write(byteArrayOf(ESC.toByte(), 'E'.code.toByte(), 1))
        escreverLinha(out, "$quando ${horaDoPedido(pedido.criadoEm)}")
        out.write(byteArrayOf(ESC.toByte(), 'E'.code.toByte(), 0))
    }

    /**
     * Via da cozinha: itens e observações, sem preço — é só pra saber o que fazer.
     * Também sai o nome e telefone do cliente, pra não ter dúvida de quem é.
     * No bar é a mesma via, com outro nome.
     */
    private fun escreverViaCozinha(out: Saida, pedido: Pedido) {
        out.write(byteArrayOf(ESC.toByte(), 'a'.code.toByte(), 1))
        tamanho(out, TITULO)
        escreverLinha(out, pedido.entrega?.titulo() ?: "MESA ${pedido.mesaNumero}")
        tamanho(out, NORMAL)
        out.write(byteArrayOf(ESC.toByte(), 'E'.code.toByte(), 1))
        escreverLinha(out, if (pedido.noBar) "BAR" else if (pedido.setor == Posto.SETOR_BAR) "PEDIDO DO BAR" else "VIA COZINHA")
        out.write(byteArrayOf(ESC.toByte(), 'E'.code.toByte(), 0))
        escreverSeAtrasou(out, pedido)

        out.write(byteArrayOf(ESC.toByte(), 'a'.code.toByte(), 0))
        escreverDadosCliente(out, pedido)
        pedido.entrega?.let { entrega ->
            // Na cozinha sai o endereço também: é dali que o pedido sai pra entrega.
            escreverLinha(out, "-".repeat(out.colunas))
            escreverDadosEntrega(out, entrega, totalComTaxa(pedido))
        }
        escreverLinha(out, "-".repeat(out.colunas))

        escreverUnidadesCozinha(out, expandirUnidades(pedido.itens))

        escreverLinha(out, "-".repeat(out.colunas))
        escreverLinha(out, horarioAgora())
    }

    /**
     * Via única do pedido de casa (quando o restaurante imprime só 1 via):
     * itens com adicionais e preços, total, endereço, pagamento e troco.
     */
    private fun escreverViaUnicaCasa(out: Saida, pedido: Pedido) {
        val entrega = pedido.entrega ?: return
        out.write(byteArrayOf(ESC.toByte(), 'a'.code.toByte(), 1))
        tamanho(out, TITULO)
        escreverLinha(out, entrega.titulo())
        tamanho(out, NORMAL)
        out.write(byteArrayOf(ESC.toByte(), 'E'.code.toByte(), 1))
        escreverLinha(out, "VIA ÚNICA")
        out.write(byteArrayOf(ESC.toByte(), 'E'.code.toByte(), 0))
        escreverSeAtrasou(out, pedido)

        out.write(byteArrayOf(ESC.toByte(), 'a'.code.toByte(), 0))
        escreverDadosCliente(out, pedido)
        escreverLinha(out, "-".repeat(out.colunas))

        var total = escreverUnidadesComPreco(out, pedido.itens)

        escreverLinha(out, "-".repeat(out.colunas))
        if (entrega.taxaEntrega > 0) {
            escreverLinha(out, montarLinhaComPrecoAlinhado(out, "Subtotal", formatarPreco(total)))
            escreverLinha(out, montarLinhaComPrecoAlinhado(out, "Taxa de entrega", formatarPreco(entrega.taxaEntrega)))
            total += entrega.taxaEntrega
        }
        out.write(byteArrayOf(ESC.toByte(), 'E'.code.toByte(), 1))
        escreverLinha(out, montarLinhaComPrecoAlinhado(out, "TOTAL", formatarPreco(total)))
        out.write(byteArrayOf(ESC.toByte(), 'E'.code.toByte(), 0))
        escreverLinha(out, "-".repeat(out.colunas))
        escreverDadosEntrega(out, entrega, total)
        escreverLinha(out, "-".repeat(out.colunas))
        escreverLinha(out, horarioAgora())
    }

    /**
     * Itens com preço alinhado na direita; adicionais embaixo do item ("+ Bacon").
     * Devolve a soma de tudo. [destaque] deixa o nome do item em negrito e alto
     * (pra cozinha ler de longe na via única).
     */
    private fun escreverItensComPreco(
        out: Saida,
        itens: List<ItemPedido>,
        comDetalhes: Boolean,
        destaque: Boolean
    ): Double {
        var total = 0.0
        for (grupo in agruparAdicionais(itens)) {
            val item = grupo.item
            val subtotal = item.preco * item.quantidade
            total += subtotal
            if (destaque) {
                out.write(byteArrayOf(ESC.toByte(), 'E'.code.toByte(), 1))
                tamanho(out, DETALHE)
            }
            escreverLinha(out, montarLinhaComPrecoAlinhado(out, "${item.quantidade} ${item.nome}", formatarPreco(subtotal)))
            if (destaque) {
                tamanho(out, NORMAL)
                out.write(byteArrayOf(ESC.toByte(), 'E'.code.toByte(), 0))
            }
            for (adicional in grupo.adicionais) {
                val subtotalAdicional = adicional.item.preco * adicional.item.quantidade
                total += subtotalAdicional
                tamanhoDetalhe(out, true)
                escreverLinha(
                    out,
                    montarLinhaComPrecoAlinhado(out, "  ${textoAdicional(adicional)}", formatarPreco(subtotalAdicional))
                )
                tamanhoDetalhe(out, false)
            }
            if (comDetalhes) {
                for ((chave, valor) in item.variacoes) {
                    escreverLinha(out, "  $chave: $valor")
                }
                if (item.observacao.isNotBlank()) {
                    escreverLinha(out, "  obs: ${item.observacao}")
                }
                if (destaque) escreverLinha(out, "")
            }
        }
        return total
    }

    /** Um lanche avulso do pedido, com o tamanho separado do nome e os adicionais dele. */
    private class Unidade(
        val nome: String,
        val tamanho: String?,
        val item: ItemPedido,
        val adicionais: List<AdicionalUnidade>
    )

    private class AdicionalUnidade(val nome: String, val quantidade: Int, val precoUnitario: Double)

    /**
     * Cada lanche sai numa linha própria (pro chapeiro montar um por um).
     * Os adicionais vão logo abaixo de cada lanche, e o tamanho fica por último.
     */
    private fun expandirUnidades(itens: List<ItemPedido>): List<Unidade> {
        val unidades = mutableListOf<Unidade>()
        for (grupo in agruparAdicionais(itens)) {
            val item = grupo.item
            val (base, tamanho) = separarTamanho(item.nome)
            for (indice in 0 until item.quantidade) {
                val adicionais = mutableListOf<AdicionalUnidade>()
                for (adicional in grupo.adicionais) {
                    val total = adicional.item.quantidade
                    // Um adicional por lanche, até acabar; se sobrar mais que os lanches, vai no primeiro.
                    var quantidade = if (indice < total) 1 else 0
                    if (indice == 0 && total > item.quantidade) quantidade += total - item.quantidade
                    if (quantidade > 0) {
                        adicionais.add(AdicionalUnidade(adicional.nome, quantidade, adicional.item.preco))
                    }
                }
                unidades.add(Unidade(base, tamanho, item, adicionais))
            }
        }
        return unidades
    }

    /** "Pastel de carne - Médio" vira ("Pastel de carne", "Médio"). Sem " - ", o tamanho fica nulo. */
    private fun separarTamanho(nome: String): Pair<String, String?> {
        val corte = nome.lastIndexOf(" - ")
        if (corte <= 0) return nome to null
        val base = nome.substring(0, corte).trim()
        val tamanho = nome.substring(corte + 3).trim()
        if (base.isEmpty() || tamanho.isEmpty()) return nome to null
        return base to tamanho
    }

    private fun textoAdicionalUnidade(adicional: AdicionalUnidade): String =
        "+ ${adicional.nome}" + if (adicional.quantidade > 1) " (${adicional.quantidade} un)" else ""

    /** Via da cozinha: uma linha por lanche, com adicionais em negrito logo abaixo e o tamanho no fim. */
    private fun escreverUnidadesCozinha(out: Saida, unidades: List<Unidade>) {
        for (unidade in unidades) {
            out.write(byteArrayOf(ESC.toByte(), 'E'.code.toByte(), 1))
            tamanho(out, DETALHE)
            escreverLinha(out, "1 ${unidade.nome}")
            tamanho(out, NORMAL)
            out.write(byteArrayOf(ESC.toByte(), 'E'.code.toByte(), 0))

            // Detalhes do lanche (SEM, variações, adicionais, obs, tamanho) em tamanho maior.
            tamanhoDetalhe(out, true)
            for ((chave, valor) in unidade.item.variacoes) {
                if (chave == "Sem") {
                    // Ingrediente tirado: sai em negrito pra cozinha não passar batido.
                    out.write(byteArrayOf(ESC.toByte(), 'E'.code.toByte(), 1))
                    escreverLinha(out, "  SEM: $valor")
                    out.write(byteArrayOf(ESC.toByte(), 'E'.code.toByte(), 0))
                } else {
                    escreverLinha(out, "  $chave: $valor")
                }
            }
            if (unidade.adicionais.isNotEmpty()) {
                out.write(byteArrayOf(ESC.toByte(), 'E'.code.toByte(), 1))
                for (adicional in unidade.adicionais) {
                    escreverLinha(out, "  ${textoAdicionalUnidade(adicional)}")
                }
                out.write(byteArrayOf(ESC.toByte(), 'E'.code.toByte(), 0))
            }
            if (unidade.item.observacao.isNotBlank()) {
                escreverLinha(out, "  obs: ${unidade.item.observacao}")
            }
            unidade.tamanho?.let { escreverLinha(out, "  Tamanho: $it") }
            tamanhoDetalhe(out, false)
            escreverLinha(out, "")
        }
    }

    /**
     * Via única (pedido de casa): cada lanche com o preço dele, os adicionais com preço
     * logo abaixo e o tamanho por último. Devolve a soma de tudo (lanches + adicionais).
     */
    private fun escreverUnidadesComPreco(out: Saida, itens: List<ItemPedido>): Double {
        var total = 0.0
        for (unidade in expandirUnidades(itens)) {
            total += unidade.item.preco
            out.write(byteArrayOf(ESC.toByte(), 'E'.code.toByte(), 1))
            tamanho(out, DETALHE)
            escreverLinha(out, montarLinhaComPrecoAlinhado(out, "1 ${unidade.nome}", formatarPreco(unidade.item.preco)))
            tamanho(out, NORMAL)
            out.write(byteArrayOf(ESC.toByte(), 'E'.code.toByte(), 0))

            // Detalhes do lanche em tamanho maior, como na via da cozinha.
            tamanhoDetalhe(out, true)
            for ((chave, valor) in unidade.item.variacoes) {
                escreverLinha(out, "  $chave: $valor")
            }
            for (adicional in unidade.adicionais) {
                val subtotal = adicional.precoUnitario * adicional.quantidade
                total += subtotal
                escreverLinha(
                    out,
                    montarLinhaComPrecoAlinhado(out, "  ${textoAdicionalUnidade(adicional)}", formatarPreco(subtotal))
                )
            }
            if (unidade.item.observacao.isNotBlank()) {
                escreverLinha(out, "  obs: ${unidade.item.observacao}")
            }
            unidade.tamanho?.let { escreverLinha(out, "  Tamanho: $it") }
            tamanhoDetalhe(out, false)
            escreverLinha(out, "")
        }
        return total
    }

    // ---- Adicionais ----------------------------------------------------------
    // No pedido, cada adicional (bacon, catupiri...) é uma linha própria com a
    // observação "Adicional de: <item>". No papel ele sai embaixo do item, como
    // "+ Bacon", pra não parecer outro item ("1 Extra Bacon").

    private const val PREFIXO_ADICIONAL = "Adicional de: "

    private class AdicionalAgrupado(val item: ItemPedido, val nome: String, val detalhe: String)

    private class ItemAgrupado(val item: ItemPedido, val adicionais: List<AdicionalAgrupado>)

    private fun itemPaiDoAdicional(item: ItemPedido): String? {
        if (!item.observacao.startsWith(PREFIXO_ADICIONAL)) return null
        return item.observacao.removePrefix(PREFIXO_ADICIONAL).trim().ifEmpty { null }
    }

    /** "Extra Bacon - Médio" (do "Pastel de carne - Médio") vira "Bacon". */
    private fun nomeCurtoAdicional(nome: String, nomePai: String): String {
        var curto = nome.replace(Regex("^(extra|adicional)(\\s+de)?\\s+", RegexOption.IGNORE_CASE), "").trim()
        val corte = nomePai.lastIndexOf(" - ")
        if (corte >= 0) {
            val sufixo = nomePai.substring(corte)
            if (curto.lowercase().endsWith(sufixo.lowercase())) curto = curto.dropLast(sufixo.length).trim()
        }
        if (curto.isEmpty()) return nome
        return curto.replaceFirstChar { it.uppercase() }
    }

    /**
     * Junta cada adicional embaixo do item dele. Adicional sem o item no mesmo
     * pedido continua saindo como linha normal (com a observação), pra não sumir.
     */
    private fun agruparAdicionais(itens: List<ItemPedido>): List<ItemAgrupado> {
        val principais = itens.filter { itemPaiDoAdicional(it) == null }
        val adicionaisPorPrincipal = principais.map { mutableListOf<AdicionalAgrupado>() }
        val soltos = mutableListOf<ItemPedido>()
        for (adicional in itens) {
            val nomePai = itemPaiDoAdicional(adicional) ?: continue
            val indice = principais.indexOfFirst { it.nome == nomePai }
            if (indice < 0) {
                soltos.add(adicional)
                continue
            }
            val quantidadePai = principais[indice].quantidade
            val detalhe = when {
                adicional.quantidade == quantidadePai -> ""
                adicional.quantidade < quantidadePai -> "em ${adicional.quantidade}"
                else -> "${adicional.quantidade} un"
            }
            adicionaisPorPrincipal[indice].add(
                AdicionalAgrupado(adicional, nomeCurtoAdicional(adicional.nome, nomePai), detalhe)
            )
        }
        return principais.mapIndexed { i, item -> ItemAgrupado(item, adicionaisPorPrincipal[i]) } +
            soltos.map { ItemAgrupado(it, emptyList()) }
    }

    /** "+ Bacon" ou "+ Bacon (em 2)" quando só parte dos itens leva. */
    private fun textoAdicional(adicional: AdicionalAgrupado): String =
        "+ ${adicional.nome}" + if (adicional.detalhe.isNotEmpty()) " (${adicional.detalhe})" else ""

    /**
     * Via do caixa: itens com preço de cada um, mais o total do pedido — pra cobrança.
     * Também sai o nome e telefone do cliente.
     */
    private fun escreverViaCaixa(out: Saida, pedido: Pedido) {
        out.write(byteArrayOf(ESC.toByte(), 'a'.code.toByte(), 1))
        tamanho(out, TITULO)
        escreverLinha(out, pedido.entrega?.titulo() ?: "MESA ${pedido.mesaNumero}")
        tamanho(out, NORMAL)
        out.write(byteArrayOf(ESC.toByte(), 'E'.code.toByte(), 1))
        escreverLinha(out, "VIA CAIXA")
        out.write(byteArrayOf(ESC.toByte(), 'E'.code.toByte(), 0))
        escreverSeAtrasou(out, pedido)

        out.write(byteArrayOf(ESC.toByte(), 'a'.code.toByte(), 0))
        escreverDadosCliente(out, pedido)
        escreverLinha(out, "-".repeat(out.colunas))

        var total = escreverItensComPreco(out, pedido.itens, comDetalhes = false, destaque = false)

        escreverLinha(out, "-".repeat(out.colunas))
        val entrega = pedido.entrega
        if (entrega != null && entrega.taxaEntrega > 0) {
            escreverLinha(out, montarLinhaComPrecoAlinhado(out, "Subtotal", formatarPreco(total)))
            escreverLinha(out, montarLinhaComPrecoAlinhado(out, "Taxa de entrega", formatarPreco(entrega.taxaEntrega)))
            total += entrega.taxaEntrega
        }
        out.write(byteArrayOf(ESC.toByte(), 'E'.code.toByte(), 1))
        escreverLinha(out, montarLinhaComPrecoAlinhado(out, "TOTAL", formatarPreco(total)))
        out.write(byteArrayOf(ESC.toByte(), 'E'.code.toByte(), 0))
        if (entrega != null) {
            escreverLinha(out, "-".repeat(out.colunas))
            escreverDadosEntrega(out, entrega, total)
        }
        escreverLinha(out, "-".repeat(out.colunas))
        escreverLinha(out, horarioAgora())
    }

    /** Total do pedido de casa: itens + taxa de entrega. */
    private fun totalComTaxa(pedido: Pedido): Double =
        pedido.itens.sumOf { it.preco * it.quantidade } + (pedido.entrega?.taxaEntrega ?: 0.0)

    /**
     * Pedido de casa: endereço (ou retirada), forma de pagamento e quanto levar de troco.
     */
    private fun escreverDadosEntrega(out: Saida, entrega: Entrega, total: Double) {
        out.write(byteArrayOf(ESC.toByte(), 'E'.code.toByte(), 1))
        if (entrega.ehEntrega) {
            escreverLinha(out, "ENTREGAR EM:")
            out.write(byteArrayOf(ESC.toByte(), 'E'.code.toByte(), 0))
            escreverLinha(out, "${entrega.rua}, ${entrega.numeroCasa}")
            if (entrega.bairro.isNotBlank()) escreverLinha(out, "Bairro: ${entrega.bairro}")
            if (entrega.complemento.isNotBlank()) escreverLinha(out, "Compl.: ${entrega.complemento}")
            if (entrega.referencia.isNotBlank()) escreverLinha(out, "Ref.: ${entrega.referencia}")
        } else {
            escreverLinha(out, "RETIRADA NO BALCÃO")
            out.write(byteArrayOf(ESC.toByte(), 'E'.code.toByte(), 0))
        }
        if (entrega.formaPagamento.isNotBlank()) {
            escreverLinha(out, "Pagamento: ${entrega.rotuloPagamento()}")
            if (entrega.formaPagamento == "dinheiro") {
                val troco = entrega.trocoPara
                if (troco != null && troco > 0) {
                    escreverLinha(out, "Troco para ${formatarPreco(troco)}")
                    out.write(byteArrayOf(ESC.toByte(), 'E'.code.toByte(), 1))
                    escreverLinha(out, "LEVAR TROCO: ${formatarPreco((troco - total).coerceAtLeast(0.0))}")
                    out.write(byteArrayOf(ESC.toByte(), 'E'.code.toByte(), 0))
                } else {
                    escreverLinha(out, "Sem troco")
                }
            }
        }
        if (entrega.observacao.isNotBlank()) escreverLinha(out, "Obs.: ${entrega.observacao}")
    }

    /**
     * Escreve o nome e telefone do cliente, se tiverem sido informados.
     */
    private fun escreverDadosCliente(out: Saida, pedido: Pedido) {
        if (pedido.nomeCliente.isNotBlank()) {
            escreverLinha(out, "Cliente: ${pedido.nomeCliente}")
        }
        if (pedido.telefoneCliente.isNotBlank()) {
            escreverLinha(out, "Tel: ${pedido.telefoneCliente}")
        }
    }

    private fun horarioAgora(): String =
        SimpleDateFormat("HH:mm:ss", Locale("pt", "BR")).format(Date())

    private fun formatarPreco(valor: Double): String =
        "R$ " + String.format(Locale("pt", "BR"), "%.2f", valor)

    /**
     * Junta o texto da esquerda com o preço na direita, preenchendo o meio com espaços
     * pra ficar tudo alinhado dentro da largura do papel (ex: "2x Suco    R$ 18,00").
     */
    private fun montarLinhaComPrecoAlinhado(out: Saida, esquerda: String, direita: String): String {
        val largura = out.colunas
        val espacoDisponivel = largura - direita.length
        return if (esquerda.length >= espacoDisponivel) {
            "$esquerda\n" + " ".repeat((largura - direita.length).coerceAtLeast(0)) + direita
        } else {
            esquerda + " ".repeat(espacoDisponivel - esquerda.length) + direita
        }
    }

    /**
     * Liga/desliga o tamanho grande nas linhas de detalhe (adicionais, SEM, obs, tamanho).
     * Dobra só a altura da letra: a largura continua de 32 colunas, então as linhas
     * com preço continuam alinhadas e não quebram.
     */
    private fun tamanhoDetalhe(out: Saida, ligado: Boolean) {
        tamanho(out, if (ligado) DETALHE else NORMAL)
    }

    /**
     * Muda o tamanho da letra (GS !) e guarda quantas colunas cabem nele.
     * Letra normal: texto 1x, detalhe com o dobro da altura, título 2x.
     * Letra grande: texto e detalhe 2x (dobro da largura e da altura), título 3x.
     */
    private fun tamanho(out: Saida, qual: Int) {
        val codigo = if (out.grande) {
            if (qual == TITULO) 0x22 else 0x11
        } else {
            when (qual) {
                TITULO -> 0x11
                DETALHE -> 0x01
                else -> 0x00
            }
        }
        out.write(byteArrayOf(GS.toByte(), '!'.code.toByte(), codigo.toByte()))
        val vezesLargura = ((codigo shr 4) and 0x0F) + 1
        out.colunas = (if (out.grande) COLUNAS_80MM else LARGURA) / vezesLargura
        if (out.grande) {
            // Espaço entre linhas = altura da letra + 1 mm, pra uma linha não encostar na outra.
            val vezesAltura = (codigo and 0x0F) + 1
            out.write(byteArrayOf(ESC.toByte(), '3'.code.toByte(), (24 * vezesAltura + 8).toByte()))
        }
    }

    /**
     * Começo de toda impressão: reset, espaçamento entre linhas, sai do modo de
     * letras chinesas e escolhe a tabela PC850 (a que tem os acentos do português).
     *
     * Muitas térmicas chinesas (ex.: a ASAWAKA de 80 mm) ligam no modo chinês: aí cada
     * "ç", "í" ou "ã" vira um ideograma e ainda come a letra seguinte ("Açaí" saía
     * "A" + um ideograma). O FS . desliga esse modo; quem não tem modo chinês ignora.
     */
    private fun iniciarImpressora(out: Saida) {
        out.write(byteArrayOf(ESC.toByte(), '@'.code.toByte()))
        out.write(byteArrayOf(FS.toByte(), '.'.code.toByte()))
        out.write(byteArrayOf(ESC.toByte(), 't'.code.toByte(), TABELA_PC850.toByte()))
        out.write(byteArrayOf(ESC.toByte(), '3'.code.toByte(), 45))
        tamanho(out, NORMAL)
    }

    /**
     * Escreve uma linha. Linha maior que a largura do papel é quebrada entre palavras
     * (antes a impressora cortava no meio: "Farof" / "a"), e o texto vai na tabela PC850.
     */
    private fun escreverLinha(out: Saida, texto: String) {
        for (linha in texto.split("\n")) {
            for (pedaco in quebrarEmLinhas(linha, out.colunas)) {
                out.write(paraPc850(pedaco, out.acentos))
                out.write('\n'.code)
            }
        }
    }

    /**
     * Quebra o texto em linhas de até [largura] caracteres, sem cortar palavra.
     * As linhas de continuação ficam recuadas (o recuo original + 2 espaços).
     * Palavra maior que a linha inteira é cortada, que não tem outro jeito.
     */
    private fun quebrarEmLinhas(linha: String, largura: Int): List<String> {
        val semFim = linha.trimEnd()
        if (semFim.length <= largura) return listOf(semFim)

        val recuoOriginal = semFim.takeWhile { it == ' ' }
        val recuoContinuacao = (recuoOriginal + "  ").take(largura / 2)
        val palavras = semFim.trimStart().split(' ').filter { it.isNotEmpty() }

        val linhas = mutableListOf<String>()
        var atual = StringBuilder(recuoOriginal)
        var temPalavra = false
        for (palavraOriginal in palavras) {
            var palavra = palavraOriginal
            while (true) {
                val separador = if (temPalavra) " " else ""
                if (atual.length + separador.length + palavra.length <= largura) {
                    atual.append(separador).append(palavra)
                    temPalavra = true
                    break
                }
                if (temPalavra) {
                    linhas.add(atual.toString())
                    atual = StringBuilder(recuoContinuacao)
                    temPalavra = false
                    continue
                }
                // Palavra sozinha não cabe: corta no limite da linha.
                val cabe = (largura - atual.length).coerceAtLeast(1)
                atual.append(palavra.take(cabe))
                linhas.add(atual.toString())
                atual = StringBuilder(recuoContinuacao)
                palavra = palavra.drop(cabe)
                if (palavra.isEmpty()) break
            }
        }
        if (temPalavra) linhas.add(atual.toString())
        return linhas
    }

    // Letras com acento (e alguns símbolos) na tabela PC850, conferida com a tabela oficial.
    private val PC850: Map<Char, Int> = mapOf(
        'Ç' to 0x80, 'ü' to 0x81, 'é' to 0x82, 'â' to 0x83, 'ä' to 0x84, 'à' to 0x85, 'å' to 0x86, 'ç' to 0x87,
        'ê' to 0x88, 'ë' to 0x89, 'è' to 0x8A, 'ï' to 0x8B, 'î' to 0x8C, 'ì' to 0x8D, 'Ä' to 0x8E, 'Å' to 0x8F,
        'É' to 0x90, 'æ' to 0x91, 'Æ' to 0x92, 'ô' to 0x93, 'ö' to 0x94, 'ò' to 0x95, 'û' to 0x96, 'ù' to 0x97,
        'ÿ' to 0x98, 'Ö' to 0x99, 'Ü' to 0x9A, 'ø' to 0x9B, 'Ø' to 0x9D, 'á' to 0xA0, 'í' to 0xA1, 'ó' to 0xA2,
        'ú' to 0xA3, 'ñ' to 0xA4, 'Ñ' to 0xA5, 'ª' to 0xA6, 'º' to 0xA7, 'Á' to 0xB5, 'Â' to 0xB6, 'À' to 0xB7,
        'Ã' to 0xC7, 'ã' to 0xC6, 'Ê' to 0xD2, 'Ë' to 0xD3, 'È' to 0xD4, 'Í' to 0xD6, 'Î' to 0xD7, 'Ï' to 0xD8,
        'Ì' to 0xDE, 'Ó' to 0xE0, 'ß' to 0xE1, 'Ô' to 0xE2, 'Ò' to 0xE3, 'õ' to 0xE4, 'Õ' to 0xE5, 'Ú' to 0xE9,
        'Û' to 0xEA, 'Ù' to 0xEB, 'ý' to 0xEC, 'Ý' to 0xED, '°' to 0xF8, '½' to 0xAB, '¼' to 0xAC, '¿' to 0xA8,
        '¡' to 0xAD, '«' to 0xAE, '»' to 0xAF, '£' to 0x9C, '©' to 0xB8, '®' to 0xA9, '±' to 0xF1, '·' to 0xFA,
        '²' to 0xFD, '³' to 0xFC, '¹' to 0xFB, '§' to 0xF5, 'µ' to 0xE6
    )

    // Pontuação "bonita" que a térmica não tem: troca pelo equivalente simples.
    private val TROCAS: Map<Char, String> = mapOf(
        '“' to "\"", '”' to "\"", '„' to "\"", '‘' to "'", '’' to "'", '‚' to "'",
        '–' to "-", '—' to "-", '−' to "-", '…' to "...", '•' to "*", '×' to "x",
        ' ' to " ", '\t' to " "
    )

    /**
     * Converte o texto para a tabela PC850. Letra que não está na tabela perde o
     * acento (ex.: "ŝ" vira "s"); emoji e outros símbolos são deixados de fora.
     */
    private fun paraPc850(texto: String, acentos: Boolean): ByteArray {
        val saida = ByteArrayOutputStream()
        var i = 0
        while (i < texto.length) {
            val c = texto[i]
            i++
            if (Character.isHighSurrogate(c)) {
                // Emoji e afins (ocupam 2 posições): a térmica não tem, pula.
                if (i < texto.length && Character.isLowSurrogate(texto[i])) i++
                continue
            }
            val codigo = c.code
            when {
                codigo in 0x20..0x7E -> saida.write(codigo)
                acentos && PC850[c] != null -> saida.write(PC850.getValue(c))
                TROCAS[c] != null -> saida.write(TROCAS.getValue(c).toByteArray(Charsets.US_ASCII))
                else -> {
                    val semAcento = Normalizer.normalize(c.toString(), Normalizer.Form.NFD)
                        .filter { it.code in 0x20..0x7E }
                    if (semAcento.isNotEmpty()) saida.write(semAcento.toByteArray(Charsets.US_ASCII))
                }
            }
        }
        return saida.toByteArray()
    }
}
