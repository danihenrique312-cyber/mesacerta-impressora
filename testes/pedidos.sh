#!/bin/bash
# Testa o caminho inteiro do pedido, do servidor ao papel, num celular virtual, com servidor e
# impressora de mentira (servidor_falso.py). Uso: pedidos.sh [app com a impressora de mentira]
# LONGO=sim deixa a impressora 10 minutos desligada (o app antigo desistia em 9).
set -u
APK=${1:-falsa.apk}
PKG=com.mesacerta.impressora.debug
CLS=com.mesacerta.impressora
SVC=$PKG/$CLS.ServicoImpressao
RUINS=0; SAIDA=""
diz() { echo "$1"; SAIDA="$SAIDA$1%0A"; }
certo() { diz "ok      $1"; }
ruim() { diz "FALHOU  $1"; RUINS=$((RUINS + 1)); }
confere() { if [ "$2" = "$3" ]; then certo "$1"; else ruim "$1 (esperado: $2 | veio: $3)"; fi; }
contem() { case "$3" in *"$2"*) certo "$1: $3";; *) ruim "$1 (esperado: $2 | veio: $3)";; esac; }
sh_() { adb shell "$@" 2>/dev/null | tr -d '\r'; }
firmar() { # o celular virtual às vezes reinicia sozinho logo depois de ligar: espera ele ficar de pé 20 s seguidos
  local bons=0; for _ in $(seq 1 90); do
    if adb shell service check settings 2>/dev/null | grep -q ': found' && [ "$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ] && adb shell pm path android >/dev/null 2>&1; then bons=$((bons + 1)); else bons=0; fi
    [ $bons -ge 10 ] && return 0; sleep 2
  done; echo "o celular virtual não firmou"; }
travou() { adb logcat -d | grep -A2 'FATAL EXCEPTION' | grep -c "Process: $PKG"; } # só conta o nosso app
porque_travou() { adb logcat -d | grep -A14 'FATAL EXCEPTION' | grep -A12 "Process: $PKG" | grep -vE '^--' | sed -E 's/^[0-9-]+ ([0-9:]+)\.[0-9]+ +[0-9]+ +[0-9]+ /\1 /' | head -9 | cut -c1-200; }
c() { curl -s "http://127.0.0.1:8099/c/$1"; }
pid() { sh_ pidof "$PKG"; }

aviso() { # id da notificação: "título | texto", ou vazio
  sh_ dumpsys notification --noredact | awk -v p="pkg=$PKG " -v i=" id=$1 " '
    /NotificationRecord\(/ {d = index($0, p) > 0 && index($0, i) > 0}
    d && /android.title=/ {sub(/.*android.title=[A-Za-z.]* \(/, ""); sub(/\)$/, ""); t = $0}
    d && /android.text=/ {sub(/.*android.text=[A-Za-z.]* \(/, ""); sub(/\)$/, ""); x = $0}
    END {if (t != "") print t " | " x}'
}
toques() { adb logcat -b events -d | grep 'notification_alert' | grep -cE '\|1003\|[^,]*,[01],1'; } # quantas vezes tocou
espera_aviso() { # trecho, segundos
  local fim=$(($(date +%s) + $2)) a; while [ "$(date +%s)" -lt "$fim" ]; do a=$(aviso 1003); case "$a" in *"$1"*) echo "$a"; return 0;; esac; sleep 1; done; echo "não apareceu em $2s; agora: ${a:-nenhum aviso}"; return 1
}
espera_sem_aviso() { local fim=$(($(date +%s) + $1)); while [ "$(date +%s)" -lt "$fim" ]; do [ -z "$(aviso 1003)" ] && return 0; sleep 1; done; return 1; }
saiu() { # mesa, máximo de segundos, o que está sendo testado
  local ini; ini=$(date +%s)
  while [ $(($(date +%s) - ini)) -le "$2" ]; do [ "$(c "papeis?mesa=$1")" -ge 1 ] && { certo "$3: saiu em $(($(date +%s) - ini))s"; return 0; }; sleep 0.5; done
  ruim "$3: NÃO saiu em $2s"; return 1
}
tocar() { # toca num botão pelo id
  local b
  for _ in 1 2 3; do
    adb shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; adb pull -q /sdcard/u.xml /tmp/u.xml >/dev/null 2>&1
    b=$(tr '>' '\n' < /tmp/u.xml | grep "resource-id=\"$1\"" | head -1 | sed -E 's/.*bounds="\[([0-9]+),([0-9]+)\]\[([0-9]+),([0-9]+)\]".*/\1 \2 \3 \4/')
    # shellcheck disable=SC2086
    if [ -n "$b" ]; then set -- "$1" $b; adb shell input tap $((($2 + $4) / 2)) $((($3 + $5) / 2)); return 0; fi
    rolar; sleep 1
  done; return 1
}
rolar() { adb shell input swipe $((LARG / 2)) $((ALT * 7 / 10)) $((LARG / 2)) $((ALT * 3 / 10)) 300; }
ver_tela() { adb shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; adb pull -q /sdcard/u.xml /tmp/u.xml >/dev/null 2>&1; tr '>' '\n' < /tmp/u.xml | grep "resource-id=\"$PKG:id/$1\"" | sed -E "s/.* text=(\"([^\"]*)\"|'([^']*)').*/\2\3/" | head -1; }
na_frente() { sh_ dumpsys activity activities | grep -E 'ResumedActivity' | head -1 | sed 's/.*u0 //; s/ .*//'; }
tocar_texto() { # toca no que tem exatamente esse texto (linha de uma lista aberta)
  adb shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; adb pull -q /sdcard/u.xml /tmp/u.xml >/dev/null 2>&1
  local b; b=$(tr '>' '\n' < /tmp/u.xml | grep -F "text=\"$1\"" | tail -1 | sed -E 's/.*bounds="\[([0-9]+),([0-9]+)\]\[([0-9]+),([0-9]+)\]".*/\1 \2 \3 \4/')
  [ -n "$b" ] || return 1
  # shellcheck disable=SC2086
  set -- $b; adb shell input tap $((($1 + $3) / 2)) $((($2 + $4) / 2))
}
subir() { adb shell input swipe $((LARG / 2)) $((ALT * 3 / 10)) $((LARG / 2)) $((ALT * 8 / 10)) 200; sleep 1; }
escolher() { subir; tocar "$PKG:id/spinnerImpressora" && sleep 1 && tocar_texto "$1" || ruim "   não achei \"$1\" na lista de impressoras"; sleep 1; }
na_lista() { adb shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; adb pull -q /sdcard/u.xml /tmp/u.xml >/dev/null 2>&1; tr '>' '\n' < /tmp/u.xml | grep 'resource-id="android:id/text1"' | sed -E 's/.* text="([^"]*)".*/\1/' | head -1; }
fechar_teclado() { sh_ dumpsys input_method | grep -q 'mInputShown=true' && adb shell input keyevent KEYCODE_BACK; sleep 1; }
foto() { mkdir -p fotos; adb exec-out screencap -p > "fotos/$1.png" 2>/dev/null; }
abrir() { adb shell am start -W -n "$PKG/$CLS.MainActivity" >/dev/null 2>&1; }

configurar() {
  cat > /tmp/p.xml <<'XML'
<?xml version='1.0' encoding='utf-8' standalone='yes' ?>
<map>
    <string name="impressora_mac">00:11:22:33:44:55</string>
    <string name="impressora_nome">Teste</string>
    <string name="restaurante_slug">teste</string>
    <string name="chave_equipe">teste</string>
    <boolean name="servico_ativo" value="true" />
</map>
XML
  adb push -q /tmp/p.xml /data/local/tmp/p.xml >/dev/null 2>&1
  adb shell "run-as $PKG sh -c 'mkdir -p shared_prefs; cat /data/local/tmp/p.xml > shared_prefs/mesacerta_impressora.xml'"
}
ligar() { # apk
  adb uninstall "$PKG" >/dev/null 2>&1; adb install -g "$1" 2>&1 | tail -1 | grep -q Success || ruim "instalar $1"
  adb shell dumpsys deviceidle whitelist "+$PKG" >/dev/null; configurar
  adb shell am start-foreground-service -n "$SVC" >/dev/null 2>&1; sleep 8
}

adb root >/dev/null 2>&1; sleep 4; adb wait-for-device; firmar
python3 testes/servidor_falso.py & SERVIDOR=$!
trap 'kill $SERVIDOR 2>/dev/null' EXIT
sleep 1
read -r LARG ALT < <(sh_ wm size | grep -oE '[0-9]+x[0-9]+' | tail -1 | tr x ' ')
diz "Android $(sh_ getprop ro.build.version.release), $APK"
TEM_BT=$(sh_ pm list features | grep -c 'android.hardware.bluetooth$')
[ "$TEM_BT" -gt 0 ] && { adb shell svc bluetooth enable >/dev/null 2>&1; sleep 4; }
adb logcat -b all -c

# ---- Primeira vez no celular: recusar as permissões não pode derrubar o app
if [ "$(sh_ getprop ro.build.version.sdk)" -ge 31 ]; then
  adb uninstall "$PKG" >/dev/null 2>&1; adb install "$APK" >/dev/null 2>&1
  abrir; sleep 3
  for _ in 1 2 3 4 5 6; do case "$(na_frente)" in *[Pp]ermission*) tocar com.android.permissioncontroller:id/permission_deny_button; sleep 2;; esac; done
  sleep 2; confere "1. recusou as permissões: o app não fecha" "0" "$(travou)"
  contem "   a tela diz o que falta" "Falta permitir o Bluetooth" "$(ver_tela textoPendencia)"
  adb shell input keyevent KEYCODE_HOME; adb logcat -c
