package com.mesacerta.impressora

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ListaImpressorasTest {

    private val fone = Aparelho("JBL Tune", "AA:00:00:00:00:01", TipoAparelho.SOM)
    private val carro = Aparelho("CAR MULTIMEDIA", "AA:00:00:00:00:02", TipoAparelho.SOM)
    private val impressora = Aparelho("MPT-III", "00:11:22:33:44:55", TipoAparelho.IMPRESSORA)
    private val outra = Aparelho("MPT-III", "00:11:22:33:44:66", TipoAparelho.IMPRESSORA)
    private val semTipo = Aparelho("BlueTooth Printer", "00:11:22:33:44:77", TipoAparelho.NAO_DIZ)

    private fun enderecos(vararg a: Aparelho) = a.map { it.mac }.toSet()

    @Test
    fun sabeOQueNaoEImpressora() {
        assertEquals(TipoAparelho.IMPRESSORA, TipoAparelho.daClasse(0x0600))
        assertEquals(TipoAparelho.SOM, TipoAparelho.daClasse(0x0400))
        assertEquals(TipoAparelho.CELULAR, TipoAparelho.daClasse(0x0200))
        assertEquals(TipoAparelho.RELOGIO, TipoAparelho.daClasse(0x0700))
        // Impressora barata que não diz o que é, ou diz errado, não pode levar nota nem sumir.
        for (classe in listOf(null, 0x0000, 0x1F00, 0x0500)) assertEquals(TipoAparelho.NAO_DIZ, TipoAparelho.daClasse(classe))
    }

    @Test
    fun impressorasPrimeiroECadaNomeComOQueE() {
        val lista = ListaImpressoras.ordenar(listOf(fone, semTipo, impressora, carro))
        assertEquals(listOf(impressora, semTipo, carro, fone), lista)
        assertEquals(
            listOf("MPT-III", "BlueTooth Printer", "CAR MULTIMEDIA (fone ou som)", "JBL Tune (fone ou som)"),
            ListaImpressoras.rotulos(lista)
        )
    }

    @Test
    fun duasIguaisMostramOFimDoEndereco() {
        assertEquals(listOf("MPT-III (44:55)", "MPT-III (44:66)"), ListaImpressoras.rotulos(listOf(impressora, outra)))
    }

    @Test
    fun naoDeixaOFoneEscolhidoSozinho() {
        assertNull(ListaImpressoras.escolher(listOf(fone), atual = "", antes = null))
        assertNull(ListaImpressoras.escolher(listOf(carro, fone), atual = null, antes = emptySet()))
        assertEquals(impressora, ListaImpressoras.escolher(listOf(impressora, semTipo, fone), atual = "", antes = null))
        assertEquals(semTipo, ListaImpressoras.escolher(listOf(semTipo, fone), atual = "", antes = null))
        assertNull("duas possíveis: a pessoa escolhe", ListaImpressoras.escolher(listOf(impressora, outra), atual = "", antes = null))
    }

    @Test
    fun mantemAQueJaEstava() {
        assertEquals(outra, ListaImpressoras.escolher(listOf(impressora, outra, fone), atual = outra.mac, antes = null))
        // Escolheram na mão um aparelho com cara de fone: não troca por conta própria.
        assertEquals(fone, ListaImpressoras.escolher(listOf(impressora, fone), atual = fone.mac, antes = null))
    }

    @Test
    fun acabaramDeParear() {
        val lista = listOf(impressora, outra, fone)
        assertEquals(outra, ListaImpressoras.escolher(lista, atual = impressora.mac, antes = enderecos(impressora, fone)))
        // Parearam um fone: não mexe na impressora.
        assertEquals(impressora, ListaImpressoras.escolher(listOf(impressora, fone), atual = impressora.mac, antes = enderecos(impressora)))
        // Com a impressão ligada (antes = null), não troca sozinho.
        assertEquals(impressora, ListaImpressoras.escolher(lista, atual = impressora.mac, antes = null))
    }
}
