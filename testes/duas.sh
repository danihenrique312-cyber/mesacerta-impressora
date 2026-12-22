#!/bin/bash
# Testa o celular que cuida de duas impressoras, a da cozinha e a do bar, com servidor e impressoras
# de mentira (servidor_falso.py). A do bar, desligada, demora 40 s para desistir, como a de verdade: é
# assim que se vê se ela segura a da cozinha. Uso: duas.sh [app com a impressora de mentira]
# As fotos da tela e o que o app contou ficam na pasta fotos.
set -u
APK=${1:-falsa.apk}
. "$(dirname "$0")/comum.sh"
COZINHA=1003; BAR=1004; LINK=1005 # números dos avisos
DUAS='<boolean name="duas_impressoras" value="true" /><string name="impressora_bar_mac">00:11:22:33:44:BB</string>'

saiu_em() { # mesa, máximo de segundos, impressora, o que está sendo testado
  saiu "$1" "$2" "$4" && confere "      na impressora certa" "$3" "$(c "onde?mesa=$1")"
}
foto() { mkdir -p fotos; adb exec-out screencap -p > "fotos/$1.png"; }
foto_avisos() { adb shell cmd statusbar expand-notifications; sleep 3; foto "$1"; adb shell cmd statusbar collapse; sleep 1; }
em_cima() { for _ in 1 2 3; do adb shell input swipe $((LARG / 2)) $((ALT * 3 / 10)) $((LARG / 2)) $((ALT * 8 / 10)) 200; done; sleep 1; }
embaixo() { rolar; rolar; rolar; sleep 1; }
status() { fechar_teclado; embaixo; ver_tela textoStatus | sed 's/&#10;/ | /g'; }
marcada() { olhar | grep "resource-id=\"$PKG:id/$1\"" | grep -o ' checked="[a-z]*"' | cut -d'"' -f2; }
escolher_bar() { em_cima; tocar "$PKG:id/spinnerBar"; sleep 2; tocar "texto=$1" || ruim "   não achei a impressora $1 na lista"; sleep 1; }
religar() { # código do link, outras linhas da configuração: fecha o app, muda e liga de novo
  adb shell am force-stop "$PKG"; configurar "$1" "$2<long name=\"ultimo_contato_ms\" value=\"1\" />"
  adb shell am start-foreground-service -n "$SVC" >/dev/null 2>&1; sleep 6
}

comecar

# ---- O Bluetooth de verdade, sem nenhuma impressora por perto
if [ -f real.apk ] && [ "$TEM_BT" -gt 0 ]; then
  ligar real.apk teste "$DUAS"
  P=$(pid); FDS=$(sh_ ls "/proc/$P/fd" | wc -l)
  c "novo?mesa=R1&setor=bar" >/dev/null; sleep 5; c "novo?mesa=R2" >/dev/null
  contem "1. Bluetooth de verdade, nenhuma por perto: avisa da cozinha" "Cozinha: 1 pedido sem imprimir" "$(espera_aviso 'Cozinha: 1 pedido' 300 $COZINHA)"
  contem "   e do bar" "Bar: 1 pedido sem imprimir" "$(espera_aviso 'Bar: 1 pedido' 200 $BAR)"
  for _ in $(seq 1 60); do c eventos | grep -q 'esperando a vez' && break; sleep 4; done
  contem "   uma dá a vez para a outra" "[Bar]" "$(c eventos | grep -m1 'esperando a vez' | cut -c1-150)"
  confere "   o app continua o mesmo, sem travar" "$P 0" "$(pid) $(travou)"
  DEPOIS=$(sh_ ls "/proc/$(pid)/fd" | wc -l)
  if [ $((DEPOIS - FDS)) -lt 14 ]; then certo "   as conexões são fechadas ($FDS → $DEPOIS arquivos abertos)"; else ruim "   conexões ficando abertas ($FDS → $DEPOIS)"; fi
  diz "   contou ao painel: $(c eventos | grep '^falhou' | head -4 | cut -c1-130 | paste -sd'~' | sed 's/~/%0A      /g')"
  c "cancelar?mesa=R1" >/dev/null; c "cancelar?mesa=R2" >/dev/null