fi

# ---- A impressora Bluetooth de verdade, sem nenhuma impressora por perto
if [ -f real.apk ] && [ "$APK" = falsa.apk ]; then
  ligar real.apk
  FDS=$(sh_ ls "/proc/$(pid)/fd" | wc -l); P=$(pid)
  c "novo?mesa=R1" >/dev/null
  if [ "$TEM_BT" -gt 0 ]; then a=$(espera_aviso "1 pedido sem imprimir" 240); else a=$(espera_aviso "1 pedido sem imprimir" 60); fi
  contem "2. sem impressora por perto, avisa" "A impressora não responde" "$a"
  sleep 60; confere "   o app continua o mesmo, sem travar" "$P 0" "$(pid) $(travou)"
  DEPOIS=$(sh_ ls "/proc/$(pid)/fd" | wc -l)
  if [ $((DEPOIS - FDS)) -lt 12 ]; then certo "   conexões que não deram certo são fechadas ($FDS → $DEPOIS arquivos abertos)"; else ruim "   conexões ficando abertas ($FDS → $DEPOIS)"; fi
  diz "   contou ao painel: $(c eventos | grep '^falhou' | head -1 | cut -c1-150)"
  c "cancelar?mesa=R1" >/dev/null
  if [ "$TEM_BT" -gt 0 ]; then
    sleep 5; adb logcat -c; adb shell am stopservice -n "$SVC" >/dev/null 2>&1; sleep 2; c "novo?mesa=R2" >/dev/null
    adb shell am start-foreground-service -n "$SVC" >/dev/null 2>&1
    for _ in $(seq 1 60); do case "$(aviso 1001)" in *"Procurando a impressora"*) break;; esac; sleep 0.5; done
    contem "   a notificação mostra o andamento" 'Procurando a impressora "Teste"' "$(aviso 1001)"
    adb shell am stopservice -n "$SVC" >/dev/null 2>&1; sleep 3
    contem "   desligar no meio da tentativa larga a impressora na hora" "Parou de tentar" "$(adb logcat -d | grep -m1 -oE 'Parou de tentar.*')"
    c "cancelar?mesa=R2" >/dev/null
  fi
