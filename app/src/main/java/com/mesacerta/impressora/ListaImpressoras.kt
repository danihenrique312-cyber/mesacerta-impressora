package com.mesacerta.impressora

/**
 * O que o aparelho pareado diz que é. Muita impressora barata não diz nada ou diz errado, então só leva
 * nota o que com certeza não é impressora.
 */
enum class TipoAparelho(val nota: String?) {
    IMPRESSORA(null),
    NAO_DIZ(null),
    SOM("fone ou som"),
    CELULAR("celular"),
    COMPUTADOR("computador"),
    RELOGIO("relógio");

    val podeSerImpressora get() = nota == null

    companion object {
        /** `classe`: BluetoothClass.getMajorDeviceClass(), ou null se o Android não souber. */
        fun daClasse(classe: Int?): TipoAparelho = when (classe) {
            0x0600 -> IMPRESSORA // "imaging": impressora, scanner, câmera
            0x0400 -> SOM
            0x0200 -> CELULAR
            0x0100 -> COMPUTADOR
            0x0700 -> RELOGIO
            else -> NAO_DIZ
        }
    }
}

data class Aparelho(val nome: String, val mac: String, val tipo: TipoAparelho)

/**
 * A lista de impressoras da tela do app. O Android só entrega "aparelhos pareados", com fone, carro e
 * relógio no meio. Antes o app deixava escolhido o primeiro da lista, que podia ser o fone da pessoa.
 * Não usa nada do Android, então dá para testar isolado.
 */
object ListaImpressoras {

    /** Impressoras primeiro, depois quem não diz o que é, e por último o que não é impressora. */
    fun ordenar(pareados: List<Aparelho>): List<Aparelho> = pareados.sortedWith(
        compareBy(
            { if (it.tipo == TipoAparelho.IMPRESSORA) 0 else if (it.tipo.podeSerImpressora) 1 else 2 },
            { it.nome.lowercase() },
            { it.mac }
        )
    )

    /** O nome na lista. Dois aparelhos com o mesmo nome mostram o fim do endereço, para não trocar. */
    fun rotulos(aparelhos: List<Aparelho>): List<String> = aparelhos.map { a ->
        val nome = if (aparelhos.count { it.nome == a.nome } > 1) "${a.nome} (${a.mac.takeLast(5)})" else a.nome
        a.tipo.nota?.let { "$nome ($it)" } ?: nome
    }

    /**
     * Qual deixar escolhida, ou null para a pessoa escolher.
     * `atual`: a que já estava. `antes`: os endereços da lista anterior, para achar a que acabaram de
     * parear (null = é a primeira vez, ou a impressão está ligada e não é para trocar sozinho).
     */
    fun escolher(aparelhos: List<Aparelho>, atual: String?, antes: Set<String>?): Aparelho? {
        val nova = antes?.let { a -> aparelhos.filter { it.mac !in a && it.tipo.podeSerImpressora }.singleOrNull() }
        return nova
            ?: aparelhos.firstOrNull { it.mac == atual }
            ?: aparelhos.filter { it.tipo == TipoAparelho.IMPRESSORA }.singleOrNull()
            ?: aparelhos.filter { it.tipo.podeSerImpressora }.singleOrNull()
    }
}
