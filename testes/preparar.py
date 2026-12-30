#!/usr/bin/env python3
"""Deixa o código pronto para montar o app de teste (só na máquina do GitHub, nunca no app de verdade).

  preparar.py servidor     o app passa a falar com o servidor_falso.py
  preparar.py impressora   e com a impressora de mentira (ImpressoraDeTeste.kt), numa lista de
                           aparelhos pareados também de mentira (AparelhosDeTeste.kt)
"""
import pathlib
import shutil
import sys

aqui = pathlib.Path(__file__).resolve().parent
app = pathlib.Path("app/src/main")
kt = app / "java/com/mesacerta/impressora"


def troca(arquivo, de, para):
    texto = arquivo.read_text()
    assert texto.count(de) == 1, f"{arquivo}: esperava achar uma vez: {de}"
    arquivo.write_text(texto.replace(de, para))


if sys.argv[1] == "servidor":
    troca(kt / "Config.kt", "https://sistema-cardapio-theta.vercel.app", "http://10.0.2.2:8099")
    troca(app / "AndroidManifest.xml", 'usesCleartextTraffic="false"', 'usesCleartextTraffic="true"')
elif sys.argv[1] == "impressora":
    shutil.copy(aqui / "ImpressoraDeTeste.kt", kt / "ImpressoraBluetooth.kt")
    shutil.copy(aqui / "AparelhosDeTeste.kt", kt / "AparelhosDeTeste.kt")
    troca(kt / "MainActivity.kt", """adapter.bondedDevices.map {
                Aparelho(it.name ?: it.address, it.address, TipoAparelho.daClasse(it.bluetoothClass?.majorDeviceClass))
            })""", "APARELHOS_DE_TESTE)")
else:
    sys.exit("use: servidor ou impressora")