fi

# ---- Daqui em diante, com a impressora de mentira
ligar "$APK"
c "novo?mesa=1" >/dev/null
saiu 1 20 "3. pedido normal"
sleep 3; confere "   o painel sabe que saiu" "impresso" "$(c "pedido?mesa=1")"
confere "   sem aviso nenhum" "" "$(aviso 1003)"

abrir; sleep 4
tocar "$PKG:id/botaoTeste" || ruim "   não achei o botão de imprimir um teste"
saiu TESTE 12 "   botão Imprimir um teste"; sleep 2
contem "   o papel" "Se este papel saiu inteiro" "$(c "texto?mesa=TESTE" | tr -s ' /' ' ' | cut -c1-140)"; contem "   a tela" "Teste impresso" "$(ver_tela textoStatus)"
c "modo?impressora=fora" >/dev/null; sleep 1; tocar "$PKG:id/botaoTeste"; sleep 9
contem "   com a impressora desligada, a tela diz" "O teste não saiu" "$(ver_tela textoStatus)"
contem "   o painel fica sabendo do teste que saiu" 'Teste: saiu na impressora "Teste"' "$(c eventos | grep -m1 '^imprimiu: Teste')"
contem "   e do que não saiu, com o motivo" "Não consegui conectar à impressora" "$(c eventos | grep -m1 '^falhou: Teste em')"
contem "   o painel sabe qual é a impressora" 'impressora "Teste"' "$(c eventos | grep '^app_iniciou' | tail -1)"
adb shell input keyevent KEYCODE_HOME