fi

# ---- A tela: ligar a segunda impressora (sem Bluetooth no celular virtual, a tela nem lista)
if [ "$TEM_BT" -gt 0 ]; then
  instalar "$APK"; abrir; sleep 5
  confere "2. a tela começa com uma impressora só" "false Impressora Bluetooth:" "$(marcada checkDuas) $(ver_tela rotuloImpressora)"
  confere "   sem nada do bar" "" "$(marcada checkLetraGrandeBar)"; foto 1-uma-impressora
  tocar "$PKG:id/checkDuas"; sleep 2
  contem "   marcaram o bar" "Impressora da cozinha" "$(ver_tela rotuloImpressora)"; foto 2-duas-escolher
  tocar "$PKG:id/campoSlug"; sleep 1; adb shell "input text 'https://mesacerta/cozinha/teste?k=teste'"; sleep 1
  fechar_teclado
  tocar "$PKG:id/botaoLigar"; sleep 3
  contem "   sem escolher a do bar, não liga" "Desligado" "$(status)"
  escolher_bar 44:AA; tocar "$PKG:id/botaoLigar"; sleep 3
  contem "   a mesma nas duas, não liga" "Desligado" "$(status)"
  escolher_bar 44:BB; em_cima; foto 3-duas-escolhidas
  tocar "$PKG:id/botaoLigar"; sleep 12
  contem "   com as duas certas, liga" "Conectado" "$(status)"; foto 4-duas-ligadas
  adb shell input keyevent KEYCODE_HOME
else
  ligar "$APK" teste "$DUAS"
fi
contem "   o painel sabe que são duas" "2 impressoras" "$(c eventos | grep app_iniciou | tail -1)"

# ---- Tudo funcionando
c "novo?mesa=1" >/dev/null; saiu_em 1 25 cozinha "3. pedido da cozinha"
contem "      o papel" "MESA 1 / VIA COZINHA" "$(c "texto?mesa=1" | cut -c1-60)"
c "novo?mesa=2&setor=bar" >/dev/null; saiu_em 2 25 bar "   pedido do bar"
contem "      o papel" "MESA 2 / BAR" "$(c "texto?mesa=2" | cut -c1-60)"
sleep 4; confere "   o painel sabe que saíram" "impresso impresso" "$(c "pedido?mesa=1") $(c "pedido?mesa=2")"
c "novo?mesa=3" >/dev/null; c "novo?mesa=4&setor=bar" >/dev/null
saiu_em 3 30 cozinha "   comida e bebida juntas: a comida"; saiu_em 4 15 bar "   a bebida"
confere "   sem aviso nenhum" "" "$(aviso $COZINHA)$(aviso $BAR)$(aviso $LINK)"

read -r A B < <(c consultas); sleep 60; read -r C D < <(c consultas)
if [ $((C - A + D - B)) -le 22 ] && [ $((C - A)) -ge 7 ] && [ $((D - B)) -ge 7 ]; then
  certo "4. em 1 minuto parado perguntou $((C - A)) vezes pela cozinha e $((D - B)) pelo bar: o mesmo que com uma impressora só"
else ruim "4. perguntas ao servidor em 1 minuto: cozinha $((C - A)), bar $((D - B))"; fi

abrir; sleep 4; tocar "$PKG:id/botaoTeste" || ruim "   não achei o botão de imprimir um teste"
saiu TESTE 40 "5. Imprimir um teste sai nas duas" 2; confere "      uma em cada" "cozinha bar" "$(c "onde?mesa=TESTE")"
contem "      o da cozinha" "TESTE / COZINHA" "$(c "texto?mesa=TESTE&onde=cozinha" | cut -c1-40)"; contem "      o do bar" "TESTE / BAR" "$(c "texto?mesa=TESTE&onde=bar" | cut -c1-40)"
adb shell input keyevent KEYCODE_HOME

