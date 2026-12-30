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