adb logcat -b events -c; c "modo?impressora=fora" >/dev/null
c "novo?mesa=2" >/dev/null
contem "4. impressora desligada: avisa" "1 pedido sem imprimir" "$(espera_aviso '1 pedido sem imprimir' 60)"
# O celular virtual do Android 10 às vezes liga com todos os avisos mudos: aí não dá para conferir o som.
sh_ dumpsys notification | grep -q 'mDisableNotificationEffects=true' && MUDO=sim || MUDO=nao
confere_som() { if [ $MUDO = sim ]; then diz "--      $1: este celular virtual está mudo, não dá para conferir"; else confere "$1" "$2" "$(toques)"; fi; }
sleep 2; confere_som "   com som" "1"
diz "   canal: $(sh_ dumpsys notification | grep -m1 "mId='mesacerta_parado'" | grep -oE "mImportance=[0-9]|mSound=[^,]*" | paste -sd' ') | som padrão do celular: $(sh_ settings get system notification_sound) | volume: $(sh_ dumpsys audio | grep -A4 'STREAM_NOTIFICATION' | grep -m1 -oE 'Current:.*' | cut -c1-60) | $(adb logcat -b events -d | grep 'notification_alert' | grep '|1003|' | tail -1 | sed 's/.*notification_alert/notification_alert/' | cut -c1-110)"
c "novo?mesa=3" >/dev/null
contem "   mais um pedido" "2 pedidos sem imprimir" "$(espera_aviso '2 pedidos sem imprimir' 30)"
sleep 2; confere_som "   toca de novo" "2"
sleep 20; confere_som "   e não fica apitando" "2"
c "modo?impressora=ligada" >/dev/null
saiu 2 140 "   ligaram a impressora: pedido 2"; saiu 3 15 "   pedido 3"
espera_sem_aviso 10 && certo "   o aviso some" || ruim "   o aviso ficou: $(aviso 1003)"

c "modo?impressora=fora" >/dev/null; c "novo?mesa=4" >/dev/null; sleep 75
c "modo?impressora=ligada" >/dev/null; abrir
saiu 4 15 "5. abriram o app: testa na hora"; adb shell input keyevent KEYCODE_HOME

c "modo?impressora=fora" >/dev/null; c "novo?mesa=5" >/dev/null; sleep 100
P=$(pid); adb shell kill -9 "$P"; sleep 6
c "modo?impressora=ligada" >/dev/null
saiu 5 60 "6. reiniciaram o app com pedido esperando"

c "modo?servidor=fora" >/dev/null; c "novo?mesa=6" >/dev/null; sleep 20
c "modo?servidor=ok" >/dev/null
saiu 6 20 "7. servidor voltou"

c "modo?confirmar=0" >/dev/null; c "novo?mesa=7" >/dev/null
saiu 7 20 "8. servidor não confirma que saiu"
sleep 45; P=$(pid); adb shell kill -9 "$P"; sleep 45
confere "   não sai de novo, nem reiniciando o app" "1" "$(c "papeis?mesa=7")"
c "modo?confirmar=1" >/dev/null; sleep 40
confere "   depois confirma" "impresso" "$(c "pedido?mesa=7")"

c "modo?impressora=fora" >/dev/null; c "novo?mesa=8" >/dev/null; sleep 8
c "reimprimir?mesa=8" >/dev/null; sleep 12
confere "9. mandaram reimprimir com a impressora desligada: continua pendente" "pendente" "$(c "pedido?mesa=8")"
c "modo?impressora=ligada" >/dev/null
saiu 8 140 "   e sai quando ela volta"