# ---- A do bar desligada
c "modo?bar=fora" >/dev/null; c "novo?mesa=5&setor=bar" >/dev/null; sleep 6; c "novo?mesa=6" >/dev/null
saiu_em 6 30 cozinha "6. impressora do bar desligada: a comida não espera por ela"
contem "   avisa qual é" "A impressora do bar não responde" "$(espera_aviso 'Bar: 1 pedido sem imprimir' 110 $BAR)"
confere "   da cozinha, nenhum aviso" "" "$(aviso $COZINHA)"; foto_avisos 5-aviso-do-bar
c "novo?mesa=7" >/dev/null; saiu_em 7 30 cozinha "   outro pedido da cozinha"
saiu_em 5 200 cozinha "   uns minutos depois, o pedido do bar sai na cozinha"
contem "      o papel diz que é do bar" "MESA 5 (BAR) / PEDIDO DO BAR" "$(c "texto?mesa=5" | cut -c1-60)"
contem "   o aviso muda" "Pedidos do bar saindo na cozinha" "$(espera_aviso 'Pedidos do bar saindo na cozinha' 15 $BAR)"; foto_avisos 6-aviso-bar-na-cozinha
c "novo?mesa=8&setor=bar" >/dev/null; saiu_em 8 35 cozinha "   o próximo do bar já sai na cozinha"
abrir; sleep 4; contem "   a tela fala das duas" "| ● Bar: " "$(status)"; foto 7-tela-bar-fora; adb shell input keyevent KEYCODE_HOME
c "modo?bar=ligada" >/dev/null # abrir o app já testou, e ela ainda estava desligada: testa de novo logo depois
espera_sem_aviso 90 $BAR && certo "   ligaram a do bar: o app descobre sozinho e o aviso some" || ruim "   o aviso ficou: $(aviso $BAR)"
c "novo?mesa=9&setor=bar" >/dev/null; saiu_em 9 25 bar "   e o bar volta a sair no bar"

# ---- A da cozinha desligada
c "modo?impressora=fora" >/dev/null; c "novo?mesa=10" >/dev/null; sleep 3; c "novo?mesa=11&setor=bar" >/dev/null
saiu_em 11 35 bar "7. impressora da cozinha desligada: o bar continua saindo"
contem "   avisa qual é" "A impressora da cozinha não responde" "$(espera_aviso 'Cozinha: 1 pedido sem imprimir' 90 $COZINHA)"
sleep 130; confere "   a comida não vai parar no bar" "0" "$(c "papeis?mesa=10")"
c "modo?impressora=ligada" >/dev/null; saiu_em 10 140 cozinha "   ligaram: sai na cozinha"
espera_sem_aviso 10 $COZINHA && certo "   o aviso some" || ruim "   o aviso ficou: $(aviso $COZINHA)"

# ---- As duas desligadas
c "modo?impressora=fora&bar=fora" >/dev/null; c "novo?mesa=12" >/dev/null; c "novo?mesa=13&setor=bar" >/dev/null
contem "8. as duas desligadas: avisa da cozinha" "Cozinha: 1 pedido" "$(espera_aviso 'Cozinha: 1 pedido' 120 $COZINHA)"
contem "   e do bar" "Bar: 1 pedido" "$(espera_aviso 'Bar: 1 pedido' 150 $BAR)"
c "modo?impressora=ligada&bar=ligada" >/dev/null
saiu_em 12 140 cozinha "   ligaram as duas: a comida"; saiu 13 150 "   a bebida"
espera_sem_aviso 180 $BAR || ruim "   o aviso do bar ficou: $(aviso $BAR)" # sem abrir o app: 2 min, mais uma tentativa

# ---- A do bar sem papel: aceita a conexão e para no meio
c "modo?bar=presa" >/dev/null; c "novo?mesa=14&setor=bar" >/dev/null; sleep 8; c "novo?mesa=15" >/dev/null
saiu_em 15 80 cozinha "9. a do bar parou no meio (sem papel): a comida sai assim mesmo"
contem "   avisa" "A impressora do bar parou no meio" "$(espera_aviso 'parou no meio' 15 $BAR)"
c "modo?bar=ligada" >/dev/null; saiu 14 100 "   puseram papel: sai de novo, inteiro"
espera_sem_aviso 180 $BAR || ruim "   o aviso do bar ficou: $(aviso $BAR)"

