package com.mesacerta.impressora

/**
 * Configurações do app.
 * Nenhuma chave do banco fica no app: o acesso é pelo código secreto do restaurante.
 */
object Config {
    // Endereço do servidor MesaCerta. O app só fala com o servidor (rota /api/impressora),
    // sempre com o slug + o código secreto do restaurante — nunca direto com o banco.
    const val API_BASE = "https://sistema-cardapio-theta.vercel.app"

    // Nomes das chaves salvas no celular (preferências locais)
    const val PREF_NOME = "mesacerta_impressora"
    const val PREF_IMPRESSORA_MAC = "impressora_mac"
    const val PREF_IMPRESSORA_NOME = "impressora_nome"
    const val PREF_RESTAURANTE_SLUG = "restaurante_slug"
    const val PREF_CHAVE_EQUIPE = "chave_equipe"
    const val PREF_SERVICO_ATIVO = "servico_ativo"
    // Letra grande no papel (padrão: ligada). Desligar só se a impressora for de 58 mm.
    const val PREF_LETRA_GRANDE = "letra_grande"
    // Acentos no papel (padrão: desligado). Muitas térmicas chinesas não entendem a tabela de
    // acentos e sai "Aa" no lugar de "Açaí"; sem acento sempre sai certo ("Acai").
    const val PREF_ACENTOS = "acentos"
    // Duas impressoras no mesmo celular: a de cima fica com a cozinha e o caixa, e esta com o bar.
    // Desligado (padrão), o celular cuida de uma impressora só.
    const val PREF_DUAS = "duas_impressoras"
    const val PREF_BAR_MAC = "impressora_bar_mac"
    const val PREF_BAR_LETRA_GRANDE = "bar_letra_grande"
    const val PREF_BAR_ACENTOS = "bar_acentos"
    // Hora (em ms) do último contato bem-sucedido com o servidor. Usada ao reiniciar o app
    // para retomar de onde parou, sem deixar pedido sem imprimir.
    const val PREF_ULTIMO_CONTATO_MS = "ultimo_contato_ms"
    // Pedidos que saíram no papel e o servidor ainda não confirmou (ver ServicoImpressao).
    const val PREF_SEM_CONFIRMAR = "impressos_sem_confirmar"

    // Começo da chave que guarda o jeito de conectar que costuma dar certo em cada impressora (só com duas).
    const val PREF_JEITO = "jeito_"

    // Canal de notificação do serviço em primeiro plano
    const val CANAL_ID = "mesacerta_impressao"
    const val NOTIF_ID = 1001
}