c "modo?impressora=fora" >/dev/null; c "novo?mesa=9" >/dev/null; sleep 35 # entre a 2ª e a 3ª tentativa automática
c "modo?impressora=ligada" >/dev/null; c "reimprimir?mesa=9" >/dev/null
saiu 9 15 "10. reimpressão pelo painel"; sleep 30

c "modo?impressora=fora" >/dev/null; c "novo?mesa=10" >/dev/null; sleep 5; c "novo?mesa=11" >/dev/null; sleep 40
c "cancelar?mesa=10" >/dev/null; sleep 8 # se ele estivesse sendo testado bem nessa hora, ainda sairia
c "modo?impressora=ligada" >/dev/null
saiu 11 140 "11. cancelaram um pedido que esperava: o outro"; sleep 3
confere "    o cancelado não sai" "0" "$(c "papeis?mesa=10")"

c "novo?mesa=12&minutos=25" >/dev/null
saiu 12 20 "12. pedido de 25 minutos atrás"
contem "    o papel diz a hora do pedido" "PEDIDO FEITO AS $(TZ=$(sh_ getprop persist.sys.timezone) date -d '25 minutes ago' +%H:)" "$(c "texto?mesa=12" | cut -c1-90)"

if [ "$TEM_BT" -gt 0 ]; then
  adb logcat -b events -c; adb shell svc bluetooth disable >/dev/null 2>&1
  contem "13. desligaram o Bluetooth: avisa antes do pedido" "Ligue o Bluetooth" "$(espera_aviso 'Ligue o Bluetooth' 25)"
  c "novo?mesa=13" >/dev/null
  contem "    chegou pedido" "1 pedido sem imprimir | O Bluetooth" "$(espera_aviso '1 pedido sem imprimir | O Bluetooth' 25)"
  abrir; sleep 4
  contem "    abrir o app pede para ligar" "bluetooth" "$(na_frente)"
  tocar android:id/button1 || ruim "    não achei o botão de permitir"
  saiu 13 40 "    ligaram pela tela do app"
  espera_sem_aviso 10 && certo "    o aviso some" || ruim "    o aviso ficou: $(aviso 1003)"
  adb shell input keyevent KEYCODE_HOME
fi

c "modo?impressora=presa" >/dev/null; c "novo?mesa=14" >/dev/null
contem "14. impressora parou no meio: avisa" "parou no meio" "$(espera_aviso 'parou no meio' 230)"
c "modo?impressora=ligada" >/dev/null
saiu 14 60 "    sai de novo, inteiro"

c "modo?impressora=presa" >/dev/null; c "novo?mesa=17" >/dev/null; sleep 10
adb shell am stopservice -n "$SVC" >/dev/null 2>&1; sleep 15; c "modo?impressora=ligada" >/dev/null
saiu 17 30 "16. desligaram e ligaram a impressão com um pedido saindo"; sleep 25
confere "    sai uma vez só" "1" "$(c "papeis?mesa=17")"

# Como foi na Angela em 29/12: a impressora escolhida não respondia, e desligar, ligar ou trocar
# deixava a próxima tentativa esperando a velha terminar (até 1 minuto e meio).
c "modo?impressora=muda" >/dev/null; c "novo?mesa=18" >/dev/null; sleep 8
contem "17. a impressora não responde: mostra o andamento" "Procurando a impressora" "$(aviso 1001)"
c "modo?impressora=ligada" >/dev/null
adb shell am stopservice -n "$SVC" >/dev/null 2>&1; sleep 1; adb shell am start-foreground-service -n "$SVC" >/dev/null 2>&1
saiu 18 15 "    desligaram e ligaram"
c "modo?impressora=muda" >/dev/null; c "novo?mesa=19" >/dev/null; sleep 8; c "modo?impressora=ligada" >/dev/null
adb shell am start-foreground-service -n "$SVC" >/dev/null 2>&1
saiu 19 15 "    trocaram a impressora com o app ligado"
c "modo?impressora=muda" >/dev/null; abrir; sleep 3; ANTES=$(c "papeis?mesa=TESTE")
for _ in 1 2 3; do tocar "$PKG:id/botaoTeste"; sleep 1; done
contem "    apertaram o teste 3 vezes: a tela" "Procurando a impressora" "$(ver_tela textoStatus)"
c "modo?impressora=ligada" >/dev/null; adb shell am start-foreground-service -n "$SVC" >/dev/null 2>&1; sleep 4
tocar "$PKG:id/botaoTeste"; sleep 8
confere "    na impressora certa sai um só" "$((ANTES + 1))" "$(c "papeis?mesa=TESTE")"
adb shell input keyevent KEYCODE_HOME