c "novo?mesa=16&setor=bar" >/dev/null; saiu_em 16 25 bar "10. pedido do bar"; sleep 3; c "reimprimir?mesa=16" >/dev/null
saiu 16 25 "    mandaram reimprimir pelo painel" 2; confere "      no bar também" "bar bar" "$(c "onde?mesa=16")"

c "modo?confirmar=0" >/dev/null; c "novo?mesa=17&setor=bar" >/dev/null; c "novo?mesa=18" >/dev/null
saiu_em 18 30 cozinha "11. o servidor não confirma: a comida"; saiu_em 17 20 bar "    a bebida"
sleep 5; adb shell kill -9 "$(pid)"; sleep 50
confere "    o app reiniciou e não saiu de novo" "1 1" "$(c "papeis?mesa=17") $(c "papeis?mesa=18")"
c "modo?confirmar=1" >/dev/null; sleep 40; confere "    depois confirma" "impresso impresso" "$(c "pedido?mesa=17") $(c "pedido?mesa=18")"

c "modo?bar=fora" >/dev/null; c "novo?mesa=19&setor=bar" >/dev/null; sleep 45; adb shell kill -9 "$(pid)"; sleep 6; c "modo?bar=ligada" >/dev/null
saiu_em 19 60 bar "12. reiniciaram o app com pedido do bar esperando"

if [ "$TEM_BT" -gt 0 ]; then
  adb shell svc bluetooth disable >/dev/null 2>&1; sleep 3; c "novo?mesa=20" >/dev/null; c "novo?mesa=21&setor=bar" >/dev/null
  contem "13. desligaram o Bluetooth: um aviso só, com os pedidos das duas" "2 pedidos sem imprimir | O Bluetooth" "$(espera_aviso '2 pedidos sem imprimir | O Bluetooth' 40 $COZINHA)"
  confere "    o do bar não repete" "" "$(aviso $BAR)"
  adb shell svc bluetooth enable >/dev/null 2>&1; saiu_em 20 60 cozinha "    ligaram: a comida"; saiu_em 21 30 bar "    a bebida"
fi

# ---- Colaram o link do QR do bar, que não mostra a comida
religar bar "$DUAS"
contem "14. colaram o link do QR do bar: avisa" "A cozinha não vai imprimir" "$(espera_aviso 'A cozinha não vai imprimir' 25 $LINK)"
c "novo?mesa=22" >/dev/null; c "novo?mesa=23&setor=bar" >/dev/null; saiu_em 23 25 bar "    a bebida sai no bar"
sleep 8; confere "    a comida não sai em lugar errado" "0" "$(c "papeis?mesa=22")"
abrir; sleep 4; contem "    a tela explica" "Cole o do QR da cozinha" "$(status)"; foto 8-link-do-bar; adb shell input keyevent KEYCODE_HOME
religar teste "$DUAS"; saiu_em 22 30 cozinha "    colaram o certo: a comida sai"; confere "    o aviso some" "" "$(aviso $LINK)"

# ---- De volta a uma impressora só: igual ao que os outros clientes usam
religar teste ""; c bar_sem_sinal >/dev/null
c "novo?mesa=24&setor=bar" >/dev/null; saiu_em 24 25 cozinha "15. desmarcaram o bar: tudo na cozinha, como antes"
contem "      o papel" "MESA 24 (BAR)" "$(c "texto?mesa=24" | cut -c1-60)"
c "novo?mesa=25" >/dev/null; saiu_em 25 25 cozinha "    a comida também"
confere "    o painel sabe que é uma só" "0" "$(c eventos | grep app_iniciou | tail -1 | grep -c '2 impressoras')"

mkdir -p fotos; { c eventos; echo; adb logcat -d -v time -s MesaCertaServico MesaCertaImpressora MesaCertaBLE MesaCertaApi MesaCertaVigia; } > fotos/registro.txt
terminar "Duas impressoras" "TESTE|16"
