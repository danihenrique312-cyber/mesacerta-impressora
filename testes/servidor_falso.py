#!/usr/bin/env python3
"""Servidor e impressora de mentira, para testar o app inteiro num celular virtual.

Porta 8099: responde como o /api/impressora do MesaCerta e recebe os comandos do teste em /c/...
Portas 9100 e 9101: as "impressoras" da cozinha e do bar. Cada conexão é um papel; só conta se chegou
até o corte. O código "teste" é o da equipe (QR da cozinha), e o "bar", o do QR do bar.

  /c/novo?mesa=5&minutos=20      faz um pedido (há 20 minutos)
  /c/novo?mesa=5&setor=bar       faz um pedido do bar
  /c/cancelar?mesa=5             cancela no painel
  /c/reimprimir?mesa=5           "Imprimir pedido" no painel
  /c/modo?impressora=ligada|fora|presa&bar=ligada|fora|presa&servidor=ok|fora&confirmar=1|0
  /c/papeis?mesa=5               quantos papéis saíram para essa mesa
  /c/onde?mesa=5                 em que impressora saiu: "cozinha", "bar" ou vazio
  /c/consultas                   quantas vezes o app perguntou pelas filas da cozinha e do bar
  /c/pedido?mesa=5               "impresso" ou "pendente", como o painel vê
  /c/ordem                       mesas na ordem em que saíram
  /c/texto?mesa=5&onde=bar       o que saiu no último papel (nessa impressora; sem "onde", em qualquer uma)
  /c/bar_sem_sinal               como se nenhum celular cuidasse do bar há mais de 3 minutos
  /c/eventos                     o que o app contou ao painel
"""
import datetime
import json
import re
import socket
import threading
import time
import uuid
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qsl, urlsplit

trava = threading.RLock()
pedidos, solicitacoes, papeis, eventos = {}, [], [], []
modo = {"impressora": "ligada", "bar": "ligada", "servidor": "ok", "confirmar": "1"}
consultas = {"cozinha": 0, "bar": 0}
bar_visto_em = None
CORTE = b"\x1dV\x00"


def agora():
    return datetime.datetime.now(datetime.timezone.utc)


def da_mesa(mesa):
    return next(p for p in pedidos.values() if p["mesa"] == mesa)


def dados_do_pedido(p, setor):
    # Pedido do bar buscado pela impressora da cozinha: o servidor põe "(BAR)" no número da mesa.
    mesa = p["mesa"] + (" (BAR)" if p["setor"] == "bar" and setor != "bar" else "")
    return {
        "id": p["id"],
        "criado_em": p["em"].isoformat(),
        "setor": p["setor"],
        "comandas": {
            "nome_cliente": "Cliente Teste", "telefone_cliente": "44999990000", "tipo": "mesa", "numero_pedido": None,
            "endereco": None, "taxa_entrega": 0, "forma_pagamento": None, "troco_para": None, "observacao": None,
            "mesas": {"numero": mesa, "restaurante_id": "r1", "restaurantes": {"imprimir_duas_vias": False}},
        },
        "itens_pedido": [{"quantidade": 2, "variacoes_escolhidas": {}, "observacao": None,
                          "itens_cardapio": {"nome": "Açaí 500 ml", "preco": 18.5}}],
    }


def do_setor(p, setor, sem_bar):
    """O pedido entra na fila desta impressora? Igual à função fila_impressora do banco."""
    if setor == "bar":
        return p["setor"] == "bar"
    bar_sem_sinal = bar_visto_em is None or (agora() - bar_visto_em).total_seconds() > 180
    return p["setor"] is None or (bar_sem_sinal and not sem_bar)


def api(corpo, rota="impressora"):
    """As mesmas respostas do servidor de verdade, para o que o app usa."""
    global bar_visto_em
    if modo["servidor"] == "fora":
        return 500, {"erro": "Erro no servidor."}
    if rota == "equipe":  # cozinha e garçom: o código do bar não entra
        return (200, {"chamadas": []}) if corpo.get("k") == "teste" else (401, {"erro": "Link inválido ou expirado."})
    acao = corpo.get("acao")
    setor = "bar" if corpo.get("k") == "bar" else corpo.get("setor")
    if acao == "fila":
        consultas[setor or "cozinha"] += 1
        if setor == "bar":
            bar_visto_em = agora()
        desde = datetime.datetime.fromisoformat(corpo["desde"].replace("Z", "+00:00"))
        ignorar = set(corpo.get("ignorar") or [])
        fila = sorted((p for p in pedidos.values() if not p["impresso"] and not p["cancelado"]
                       and do_setor(p, setor, corpo.get("sem_bar")) and p["em"] >= desde and p["id"] not in ignorar),
                      key=lambda p: p["em"])
        manuais = [s for s in solicitacoes if s["status"] == "pendente"
                   and (pedidos[s["pedido_id"]]["setor"] == "bar") == (setor == "bar")]
        return 200, {"pedidos": [p["id"] for p in fila], "solicitacoes": manuais}
    if acao == "pedido":
        p = pedidos.get(corpo.get("id"))
        return 200, {"dados": dados_do_pedido(p, setor) if p else None}
    if acao == "marcar_pedido":
        if modo["confirmar"] == "0":
            return 500, {"erro": "Erro no servidor."}
        pedidos[corpo["id"]]["impresso"] = True
        return 200, {"ok": True}
    if acao == "marcar_solicitacao":
        for s in solicitacoes:
            if s["id"] == corpo["id"]:
                s["status"] = corpo["status"]
        return 200, {"ok": True}
    if acao == "evento":
        eventos.append(f"{corpo.get('tipo')}: {'[Bar] ' if setor == 'bar' else ''}{corpo.get('detalhe')}")
        return 200, {"ok": True}
    return 400, {"erro": "Ação desconhecida."}