if [ "${LONGO:-nao}" = sim ]; then
  c "modo?impressora=fora" >/dev/null; c "novo?mesa=15" >/dev/null; sleep 600
  c "modo?impressora=ligada" >/dev/null
  saiu 15 140 "15. 10 minutos com a impressora desligada"
  contem "    o papel diz a hora do pedido" "PEDIDO FEITO AS" "$(c "texto?mesa=15" | cut -c1-90)"
fi

# ---- A tela inteira, do jeito que se instala num cliente
if [ "$TEM_BT" -gt 0 ]; then
  adb uninstall "$PKG" >/dev/null 2>&1; adb install -g "$APK" >/dev/null 2>&1; adb shell dumpsys deviceidle whitelist "+$PKG" >/dev/null
  # Tela do tamanho da de um celular simples (é onde a situação ficava escondida).
  adb shell wm size 720x1520; adb shell wm density 320; sleep 2; LARG=720; ALT=1520
  c "modo?impressora=ligada" >/dev/null; abrir; sleep 4
  confere "18. app novo: já vem escolhida a impressora, e não o fone" "MPT-III" "$(na_lista)"; foto 1-aberto
  escolher "JBL Tune 510BT (fone ou som)"
  contem "    escolheram o fone: a tela avisa" "é fone ou som, não impressora" "$(ver_tela textoPendencia)"; foto 2-fone
  escolher "Impressora velha"
  tocar "$PKG:id/campoSlug"; adb shell input text teste; fechar_teclado
  tocar "$PKG:id/campoChave"; adb shell input text teste; fechar_teclado
  tocar "$PKG:id/botaoLigar"; sleep 5; tocar "$PKG:id/botaoTeste" || ruim "    não achei o botão de teste"; sleep 3
  contem "    ligaram na impressora errada e pediram um teste" "Procurando a impressora" "$(ver_tela textoStatus)"; foto 3-procurando
  ANTES=$(c "papeis?mesa=TESTE")
  escolher "MPT-III"; sleep 2; subir; tocar "$PKG:id/botaoTeste"; sleep 9
  confere "    trocaram na lista, com o app ligado: o teste sai" "$((ANTES + 1))" "$(c "papeis?mesa=TESTE")"
  contem "    a tela" "Teste impresso" "$(ver_tela textoStatus)"; foto 4-impresso
  c "novo?mesa=20" >/dev/null; saiu 20 15 "    e o pedido também"
  c "modo?impressora=fora" >/dev/null; sleep 1; tocar "$PKG:id/botaoTeste"; sleep 9
  contem "    com ela desligada, a tela explica" "O teste não saiu em" "$(ver_tela textoStatus)"; foto 5-nao-saiu
  subir; subir; tocar "$PKG:id/botaoParear"; sleep 3; contem "    o botão Parear abre o Bluetooth do celular" "ettings" "$(na_frente)"; foto 6-parear
  contem "    o painel sabe da troca" "trocaram a impressora" "$(c eventos | grep '^app_iniciou' | tail -1)"
  adb shell input keyevent KEYCODE_HOME; adb shell wm size reset; adb shell wm density reset
fi

sleep 5; REPETIDOS=$(c ordem | tr ' ' '\n' | grep -v '^TESTE$' | sort | uniq -d | paste -sd' ')
confere "Nenhum pedido saiu duas vezes" "" "$REPETIDOS"
confere "O app não travou nenhuma vez" "0" "$(travou)"
[ "$(travou)" -gt 0 ] && diz "   POR QUE TRAVOU: $(porque_travou | paste -sd'~')"
diz "Ordem em que saíram: $(c ordem)"
[ "$RUINS" = 0 ] && diz "TUDO CERTO" || diz "$RUINS FALHARAM"
echo "::notice title=Pedidos no Android $(sh_ getprop ro.build.version.release) ($APK)::$SAIDA"
exit $((RUINS > 0))
