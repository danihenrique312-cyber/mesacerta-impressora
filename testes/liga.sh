#!/bin/bash
# Instala, configura e liga o serviço muitas vezes seguidas. No primeiro travamento, mostra por quê.
set -u
PKG=com.mesacerta.impressora.debug; CLS=com.mesacerta.impressora; SVC=$PKG/$CLS.ServicoImpressao; SAIDA=""
diz() { echo "$1"; SAIDA="$SAIDA$1%0A"; }
sh_() { adb shell "$@" 2>/dev/null | tr -d '\r'; }
python3 testes/servidor_falso.py & S=$!; trap 'kill $S' EXIT
adb root >/dev/null 2>&1; sleep 4; adb wait-for-device
printf "<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n<map><string name=\"impressora_mac\">00:11:22:33:44:55</string><string name=\"impressora_nome\">Teste</string><string name=\"restaurante_slug\">teste</string><string name=\"chave_equipe\">teste</string><boolean name=\"servico_ativo\" value=\"true\" /></map>\n" > /tmp/p.xml
adb push -q /tmp/p.xml /data/local/tmp/p.xml >/dev/null 2>&1
BONS=0; RUINS=0
for i in $(seq 1 18); do
  A=$([ $((i % 2)) = 0 ] && echo novo.apk || echo real.apk)
  adb uninstall $PKG >/dev/null 2>&1; adb install -g $A >/dev/null 2>&1
  adb shell dumpsys deviceidle whitelist "+$PKG" >/dev/null
  adb shell "run-as $PKG sh -c 'mkdir -p shared_prefs; cat /data/local/tmp/p.xml > shared_prefs/mesacerta_impressora.xml'"
  adb logcat -b all -c; adb shell am start-foreground-service -n "$SVC" >/dev/null 2>&1; sleep 11
  N=$(adb logcat -d | grep -A2 'FATAL EXCEPTION' | grep -c "Process: $PKG")
  if [ "$N" = 0 ] && [ -n "$(sh_ pidof $PKG)" ]; then BONS=$((BONS + 1)); else
    RUINS=$((RUINS + 1)); diz "vez $i ($A): travou ${N}x, processo '$(sh_ pidof $PKG)'"
    if [ $RUINS -le 2 ]; then
      while IFS= read -r l; do diz "   $l"; done < <(adb logcat -d | grep -A45 -m1 'FATAL EXCEPTION' | grep -vE 'GnssLoc|chatty|Zygote|art +:' | sed -E 's/^[0-9-]+ ([0-9:]+\.[0-9]+) +[0-9]+ +[0-9]+ /\1 /' | cut -c1-190 | head -42)
      while IFS= read -r l; do diz "   > $l"; done < <(adb logcat -d | grep -E "ActivityManager|MesaCerta" | grep -iE "mesacerta" | sed -E 's/^[0-9-]+ ([0-9:]+\.[0-9]+) +[0-9]+ +[0-9]+ /\1 /' | cut -c1-200 | head -14)
    fi
  fi
done
diz "ligou bem $BONS vezes, travou em $RUINS"
echo "::notice title=Liga $(sh_ getprop ro.build.version.release)::$SAIDA"