def comando(nome, q):
    global bar_visto_em
    if nome == "novo":
        p = {"id": str(uuid.uuid4()), "mesa": q["mesa"], "setor": q.get("setor"), "impresso": False, "cancelado": False,
             "em": agora() - datetime.timedelta(minutes=float(q.get("minutos", 0)))}
        pedidos[p["id"]] = p
        return p["id"]
    if nome == "cancelar":
        da_mesa(q["mesa"])["cancelado"] = True
        return "ok"
    if nome == "reimprimir":
        solicitacoes.append({"id": str(uuid.uuid4()), "tipo": "pedido", "pedido_id": da_mesa(q["mesa"])["id"], "status": "pendente"})
        return "ok"
    if nome == "modo":
        modo.update(q)
        return json.dumps(modo)
    if nome == "papeis":
        return str(sum(1 for m, _, _ in papeis if m == q["mesa"]))
    if nome == "onde":
        return " ".join(o for m, _, o in papeis if m == q["mesa"])
    if nome == "consultas":
        return f"{consultas['cozinha']} {consultas['bar']}"
    if nome == "pedido":
        return "impresso" if da_mesa(q["mesa"])["impresso"] else "pendente"
    if nome == "ordem":
        return " ".join(m for m, _, _ in papeis)
    if nome == "texto":
        return next((t for m, t, o in reversed(papeis) if m == q["mesa"] and o == q.get("onde", o)), "")
    if nome == "bar_sem_sinal":
        bar_visto_em = None
        return "ok"
    if nome == "eventos":
        return "\n".join(eventos)
    return "comando desconhecido"


class Pedidos(BaseHTTPRequestHandler):
    def responder(self, codigo, texto, tipo):
        corpo = texto.encode()
        self.send_response(codigo)
        self.send_header("Content-Type", tipo + "; charset=utf-8")
        self.send_header("Content-Length", str(len(corpo)))
        self.end_headers()
        self.wfile.write(corpo)

    def do_POST(self):
        corpo = json.loads(self.rfile.read(int(self.headers.get("Content-Length", 0))) or b"{}")
        with trava:
            codigo, resposta = api(corpo, self.path.rsplit("/", 1)[-1])
        self.responder(codigo, json.dumps(resposta), "application/json")

    def do_GET(self):
        url = urlsplit(self.path)
        with trava:
            texto = comando(url.path.rsplit("/", 1)[-1], dict(parse_qsl(url.query)))
        self.responder(200, texto, "text/plain")

    def log_message(self, *_):
        pass


def ler(conexao, n):
    dados = b""
    while len(dados) < n:
        parte = conexao.recv(n - len(dados))
        if not parte:
            return None
        dados += parte
    return dados


def imprimir(conexao, qual):
    """Lê um papel. O app manda blocos (2 bytes de tamanho + dados) e espera 1 byte de volta em cada um."""
    papel = b""
    try:
        with conexao:
            while True:
                tamanho = ler(conexao, 2)
                if tamanho is None:
                    break
                bloco = ler(conexao, int.from_bytes(tamanho, "big"))
                if bloco is None:
                    break
                papel += bloco
                while modo[qual] == "presa":  # sem papel: não responde mais
                    time.sleep(0.2)
                    conexao.settimeout(0.01)
                    try:
                        if conexao.recv(1) == b"":
                            return  # o app desistiu desta conexão
                    except socket.timeout:
                        pass
                    finally:
                        conexao.settimeout(None)
                conexao.sendall(b"\x06")
    except OSError:
        return
    if papel.endswith(CORTE):
        texto = re.sub(rb"\x1b@|\x1b[!aEt3M].|\x1d[!V].|\x1c\.", b"", papel, flags=re.S).decode("cp850", "replace")
        mesa = re.search(r"MESA (\S+)", texto)
        with trava:
            papeis.append((mesa.group(1) if mesa else texto.split()[0], " / ".join(l.strip() for l in texto.splitlines() if l.strip()),
                           "bar" if qual == "bar" else "cozinha"))


def impressora(qual, numero):
    """Abre e fecha a porta conforme o modo: fechada é impressora desligada."""
    porta = None
    while True:
        ligada = modo[qual] != "fora"
        if ligada and porta is None:
            porta = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
            porta.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
            porta.bind(("127.0.0.1", numero))
            porta.listen(5)
            porta.settimeout(0.2)
        if not ligada and porta is not None:
            porta.close()
            porta = None
        if porta is None:
            time.sleep(0.1)
            continue
        try:
            conexao, _ = porta.accept()
        except socket.timeout:
            continue
        conexao.settimeout(None)
        threading.Thread(target=imprimir, args=(conexao, qual), daemon=True).start()


if __name__ == "__main__":
    threading.Thread(target=impressora, args=("impressora", 9100), daemon=True).start()
    threading.Thread(target=impressora, args=("bar", 9101), daemon=True).start()
    ThreadingHTTPServer(("127.0.0.1", 8099), Pedidos).serve_forever()
