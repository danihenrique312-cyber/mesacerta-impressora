package com.mesacerta.impressora

/**
 * Só para teste: os aparelhos "pareados" do celular virtual (ele não tem como parear de verdade). O
 * fone da pessoa, uma impressora que não responde e a certa. O endereço que começa com AA nunca responde.
 */
val APARELHOS_DE_TESTE = listOf(
    Aparelho("JBL Tune 510BT", "AA:00:00:00:00:01", TipoAparelho.SOM),
    Aparelho("Impressora velha", "AA:00:00:00:00:02", TipoAparelho.NAO_DIZ),
    Aparelho("MPT-III", "00:11:22:33:44:55", TipoAparelho.IMPRESSORA)
)
