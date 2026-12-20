#!/bin/bash
# Testa o app num celular virtual (COM_ANTIGO=sim compara com o build-44). O celular virtual não
# tem impressora, então a impressão é ligada gravando a configuração direto. O código do
# restaurante é inválido de propósito: "código incorreto" prova que o app falou com o servidor.
set -u
PKG=com.mesacerta.impressora.debug
CLS=com.mesacerta.impressora
SVC=$PKG/$CLS.ServicoImpressao
SAIDA=""
diz() { echo "$1"; SAIDA="$SAIDA$1%0A"; }
sh_() { adb shell "$@" 2>/dev/null | tr -d '\r'; }
firmar() { # o celular virtual às vezes reinicia sozinho logo depois de ligar: espera ele ficar de pé 20 s seguidos
  local bons=0; for _ in $(seq 1 90); do
    if adb shell service check settings 2>/dev/null | grep -q ': found' && [ "$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ] && adb shell pm path android >/dev/null 2>&1; then bons=$((bons + 1)); else bons=0; fi
    [ $bons -ge 10 ] && return 0; sleep 2
  done; echo "o celular virtual não firmou"; }
travou() { adb logcat -d | grep -A2 'FATAL EXCEPTION' | grep -c "Process: $PKG"; } # só conta o nosso app
porque_travou() { adb logcat -d | grep -A14 'FATAL EXCEPTION' | grep -A12 "Process: $PKG" | grep -vE '^--' | sed -E 's/^[0-9-]+ ([0-9:]+)\.[0-9]+ +[0-9]+ +[0-9]+ /\1 /' | head -9 | cut -c1-200; }

no_ar() { sh_ dumpsys activity services "$PKG" | grep -q "isForeground=true"; }
pid() { sh_ pidof "$PKG"; }
texto() { sh_ dumpsys notification --noredact | awk -v p="pkg=$PKG" '/NotificationRecord/ {d = index($0, p) > 0} d && /android.text=/ {sub(/.*android.text=[A-Za-z]* \(/, ""); sub(/\)$/, ""); print}' | head -3 | paste -sd'|'; }
tocar() { # toca num botão pelo id
  for _ in 1 2 3; do
    adb shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; adb pull -q /sdcard/u.xml /tmp/u.xml >/dev/null 2>&1
    b=$(tr '>' '\n' < /tmp/u.xml | grep "resource-id=\"$1\"" | head -1 | sed -E 's/.*bounds="\[([0-9]+),([0-9]+)\]\[([0-9]+),([0-9]+)\]".*/\1 \2 \3 \4/')
    if [ -n "$b" ]; then set -- "$1" $b; adb shell input tap $(( ($2 + $4) / 2 )) $(( ($3 + $5) / 2 )); return 0; fi
    adb shell input swipe $((LARG / 2)) $((ALT * 7 / 10)) $((LARG / 2)) $((ALT * 3 / 10)) 300; sleep 1
  done; return 1
}
ver_tela() { adb shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; adb pull -q /sdcard/u.xml /tmp/u.xml >/dev/null 2>&1; tr '>' '\n' < /tmp/u.xml | grep "resource-id=\"$PKG:id/$1\"" | sed -E 's/.* text="([^"]*)".*/\1/' | head -1; }
espera_no_ar() { for i in $(seq 1 "$1"); do no_ar && { echo "$i"; return 0; }; sleep 1; done; return 1; }

configurar() {
  cat > /tmp/p.xml <<'XML'
<?xml version='1.0' encoding='utf-8' standalone='yes' ?>
<map>
    <string name="impressora_mac">00:11:22:33:44:55</string>
    <string name="impressora_nome">Teste</string>
    <string name="restaurante_slug">teste-do-app</string>
    <string name="chave_equipe">codigoinvalido</string>
    <boolean name="servico_ativo" value="true" />
</map>
XML
  adb push -q /tmp/p.xml /data/local/tmp/p.xml >/dev/null 2>&1
  adb shell "run-as $PKG sh -c 'mkdir -p shared_prefs; cat /data/local/tmp/p.xml > shared_prefs/mesacerta_impressora.xml'"
}
instalar() { adb uninstall "$PKG" >/dev/null 2>&1; adb install -g "$1" 2>&1 | tail -1; }

testar() { # nome, apk
  local N=$1 APK=$2 t p1
  diz "===== $N ====="
  diz "instala: $(instalar "$APK")"
  adb logcat -c
  adb shell am start -W -n "$PKG/$CLS.MainActivity" >/dev/null 2>&1; sleep 4
  tocar "$PKG:id/botaoBateria" || diz "não achei o botão da bateria"
  sleep 4
  if sh_ dumpsys activity activities | grep -E "ResumedActivity" | grep -q RequestIgnoreBattery; then
    diz "1. botão da bateria: ABRIU o pedido do Android"
    tocar "android:id/button1"; sleep 2
  else diz "1. botão da bateria: NÃO abriu nada ($(adb logcat -d | grep -i 'does not hold permission' | head -1 | sed 's/.*: Requested/Requested/' | cut -c1-110))"; fi
  diz "   liberado na bateria: $(sh_ dumpsys deviceidle whitelist | grep -c "$PKG")"
  diz "   aviso na tela: $(ver_tela textoAvisoBateria | cut -c1-70)"

  adb shell input keyevent KEYCODE_HOME; adb shell am force-stop "$PKG"; configurar; adb logcat -c
  adb shell am start-foreground-service -n "$SVC" >/dev/null 2>&1; sleep 10
  diz "2. ligado: $(no_ar && echo sim || echo NÃO) | $(texto)"

  # celular parado em cima do balcão, fora da tomada, tela apagada
  adb shell dumpsys battery unplug >/dev/null; adb shell input keyevent KEYCODE_SLEEP; sleep 2
  local ocioso; ocioso=$(sh_ dumpsys deviceidle force-idle deep | head -1); sleep 70
  diz "3. celular parado com a tela apagada ($ocioso / $(sh_ dumpsys deviceidle get deep)): $(texto)"
  adb shell dumpsys deviceidle unforce >/dev/null 2>&1; adb shell dumpsys battery reset >/dev/null; adb shell input keyevent KEYCODE_WAKEUP; sleep 8

  # o Android mata o app pra economizar
  for v in 1 2 3; do
    p1=$(pid); [ -z "$p1" ] && { diz "4.$v não tinha o que matar: o app já estava fora"; continue; }
    adb shell kill -9 "$p1"; sleep 1
    if t=$(espera_no_ar 100); then diz "4.$v app morto pelo sistema: voltou em ${t}s"; else diz "4.$v app morto pelo sistema: NÃO voltou em 100s"; fi
    sleep 4
  done
  diz "   erros: $(adb logcat -d | grep -cE 'ForegroundServiceStartNotAllowed')x bloqueio do Android, $(travou)x travou | $(texto)"
  [ "$(travou)" -gt 0 ] && diz "   POR QUE TRAVOU: $(porque_travou | paste -sd'~')"
  diz "   outros programas do celular que travaram: $(adb logcat -d | grep -A2 'FATAL EXCEPTION' | grep -oE 'Process: [^,]+' | grep -v "$PKG" | sort | uniq -c | paste -sd' ' | cut -c1-160)"

  # o serviço é encerrado (limpeza de memória, economia de bateria do fabricante)
  configurar; adb shell am start-foreground-service -n "$SVC" >/dev/null 2>&1; sleep 6
  adb shell am stopservice -n "$SVC" >/dev/null 2>&1; sleep 2
  if t=$(espera_no_ar 100); then diz "5. serviço encerrado pelo sistema: voltou em ${t}s"; else diz "5. serviço encerrado pelo sistema: NÃO voltou em 100s"; fi

  # bateria do app em "Restrito" (o que o celular faz com app que acha que gasta demais)
  configurar; adb shell am start-foreground-service -n "$SVC" >/dev/null 2>&1; sleep 6; adb shell input keyevent KEYCODE_HOME; adb logcat -c
  adb shell cmd appops set "$PKG" RUN_ANY_IN_BACKGROUND ignore; sleep 90
  diz "10. bateria em Restrito: serviço $(no_ar && echo 'continua' || echo 'ENCERRADO pelo Android') | processo $([ -n "$(pid)" ] && echo vivo || echo morto) | $(adb logcat -d | grep -iE 'Stopping service due to app idle|background.restrict|fgs.*(stop|restrict)' | head -1 | cut -c1-120)"
  adb shell am broadcast -a com.mesacerta.impressora.CONFERIR -n "$PKG/$CLS.ReiniciarReceiver" >/dev/null 2>&1; sleep 8
  diz "    o vigia tentou religar $(adb logcat -d -s MesaCertaVigia | grep -c religando)x em 90s"
  diz "    depois do vigia: serviço $(no_ar && echo no ar || echo parado) | avisos: $(texto | cut -c1-230) | travou $(travou)x"
  adb shell am start -W -n "$PKG/$CLS.MainActivity" >/dev/null 2>&1; sleep 5
  diz "    abrindo o app: serviço $(no_ar && echo no ar || echo parado) | tela: $(ver_tela textoAvisoBateria | cut -c1-60)"
  if tocar "$PKG:id/botaoBateria"; then sleep 4; diz "    botão da bateria abre: $(sh_ dumpsys activity activities | grep -E 'ResumedActivity' | head -1 | sed 's/.*u0 //; s/ .*//')"; tocar "android:id/button1"; sleep 3; fi
  diz "    restrição depois de liberar: $(sh_ cmd appops get "$PKG" RUN_ANY_IN_BACKGROUND | head -1) | na lista livre: $(sh_ dumpsys deviceidle whitelist | grep -c "$PKG")"
  adb shell cmd appops set "$PKG" RUN_ANY_IN_BACKGROUND allow; adb shell input keyevent KEYCODE_HOME
  diz "    tirando a restrição: serviço $(t=$(espera_no_ar 150) && echo "voltou ao normal em ${t}s" || echo 'NÃO voltou em 150s')"; sleep 5
  diz "    avisos: $(texto | cut -c1-120)"
}

adb root >/dev/null 2>&1; sleep 4; adb wait-for-device; firmar
read -r LARG ALT < <(sh_ wm size | grep -oE '[0-9]+x[0-9]+' | tail -1 | tr x ' ')
diz "Tela ${LARG}x${ALT}. Android $(sh_ getprop ro.build.version.release), $(sh_ getprop ro.product.model)"
if [ "${COM_ANTIGO:-nao}" = sim ]; then
  testar "ANTIGO (build-44)" antigo-44.apk
  adb uninstall "$PKG" >/dev/null 2>&1
  adb install -g antigo-43.apk >/dev/null 2>&1
  diz "6. atualizar 43 -> 44 por cima: $(adb install -r -g antigo-44.apk 2>&1 | grep -oE 'Success|INSTALL_FAILED[A-Z_]*' | head -1)"
fi
testar "NOVO" novo.apk

diz "6. atualizar por cima: $(adb install -r -g novo-2.apk 2>&1 | grep -oE 'Success|INSTALL_FAILED[A-Z_]*' | head -1), versão $(sh_ dumpsys package "$PKG" | grep -m1 versionName | tr -d ' '), serviço $(t=$(espera_no_ar 60) && echo "voltou em ${t}s" || echo "NÃO voltou")"
diz "   registro: $(adb logcat -d -s MesaCertaServico | grep -o 'Serviço iniciado.*' | tail -1 | cut -c1-230)"

adb shell cmd appops write-settings >/dev/null 2>&1 # senão o celular virtual reinicia esquecendo que a restrição saiu
adb reboot; adb wait-for-device; for _ in $(seq 1 90); do [ "$(sh_ getprop sys.boot_completed)" = 1 ] && break; sleep 2; done
adb root >/dev/null 2>&1; sleep 4; adb wait-for-device
diz "7. celular reiniciado: $(t=$(espera_no_ar 300) && echo "voltou em ${t}s" || echo "NÃO voltou") | $(adb logcat -d -s MesaCertaServico | grep -o 'Serviço iniciado: [^.]*' | tail -1)"

# a equipe desliga: tem que ficar desligado
adb shell input keyevent KEYCODE_WAKEUP; adb shell wm dismiss-keyguard >/dev/null 2>&1
adb shell am start -W -n "$PKG/$CLS.MainActivity" >/dev/null 2>&1; sleep 4
diz "8. botão antes: $(ver_tela botaoLigar)"; tocar "$PKG:id/botaoLigar"; sleep 4
diz "   botão depois: $(ver_tela botaoLigar) | vigia ainda marcado: $(sh_ dumpsys alarm | grep -A4 "Alarm{.* $PKG}" | grep -c 'CONFERIR')"
adb shell am broadcast -a com.mesacerta.impressora.CONFERIR -n "$PKG/$CLS.ReiniciarReceiver" >/dev/null 2>&1; sleep 45
diz "   45s depois de desligar, com o vigia chamado: $(no_ar && echo 'LIGOU SOZINHO (errado)' || echo 'continua desligado (certo)')"

# sem liberar a bateria: avisa em vez de travar
adb shell dumpsys deviceidle whitelist "-$PKG" >/dev/null 2>&1; adb shell am force-stop "$PKG"; configurar; adb shell input keyevent KEYCODE_HOME; adb logcat -c
adb shell am start -n "$PKG/$CLS.MainActivity" >/dev/null 2>&1; sleep 6; adb shell input keyevent KEYCODE_HOME; sleep 20
p1=$(pid); adb shell kill -9 "$p1"; sleep 40
diz "9. bateria SEM liberar e app morto: serviço $(no_ar && echo 'voltou' || echo 'parado') | $(texto) | travou $(travou)x"
echo "::notice title=Android $(sh_ getprop ro.build.version.release)::$SAIDA"
