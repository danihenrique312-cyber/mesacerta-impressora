# Funções dos testes de impressão num celular virtual (pedidos.sh e duas.sh). Servidor e impressoras
# são de mentira (servidor_falso.py), e o app a testar está em $APK.
PKG=com.mesacerta.impressora.debug
CLS=com.mesacerta.impressora
SVC=$PKG/$CLS.ServicoImpressao
RUINS=0; SAIDA=""; PARTES=()
diz() { # o GitHub corta anotação comprida: o relatório vai em partes
  echo "$1"; [ $((${#SAIDA} + ${#1})) -gt 3000 ] && { PARTES+=("$SAIDA"); SAIDA=""; }
  SAIDA="$SAIDA$1%0A"
}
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

# ---- Avisos. O número é o da notificação: 1003 é a impressora (ou a da cozinha, com duas).
aviso() { # número: "título | texto", ou vazio
  sh_ dumpsys notification --noredact | awk -v p="pkg=$PKG " -v i=" id=$1 " '
    /NotificationRecord\(/ {d = index($0, p) > 0 && index($0, i) > 0}
    d && /android.title=/ {sub(/.*android.title=[A-Za-z.]* \(/, ""); sub(/\)$/, ""); t = $0}
    d && /android.text=/ {sub(/.*android.text=[A-Za-z.]* \(/, ""); sub(/\)$/, ""); x = $0}
    END {if (t != "") print t " | " x}'
}
espera_aviso() { # trecho, segundos, número
  local id=${3:-1003} fim=$(($(date +%s) + $2)) a; while [ "$(date +%s)" -lt "$fim" ]; do a=$(aviso "$id"); case "$a" in *"$1"*) echo "$a"; return 0;; esac; sleep 1; done; echo "não apareceu em $2s; agora: ${a:-nenhum aviso}"; return 1
}
espera_sem_aviso() { # segundos, número
  local id=${2:-1003} fim=$(($(date +%s) + $1)); while [ "$(date +%s)" -lt "$fim" ]; do [ -z "$(aviso "$id")" ] && return 0; sleep 1; done; return 1
}

# ---- Papéis
saiu() { # mesa, máximo de segundos, o que está sendo testado, quantos papéis (1)
  local ini; ini=$(date +%s)
  while [ $(($(date +%s) - ini)) -le "$2" ]; do [ "$(c "papeis?mesa=$1")" -ge "${4:-1}" ] && { certo "$3: saiu em $(($(date +%s) - ini))s"; return 0; }; sleep 0.5; done
  ruim "$3: NÃO saiu em $2s"; return 1
}

# ---- A tela
olhar() { adb shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; adb pull -q /sdcard/u.xml /tmp/u.xml >/dev/null 2>&1; tr '>' '\n' < /tmp/u.xml; }
rolar() { adb shell input swipe $((LARG / 2)) $((ALT * 7 / 10)) $((LARG / 2)) $((ALT * 3 / 10)) 300; }
tocar() { # toca num botão pelo id; ou, com "texto=...", no que tem esse trecho escrito
  local b procura="resource-id=\"$1\""
  case "$1" in texto=*) procura=" text=\"[^\"]*${1#texto=}";; esac
  for _ in 1 2 3; do
    b=$(olhar | grep "$procura" | head -1 | sed -E 's/.*bounds="\[([0-9]+),([0-9]+)\]\[([0-9]+),([0-9]+)\]".*/\1 \2 \3 \4/')
    # shellcheck disable=SC2086
    if [ -n "$b" ]; then set -- "$1" $b; adb shell input tap $((($2 + $4) / 2)) $((($3 + $5) / 2)); return 0; fi
    rolar; sleep 1
  done; return 1
}
ver_tela() { olhar | grep "resource-id=\"$PKG:id/$1\"" | sed -E "s/.* text=(\"([^\"]*)\"|'([^']*)').*/\2\3/" | head -1; }
fechar_teclado() { sh_ dumpsys input_method | grep -q 'mInputShown=true' && { adb shell input keyevent KEYCODE_BACK; sleep 1; }; }
na_frente() { sh_ dumpsys activity activities | grep -E 'ResumedActivity' | head -1 | sed 's/.*u0 //; s/ .*//'; }
abrir() { adb shell am start -W -n "$PKG/$CLS.MainActivity" >/dev/null 2>&1; }

# ---- O app
configurar() { # código do link, outras linhas da configuração
  cat > /tmp/p.xml <<XML
<?xml version='1.0' encoding='utf-8' standalone='yes' ?>
<map>
    <string name="impressora_mac">00:11:22:33:44:AA</string>
    <string name="impressora_nome">Teste</string>
    <string name="restaurante_slug">teste</string>
    <string name="chave_equipe">$1</string>
    <boolean name="servico_ativo" value="true" />
    $2
</map>
XML
  adb push -q /tmp/p.xml /data/local/tmp/p.xml >/dev/null 2>&1
  adb shell "run-as $PKG sh -c 'mkdir -p shared_prefs; cat /data/local/tmp/p.xml > shared_prefs/mesacerta_impressora.xml'"
}
instalar() { # apk
  adb uninstall "$PKG" >/dev/null 2>&1; adb install -g "$1" 2>&1 | tail -1 | grep -q Success || ruim "instalar $1"
  adb shell dumpsys deviceidle whitelist "+$PKG" >/dev/null
}
ligar() { # apk, código do link, outras linhas da configuração
  instalar "$1"; configurar "${2:-teste}" "${3:-}"
  adb shell am start-foreground-service -n "$SVC" >/dev/null 2>&1; sleep 8
}

comecar() { # espera o celular virtual e liga o servidor de mentira
  adb root >/dev/null 2>&1; sleep 4; adb wait-for-device; firmar
  python3 testes/servidor_falso.py & SERVIDOR=$!
  trap 'kill $SERVIDOR 2>/dev/null' EXIT
  sleep 1
  read -r LARG ALT < <(sh_ wm size | grep -oE '[0-9]+x[0-9]+' | tail -1 | tr x ' ')
  diz "Android $(sh_ getprop ro.build.version.release), $APK"
  TEM_BT=$(sh_ pm list features | grep -c 'android.hardware.bluetooth$')
  [ "$TEM_BT" -gt 0 ] && { adb shell svc bluetooth enable >/dev/null 2>&1; sleep 4; }
  adb logcat -b all -c
}
terminar() { # nome do teste, mesas que podem sair mais de uma vez
  sleep 5
  confere "Nenhum pedido saiu duas vezes" "" "$(c ordem | tr ' ' '\n' | grep -vxE "${2:-nenhuma}" | sort | uniq -d | paste -sd' ')"
  confere "O app não travou nenhuma vez" "0" "$(travou)"
  [ "$(travou)" -gt 0 ] && diz "   POR QUE TRAVOU: $(porque_travou | paste -sd'~')"
  diz "Ordem em que saíram: $(c ordem)"
  [ "$RUINS" = 0 ] && diz "TUDO CERTO" || diz "$RUINS FALHARAM"
  PARTES+=("$SAIDA"); local n=0 android; android=$(sh_ getprop ro.build.version.release)
  for parte in "${PARTES[@]}"; do n=$((n + 1)); echo "::notice title=$1 no Android $android ($APK), parte $n de ${#PARTES[@]}::$parte"; done
  exit $((RUINS > 0))
}
